#!/system/bin/sh
MODDIR=${0%/*}
. "$MODDIR/scripts/compat.sh" || exit 1

watchdog_only=0
[ "${1:-}" != --watchdog ] || watchdog_only=1

# Keep the old helper through staging so the previous WebUI still works.
if [ "$watchdog_only" = 0 ] && [ "$MODDIR" -ef /data/adb/modules/bindhosts_personal ]; then
  rm -f /data/adb/adblockpro/bin/adblock-ai
fi

history_log() {
  ( abp_append_history /data/adb/adblockpro/history.log line "$1" ) >/dev/null 2>&1 9>&- 8>&- || true
}

STATE_DIR=/data/adb/bindhosts_personal
AUTOSTART=$STATE_DIR/autostart
# Keep debug lifecycle evidence bounded and free of configuration or domains.
lifecycle_debug() {
  [ -f "$MODDIR/debug-build" ] || return 0
  [ "$watchdog_only" = 0 ] || return 0
  mkdir -p "$STATE_DIR/debug" 2>/dev/null || return 0
  boot_id=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)
  case "$boot_id" in ''|*[!a-fA-F0-9-]*) boot_id=unknown ;; esac
  debug_version=$(sed -n 's/^version=//p' "$MODDIR/module.prop" 2>/dev/null)
  case "$debug_version" in ''|*[!A-Za-z0-9._+-]*) debug_version=unknown ;; esac
  printf 'boot_id=%s\nversion=%s\nmigration=%s\n' "$boot_id" "$debug_version" "$1" > "$STATE_DIR/debug/lifecycle-service.tmp" &&
    chmod 600 "$STATE_DIR/debug/lifecycle-service.tmp" &&
    mv -f "$STATE_DIR/debug/lifecycle-service.tmp" "$STATE_DIR/debug/lifecycle-service"
}
# Temporary root may skip post-fs-data.sh; run idempotent state migration here.
if [ "$watchdog_only" = 0 ]; then
  lifecycle_debug started
  migration_result=missing
  if [ -x /data/adb/adblockpro/bin/adblock-bootstrap ]; then
    if /data/adb/adblockpro/bin/adblock-bootstrap migrate-state >/dev/null 2>&1; then
      migration_result=ok
    else
      migration_result=failed
      history_log "$(date '+%Y-%m-%d %H:%M:%S') [警告] 状态迁移失败，请查看环境诊断。"
    fi
  fi
  lifecycle_debug "$migration_result"
fi
# If a reboot interrupted a temporary query-log observation, restore its
# original setting before honoring the autostart preference.
"$BB" sh "$MODDIR/bindhosts.sh" --recover-observation >/dev/null 2>&1 || true
[ -f "$AUTOSTART" ] || printf 'on\n' > "$AUTOSTART"
# The module's DNS listener should start after Android has finished booting.
# Network readiness is only a bounded hint: no DNS or internet requests here.
# Existing installations keep their old settings.conf, so defaults live here.
BOOT_SETTINGS=/data/adb/adblockpro/settings.conf
boot_start_delay=8
boot_network_wait=20
[ ! -r "$BOOT_SETTINGS" ] || . "$BOOT_SETTINGS"

# Clamp untrusted/malformed settings to prevent accidental endless boot waits.
case "$boot_start_delay" in ''|*[!0-9]*) boot_start_delay=8 ;; esac
case "$boot_network_wait" in ''|*[!0-9]*) boot_network_wait=20 ;; esac
# Keep numeric test operands within Android mksh's signed 32-bit range.
[ ${#boot_start_delay} -le 2 ] || boot_start_delay=60
[ ${#boot_network_wait} -le 2 ] || boot_network_wait=90
[ "$boot_start_delay" -le 60 ] || boot_start_delay=60
[ "$boot_network_wait" -le 90 ] || boot_network_wait=90

# Android often stores per-network routes in non-main routing tables. Check
# all tables without resolving hostnames or requiring external internet access.
boot_route_ready() {
  ip_cmd=$(command -v ip 2>/dev/null)
  [ -n "$ip_cmd" ] || return 2
  routes=$("$ip_cmd" -4 route show table all 2>/dev/null)
  printf '%s\n' "$routes" | grep -Eq '^[[:space:]]*default[[:space:]]' && return 0
  routes=$("$ip_cmd" -6 route show table all 2>/dev/null)
  printf '%s\n' "$routes" | grep -Eq '^[[:space:]]*default[[:space:]]'
}

wait_for_boot_network() {
  local waited=0
  [ "$boot_network_wait" -gt 0 ] || return 0
  command -v ip >/dev/null 2>&1 || return 0
  while [ "$waited" -lt "$boot_network_wait" ]; do
    boot_route_ready && return 0
    sleep 2
    waited=$((waited + 2))
  done
  history_log "$(printf '%s [提示] 等待网络路由 %s 秒后仍未就绪，将离线启动 DNS 核心。' \
    "$(date '+%Y-%m-%d %H:%M:%S')" "$boot_network_wait")"
  return 0
}

# Start the module enable/disable watcher even when boot autostart is off.
# A manually resumed DNS service still needs lifecycle hooks and crash safety.
ABP_PROC_ROOT="${ABP_PROC_ROOT:-/proc}"
ABP_WATCHDOG_META="${ABP_WATCHDOG_META_FILE:-/data/adb/adblockpro/run/watchdog.meta}"
ABP_WATCHDOG_FUSE="${ABP_WATCHDOG_FUSE_FILE:-/data/adb/adblockpro/run/watchdog-fuse.json}"
ABP_WATCHDOG_BOOT_ID_FILE="${ABP_BOOT_ID_FILE:-/proc/sys/kernel/random/boot_id}"

# Last boot's runtime request, VPN pause state, and watchdog fuse must not survive a fresh boot.
if [ "$watchdog_only" = 0 ]; then
  rm -f "$STATE_DIR/runtime-request" "$STATE_DIR/vpn-compat-state" "$STATE_DIR/vpn-clear-count" "$ABP_WATCHDOG_FUSE"
fi

abp_watchdog_write_fuse() {
  local reason=$1 failures=$2 dir tmp ts payload
  case "$ABP_WATCHDOG_FUSE" in
    */*) dir=${ABP_WATCHDOG_FUSE%/*} ;;
    *) dir=. ;;
  esac
  [ -n "$dir" ] || dir=/
  [ -d "$dir" ] || ( abp_mkdir_p "$dir" ) >/dev/null 2>&1 9>&- 8>&- || return 1
  tmp="${ABP_WATCHDOG_FUSE}.tmp.$$"
  ts=$(date -u '+%Y-%m-%dT%H:%M:%SZ' 2>/dev/null 9>&- 8>&- || echo '')
  if [ -n "$ts" ]; then
    payload=$(printf '{"tripped":true,"reason":"%s","exit_code":1,"failures":%s,"tripped_at":"%s"}\n' "$reason" "$failures" "$ts")
  else
    payload=$(printf '{"tripped":true,"reason":"%s","exit_code":1,"failures":%s}\n' "$reason" "$failures")
  fi
  ( umask 077; printf '%s\n' "$payload" > "$tmp" ) 2>/dev/null 9>&- 8>&- || { rm -f "$tmp" 2>/dev/null 9>&- 8>&-; return 1; }
  mv -f "$tmp" "$ABP_WATCHDOG_FUSE" 2>/dev/null 9>&- 8>&- || { rm -f "$tmp" 2>/dev/null 9>&- 8>&-; return 1; }
}

abp_watchdog_read_boot_id() {
  local raw
  [ -r "$ABP_WATCHDOG_BOOT_ID_FILE" ] || return 1
  raw=$( { "$BB" tr -d '[:space:]' < "$ABP_WATCHDOG_BOOT_ID_FILE"; } 2>/dev/null 9>&- 8>&- ) || return 1
  case "$raw" in ''|*[!A-Za-z0-9-]*) return 1 ;; esac
  printf '%s' "$raw"
}

abp_watchdog_version_code() {
  local vc=unknown
  if [ -r "$MODDIR/module.prop" ]; then
    vc=$( { "$BB" awk -F= '$1 == "versionCode" { sub(/\r$/, "", $2); print $2; exit }' "$MODDIR/module.prop"; } 2>/dev/null 9>&- 8>&- ) || vc=''
    case "$vc" in ''|*[!0-9]*) vc=unknown ;; esac
  fi
  printf '%s' "$vc"
}

abp_watchdog_proc_stat() {
  local pid=$1
  case "$pid" in ''|*[!0-9]*) return 1 ;; esac
  [ -r "$ABP_PROC_ROOT/$pid/stat" ] || return 1
  (
    "$BB" awk '
      { buf = buf $0 "\n" }
      END {
        if (buf !~ /\)[[:space:]]+/) exit 1
        sub(/^.*\)[[:space:]]+/, "", buf)
        gsub(/[[:space:]]+$/, "", buf)
        n = split(buf, f, /[[:space:]]+/)
        if (n < 20) exit 1
        if (f[2] !~ /^[0-9]+$/ || f[20] !~ /^[0-9]+$/) exit 1
        printf "%s %s\n", f[2], f[20]
      }' "$ABP_PROC_ROOT/$pid/stat"
  ) 9>&- 8>&- 2>/dev/null
}

abp_watchdog_proc_starttime() {
  local fields
  fields=$( { abp_watchdog_proc_stat "$1"; } 2>/dev/null 9>&- 8>&- ) || return 1
  [ -n "$fields" ] || return 1
  printf '%s' "${fields#* }"
}

abp_watchdog_pid_alive() {
  local pid=$1
  case "$pid" in ''|*[!0-9]*) return 1 ;; esac
  [ -r "$ABP_PROC_ROOT/$pid/stat" ] || return 1
  (
    "$BB" awk '
      { buf = buf $0 "\n" }
      END {
        if (buf !~ /\)[[:space:]]+/) exit 1
        sub(/^.*\)[[:space:]]+/, "", buf)
        gsub(/[[:space:]]+$/, "", buf)
        n = split(buf, f, /[[:space:]]+/)
        if (n < 1) exit 1
        if (f[1] == "Z" || f[1] == "X" || f[1] == "x") exit 1
        exit 0
      }' "$ABP_PROC_ROOT/$pid/stat"
  ) 9>&- 8>&- 2>/dev/null
}

abp_watchdog_write_meta() {
  (
    wpid=$1
    wstart=$2
    case "$wpid" in ''|*[!0-9]*) exit 1 ;; esac
    case "$wstart" in ''|*[!0-9]*) exit 1 ;; esac
    bid=$(abp_watchdog_read_boot_id) || exit 1
    [ -n "$bid" ] || exit 1
    vc=$(abp_watchdog_version_code)
    case "$vc" in unknown|[0-9]*) ;; *) exit 1 ;; esac
    case "$vc" in *[!0-9]*)
      [ "$vc" = unknown ] || exit 1 ;;
    esac
    meta_dir=${ABP_WATCHDOG_META%/*}
    [ "$meta_dir" != "$ABP_WATCHDOG_META" ] || meta_dir=.
    [ ! -d "$ABP_WATCHDOG_META" ] || exit 1
    tmpfile="${ABP_WATCHDOG_META}.tmp.$$"
    ( abp_mkdir_p "$meta_dir" ) >/dev/null 2>&1 9>&- 8>&- || exit 1
    if [ ! -d "$ABP_WATCHDOG_META" ] &&
       printf 'engine=abp-dns\nboot_id=%s\nversion_code=%s\npid=%s\nstarttime=%s\n' \
        "$bid" "$vc" "$wpid" "$wstart" > "$tmpfile" 2>/dev/null &&
       chmod 600 "$tmpfile" 2>/dev/null &&
       mv -f "$tmpfile" "$ABP_WATCHDOG_META" 2>/dev/null &&
       [ -f "$ABP_WATCHDOG_META" ] && [ ! -d "$ABP_WATCHDOG_META" ]; then
      exit 0
    fi
    rm -f "$tmpfile" 2>/dev/null || true
    exit 1
  ) 9>&- 8>&- 2>/dev/null
}

abp_watchdog_read_meta() {
  META_ENGINE=''
  META_BOOT_ID=''
  META_VERSION_CODE=''
  META_PID=''
  META_STARTTIME=''
  [ -r "$ABP_WATCHDOG_META" ] || return 1
  local out
  out=$( { "$BB" awk '
    BEGIN { bad = 0 }
    {
      line = $0
      sub(/\r$/, "", line)
      if (line == "" || index(line, "=") <= 1) { bad = 1; exit 1 }
      idx = index(line, "=")
      key = substr(line, 1, idx - 1)
      val = substr(line, idx + 1)
      if (key !~ /^(engine|boot_id|version_code|pid|starttime)$/) { bad = 1; exit 1 }
      if (key in seen) { bad = 1; exit 1 }
      seen[key] = 1
      if (key == "engine") {
        if (val !~ /^[A-Za-z0-9._-]+$/) { bad = 1; exit 1 }
      } else if (key == "boot_id") {
        if (val !~ /^[A-Za-z0-9-]+$/) { bad = 1; exit 1 }
      } else if (key == "version_code") {
        if (val !~ /^([0-9]+|unknown)$/) { bad = 1; exit 1 }
      } else {
        if (val !~ /^[0-9]+$/) { bad = 1; exit 1 }
      }
      value[key] = val
    }
    END {
      if (bad) exit 1
      if (!("engine" in seen) || !("boot_id" in seen) || !("version_code" in seen) ||
          !("pid" in seen) || !("starttime" in seen)) exit 1
      printf "%s %s %s %s %s\n", value["engine"], value["boot_id"],
        value["version_code"], value["pid"], value["starttime"]
    }' "$ABP_WATCHDOG_META"; } 2>/dev/null 9>&- 8>&- ) || return 1
  [ -n "$out" ] || return 1
  local saved_ifs=$IFS
  IFS=' '
  set -- $out
  IFS=$saved_ifs
  [ "$#" -eq 5 ] || return 1
  META_ENGINE=$1
  META_BOOT_ID=$2
  META_VERSION_CODE=$3
  META_PID=$4
  META_STARTTIME=$5
  return 0
}

abp_watchdog_meta_same_version() {
  local cur_boot cur_version
  abp_watchdog_read_meta || return 1
  [ "$META_ENGINE" = 'abp-dns' ] || return 1
  cur_boot=$(abp_watchdog_read_boot_id 9>&- 8>&- 2>/dev/null) || return 1
  [ -n "$cur_boot" ] || return 1
  [ "$META_BOOT_ID" = "$cur_boot" ] || return 1
  cur_version=$(abp_watchdog_version_code 9>&- 8>&- 2>/dev/null)
  [ -n "$cur_version" ] || return 1
  [ "$META_VERSION_CODE" = "$cur_version" ] || return 1
  return 0
}

abp_watchdog_lock_id() {
  local raw
  [ -e "$STATE_DIR/watchdog.lock" ] || return 1
  raw=$( { "$BB" stat -L -c '%d %i' "$STATE_DIR/watchdog.lock"; } 2>/dev/null 9>&- 8>&- ) || return 1
  (
    printf '%s\n' "$raw" | "$BB" awk '
      NF == 2 && $1 ~ /^[0-9]+$/ && $2 ~ /^[0-9]+$/ {
        d = $1 + 0
        low8 = d % 256
        maj = int(d / 256) % 4096
        high = int(d / 1048576)
        min = low8 + high * 256
        printf "%d %d %s\n", maj, min, $2
        ok = 1
        exit 0
      }
      END { if (!ok) exit 1 }'
  ) 9>&- 8>&- 2>/dev/null
}

abp_watchdog_fdinfo_holds_flock() {
  local pid=$1 fdnum=$2 want_maj=$3 want_min=$4 want_ino=$5 info
  case "$pid" in ''|*[!0-9]*) return 1 ;; esac
  case "$fdnum" in ''|*[!0-9]*) return 1 ;; esac
  case "$want_maj" in ''|*[!0-9]*) return 1 ;; esac
  case "$want_min" in ''|*[!0-9]*) return 1 ;; esac
  case "$want_ino" in ''|*[!0-9]*) return 1 ;; esac
  info="$ABP_PROC_ROOT/$pid/fdinfo/$fdnum"
  [ -r "$info" ] || return 1
  (
    "$BB" awk -v want_maj="$want_maj" -v want_min="$want_min" -v want_ino="$want_ino" '
      function hex2dec(s,    i, c, v, pos) {
        s = tolower(s)
        if (s !~ /^[0-9a-f]+$/) return -1
        v = 0
        for (i = 1; i <= length(s); i++) {
          c = substr(s, i, 1)
          pos = index("0123456789abcdef", c)
          if (pos == 0) return -1
          v = v * 16 + (pos - 1)
        }
        return v
      }
      BEGIN { bad = 0; matched = 0; seen_ino = 0 }
      $1 == "ino:" {
        if (NF != 2 || $2 != want_ino) { bad = 1; exit 1 }
        seen_ino = 1
        next
      }
      $1 == "lock:" {
        if (NF != 9) { bad = 1; exit 1 }
        if ($2 !~ /^[0-9]+:$/ || $6 !~ /^[0-9]+$/ || $8 !~ /^[0-9]+$/ || $9 !~ /^([0-9]+|EOF)$/) {
          bad = 1; exit 1
        }
        if ($7 !~ /^[0-9a-fA-F]+:[0-9a-fA-F]+:[0-9]+$/) { bad = 1; exit 1 }
        if (split($7, p, ":") != 3) { bad = 1; exit 1 }
        maj = hex2dec(p[1])
        min = hex2dec(p[2])
        if (maj < 0 || min < 0) { bad = 1; exit 1 }
        if (maj != (want_maj + 0) || min != (want_min + 0) || p[3] != want_ino) {
          bad = 1; exit 1
        }
        if ($3 == "FLOCK" && $4 == "ADVISORY" && $5 == "WRITE" && $8 == "0" && $9 == "EOF") {
          matched++
        } else {
          bad = 1; exit 1
        }
      }
      END {
        if (bad || matched < 1) exit 1
        exit 0
      }' "$info"
  ) 9>&- 8>&- 2>/dev/null
}

abp_watchdog_pid_holds_lock() {
  local pid=$1 fddir fd fdnum lock_id rest want_maj want_min want_ino
  case "$pid" in ''|*[!0-9]*) return 1 ;; esac
  fddir="$ABP_PROC_ROOT/$pid/fd"
  [ -d "$fddir" ] && [ -r "$fddir" ] && [ -x "$fddir" ] || return 1
  [ -d "$ABP_PROC_ROOT/$pid/fdinfo" ] && [ -r "$ABP_PROC_ROOT/$pid/fdinfo" ] && [ -x "$ABP_PROC_ROOT/$pid/fdinfo" ] || return 1
  [ -e "$STATE_DIR/watchdog.lock" ] || return 1
  lock_id=$( { abp_watchdog_lock_id; } 2>/dev/null 9>&- 8>&- ) || return 1
  case "$lock_id" in *' '*' '*) ;; *) return 1 ;; esac
  want_maj=${lock_id%% *}
  rest=${lock_id#* }
  want_min=${rest%% *}
  want_ino=${rest#* }
  case "$want_maj:$want_min:$want_ino" in
    *[!0-9:]*|:*|*:*:|*::*) return 1 ;;
  esac
  for fd in "$fddir"/*; do
    [ -e "$fd" ] || continue
    fdnum=${fd##*/}
    case "$fdnum" in ''|*[!0-9]*) continue ;; esac
    if [ "$fd" -ef "$STATE_DIR/watchdog.lock" ] 2>/dev/null &&
       abp_watchdog_fdinfo_holds_flock "$pid" "$fdnum" "$want_maj" "$want_min" "$want_ino"; then
      return 0
    fi
  done
  return 1
}

abp_watchdog_cmdline_is_service() {
  local pid=$1 cmd
  case "$pid" in ''|*[!0-9]*) return 1 ;; esac
  cmd="$ABP_PROC_ROOT/$pid/cmdline"
  [ -r "$cmd" ] || return 1
  (
    "$BB" tr '\n' '\001' < "$cmd" 2>/dev/null |
      "$BB" tr '\000' '\n' 2>/dev/null |
      "$BB" awk -v target="$MODDIR/service.sh" '
        { args[++n] = $0 }
        END {
          if (n == 0) exit 1
          for (i = 1; i <= n; i++) {
            if (args[i] == "") exit 1
            if (index(args[i], "abp-dns") > 0) exit 1
            if (index(args[i], "AdGuardHome") > 0) exit 1
          }
          if (args[1] == target) {
            i = 2
          } else if (args[1] ~ /(^|\/)(sh|ash|mksh|dash|bash)$/) {
            i = 2
            while (i <= n && args[i] ~ /^-[A-Za-z]$/) {
              if (args[i] == "-c" || args[i] == "-s") exit 1
              i++
            }
            if (i > n || args[i] != target) exit 1
            i++
          } else if (args[1] ~ /(^|\/)busybox$/ && n >= 2 && args[2] ~ /^(sh|ash)$/) {
            i = 3
            while (i <= n && args[i] ~ /^-[A-Za-z]$/) {
              if (args[i] == "-c" || args[i] == "-s") exit 1
              i++
            }
            if (i > n || args[i] != target) exit 1
            i++
          } else {
            exit 1
          }
          watchdogs = 0
          while (i <= n) {
            if (args[i] == "--watchdog") {
              watchdogs++
              if (watchdogs > 1) exit 1
            } else {
              exit 1
            }
            i++
          }
          exit 0
        }'
  ) 9>&- 8>&- 2>/dev/null
}

abp_watchdog_cmdline_is_sleep() {
  local pid=$1 cmd
  case "$pid" in ''|*[!0-9]*) return 1 ;; esac
  cmd="$ABP_PROC_ROOT/$pid/cmdline"
  [ -r "$cmd" ] || return 1
  (
    "$BB" tr '\n' '\001' < "$cmd" 2>/dev/null |
      "$BB" tr '\000' '\n' 2>/dev/null |
      "$BB" awk '
        { args[++n] = $0 }
        END {
          if (n == 0) exit 1
          for (i = 1; i <= n; i++) {
            if (args[i] == "") exit 1
          }
          if (args[1] ~ /(^|\/)sleep$/ && n == 2 && args[2] ~ /^[0-9]+$/) exit 0
          if (args[1] ~ /(^|\/)busybox$/ && n == 3 && args[2] == "sleep" && args[3] ~ /^[0-9]+$/) exit 0
          exit 1
        }'
  ) 9>&- 8>&- 2>/dev/null
}

abp_watchdog_exclude_add() {
  local pid=$1
  case "$pid" in ''|*[!0-9]*) return 1 ;; esac
  case "
$ABP_EXCLUDE_LIST
" in
    *"
$pid
"*) return 0 ;;
  esac
  if [ -z "$ABP_EXCLUDE_LIST" ]; then
    ABP_EXCLUDE_LIST=$pid
  else
    ABP_EXCLUDE_LIST="$ABP_EXCLUDE_LIST
$pid"
  fi
  return 0
}

abp_watchdog_pid_excluded() {
  local pid=$1
  case "$pid" in ''|*[!0-9]*) return 0 ;; esac
  case "
$ABP_EXCLUDE_LIST
" in
    *"
$pid
"*) return 0 ;;
  esac
  return 1
}

abp_watchdog_exclude_grep_hits() {
  local hits=$1 hit pid saved_ifs
  [ -n "$hits" ] || return 0
  saved_ifs=$IFS
  IFS='
'
  for hit in $hits; do
    case "$hit" in
      */cmdline)
        pid=${hit%/cmdline}
        pid=${pid##*/}
        case "$pid" in ''|*[!0-9]*) ;; *) abp_watchdog_exclude_add "$pid" ;; esac
        ;;
    esac
  done
  IFS=$saved_ifs
  return 0
}

abp_watchdog_validate_target() {
  local pid=$1 want=${2:-} fields st
  case "$pid" in ''|*[!0-9]*) return 1 ;; esac
  abp_watchdog_pid_excluded "$pid" && return 1
  abp_watchdog_cmdline_is_service "$pid" || return 1
  fields=$( { abp_watchdog_proc_stat "$pid"; } 2>/dev/null 9>&- 8>&- ) || return 1
  [ -n "$fields" ] || return 1
  st=${fields#* }
  case "$st" in ''|*[!0-9]*) return 1 ;; esac
  if [ -n "$want" ] && [ "$st" != "$want" ]; then return 1; fi
  abp_watchdog_pid_holds_lock "$pid" || return 1
  printf '%s' "$st"
}

abp_watchdog_sleep_entry_add() {
  local entry="$1:$2"
  case "
$ABP_SLEEP_LIST
" in
    *"
$entry
"*) return 0 ;;
  esac
  if [ -z "$ABP_SLEEP_LIST" ]; then
    ABP_SLEEP_LIST=$entry
  else
    ABP_SLEEP_LIST="$ABP_SLEEP_LIST
$entry"
  fi
  return 0
}

abp_watchdog_sleep_child_valid() {
  local pid=$1 want=$2 parent=$3 require_ppid=$4 fields ppid st
  case "$pid" in ''|*[!0-9]*) return 1 ;; esac
  [ "$pid" != "$parent" ] || return 1
  abp_watchdog_pid_excluded "$pid" && return 1
  abp_watchdog_cmdline_is_sleep "$pid" || return 1
  fields=$( { abp_watchdog_proc_stat "$pid"; } 2>/dev/null 9>&- 8>&- ) || return 1
  [ -n "$fields" ] || return 1
  ppid=${fields%% *}
  st=${fields#* }
  [ "$st" = "$want" ] || return 1
  if [ "$require_ppid" = 1 ]; then
    [ "$ppid" = "$parent" ] || return 1
  fi
  abp_watchdog_pid_holds_lock "$pid" || return 1
  return 0
}

abp_watchdog_collect_sleeps() {
  local target=$1 hits hit pid fields ppid st saved_ifs
  hits=$( { "$BB" grep -l -F 'sleep' "$ABP_PROC_ROOT"/[0-9]*/cmdline; } 2>/dev/null 9>&- 8>&- )
  [ -n "$hits" ] || return 0
  saved_ifs=$IFS
  IFS='
'
  for hit in $hits; do
    case "$hit" in */cmdline) pid=${hit%/cmdline}; pid=${pid##*/} ;; *) continue ;; esac
    case "$pid" in ''|*[!0-9]*) continue ;; esac
    fields=$( { abp_watchdog_proc_stat "$pid"; } 2>/dev/null 9>&- 8>&- ) || continue
    [ -n "$fields" ] || continue
    ppid=${fields%% *}
    st=${fields#* }
    [ "$ppid" = "$target" ] || continue
    abp_watchdog_cmdline_is_sleep "$pid" || continue
    abp_watchdog_pid_excluded "$pid" && continue
    abp_watchdog_pid_holds_lock "$pid" || continue
    abp_watchdog_sleep_entry_add "$pid" "$st"
  done
  IFS=$saved_ifs
  return 0
}

abp_watchdog_sleep_200ms() {
  if "$BB" usleep 200000 >/dev/null 2>&1 9>&- 8>&-; then return 0; fi
  if "$BB" sleep 0.2 >/dev/null 2>&1 9>&- 8>&-; then return 0; fi
  sleep 1 9>&- 8>&- 2>/dev/null || true
}

abp_watchdog_inotify_running() {
  local hits hit pid cmd saved_ifs
  hits=$( { "$BB" grep -l -F 'inotifyd' "$ABP_PROC_ROOT"/[0-9]*/cmdline; } 2>/dev/null 9>&- 8>&- )
  [ -n "$hits" ] || return 1
  saved_ifs=$IFS
  IFS='
'
  for hit in $hits; do
    case "$hit" in */cmdline) pid=${hit%/cmdline}; pid=${pid##*/} ;; *) continue ;; esac
    case "$pid" in ''|*[!0-9]*) continue ;; esac
    [ "$pid" != "$$" ] || continue
    cmd="$ABP_PROC_ROOT/$pid/cmdline"
    [ -r "$cmd" ] || continue
    if ( "$BB" tr '\n' '\001' < "$cmd" 2>/dev/null |
         "$BB" tr '\000' '\n' 2>/dev/null |
         "$BB" awk -v s="/data/adb/adblockpro/scripts/inotify.sh" -v m="$MODDIR:d,n" -v md="$MODDIR" '
           { a[++n] = $0 }
           END {
             is_i = 0; fs = 0; fm = 0
             for (i = 1; i <= n; i++) {
               if (a[i] == "inotifyd" || a[i] ~ /(^|\/)inotifyd$/) is_i = 1
               if (a[i] == s) fs = 1
               # BusyBox inotifyd replaces ":" with NUL in-place in argv.
               if (a[i] == m || (a[i] == md && i < n && a[i + 1] == "d,n")) fm = 1
             }
             exit !(is_i && fs && fm)
           }' ) 9>&- 8>&- 2>/dev/null; then
      IFS=$saved_ifs
      return 0
    fi
  done
  IFS=$saved_ifs
  return 1
}

abp_watchdog_try_takeover() {
  local meta_valid=0 target_list='' target_pid='' target_start='' vst entry
  local mpid mstart mfields mst hits hit pid saved_ifs
  local tpid tstart spid sstart round got
  local anc_cur anc_depth anc_fields anc_next agh_pid term_rounds kill_rounds protected_hits

  # Caller holds watchdog-takeover.lock (FD 8) and keeps it held until Phase 1
  # metadata publication completes or takeover aborts.
  if "$BB" flock -n 9 9>&9 8>&- 2>/dev/null; then
    return 0
  fi
  if abp_watchdog_meta_same_version; then
    return 1
  fi

  # Every identity check depends on readable process information, including fdinfo.
  if [ ! -r "$ABP_PROC_ROOT/$$/stat" ] ||
     [ ! -r "$ABP_PROC_ROOT/$$/cmdline" ] ||
     [ ! -d "$ABP_PROC_ROOT/$$/fd" ] ||
     [ ! -r "$ABP_PROC_ROOT/$$/fd" ] ||
     [ ! -x "$ABP_PROC_ROOT/$$/fd" ] ||
     [ ! -d "$ABP_PROC_ROOT/$$/fdinfo" ] ||
     [ ! -r "$ABP_PROC_ROOT/$$/fdinfo" ] ||
     [ ! -x "$ABP_PROC_ROOT/$$/fdinfo" ]; then
    return 1
  fi

  ABP_EXCLUDE_LIST=''
  abp_watchdog_exclude_add "$$"
  anc_cur=''
  if anc_fields=$( { abp_watchdog_proc_stat "$$"; } 2>/dev/null 9>&- 8>&- ) && [ -n "$anc_fields" ]; then
    anc_cur=${anc_fields%% *}
  fi
  [ -n "$anc_cur" ] || anc_cur=${PPID:-}
  case "$anc_cur" in ''|*[!0-9]*) anc_cur='' ;; *) abp_watchdog_exclude_add "$anc_cur" ;; esac
  anc_depth=0
  while [ -n "$anc_cur" ] && [ "$anc_depth" -lt 32 ]; do
    anc_fields=$( { abp_watchdog_proc_stat "$anc_cur"; } 2>/dev/null 9>&- 8>&- ) || break
    [ -n "$anc_fields" ] || break
    anc_next=${anc_fields%% *}
    case "$anc_next" in ''|*[!0-9]*) break ;; esac
    [ "$anc_next" -gt 0 ] 2>/dev/null || break
    [ "$anc_next" != "$anc_cur" ] || break
    abp_watchdog_exclude_add "$anc_next"
    anc_cur=$anc_next
    anc_depth=$((anc_depth + 1))
  done

  if [ -r /data/adb/adblockpro/bin/agh.pid ]; then
    agh_pid=$( { "$BB" tr -d '[:space:]' < /data/adb/adblockpro/bin/agh.pid; } 2>/dev/null 9>&- 8>&- )
    case "$agh_pid" in ''|*[!0-9]*) ;; *) abp_watchdog_exclude_add "$agh_pid" ;; esac
  fi

  protected_hits=$( { "$BB" grep -l -E 'abp-dns|AdGuardHome' "$ABP_PROC_ROOT"/[0-9]*/cmdline; } 2>/dev/null 9>&- 8>&- )
  abp_watchdog_exclude_grep_hits "$protected_hits"

  meta_valid=0
  if abp_watchdog_read_meta; then meta_valid=1; fi
  if [ "$meta_valid" = 1 ]; then
    mpid=$META_PID
    mstart=$META_STARTTIME
    if [ -d "$ABP_PROC_ROOT/$mpid" ]; then
      mfields=$( { abp_watchdog_proc_stat "$mpid"; } 2>/dev/null 9>&- 8>&- ) || mfields=''
      if [ -n "$mfields" ]; then
        mst=${mfields#* }
        if [ "$mst" != "$mstart" ]; then
          abp_watchdog_exclude_add "$mpid"
        else
          vst=$( { abp_watchdog_validate_target "$mpid" "$mstart"; } 2>/dev/null 9>&- 8>&- ) || vst=''
          if [ -n "$vst" ]; then
            target_list="$mpid:$vst"
          else
            abp_watchdog_exclude_add "$mpid"
          fi
        fi
      else
        abp_watchdog_exclude_add "$mpid"
      fi
    fi
  fi

  if [ -z "$target_list" ]; then
    hits=$( { "$BB" grep -l -F "$MODDIR/service.sh" "$ABP_PROC_ROOT"/[0-9]*/cmdline; } 2>/dev/null 9>&- 8>&- )
    if [ -n "$hits" ]; then
      saved_ifs=$IFS
      IFS='
'
      for hit in $hits; do
        case "$hit" in */cmdline) pid=${hit%/cmdline}; pid=${pid##*/} ;; *) continue ;; esac
        case "$pid" in ''|*[!0-9]*) continue ;; esac
        vst=$( { abp_watchdog_validate_target "$pid" ''; } 2>/dev/null 9>&- 8>&- ) || vst=''
        [ -n "$vst" ] || continue
        if [ -z "$target_list" ]; then
          target_list="$pid:$vst"
        else
          target_list="$target_list
$pid:$vst"
        fi
      done
      IFS=$saved_ifs
    fi
  fi

  if [ -z "$target_list" ]; then
    return 1
  fi

  ABP_SLEEP_LIST=''
  saved_ifs=$IFS
  IFS='
'
  for entry in $target_list; do
    tpid=${entry%%:*}
    abp_watchdog_collect_sleeps "$tpid"
  done
  for entry in $target_list; do
    tpid=${entry%%:*}
    kill -TERM "$tpid" 2>/dev/null || true
  done
  IFS=$saved_ifs
  if [ -n "$ABP_SLEEP_LIST" ]; then
    saved_ifs=$IFS
    IFS='
'
    for entry in $ABP_SLEEP_LIST; do
      spid=${entry%%:*}
      sstart=${entry#*:}
      if abp_watchdog_sleep_child_valid "$spid" "$sstart" '' 0; then
        kill -TERM "$spid" 2>/dev/null || true
      fi
    done
    IFS=$saved_ifs
  fi

  term_rounds=${ABP_WATCHDOG_TERM_WAIT_ROUNDS:-15}
  case "$term_rounds" in ''|*[!0-9]*) term_rounds=15 ;; esac
  if [ ${#term_rounds} -gt 3 ]; then term_rounds=15; fi
  if "$BB" flock -n 9 9>&9 8>&- 2>/dev/null; then
    return 0
  fi
  round=0
  got=0
  while [ "$round" -lt "$term_rounds" ]; do
    abp_watchdog_sleep_200ms
    if "$BB" flock -n 9 9>&9 8>&- 2>/dev/null; then
      got=1
      break
    fi
    round=$((round + 1))
  done
  if [ "$got" = 1 ]; then
    return 0
  fi

  # Re-verify every target immediately before an irreversible KILL.
  saved_ifs=$IFS
  IFS='
'
  for entry in $target_list; do
    tpid=${entry%%:*}
    tstart=${entry#*:}
    if [ -n "$( { abp_watchdog_validate_target "$tpid" "$tstart"; } 2>/dev/null 9>&- 8>&- )" ]; then
      kill -KILL "$tpid" 2>/dev/null || true
    fi
  done
  IFS=$saved_ifs
  if [ -n "$ABP_SLEEP_LIST" ]; then
    saved_ifs=$IFS
    IFS='
'
    for entry in $ABP_SLEEP_LIST; do
      spid=${entry%%:*}
      sstart=${entry#*:}
      if abp_watchdog_sleep_child_valid "$spid" "$sstart" '' 0; then
        kill -KILL "$spid" 2>/dev/null || true
      fi
    done
    IFS=$saved_ifs
  fi

  kill_rounds=${ABP_WATCHDOG_KILL_WAIT_ROUNDS:-10}
  case "$kill_rounds" in ''|*[!0-9]*) kill_rounds=10 ;; esac
  if [ ${#kill_rounds} -gt 3 ]; then kill_rounds=10; fi
  if "$BB" flock -n 9 9>&9 8>&- 2>/dev/null; then
    return 0
  fi
  round=0
  got=0
  while [ "$round" -lt "$kill_rounds" ]; do
    abp_watchdog_sleep_200ms
    if "$BB" flock -n 9 9>&9 8>&- 2>/dev/null; then
      got=1
      break
    fi
    round=$((round + 1))
  done
  if [ "$got" = 1 ]; then
    return 0
  fi
  return 1
}

abp_watchdog_record_monitor() {
  local pid=$1 fields1 fields2 st1 st2
  case "$pid" in ''|*[!0-9]*) return 1 ;; esac
  # First full check: alive + valid starttime + verified FLOCK WRITE holder.
  abp_watchdog_pid_alive "$pid" || return 1
  fields1=$( { abp_watchdog_proc_stat "$pid"; } 2>/dev/null 9>&- 8>&- ) || return 1
  [ -n "$fields1" ] || return 1
  st1=${fields1#* }
  case "$st1" in ''|*[!0-9]*) return 1 ;; esac
  abp_watchdog_pid_holds_lock "$pid" || return 1
  # Second full check: still alive + identical starttime + still holds FLOCK WRITE.
  abp_watchdog_pid_alive "$pid" || return 1
  fields2=$( { abp_watchdog_proc_stat "$pid"; } 2>/dev/null 9>&- 8>&- ) || return 1
  [ -n "$fields2" ] || return 1
  st2=${fields2#* }
  [ "$st2" = "$st1" ] || return 1
  abp_watchdog_pid_holds_lock "$pid" || return 1
  abp_watchdog_write_meta "$pid" "$st1"
}

abp_mkdir_p "$STATE_DIR" >/dev/null 2>&1 || true
watchdog_acquired=0
watchdog_fast_skip=0
if [ -e "$STATE_DIR/watchdog.lock" ] && [ ! -d "$STATE_DIR/watchdog.lock" ] &&
   ! "$BB" flock -n "$STATE_DIR/watchdog.lock" true 2>/dev/null &&
   abp_watchdog_meta_same_version; then
  watchdog_fast_skip=1
fi
if [ "$watchdog_fast_skip" != 1 ] && [ -d "$STATE_DIR" ] && [ -w "$STATE_DIR" ] &&
   [ ! -d "$STATE_DIR/watchdog-takeover.lock" ] && [ ! -d "$STATE_DIR/watchdog.lock" ]; then
  # Serialize both fresh acquisition and legacy takeover under takeover.lock
  # until Phase 1 metadata is published, so concurrent new launches never see a
  # held watchdog.lock without current-version identity metadata.
  exec 8>"$STATE_DIR/watchdog-takeover.lock" 2>/dev/null || true
  if "$BB" flock -n 8 8>&8 2>/dev/null; then
    exec 9>"$STATE_DIR/watchdog.lock" 2>/dev/null || true
    if "$BB" flock -n 9 9>&9 8>&- 2>/dev/null; then
      watchdog_acquired=1
    elif abp_watchdog_try_takeover; then
      watchdog_acquired=1
    fi
    if [ "$watchdog_acquired" = 1 ]; then
      # Phase 1 metadata publication is a mandatory gate before any background
      # child (inotifyd or monitor) is forked. If it fails, release FD 9 and
      # verify the lock is actually free before releasing takeover.lock.
      watchdog_self_start=$( { abp_watchdog_proc_starttime "$$"; } 2>/dev/null 9>&- 8>&- ) || watchdog_self_start=''
      if [ -z "$watchdog_self_start" ] ||
         ! abp_watchdog_write_meta "$$" "$watchdog_self_start"; then
        watchdog_acquired=0
        exec 9>&- 2>/dev/null || true
        if ! "$BB" flock -n "$STATE_DIR/watchdog.lock" true 8>&- 2>/dev/null; then
          history_log "$(printf '%s [警告] Phase 1 元数据写入失败后 watchdog.lock 仍被占用，已中止看门狗启动。' "$(date '+%Y-%m-%d %H:%M:%S' 9>&- 8>&-)" 9>&- 8>&-)"
        fi
      fi
    else
      exec 9>&- 2>/dev/null || true
    fi
    exec 8>&- 2>/dev/null || true
  else
    exec 8>&- 2>/dev/null || true
  fi
fi

if [ "$watchdog_acquired" = 1 ]; then
  if ! ( abp_watchdog_inotify_running ) 9>&- 8>&- 2>/dev/null; then
    "$BB" inotifyd /data/adb/adblockpro/scripts/inotify.sh "$MODDIR:d,n" 9>&- 8>&- &
  fi
elif [ "$watchdog_only" = 1 ]; then
  exec 8>&- 2>/dev/null || true
  exec 9>&- 2>/dev/null || true
  exit 0
fi

if [ "$watchdog_only" = 0 ] && [ "$(cat "$AUTOSTART" 2>/dev/null 9>&- 8>&-)" = on ]; then
  # Some ROMs do not expose init.svc.bootanim, so never wait forever.
  # Prefer Android's boot-completed flag, with a bounded fallback.
  boot_waited=0
  while [ "$(getprop sys.boot_completed 9>&- 8>&-)" != 1 ] &&
        [ "$(getprop init.svc.bootanim 9>&- 8>&-)" != stopped ]; do
    [ "$boot_waited" -lt 180 ] || {
      history_log "$(printf '%s [警告] 开机完成信号未返回，继续尝试启动 DNS 服务。' "$(date '+%Y-%m-%d %H:%M:%S' 9>&- 8>&-)" 9>&- 8>&-)"
      break
    }
    sleep 5 9>&- 8>&-
    boot_waited=$((boot_waited + 5))
  done
  # A short post-boot grace period helps Android bring networking up.
  [ "$boot_start_delay" -eq 0 ] || sleep "$boot_start_delay" 9>&- 8>&-
  # No indefinite wait: offline boots must still have a working DNS service.
  ( wait_for_boot_network ) 9>&- 8>&-
  # The preference or module enabled state may have changed while waiting.
  if [ "$(cat "$AUTOSTART" 2>/dev/null 9>&- 8>&-)" = on ] &&
     [ ! -f "$MODDIR/disable" ]; then
    /data/adb/adblockpro/scripts/tool.sh start 9>&- 8>&-
  fi
fi

if [ "$watchdog_acquired" != 1 ]; then
  if [ "$watchdog_only" = 0 ] && [ -r /data/adb/adblockpro/bin/agh.pid ]; then
    "$BB" sh "$MODDIR/bindhosts.sh" --ensure-shared >/dev/null 2>&1 9>&- 8>&- ||
      history_log "$(printf '%s [提醒] 共享抓包规则待应用；现有 DNS 核心继续运行。' "$(date '+%Y-%m-%d %H:%M:%S' 9>&- 8>&-)" 9>&- 8>&-)"
  fi
  exec 8>&- 2>/dev/null || true
  exec 9>&- 2>/dev/null || true
  exit 0
fi

# Fail open if the resolver crashes after DNS redirection was installed.
# Remove only our redirects first, then make bounded attempts to recover an
# explicitly requested core. Never change autostart or takeover preferences.
(
  exec 8>&- 2>/dev/null || true
  AGH=/data/adb/adblockpro
  cleanup_warning=0
  auto_update_ticks=0
  recovery_request=''
  recovery_attempts=0
  recovery_ticks=0
  recovery_stable=0
  recovery_warning=0
  last_net_sig=''
  last_net_pid=''
  takeover_heal_ticks=0
  while [ -d "$MODDIR" ]; do
    sleep 5 9>&-
    [ -d "$MODDIR" ] || break
    request=$(cat /data/adb/bindhosts_personal/runtime-request 2>/dev/null 9>&-)
    if [ "$request" != "$recovery_request" ]; then
      if [ -n "$recovery_request" ]; then
        case "$request" in
          run:*) rm -f "$ABP_WATCHDOG_FUSE" 2>/dev/null 9>&- || true ;;
        esac
      fi
      recovery_request=$request
      recovery_attempts=0
      recovery_ticks=0
      recovery_stable=0
      recovery_warning=0
    fi
    pid=$(cat "$AGH/bin/agh.pid" 2>/dev/null 9>&-)
    alive=0
    case "$pid" in ''|*[!0-9]*) ;; *)
      if [ -r "/proc/$pid/cmdline" ] && "$BB" tr '\000' ' ' < "/proc/$pid/cmdline" 9>&- | "$BB" grep -Fq "$AGH/bin/abp-dns" 9>&-; then alive=1; fi
      ;;
    esac
    # Leave a healthy enabled core alone, without polling firewall snapshots.
    if [ "$alive" = 1 ] && [ ! -f "$MODDIR/disable" ] && [ ! -f "$MODDIR/remove" ]; then
      cleanup_warning=0
      if [ "$pid" != "$last_net_pid" ]; then
        last_net_pid=$pid
        last_net_sig=''
      fi
      # Detect background network/VPN switches (Wi-Fi <-> cellular, IP/gw or
      # offline -> online) and signal abp-dns to reset idle upstream pools.
      if command -v ip >/dev/null 2>&1 9>&-; then
        net_sig=$( (ip route get 1.1.1.1 2>/dev/null 9>&- || ip -6 route get 2606:4700:4700::1111 2>/dev/null 9>&-) | "$BB" awk 'NR==1 {
          v=""; d=""; s=""
          for (i=1; i<=NF; i++) {
            if ($i == "via" && i < NF) v = $(i+1)
            else if ($i == "dev" && i < NF) d = $(i+1)
            else if ($i == "src" && i < NF) s = $(i+1)
          }
          if (d != "") printf "%s|%s|%s\n", d, v, s
          exit
        }' 9>&-)
        [ -n "$net_sig" ] || net_sig='offline'
        if [ -n "$last_net_sig" ] && [ "$net_sig" != "$last_net_sig" ]; then
          [ "$net_sig" = 'offline' ] || kill -USR1 "$pid" 2>/dev/null 9>&- || true
        fi
        last_net_sig=$net_sig
      fi
      if [ -f /data/adb/bindhosts_personal/vpn-compat-state ] ||
         [ "$(cat /data/adb/bindhosts_personal/vpn-compat 2>/dev/null 9>&-)" = on ] ||
         [ "$(cat /data/adb/bindhosts_personal/dns-takeover 2>/dev/null 9>&-)" = off ] ||
         [ -f "$AGH/run/wifi-pause" ] ||
         { [ -r "$AGH/settings.conf" ] && "$BB" grep -Eq '^trusted_wifi_ssids="?[^"[:space:]]' "$AGH/settings.conf" 9>&-; }; then
        takeover_heal_ticks=0
        "$BB" sh "$AGH/scripts/vpn-compat.sh" watch >/dev/null 2>&1 9>&- || true
      elif [ "$(cat /data/adb/bindhosts_personal/dns-takeover 2>/dev/null 9>&-)" = on ]; then
        takeover_heal_ticks=$((takeover_heal_ticks + 1))
        if [ "$takeover_heal_ticks" -ge 6 ]; then
          takeover_heal_ticks=0
          "$BB" sh "$AGH/scripts/vpn-compat.sh" watch >/dev/null 2>&1 9>&- || true
        fi
      fi
      # A short-lived successful launch must not reset a crash-loop budget.
      recovery_stable=$((recovery_stable + 1))
      if [ "$recovery_stable" -eq 60 ]; then
        rm -f "$ABP_WATCHDOG_FUSE" 2>/dev/null 9>&- || true
        recovery_attempts=0
        recovery_ticks=0
        recovery_warning=0
      fi
      auto_update_ticks=$((auto_update_ticks + 1))
      if [ "$auto_update_ticks" -ge 12 ]; then
        auto_update_ticks=0
        # Downloads must not block crash cleanup on a slow network.
        9>&- "$BB" sh "$MODDIR/bindhosts.sh" --auto-update >/dev/null 2>&1 &
      fi
      continue
    fi
    recovery_stable=0
    auto_update_ticks=0
    takeover_heal_ticks=0
    last_net_sig=''
    last_net_pid=''
    # Saved takeover=off cannot prove that a previous redirect was removed.
    # Require the explicit snapshot result: a failed helper can also exit 1.
    redirect_state=$("$AGH/scripts/iptables.sh" status 2>/dev/null 9>&-)
    if [ "$redirect_state" != absent ]; then
      # The core may have restarted since the snapshot. Recheck under the
      # same lock as start/stop before touching a healthy core's firewall.
      redirect_state=$("$BB" sh "$AGH/scripts/tool.sh" protect 2>/dev/null 9>&-)
      case "$?" in 75) continue ;; 0) ;; *) redirect_state=unknown ;; esac
      cleanup_reason='abp-dns 进程异常退出'
      [ ! -f "$MODDIR/disable" ] || cleanup_reason='模块已禁用'
      [ ! -f "$MODDIR/remove" ] || cleanup_reason='模块待卸载'
      if [ "$redirect_state" = absent ]; then
        history_log "$(printf '%s [恢复] %s，已解除本模块 DNS 重定向。' "$(date '+%Y-%m-%d %H:%M:%S' 9>&-)" "$cleanup_reason" 9>&-)"
        cleanup_warning=0
      elif [ "$cleanup_warning" = 0 ]; then
        history_log "$(printf '%s [警告] %s，DNS 重定向仍有残留或状态未知，将继续重试。' "$(date '+%Y-%m-%d %H:%M:%S' 9>&-)" "$cleanup_reason" 9>&-)"
        cleanup_warning=1
      fi
    fi
    [ "$redirect_state" != absent ] || cleanup_warning=0
    if [ "$redirect_state" != absent ] || [ "$alive" = 1 ] ||
      [ -f "$MODDIR/disable" ] || [ -f "$MODDIR/remove" ]; then
      recovery_ticks=0
      continue
    fi
    case "$request" in run:*) ;; *) recovery_ticks=0; continue ;; esac
    if [ "$recovery_attempts" -ge 3 ]; then
      if [ "$recovery_warning" = 0 ]; then
        abp_watchdog_write_fuse "crash_loop_3_in_window" "$recovery_attempts" 2>/dev/null 9>&- || true
        "$BB" sh -c 'MOD_PATH="$1"; AGH_DIR=/data/adb/adblockpro; . "$AGH_DIR/scripts/base.sh" && update_description "🔴 Core fuse tripped (direct DNS)" "🔴 核心已熔断降级（已恢复直连）"' sh "$MODDIR" >/dev/null 2>&1 9>&- 8>&- || true
        history_log "$(printf '%s [警告] DNS 核心连续异常，已停止自动恢复；请检查运行日志后手动恢复。' \
          "$(date '+%Y-%m-%d %H:%M:%S' 9>&-)" 9>&-)"
        recovery_warning=1
      fi
      continue
    fi
    # Three delays: at least 30, 60, 120 seconds. Busy maintenance does not
    # consume an attempt; tool.sh rechecks intent inside all three locks.
    recovery_ticks=$((recovery_ticks + 1))
    recovery_delay=$((6 << recovery_attempts))
    [ "$recovery_ticks" -ge "$recovery_delay" ] || continue
    "$BB" sh "$AGH/scripts/tool.sh" recover >/dev/null 2>&1 9>&-
    recovery_result=$?
    case "$recovery_result" in
      0|2)
        recovery_ticks=0
        recovery_attempts=$((recovery_attempts + 1))
        recovery_message='DNS 核心已完成自动恢复'
        [ "$recovery_result" = 0 ] || recovery_message='DNS 核心自动恢复未完成'
        history_log "$(printf '%s [恢复] %s（本轮 %s/3）。' "$(date '+%Y-%m-%d %H:%M:%S' 9>&-)" \
          "$recovery_message" "$recovery_attempts" 9>&-)"
        ;;
    esac
  done
) >/dev/null 2>&1 &

# Register the bundled shared filter on upgrades too, after crash protection
# is running. No GitHub request or private-list migration occurs at boot.
watchdog_pid=$!
if [ "$watchdog_acquired" = 1 ]; then
  abp_watchdog_record_monitor "$watchdog_pid" || true
fi
if [ "$watchdog_only" = 0 ] && [ -r /data/adb/adblockpro/bin/agh.pid ]; then
  "$BB" sh "$MODDIR/bindhosts.sh" --ensure-shared >/dev/null 2>&1 9>&- 8>&- ||
    history_log "$(printf '%s [提醒] 共享抓包规则待应用；现有 DNS 核心继续运行。' "$(date '+%Y-%m-%d %H:%M:%S' 9>&-)" 9>&-)"
fi
exec 9>&- 8>&- 2>/dev/null || true
