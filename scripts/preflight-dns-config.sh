#!/system/bin/sh
# Validate an installed abp-dns configuration against a candidate binary.
# The caller passes a private copy, so a failed check never touches the live
# configuration file.
umask 077
candidate=$1
config=$2
work=$3
if [ -z "$candidate" ] || [ -z "$config" ] || [ -z "$work" ]; then
  echo '[!] 用法：preflight-dns-config.sh <核心二进制> <配置> <工作目录>' >&2
  exit 2
fi
[ -x "$candidate" ] || { echo '[!] DNS 核心不可执行，已保留现有文件。' >&2; exit 1; }
[ -r "$config" ] || { echo '[!] DNS 配置不可读，已保留现有文件。' >&2; exit 1; }
cp "$config" "$work/abp-dns.json" && chmod 600 "$work/abp-dns.json" || {
  echo '[!] 无法准备私有的 DNS 配置副本，已保留现有文件。' >&2
  exit 1
}
if "$candidate" -check-config -config "$work/abp-dns.json" > "$work/check.log" 2>&1; then
  exit 0
fi
echo '[!] DNS 配置校验失败；现有文件已保留。' >&2
exit 1
