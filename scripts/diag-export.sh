#!/system/bin/sh
# One-click sanitized diagnostic bundle.
#
# Produces <output>/adblock-pro-diag-YYYYMMDD-HHMMSS.zip (zip when available,
# tar.gz otherwise) for support requests.
#
# HARD INVARIANT: the bundle never contains admin.auth contents, AI API keys,
# query-log entries, personal allow/block lists or Wi-Fi SSIDs.
#   - admin.auth, AdGuardHome.yaml, abp-dns.json, query logs and the personal
#     list files are never opened or copied.
#   - settings.conf is rebuilt from an allowlist of documented non-secret keys.
#   - every collected text file passes a redaction pass (credentials, tokens,
#     basic-auth hashes, SSID values, known SSIDs).
#   - the staged bundle is re-scanned before packaging; if anything still looks
#     like a secret the export is aborted and no archive is written.
#
# Usage: diag-export.sh [--output-dir DIR] [--summary]
#   --summary prints a compact sanitized plain-text summary (<= 24 KB) to
#   stdout instead of writing an archive; the in-app feedback form uses it.
# Environment overrides (tests and power users):
#   ABP_DIAG_OUT_DIR   default "/sdcard/Download/AdBlock Pro"
#   ABP_DIAG_LOG_LINES default 200
#   ABP_DIAG_NOW       fixed YYYYMMDD-HHMMSS archive stamp
#   ABP_DIAG_ARCHIVER  auto|zip|tar
#   ABP_DIAG_SCRUB_FILE  extra SSID/secret strings to remove, one per line
#   ABP_DIAG_NOTE_FILE   optional user note staged as user-note.txt (sanitized)
umask 077
. "${0%/*}/compat.sh" || exit 1

AGH=${ABP_AGH_DIR:-/data/adb/adblockpro}
STATE=${ABP_STATE_DIR:-/data/adb/bindhosts_personal}
MODULE_PROP=${ABP_MODULE_PROP:-/data/adb/modules/bindhosts_personal/module.prop}
SETTINGS=${ABP_SETTINGS_FILE:-$AGH/settings.conf}
OUT_DIR=${ABP_DIAG_OUT_DIR:-"/sdcard/Download/AdBlock Pro"}
TAIL_LINES=${ABP_DIAG_LOG_LINES:-200}
TMP_BASE=${ABP_DIAG_TMP_DIR:-${TMPDIR:-/data/local/tmp}}
ARCHIVER=${ABP_DIAG_ARCHIVER:-auto}
SUMMARY=0
SUMMARY_MAX=${ABP_DIAG_SUMMARY_MAX:-24576}
case "$SUMMARY_MAX" in ''|*[!0-9]*) SUMMARY_MAX=24576 ;; esac
PROC_ROOT=${ABP_PROC_ROOT:-/proc}
TAR=${ABP_TAR:-tar}
STAMP=${ABP_DIAG_NOW:-$(date +%Y%m%d-%H%M%S)}

usage() {
  printf 'usage: %s [--output-dir DIR] [--summary]\n' "${0##*/}"
}

while [ $# -gt 0 ]; do
  case "$1" in
    --output-dir)
      shift
      [ $# -ge 1 ] || { usage >&2; exit 2; }
      OUT_DIR=$1
      ;;
    --output-dir=*) OUT_DIR=${1#--output-dir=} ;;
    --summary) SUMMARY=1 ;;
    -h|--help) usage; exit 0 ;;
    *) usage >&2; exit 2 ;;
  esac
  shift
done
[ -n "$OUT_DIR" ] || { usage >&2; exit 2; }
case "$TAIL_LINES" in ''|*[!0-9]*) TAIL_LINES=200 ;; esac
[ "$TAIL_LINES" -gt 0 ] || TAIL_LINES=200
case "$STAMP" in
  [0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9]-[0-9][0-9][0-9][0-9][0-9][0-9]) ;;
  *) STAMP=$(date +%Y%m%d-%H%M%S) ;;
esac

stage=''
scrub=''
cleanup() {
  [ -z "$stage" ] || rm -rf "$stage"
  [ -z "$scrub" ] || rm -f "$scrub"
}
trap 'cleanup' EXIT
trap 'cleanup; exit 130' INT TERM HUP

mkdir -p "$TMP_BASE" 2>/dev/null
stage=$("$BB" mktemp -d "$TMP_BASE/adblock-pro-diag.XXXXXX" 2>/dev/null) || {
  printf '[AdBlock Pro] 无法创建临时目录：%s\n' "$TMP_BASE" >&2
  exit 1
}
scrub=$("$BB" mktemp "$TMP_BASE/.abp-diag-scrub.XXXXXX" 2>/dev/null) || scrub=''
if [ -z "$scrub" ]; then
  scrub=$TMP_BASE/.abp-diag-scrub.$$
  : > "$scrub" || exit 1
fi
: > "$scrub" || exit 1

prop() {
  local value=''
  if command -v getprop >/dev/null 2>&1; then
    value=$(getprop "$1" 2>/dev/null) || value=''
  fi
  [ -n "$value" ] || value=unknown
  printf '%s\n' "$value"
}

module_value() {
  [ -r "$MODULE_PROP" ] || return 1
  "$BB" awk -F= -v key="$1" '
    { sub(/\r$/, "") }
    $1 == key { print $2; found = 1; exit }
    END { exit !found }
  ' "$MODULE_PROP" 2>/dev/null
}

version_code=$(module_value versionCode 2>/dev/null) || version_code=''
case "$version_code" in ''|*[!0-9]*) version_code=-1 ;; esac
module_version=$(module_value version 2>/dev/null) || module_version=unknown
case "$module_version" in ''|*[!A-Za-z0-9._-]*) module_version=unknown ;; esac
root_family=$(abp_root_family 2>/dev/null) || root_family=unknown
case "$root_family" in KernelSU|Magisk|APatch) ;; *) root_family=unknown ;; esac

# Known Wi-Fi SSIDs are only read to remove them from the bundle; the settings
# file itself is never exported verbatim.
build_scrub_list() {
  [ -r "$SETTINGS" ] || return 0
  "$BB" awk '
    { sub(/\r$/, "") }
    /^[[:blank:]]*trusted_wifi_ssids=/ {
      value = $0
      sub(/^[^=]*=/, "", value)
      sub(/[[:blank:]]+#.*$/, "", value)
      sub(/^[[:blank:]]+/, "", value)
      sub(/[[:blank:]]+$/, "", value)
      gsub(/^"|"$/, "", value)
      n = split(value, parts, /[,;]/)
      for (i = 1; i <= n; i++) {
        sub(/^[[:blank:]]+/, "", parts[i])
        sub(/[[:blank:]]+$/, "", parts[i])
        if (length(parts[i]) < 2 || parts[i] ~ /^(true|false|on|off)$/) continue
        print parts[i]
      }
      exit
    }
  ' "$SETTINGS" >> "$scrub" 2>/dev/null
  if [ -n "${ABP_DIAG_SCRUB_FILE:-}" ] && [ -r "$ABP_DIAG_SCRUB_FILE" ]; then
    cat "$ABP_DIAG_SCRUB_FILE" >> "$scrub" 2>/dev/null
  fi
}

REDACT_AWK='
function escape_regex(s,   i, c, out, special) {
  special = "\\^$.[]|()*+?{}"
  out = ""
  for (i = 1; i <= length(s); i++) {
    c = substr(s, i, 1)
    if (index(special, c) > 0) out = out "\\"
    out = out c
  }
  return out
}
# A sensitive URL keeps only its scheme; host, path, query and embedded
# credentials are all dropped, because a subscription host can be a per-user
# node. Public list and notice URLs (no query string, no userinfo, not a
# subscription field or fetch line) pass through untouched so support can still
# see which public resource failed.
function redact_urls(line, force,   out, pos, rest, token, sp, hostpart, cut, q, host, at) {
  out = ""
  while ((pos = match(line, /[Hh][Tt][Tt][Pp][Ss]?:\/\//)) > 0) {
    out = out substr(line, 1, pos - 1)
    rest = substr(line, pos)
    match(rest, /[^[:space:]]+/)
    token = substr(rest, RSTART, RLENGTH)
    line = substr(rest, RSTART + RLENGTH)
    if (force == 0 && index(token, "?") == 0 && index(token, "@") == 0) {
      out = out token
      continue
    }
    sp = index(token, "//") + 1
    hostpart = substr(token, sp + 1)
    cut = index(hostpart, "/")
    q = index(hostpart, "?")
    if (cut == 0 || (q > 0 && q < cut)) cut = q
    host = cut > 0 ? substr(hostpart, 1, cut - 1) : hostpart
    at = index(host, "@")
    if (at > 0) host = substr(host, at + 1)
    # A per-user subscription host is itself identifying, so a sensitive URL
    # keeps neither the host nor the path.
    out = out substr(token, 1, sp) "[redacted-host]" (cut > 0 ? "/[redacted-path]" : "")
  }
  return out line
}
function ci(s,   i, c, out) {
  out = ""
  for (i = 1; i <= length(s); i++) {
    c = substr(s, i, 1)
    if (c ~ /[A-Za-z]/) out = out "[" tolower(c) toupper(c) "]"
    else out = out c
  }
  return out
}
BEGIN {
  if (scrubfile != "") while ((getline s < scrubfile) > 0) {
    sub(/\r$/, "", s)
    if (length(s) >= 2) secrets[++ns] = s
  }
  nk = split("password|passwd|passphrase|token|secret|apikey|api_key|api-key|authorization|credential|cookie", raw, "|")
  esc = sprintf("%c", 27)
}
{
  line = $0
  sub(/\r$/, "", line)
  gsub(esc "\\[[0-9;]*[A-Za-z]", "", line)
  while ((i = index(line, esc)) > 0) line = substr(line, 1, i - 1) substr(line, i + 1)
  # Drop the whole line when it looks like a stored credential pair (never a
  # URL); the content is never echoed anywhere.
  if (match(line, /[A-Za-z0-9._-]+:[A-Za-z0-9$.\/+=_-]{32,}/)) {
    token = substr(line, RSTART, RLENGTH)
    if (index(token, "://") == 0 && index(token, "rest:") == 0) {
      print "[redacted: credential-like line]"
      next
    }
  }
  # Known Wi-Fi SSIDs first: later label rules then see a uniform placeholder.
  for (i = 1; i <= ns; i++) gsub(escape_regex(secrets[i]), "[redacted]", line)
  # Authorization headers carry a scheme word plus an opaque token.
  if (match(line, /[Aa]uthorization[[:space:]]*[:=][[:space:]]*[A-Za-z]+[[:space:]]+[^[:space:]]+/)) {
    line = substr(line, 1, RSTART - 1) " authorization=[redacted]" substr(line, RSTART + RLENGTH)
  }
  for (i = 1; i <= nk; i++) {
    pattern = "[^A-Za-z0-9](" ci(raw[i]) ")[[:space:]]*[:=][[:space:]]*\"?[^\"[:space:],;]+"
    gsub(pattern, " " raw[i] "=[redacted]", line)
  }
  gsub(/[^A-Za-z0-9]([Ss][Ss][Ii][Dd])[[:space:]]*[:=][[:space:]]*"[^"]*"/, " ssid=[redacted]", line)
  gsub(/[^A-Za-z0-9]([Ss][Ss][Ii][Dd])[[:space:]]*[:=][[:space:]]*[^[:space:],;"]+/, " ssid=[redacted]", line)
  gsub(/[^A-Za-z0-9]([Ss][Ss][Ii][Dd])[[:space:]]+"[^"]*"/, " ssid=[redacted]", line)
  gsub(/[^A-Za-z0-9]([Ss][Ss][Ii][Dd])[[:space:]]+[^[:space:],;"]+/, " ssid=[redacted]", line)
  # Query names identify what the user browsed; the log keeps the label only.
  gsub(/[Qq][Nn][Aa][Mm][Ee][[:space:]]*=[[:space:]]*[^[:space:],;]+/, "qname=[redacted]", line)
  gsub(/[Dd][Oo][Mm][Aa][Ii][Nn][[:space:]]*=[[:space:]]*[^[:space:],;]+/, "domain=[redacted]", line)
  # Subscription endpoints carry an account token in the path, and their host may
  # be a per-user node. Only explicit field identifiers and the engine fetch log
  # line are treated as sensitive: a broad word such as "registry" would redact
  # public rule URLs again, which the existing contract forbids.
  force_url = line ~ /subscription_url|rule_source_url|fetcher_url|update_url|[Ff]etcher: download/ ? 1 : 0
  line = redact_urls(line, force_url)
  gsub(/:\/\/[^\/:[:space:]@]+:[^@[:space:]\/]+@/, "://[redacted]@", line)
  print line
}
'

redact_file() {
  local file=$1
  "$BB" awk -v scrubfile="$scrub" "$REDACT_AWK" "$file" > "$file.tmp" 2>/dev/null &&
    mv -f "$file.tmp" "$file" || rm -f "$file.tmp"
}

build_scrub_list

# 1. System and module facts.
{
  printf 'module=AdBlock Pro\n'
  printf 'module_version=%s\n' "$module_version"
  printf 'module_version_code=%s\n' "$version_code"
  printf 'device_model=%s\n' "$(prop ro.product.model)"
  printf 'device_brand=%s\n' "$(prop ro.product.brand)"
  printf 'android_release=%s\n' "$(prop ro.build.version.release)"
  printf 'android_sdk=%s\n' "$(prop ro.build.version.sdk)"
  printf 'abi=%s\n' "$(prop ro.product.cpu.abi)"
  printf 'root_family=%s\n' "$root_family"
  printf 'busybox=%s\n' "$BB"
  printf 'kernel=%s\n' "$("$BB" uname -a 2>/dev/null || printf unknown)"
  printf 'generated_at=%s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
} > "$stage/system.txt" 2>/dev/null

# 2. settings.conf rebuilt from a non-secret allowlist.
{
  printf '# Sanitized export: only documented non-secret keys are included.\n'
  printf '# Secrets, API keys, Wi-Fi SSIDs and unknown keys are omitted.\n'
  if [ -r "$SETTINGS" ]; then
    "$BB" awk '
      BEGIN {
        n = split("enable_iptables block_ipv6_dns enable_ipv6_dns block_dot_853 notice_enabled redir_port startup_timeout boot_start_delay boot_network_wait adg_user adg_group timezone ignore_dest_list ignore_src_list", keys, " ")
        for (i = 1; i <= n; i++) allowed[keys[i]] = 1
      }
      { sub(/\r$/, "") }
      /^[[:blank:]]*(#|$)/ { next }
      {
        line = $0
        if (line ~ /[[:blank:]]+#/) sub(/[[:blank:]]+#.*$/, "", line)
        sub(/[[:blank:]]+$/, "", line)
        key = line
        sub(/^readonly[[:blank:]]+/, "", key)
        sub(/^[[:blank:]]+/, "", key)
        sub(/=.*/, "", key)
        if (!(key in allowed)) { omitted++; next }
        value = line
        sub(/^[^=]*=/, "", value)
        if (value ~ /(token|secret|password|api[_-]?key|[Ss][Ss][Ii][Dd])/) { omitted++; next }
        print line
      }
      END { printf "# %d key(s) omitted\n", omitted }
    ' "$SETTINGS" 2>/dev/null
  else
    printf '# settings.conf missing\n'
  fi
} > "$stage/settings.conf" 2>/dev/null

# 3. Engine status: facts only, never credentials or configuration contents.
pid=$(cat "$AGH/bin/agh.pid" 2>/dev/null) || pid=''
case "$pid" in ''|*[!0-9]*) pid='' ;; esac
running=false
if [ -n "$pid" ] && [ -d "$PROC_ROOT/$pid" ]; then running=true; fi
bin_present=false; [ -x "$AGH/bin/abp-dns" ] && bin_present=true
auth_present=false; [ -r "$AGH/admin.auth" ] && auth_present=true
config_present=false; [ -r "$AGH/abp-dns.json" ] && config_present=true
takeover=unknown
if [ -r "$STATE/dns-takeover" ]; then
  case "$(cat "$STATE/dns-takeover" 2>/dev/null)" in
    on|off) takeover=$(cat "$STATE/dns-takeover" 2>/dev/null) ;;
  esac
fi
{
  printf '{"schema_version":1,"engine":"abp-dns"'
  printf ',"module_version_code":%s' "$version_code"
  printf ',"running":%s' "$running"
  if [ -n "$pid" ]; then printf ',"pid":%s' "$pid"; else printf ',"pid":null'; fi
  printf ',"binary_present":%s' "$bin_present"
  printf ',"config_present":%s' "$config_present"
  printf ',"auth_file_present":%s' "$auth_present"
  printf ',"takeover":"%s"}\n' "$takeover"
} > "$stage/abp-dns-status.json" 2>/dev/null

# 4. Firewall and routing summary (module diagnostics only; no packet captures).
{
  printf '## iptables diagnose\n'
  if [ -r "$AGH/scripts/iptables.sh" ]; then
    "$BB" timeout 6 "$BB" sh "$AGH/scripts/iptables.sh" diagnose-ipv4 2>/dev/null |
      "$BB" awk 'NR <= 40'
    "$BB" timeout 6 "$BB" sh "$AGH/scripts/iptables.sh" diagnose-ipv6 2>/dev/null |
      "$BB" awk 'NR <= 40'
  else
    printf 'iptables.sh unavailable\n'
  fi
  printf '## ip rule\n'
  "$BB" timeout 3 ip rule show 2>/dev/null || printf 'ip rule unavailable\n'
  printf '## ip -6 rule\n'
  "$BB" timeout 3 ip -6 rule show 2>/dev/null || printf 'ip -6 rule unavailable\n'
} > "$stage/iptables-summary.txt" 2>/dev/null

# 5. Private DNS and VPN mode (module diagnostics already redact endpoints).
{
  printf '## network diagnostics\n'
  if [ -r "$AGH/scripts/network-diagnostics.sh" ]; then
    "$BB" timeout 20 "$BB" sh "$AGH/scripts/network-diagnostics.sh" 2>/dev/null |
      "$BB" awk 'NR <= 80'
  else
    printf 'network-diagnostics.sh unavailable\n'
  fi
} > "$stage/network.txt" 2>/dev/null

# 6. Log tails, bounded and redacted later. Only resolver and service logs:
#    history.log can contain user subscription URLs, so it stays out.
logs_found=0
{
  for log in "$AGH/bin.log" "$AGH/service.log"; do
    [ -r "$log" ] || continue
    logs_found=$((logs_found + 1))
    printf '\n===== %s (last %s lines) =====\n' "${log##*/}" "$TAIL_LINES"
    "$BB" tail -n "$TAIL_LINES" "$log" 2>/dev/null
  done
  [ "$logs_found" -gt 0 ] || printf 'no log files found\n'
} > "$stage/logs.txt" 2>/dev/null

# 7. Bundle description for the support thread.
{
  printf 'AdBlock Pro sanitized diagnostic bundle\n'
  printf 'Generated: %s\n\n' "$STAMP"
  printf 'Included: system/module facts, allowlisted settings, engine status,\n'
  printf 'firewall/routing summary, network diagnostics, log tails.\n'
  printf 'Excluded on purpose: admin.auth, AI API keys, query log, personal\n'
  printf 'allow/block lists, Wi-Fi SSIDs and full configuration files.\n'
} > "$stage/README.txt" 2>/dev/null

# 7b. Optional note supplied by the in-app feedback form. It is staged like
#     every other text file and passes the same redaction and pre-flight scan.
if [ -n "${ABP_DIAG_NOTE_FILE:-}" ] && [ -r "$ABP_DIAG_NOTE_FILE" ]; then
  {
    printf '## 用户反馈内容（随本次反馈导出）\n\n'
    cat "$ABP_DIAG_NOTE_FILE" 2>/dev/null
    printf '\n'
  } > "$stage/user-note.txt" 2>/dev/null
fi

for file in "$stage"/*; do
  [ -f "$file" ] || continue
  case "$file" in *.tmp|*.list) continue ;; esac
  redact_file "$file"
done

# Test-only hook: inject an unredacted file to exercise the pre-flight scanner.
# It is never used in production.
if [ -n "${ABP_DIAG_EXTRA_TEXT:-}" ] && [ -r "$ABP_DIAG_EXTRA_TEXT" ]; then
  cp "$ABP_DIAG_EXTRA_TEXT" "$stage/extra.txt" 2>/dev/null
fi

# Pre-flight scan of the staged bundle. Only a category and file name are
# reported; the offending text itself is never printed.
verify_stage() {
  local file category
  for file in "$stage"/*; do
    [ -f "$file" ] || continue
    case "$file" in *.tmp|*.list) continue ;; esac
    category=$("$BB" awk -v scrubfile="$scrub" '
      function ci(s,   i, c, out) {
        out = ""
        for (i = 1; i <= length(s); i++) {
          c = substr(s, i, 1)
          if (c ~ /[A-Za-z]/) out = out "[" tolower(c) toupper(c) "]"
          else out = out c
        }
        return out
      }
      BEGIN {
        if (scrubfile != "") while ((getline s < scrubfile) > 0) {
          sub(/\r$/, "", s)
          if (length(s) >= 2) secrets[++ns] = s
        }
        nk = split("password|passwd|passphrase|token|secret|apikey|api_key|api-key", raw, "|")
      }
      {
        line = $0
        if (line ~ /[Aa]uthorization[[:space:]]*:[[:space:]]*[Bb]asic/) { print "basic-auth-header"; exit }
        if (match(line, /[A-Za-z0-9._-]+:[A-Za-z0-9$.\/+=_-]{32,}/)) {
          token = substr(line, RSTART, RLENGTH)
          if (index(token, "://") == 0 && index(token, "rest:") == 0) { print "credential-pair"; exit }
        }
        for (i = 1; i <= nk; i++) {
          if (match(line, "[^A-Za-z0-9]" ci(raw[i]) "[[:space:]]*[:=][[:space:]]*\"?[^\"[:space:],;]+")) {
            token = substr(line, RSTART, RLENGTH)
            if (token !~ /\[redacted\]"?$/) { print "secret-value"; exit }
          }
        }
        if (match(line, /[^A-Za-z0-9][Ss][Ss][Ii][Dd][[:space:]]*[:=][[:space:]]*"?[^"[:space:],;]+/)) {
          token = substr(line, RSTART, RLENGTH)
          if (token !~ /\[redacted\]"?$/) { print "ssid-value"; exit }
        }
        if (match(line, /[Qq][Nn][Aa][Mm][Ee][[:space:]]*=[[:space:]]*[^[:space:],;]+/)) {
          token = substr(line, RSTART, RLENGTH)
          if (token !~ /\[redacted\]$/) { print "qname-value"; exit }
        }
        if (match(line, /[Dd][Oo][Mm][Aa][Ii][Nn][[:space:]]*=[[:space:]]*[^[:space:],;]+/)) {
          token = substr(line, RSTART, RLENGTH)
          if (token !~ /\[redacted\]$/) { print "domain-value"; exit }
        }
        if (match(line, /[Hh][Tt][Tt][Pp][Ss]?:\/\/[^[:space:]]*[?][^[:space:]]/)) { print "url-query"; exit }
        if (match(line, /[Hh][Tt][Tt][Pp][Ss]?:\/\/[^[:space:]]+@/)) {
          token = substr(line, RSTART, RLENGTH)
          if (token !~ /\[redacted\]@$/) { print "url-credential"; exit }
        }
        if (line ~ /subscription_url|rule_source_url|fetcher_url|update_url|[Ff]etcher: download/) {
          if (match(line, /[Hh][Tt][Tt][Pp][Ss]?:\/\/[^[:space:]]+/)) {
            token = substr(line, RSTART, RLENGTH)
            if (token !~ /^[Hh][Tt][Tt][Pp][Ss]?:\/\/\[redacted-host\]/) { print "subscription-url"; exit }
          }
        }
        for (i = 1; i <= ns; i++) {
          if (index(line, secrets[i]) > 0) { print "known-secret"; exit }
        }
      }
    ' "$file" 2>/dev/null)
    if [ -n "$category" ]; then
      printf '[AdBlock Pro] 诊断包已中止：%s 仍含疑似敏感内容（%s）。\n' "${file##*/}" "$category" >&2
      return 1
    fi
  done
  return 0
}

if ! verify_stage; then
  exit 3
fi

# 7c. Compact plain-text summary for the in-app feedback form. It reuses the
#     same staged, redacted files (never logs, never archives) and is capped.
if [ "$SUMMARY" = 1 ]; then
  {
    printf '# AdBlock Pro 脱敏诊断摘要\n'
    printf '# schema_version=1 generated_at=%s\n\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
    printf '## 系统与模块\n'
    cat "$stage/system.txt" 2>/dev/null
    printf '\n## 运行配置（仅允许的非敏感键）\n'
    cat "$stage/settings.conf" 2>/dev/null
    printf '\n## DNS 引擎状态\n'
    cat "$stage/abp-dns-status.json" 2>/dev/null
    printf '\n## 防火墙与路由\n'
    cat "$stage/iptables-summary.txt" 2>/dev/null
    printf '\n## 网络诊断\n'
    cat "$stage/network.txt" 2>/dev/null
  } | "$BB" head -c "$SUMMARY_MAX" 2>/dev/null
  exit 0
fi

# 8. Package. zip is preferred; tar.gz is the universal fallback.
mkdir -p "$OUT_DIR" 2>/dev/null || {
  printf '[AdBlock Pro] 无法创建输出目录：%s\n' "$OUT_DIR" >&2
  exit 1
}
use_zip=0
case "$ARCHIVER" in
  zip) use_zip=1 ;;
  tar) use_zip=0 ;;
  *)
    if command -v zip >/dev/null 2>&1; then use_zip=1; fi
    ;;
esac
if [ "$use_zip" = 1 ] && ! command -v zip >/dev/null 2>&1; then
  printf '[AdBlock Pro] 未找到 zip，改用 tar.gz。\n' >&2
  use_zip=0
fi

if [ "$use_zip" = 1 ]; then
  ext=zip
else
  ext=tar.gz
fi
archive=$OUT_DIR/adblock-pro-diag-$STAMP.$ext
n=1
while [ -e "$archive" ]; do
  archive=$OUT_DIR/adblock-pro-diag-$STAMP-$n.$ext
  n=$((n + 1))
done

if [ "$use_zip" = 1 ]; then
  ( cd "$stage" && zip -qr "$archive" . ) >/dev/null 2>&1 || {
    rm -f "$archive"
    printf '[AdBlock Pro] 打包失败（zip）。\n' >&2
    exit 1
  }
else
  ( cd "$stage" && "$TAR" -czf "$archive" . ) >/dev/null 2>&1 || {
    rm -f "$archive"
    printf '[AdBlock Pro] 打包失败（tar.gz）。\n' >&2
    exit 1
  }
fi

# 9. Member-name guard: forbidden artefacts must never be packaged, whatever
#    the archiver decided to include.
members=''
case "$ext" in
  zip) members=$(unzip -Z1 "$archive" 2>/dev/null || zipinfo -1 "$archive" 2>/dev/null) ;;
  tar.gz) members=$("$TAR" -tzf "$archive" 2>/dev/null) ;;
esac
if [ -n "$members" ] && printf '%s\n' "$members" |
  "$BB" grep -Eq '(^|/)(admin\.auth|AdGuardHome\.yaml|abp-dns\.json|querylog[^/]*|blacklist\.txt|whitelist\.txt|sources-[^/]*|dismissed)$'; then
  rm -f "$archive"
  printf '[AdBlock Pro] 诊断包已中止：包含禁止的敏感文件。\n' >&2
  exit 3
fi

printf '%s\n' "$archive"
