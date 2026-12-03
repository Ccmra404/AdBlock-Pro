#!/system/bin/sh
# Check a private copy: AdGuard Home may migrate a configuration while checking it.
candidate=$1
config=$2
work=$3
backup=$4
umask 077
[ -r "$config" ] && [ -s "$config" ] || { echo '[!] 现有 DNS 配置无法读取，已停止安装并保留原文件。' >&2; exit 1; }
cp "$config" "$work/AdGuardHome.yaml" && chmod 600 "$work/AdGuardHome.yaml" || {
  echo '[!] 无法准备 DNS 配置副本，已停止安装并保留原文件。' >&2; exit 1;
}

older_schema() {
  awk '/^schema_version:[[:space:]]+[0-9]+[[:space:]]*$/ { found = $2 < 35; exit } END { exit !found }' "$1"
}

save_rollback_config() {
  local backup_dir temporary
  backup_dir=${backup%/*}
  [ ! -L "$backup_dir" ] && mkdir -p "$backup_dir" || return 1
  if [ -e "$backup" ] || [ -L "$backup" ]; then
    [ ! -L "$backup" ] && [ -f "$backup" ] && older_schema "$backup"
    return $?
  fi
  temporary=$(mktemp "$backup_dir/.agh-config.XXXXXX") || return 1
  if cp "$work/before-v1.yaml" "$temporary" && chmod 600 "$temporary" &&
     { ln -T "$temporary" "$backup" 2>/dev/null ||
       { [ ! -L "$backup" ] && [ -f "$backup" ] && older_schema "$backup"; }; }; then
    rm -f "$temporary"
    return 0
  fi
  rm -f "$temporary"
  return 1
}

if [ -n "$backup" ] && older_schema "$work/AdGuardHome.yaml"; then
  cp "$work/AdGuardHome.yaml" "$work/before-v1.yaml" || {
    echo '[!] 无法准备升级前配置快照，已停止安装并保留原文件。' >&2; exit 1;
  }
fi
if "$candidate" --check-config --config "$work/AdGuardHome.yaml" --work-dir "$work" > "$work/check.log" 2>&1; then
  if [ -f "$work/before-v1.yaml" ] && ! save_rollback_config; then
    echo '[!] 无法保存升级前配置快照，已停止安装并保留原文件。' >&2; exit 1
  fi
  exit 0
fi
if grep -qiE 'unknown current schema version|unknown schema_version|unknown schema version' "$work/check.log"; then
  echo '[!] 当前 DNS 配置版本高于安装包内置核心支持的版本。已停止安装并保留原配置和核心，请使用匹配的新版本。' >&2
else
  echo '[!] 安装包核心对现有 DNS 配置校验失败。已停止安装并保留原配置和核心，请检查兼容性。' >&2
fi
exit 1
