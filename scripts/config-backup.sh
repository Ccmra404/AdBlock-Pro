#!/system/bin/sh
umask 077

AGH=${ABP_AGH_DIR:-/data/adb/adblockpro}
STATE=${ABP_STATE_DIR:-/data/adb/bindhosts_personal}
TOOL=${ABP_TOOL:-$AGH/scripts/tool.sh}
BOOTSTRAP=${ABP_BOOTSTRAP:-$AGH/bin/adblock-bootstrap}
ENGINE=${ABP_ENGINE:-$AGH/bin/abp-dns}
COMPAT=${ABP_COMPAT:-$AGH/scripts/compat.sh}
TAR=${ABP_TAR:-tar}
. "$COMPAT" || exit 1

if [ "${ABP_CONFIG_BACKUP_LOCKED:-0}" != 1 ]; then
  export ABP_CONFIG_BACKUP_LOCKED=1
  exec "$BB" flock -n "$STATE/update.lock" "$BB" sh "$0" __locked "$@"
fi
if [ "${ABP_CONFIG_AI_LOCKED:-0}" != 1 ]; then
  mkdir -p "$STATE/ai" || exit 1
  export ABP_CONFIG_AI_LOCKED=1
  exec "$BB" flock -n "$STATE/ai/worker.lock" "$BB" sh "$0" "$@" || {
    echo '[!] AI 配置任务正在运行，稍后再试。' >&2; exit 1;
  }
fi

RESTORE_GATE="$STATE/config-restore.lock"
restore_gate_owned() {
  [ -n "${ABP_CONFIG_RESTORE_TOKEN:-}" ] &&
    [ "$(cat "$RESTORE_GATE" 2>/dev/null)" = "$ABP_CONFIG_RESTORE_TOKEN" ] || return 1
  if "$BB" flock -n "$RESTORE_GATE" "$BB" true >/dev/null 2>&1; then return 1; fi
  return 0
}
case "${1:-}" in
  __restore_gate_locked)
    shift
    printf '%s\n' "$ABP_CONFIG_RESTORE_TOKEN" > "$RESTORE_GATE" || exit 1
    chmod 600 "$RESTORE_GATE" || exit 1
    export ABP_CONFIG_RESTORE_GATE_LOCKED=1
    exec "$BB" sh "$0" "$@"
    ;;
esac
if { [ "${1:-}" = restore ] || { [ "${1:-}" = __locked ] && [ "${2:-}" = restore ]; }; } &&
  ! restore_gate_owned; then
  ABP_CONFIG_RESTORE_TOKEN="restore-$$-$(date +%s)"
  export ABP_CONFIG_RESTORE_TOKEN
  exec "$BB" flock -n "$RESTORE_GATE" "$BB" sh "$0" __restore_gate_locked "$@"
fi

DOWNLOAD=${ABP_DOWNLOAD_DIR:-/sdcard/Download/AdBlock Pro}
CONFIG_RUNTIME='settings.conf admin.auth abp-dns.json dns-cache bin/userfilters'
valid_name() {
  printf '%s\n' "$1" | "$BB" grep -Eq '^AdBlock-Pro-config-[0-9]{8}-[0-9]{6}(-[0-9]{1,10})?\.tar\.gz$'
}

validate_runtime_settings() {
  # Restored settings are later sourced by root scripts. Admit only literal
  # values for documented keys and the installer-defined runtime paths.
  "$BB" awk '
    { sub(/\r$/, "") }
    /^[[:blank:]]*($|#)/ { next }
    {
      sub(/[[:blank:]]+#.*$/, "")
      sub(/[[:blank:]]+$/, "")
      key = $0
      sub(/^readonly /, "", key)
      sub(/=.*/, "", key)
      if (seen[key]++) exit 1
    }
    /^readonly (AGH_DIR="\/data\/adb\/adblockpro"|BIN_DIR="\$AGH_DIR\/bin"|SCRIPT_DIR="\$AGH_DIR\/scripts"|PID_FILE="\$AGH_DIR\/bin\/agh[.]pid"|MOD_PATH="\/data\/adb\/modules\/bindhosts_personal")$/ {
      fixed_paths++
      paths[key] = $0
      next
    }
    /^(enable_iptables|block_ipv6_dns|enable_ipv6_dns)=(true|false)$/ ||
    /^block_dot_853=(on|off)$/ ||
    /^block_httpdns=(on|off)$/ ||
    /^block_doh=(on|off)$/ ||
    /^sni_block=(on|off)$/ ||
    /^notice_enabled=(on|off)$/ ||
    /^per_app_tproxy=(on|off)$/ ||
    /^per_app_dns_mode=(tproxy|redirect)$/ ||
    /^(redir_port|startup_timeout|boot_start_delay|boot_network_wait)=[0-9]+$/ ||
    /^(adg_user|adg_group)=[A-Za-z0-9_][A-Za-z0-9_-]*$/ ||
    /^timezone="[A-Za-z0-9_+:\/-]+"$/ ||
    /^ignore_(dest|src)_list="[0-9A-Fa-f.:\/[:blank:]]*"$/ ||
    /^trusted_wifi_ssids="([^"\\$`]|\\[\\"$`])*"$/ { print; next }
    { exit 1 }
    END {
      if (fixed_paths != 5) exit 1
      print paths["AGH_DIR"]
      print paths["BIN_DIR"]
      print paths["SCRIPT_DIR"]
      print paths["PID_FILE"]
      print paths["MOD_PATH"]
    }
  ' "$1"
}

copy_state_tree() {
  local source=$1 destination=$2 child name
  name=${source##*/}
  case "$name" in *.lock|runtime-request) return 0 ;; esac
  [ ! -L "$source" ] || return 1
  if [ -d "$source" ]; then
    mkdir -p "$destination" || return 1
    for child in "$source"/* "$source"/.[!.]* "$source"/..?*; do
      [ -e "$child" ] || [ -L "$child" ] || continue
      [ "$name" != ai ] || [ "${child##*/}" != jobs ] || continue
      copy_state_tree "$child" "$destination/${child##*/}" || return 1
    done
  else
    cp -p "$source" "$destination" || return 1
  fi
}

remove_state_tree() {
  local target=$1 child name
  name=${target##*/}
  case "$name" in *.lock|runtime-request) return 0 ;; esac
  if [ -d "$target" ] && [ ! -L "$target" ]; then
    for child in "$target"/* "$target"/.[!.]* "$target"/..?*; do
      [ -e "$child" ] || [ -L "$child" ] || continue
      [ "$name" != ai ] || [ "${child##*/}" != jobs ] || continue
      remove_state_tree "$child" || return 1
    done
    rmdir "$target" 2>/dev/null || :
  else
    rm -f "$target" || return 1
  fi
}

copy_config_state() {
  local state_item name
  for state_item in "$STATE"/* "$STATE"/.[!.]* "$STATE"/..?*; do
    [ -e "$state_item" ] || [ -L "$state_item" ] || continue
    name=${state_item##*/}
    case "$name" in webui-jobs|observations|debug|*.lock|runtime-request|root-family|backups|.restore-*|.config-backup-*|.abp-status.*|.abp-catalog.*) continue ;; esac
    copy_state_tree "$state_item" "$1/$name" || return 1
  done
}

copy_config_runtime() {
  local runtime_item
  for runtime_item in $CONFIG_RUNTIME; do
    mkdir -p "$1/$(dirname "$runtime_item")" || return 1
    cp -R "$AGH/$runtime_item" "$1/$runtime_item" || return 1
    if [ "$runtime_item" = abp-dns.json ]; then
      cmp -s "$AGH/$runtime_item" "$1/$runtime_item" || { echo '[!] abp-dns 正在写入配置，请稍后重试。' >&2; return 1; }
    fi
  done
}

clear_state() {
  local path
  for path in "$STATE"/* "$STATE"/.[!.]* "$STATE"/..?*; do
    [ -e "$path" ] || [ -L "$path" ] || continue
    case "${path##*/}" in webui-jobs|observations|debug|*.lock|runtime-request|root-family|backups|.abp-status.*|.abp-catalog.*) continue ;; esac
    remove_state_tree "$path" || return 1
  done
}

service_running() {
  local pid
  [ -r "$AGH/bin/agh.pid" ] || return 1
  pid=$(cat "$AGH/bin/agh.pid" 2>/dev/null)
  case "$pid" in ''|*[!0-9]*) return 1 ;; esac
  kill -0 "$pid" 2>/dev/null && [ -r "/proc/$pid/cmdline" ] &&
    "$BB" tr '\000' ' ' < "/proc/$pid/cmdline" | "$BB" grep -Fq "$AGH/bin/abp-dns"
}

backup() {
  local stage stamp dest
  [ ! -L "$DOWNLOAD" ] || { echo '[!] 下载目录不能是符号链接。' >&2; return 1; }
  mkdir -p "$DOWNLOAD" || return 1
  chmod 755 "$DOWNLOAD" || return 1
  stamp=$(date '+%Y%m%d-%H%M%S')
  dest="$DOWNLOAD/AdBlock-Pro-config-$stamp.tar.gz"
  [ ! -e "$dest" ] || dest="$DOWNLOAD/AdBlock-Pro-config-$stamp-$$.tar.gz"
  stage="$AGH/.config-backup.$$"
  mkdir -m 700 "$stage" "$stage/module-state" "$stage/dns-core" || return 1
  copy_config_state "$stage/module-state" && copy_config_runtime "$stage/dns-core" ||
    { rm -rf "$stage"; echo '[!] 配置备份读取失败。' >&2; return 1; }
  validate_runtime_settings "$stage/dns-core/settings.conf" >/dev/null || {
    rm -rf "$stage"; echo '[!] 当前运行设置格式无效，未生成无法恢复的备份。' >&2; return 1
  }
  [ -x "$ENGINE" ] && "$ENGINE" -check-config -config "$stage/dns-core/abp-dns.json" >/dev/null 2>&1 || {
    rm -rf "$stage"; echo '[!] 当前 abp-dns 配置无法校验，未生成无法恢复的备份。' >&2; return 1
  }
  ( set -C; : > "$dest.tmp" ) 2>/dev/null || { rm -rf "$stage"; echo '[!] 备份目标文件已存在。' >&2; return 1; }
  "$TAR" -czf "$dest.tmp" -C "$stage" module-state dns-core &&
    "$BOOTSTRAP" backup-check "$dest.tmp" &&
    chmod 600 "$dest.tmp" && mv "$dest.tmp" "$dest" || {
      rm -f "$dest.tmp"; rm -rf "$stage"; echo '[!] 配置备份创建或校验失败。' >&2; return 1;
    }
  rm -rf "$stage"
  echo "[备份] 完整配置已保存：$dest（包含账号和密钥，请妥善保管）"
}

restore() {
  local name=$1 input stage private old imported was_running=0 stop_request run_request
  local start_attempted=0 start_suppressed=0
  valid_name "$name" || { echo '[!] 备份文件名无效。' >&2; return 1; }
  input="$DOWNLOAD/$name"
  [ -f "$input" ] && [ ! -L "$input" ] || { echo '[!] 指定备份文件不存在或不是普通文件。' >&2; return 1; }
  stage="$AGH/.restore-$$"
  private="$stage/import.tar.gz"
  old="$stage/previous"
  mkdir -m 700 "$stage" "$old" || return 1
  cp "$input" "$private" && chmod 600 "$private" || { rm -rf "$stage"; return 1; }
  "$BOOTSTRAP" backup-check "$private" || { rm -rf "$stage"; echo '[!] 备份文件校验失败，未更改配置。' >&2; return 1; }
  mkdir "$stage/import" || { rm -rf "$stage"; return 1; }
  "$TAR" -xzf "$private" -C "$stage/import" || { rm -rf "$stage"; echo '[!] 备份解包失败，未更改配置。' >&2; return 1; }
  imported="$stage/import/dns-core"
  if [ ! -d "$imported" ]; then
    legacy="$stage/import/adguard-home"
    [ -d "$legacy" ] || {
      rm -rf "$stage"; echo '[!] 备份缺少 DNS 配置目录，未更改配置。' >&2; return 1;
    }
    mkdir -p "$imported/bin" || { rm -rf "$stage"; return 1; }
    cp -p "$legacy/admin.auth" "$imported/admin.auth" &&
      cp -p "$legacy/settings.conf" "$imported/settings.conf" &&
      { [ ! -d "$legacy/bin/userfilters" ] || cp -R "$legacy/bin/userfilters" "$imported/bin/userfilters"; } || {
        rm -rf "$stage"; echo '[!] 旧备份无法转换为 abp-dns 配置，未更改配置。' >&2; return 1;
      }
    legacy_port=$(sed -n 's/^redir_port=//p' "$imported/settings.conf" 2>/dev/null | head -n 1)
    case "$legacy_port" in ''|*[!0-9]*) legacy_port=5591 ;; esac
    [ -x "$ENGINE" ] || { rm -rf "$stage"; echo '[!] abp-dns 核心缺失，无法迁移旧备份。' >&2; return 1; }
    "$ENGINE" -migrate-legacy -legacy-yaml "$legacy/bin/AdGuardHome.yaml" \
      -legacy-cache "$legacy/bin/data/filters" -seed-defaults \
      -cache-dir "$AGH/dns-cache" -cache-out "$imported/dns-cache" \
      -config "$imported/abp-dns.json" -listen "127.0.0.1:$legacy_port" \
      -control-listen 127.0.0.1:3000 || {
        rm -rf "$stage"; echo '[!] 旧备份迁移失败，未更改配置。' >&2; return 1;
      }
  fi
  [ -s "$imported/admin.auth" ] &&
    [ -s "$imported/abp-dns.json" ] &&
    [ -s "$imported/settings.conf" ] &&
    [ -d "$stage/import/module-state" ] &&
    [ -d "$imported/bin/userfilters" ] || {
      rm -rf "$stage"; echo '[!] 备份缺少必需的 abp-dns 文件，未更改配置。' >&2; return 1;
    }
  validate_runtime_settings "$imported/settings.conf" > "$stage/settings.conf" &&
    mv -f "$stage/settings.conf" "$imported/settings.conf" || {
      rm -rf "$stage"; echo '[!] 备份中的运行设置无效，未更改配置。' >&2; return 1
    }
  # Older archives may include local query captures and diagnostics.
  rm -rf "$stage/import/module-state/observations" "$stage/import/module-state/debug" || { rm -rf "$stage"; return 1; }
  [ -x "$ENGINE" ] && "$ENGINE" -check-config -config "$imported/abp-dns.json" >/dev/null 2>&1 || {
    rm -rf "$stage"; echo '[!] 备份配置与当前 abp-dns 核心不兼容，未更改配置。' >&2; return 1;
  }
  service_running && was_running=1
  mkdir "$old/module-state" &&
    copy_config_runtime "$old/dns-core" && copy_config_state "$old/module-state" ||
    { rm -rf "$stage"; echo '[!] 当前配置无法安全暂存。' >&2; return 1; }
  stop_request="stop:restore-$$-$(date +%s)"
  run_request="run:restore-$$-$(date +%s)"
  ABP_DNS_REQUEST_TOKEN="$stop_request" "$BB" sh "$TOOL" stop || { rm -rf "$stage"; echo '[!] DNS 服务无法安全停止，未更改配置。' >&2; return 1; }
  restore_old() {
    local path
    for path in $CONFIG_RUNTIME; do
      rm -rf "$AGH/$path" || return 1
      mkdir -p "$AGH/$(dirname "$path")" || return 1
      cp -R "$old/dns-core/$path" "$AGH/$path" || return 1
    done
    rm -f "$AGH/warm-cache.bin"
    clear_state || return 1
    cp -R "$old/module-state/". "$STATE/" || return 1
  }
  install_import() {
    local path
    for path in $CONFIG_RUNTIME; do
      rm -rf "$AGH/$path" || return 1
      mkdir -p "$AGH/$(dirname "$path")" || return 1
      cp -R "$imported/$path" "$AGH/$path" || return 1
    done
    rm -f "$AGH/warm-cache.bin"
    clear_state || return 1
    cp -R "$stage/import/module-state/". "$STATE/" || return 1
    if [ -x "$BOOTSTRAP" ] && [ -f "$AGH/abp-dns.json" ]; then
      "$BOOTSTRAP" app-rules-rebind --config "$AGH/abp-dns.json" >/dev/null 2>&1 || :
    fi
  }
  start_for_restore() {
    local status current
    start_attempted=1
    ABP_DNS_EXPECT_RUNTIME_REQUEST="$stop_request" ABP_DNS_REQUEST_TOKEN="$run_request" "$BB" sh "$TOOL" start
    status=$?
    if [ "$status" = 75 ]; then
      current=$(cat "$STATE/runtime-request" 2>/dev/null)
      case "$current" in
        stop:*) if [ "$current" != "$stop_request" ]; then start_suppressed=1; return 0; fi ;;
      esac
    fi
    return "$status"
  }
  stop_failed_start() {
    local current rollback_stop
    [ "$start_attempted" = 1 ] || return 0
    current=$(cat "$STATE/runtime-request" 2>/dev/null)
    case "$current" in
      "$run_request") rollback_stop=$stop_request ;;
      stop:*) rollback_stop=$current ;;
      *) return 1 ;;
    esac
    ABP_DNS_EXPECT_RUNTIME_REQUEST="$current" ABP_DNS_REQUEST_TOKEN="$rollback_stop" "$BB" sh "$TOOL" stop
  }
  if ! install_import || { [ "$was_running" = 1 ] && ! start_for_restore; }; then
    echo '[!] 恢复未能启动 DNS，正在回滚原配置。' >&2
    if stop_failed_start && restore_old && { [ "$was_running" != 1 ] || start_for_restore; }; then
      rm -rf "$stage"; echo '[恢复] 已回滚到原配置。' >&2
    else
      echo "[!] 自动回滚未完成；原配置暂存于 $old" >&2
    fi
    return 1
  fi
  rm -rf "$stage"
  if [ "$start_suppressed" = 1 ]; then echo '[恢复] 配置已恢复；新的停止请求生效，DNS 保持停止。'
  elif [ "$was_running" = 1 ]; then echo '[恢复] 完整配置已恢复，DNS 服务已启动。'
  else echo '[恢复] 完整配置已恢复；服务恢复前处于停止状态，仍保持停止。'; fi
}

case "${1:-}" in __locked) shift ;; esac
case "${1:-}" in
  backup) [ "$#" -eq 1 ] || exit 2; backup ;;
  restore) [ "$#" -eq 2 ] || exit 2; restore "$2" ;;
  *) echo '[!] 用法：config-backup.sh backup | restore <备份文件名>' >&2; exit 2 ;;
esac
