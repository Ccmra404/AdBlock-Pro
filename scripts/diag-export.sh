#!/system/bin/sh
# One-click sanitized diagnostic bundle.
#
# Produces <output>/adblock-pro-diag-YYYYMMDD-HHMMSS.zip (zip when available,
# tar.gz otherwise) for support requests.
#
# HARD INVARIANT: the bundle never contains admin.auth contents, AI API keys,
# query-log entries, personal allow/block lists or Wi-Fi SSIDs.
#   - admin.auth, AdGuardHome.yaml, query logs and the personal list files are
#     never opened or copied. abp-dns.json is only read read-only in place for
#     aggregate metadata statistics and filter-list source classification; its
#     contents are never copied into the bundle or printed.
#   - settings.conf is rebuilt from an allowlist of documented non-secret keys.
#   - every collected text file passes a redaction pass (credentials, tokens,
#     basic-auth hashes, SSID values, known SSIDs).
#   - the staged bundle is re-scanned before packaging; if anything still looks
#     like a secret the export is aborted and no archive is written.
#
# Usage: diag-export.sh [--output-dir DIR] [--summary]
#   --summary prints a compact sanitized plain-text summary (<= 24 KB) to
#   stdout instead of writing an archive; the in-app feedback form uses it.
#   Besides the five fact sections it appends a bounded on-device triage block:
#   core process/permission facts, redacted log tails, the newest WebUI job
#   log tail and enum/count-only policy facts. That block is a staged text file,
#   so it passes the same redaction and pre-flight scan as the archive.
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
SYS_CLASS_NET=${ABP_SYS_CLASS_NET:-/sys/class/net}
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
# Bounded tails for the feedback summary. Counts only; no URL, SSID, key,
# query log or personal list content is ever emitted.
SUMMARY_SERVICE_LINES=25
SUMMARY_BIN_LINES=30
SUMMARY_DEBUG_LINES=25
SUMMARY_JOB_LINES=15
case "$STAMP" in
  [0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9]-[0-9][0-9][0-9][0-9][0-9][0-9]) ;;
  *) STAMP=$(date +%Y%m%d-%H%M%S) ;;
esac

stage=''
scrub=''
pub_allowlist=''
cleanup() {
  [ -z "$stage" ] || rm -rf "$stage"
  [ -z "$scrub" ] || rm -f "$scrub"
  [ -z "$pub_allowlist" ] || rm -f "$pub_allowlist"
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
pub_allowlist=$("$BB" mktemp "$TMP_BASE/.abp-diag-pub.XXXXXX" 2>/dev/null) || pub_allowlist=''
if [ -z "$pub_allowlist" ]; then
  pub_allowlist=$TMP_BASE/.abp-diag-pub.$$
  : > "$pub_allowlist" || exit 1
fi
: > "$pub_allowlist" || exit 1

prop() {
  local value=''
  if command -v getprop >/dev/null 2>&1; then
    value=$(getprop "$1" 2>/dev/null) || value=''
  fi
  [ -n "$value" ] || value=unknown
  printf '%s\n' "$value"
}

# Keep diagnostic output to validated hexadecimal sysfs values only.
hex_or_unknown() {
  local value=$1 hex
  case "$value" in
    0x*|0X*) ;;
    *) printf 'unknown'; return 0 ;;
  esac
  hex=${value#??}
  case "$hex" in
    ''|*[!0-9a-fA-F]*) printf 'unknown' ;;
    *) printf '%s' "$value" ;;
  esac
}

module_value() {
  [ -r "$MODULE_PROP" ] || return 1
  "$BB" awk -F= -v key="$1" '
    { sub(/\r$/, "") }
    $1 == key { print $2; found = 1; exit }
    END { exit !found }
  ' "$MODULE_PROP" 2>/dev/null
}

# One numeric field of stats.json. Prints nothing when the key is absent so the
# caller can fall back to the legacy AdGuard Home field names.
stats_field() {
  [ -r "$AGH/stats.json" ] || return 1
  "$BB" grep -Eo "\"$1\"[[:space:]]*:[[:space:]]*[0-9]+" "$AGH/stats.json" 2>/dev/null |
    "$BB" head -n 1 | "$BB" sed 's/.*://; s/[[:space:]]//g'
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
  # Pad leading space so col-1 keys (e.g. password=..., ssid=...) match the same boundary rules.
  line = " " line
  for (i = 1; i <= nk; i++) {
    pattern = "[^A-Za-z0-9](" ci(raw[i]) ")[[:space:]]*[:=][[:space:]]*(\"[^\"]*\"|[^\"[:space:],;]+)"
    gsub(pattern, " " raw[i] "=[redacted]", line)
  }
  gsub(/[^A-Za-z0-9]([Ss][Ss][Ii][Dd])[[:space:]]*[:=][[:space:]]*"[^"]*"/, " ssid=[redacted]", line)
  gsub(/[^A-Za-z0-9]([Ss][Ss][Ii][Dd])[[:space:]]*[:=][[:space:]]*[^[:space:],;"]+/, " ssid=[redacted]", line)
  gsub(/[^A-Za-z0-9]([Ss][Ss][Ii][Dd])[[:space:]]+"[^"]*"/, " ssid=[redacted]", line)
  gsub(/[^A-Za-z0-9]([Ss][Ss][Ii][Dd])[[:space:]]+[^[:space:],;"]+/, " ssid=[redacted]", line)
  sub(/^ /, "", line)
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

# Build an exact allowlist of reviewed built-in public blocklist subscriptions
# in both formats stored in abp-dns.json:
#   1) Direct reviewed HTTPS URLs (legacy / direct abp-dns subscriptions)
#   2) Module-rendered local paths: /data/adb/adblockpro/bin/userfilters/adblock-pro-source-<sha256(url)>.txt
#      and .../adblock-pro-shared-app-rules.txt
# User custom URLs (whether stored as direct HTTPS URLs or rendered locally to
# adblock-pro-source-<sha256(custom_url)>.txt) are NEVER added here and always
# classify as "unknown" (redacted).
build_public_allowlist() {
  local mod_dir reg_file u key
  : > "$pub_allowlist" 2>/dev/null || return 0
  printf '%s\n' '/data/adb/adblockpro/bin/userfilters/adblock-pro-shared-app-rules.txt' >> "$pub_allowlist"
  if [ "$AGH" != '/data/adb/adblockpro' ]; then
    printf '%s/bin/userfilters/adblock-pro-shared-app-rules.txt\n' "$AGH" >> "$pub_allowlist"
  fi
  mod_dir=${MODULE_PROP%/*}
  reg_file="$mod_dir/rules/source-registry.tsv"
  {
    cat <<'EOF'
https://edgeone.gh-proxy.org/https://raw.githubusercontent.com/lingeringsound/10007_auto/master/reward
https://lingeringsound.github.io/10007_auto/reward
https://gcore.jsdelivr.net/gh/lingeringsound/10007_auto@master/reward
https://cdn.jsdelivr.net/gh/lingeringsound/10007_auto@master/reward
https://raw.githubusercontent.com/lingeringsound/10007_auto/master/reward
https://lingeringsound.github.io/10007_auto/adb.txt
https://cdn.jsdelivr.net/gh/lingeringsound/10007_auto@master/adb.txt
https://gcore.jsdelivr.net/gh/lingeringsound/10007_auto@master/adb.txt
https://raw.githubusercontent.com/lingeringsound/10007_auto/master/adb.txt
https://cdn.uura.cn/AWAvenue/AWAvenue-Ads-Rule.txt
https://script.cx.ms/awavenue/AWAvenue-Ads-Rule-Adguard.txt
https://gcore.jsdelivr.net/gh/TG-Twilight/AWAvenue-Ads-Rule@main/AWAvenue-Ads-Rule.txt
https://raw.githubusercontent.com/TG-Twilight/AWAvenue-Ads-Rule/main/AWAvenue-Ads-Rule.txt
https://raw.githubusercontent.com/TG-Twilight/AWAvenue-Ads-Rule/main/Filters/AWAvenue-Ads-Rule-Adguard-Only.Ads.txt
https://gcore.jsdelivr.net/gh/TG-Twilight/AWAvenue-Ads-Rule@main/Filters/AWAvenue-Ads-Rule-Adguard-Only.Ads.txt
https://ghfast.top/raw.githubusercontent.com/8680/GOODBYEADS/master/data/rules/dns.txt
https://edgeone.gh-proxy.org/https://raw.githubusercontent.com/8680/GOODBYEADS/master/data/rules/dns.txt
https://raw.githubusercontent.com/8680/GOODBYEADS/master/data/rules/dns.txt
https://gcore.jsdelivr.net/gh/8680/GOODBYEADS@master/data/rules/dns.txt
https://cdn.jsdelivr.net/gh/8680/GOODBYEADS@master/data/rules/dns.txt
https://anti-ad.net/easylist.txt
https://gcore.jsdelivr.net/gh/privacy-protection-tools/anti-AD@master/anti-ad-easylist.txt
https://cdn.jsdelivr.net/gh/privacy-protection-tools/anti-AD@master/anti-ad-easylist.txt
https://raw.githubusercontent.com/privacy-protection-tools/anti-AD/master/anti-ad-easylist.txt
https://adguardteam.github.io/HostlistsRegistry/assets/filter_29.txt
https://adguardteam.github.io/AdGuardSDNSFilter/Filters/filter.txt
https://gcore.jsdelivr.net/gh/AdguardTeam/AdGuardSDNSFilter@gh-pages/Filters/filter.txt
https://raw.githubusercontent.com/AdguardTeam/AdGuardSDNSFilter/gh-pages/Filters/filter.txt
https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/light.txt
https://gcore.jsdelivr.net/gh/hagezi/dns-blocklists@main/adblock/light.txt
https://cdn.jsdelivr.net/gh/hagezi/dns-blocklists@main/adblock/light.txt
https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/pro.mini.txt
https://cdn.jsdelivr.net/gh/hagezi/dns-blocklists@main/adblock/pro.mini.txt
https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/native.xiaomi.txt
https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/native.oppo-realme.txt
https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/native.vivo.txt
https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/native.samsung.txt
https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/native.huawei.txt
https://raw.githubusercontent.com/Ccmra404/AdBlock-Pro/main/rules/shared-app-domains.txt
https://gcore.jsdelivr.net/gh/Ccmra404/AdBlock-Pro@main/rules/shared-app-domains.txt
https://cdn.jsdelivr.net/gh/Ccmra404/AdBlock-Pro@main/rules/shared-app-domains.txt
EOF
    if [ -r "$reg_file" ]; then
      "$BB" awk -F '\t' '
        { sub(/\r$/, "") }
        /^#/ || /^$/ { next }
        NF == 2 && ($1 == "10007" || $1 == "awa-full" || $1 == "goodbyeads" || $1 == "shared") &&
        $2 ~ /^https:\/\/[^[:space:]?@]+$/ { print $2 }
      ' "$reg_file" 2>/dev/null
    fi
  } | "$BB" awk '!seen[$0]++' 2>/dev/null | while IFS= read -r u; do
    [ -n "$u" ] || continue
    printf '%s\n' "$u" >> "$pub_allowlist"
    key=$(printf '%s' "$u" | "$BB" sha256sum 2>/dev/null | "$BB" awk '{print $1}')
    case "$key" in
      ''|*[!0-9a-fA-F]*) ;;
      *)
        if [ ${#key} -eq 64 ]; then
          printf '/data/adb/adblockpro/bin/userfilters/adblock-pro-source-%s.txt\n' "$key" >> "$pub_allowlist"
          if [ "$AGH" != '/data/adb/adblockpro' ]; then
            printf '%s/bin/userfilters/adblock-pro-source-%s.txt\n' "$AGH" "$key" >> "$pub_allowlist"
          fi
        fi
        ;;
    esac
  done
}

build_public_allowlist

# One bounded, labelled log tail. Used only for staged (never direct) output.
summary_log_tail() {
  summary_label=$1 summary_file=$2 summary_lines=$3
  printf '\n===== %s (last %s lines) =====\n' "$summary_label" "$summary_lines"
  if [ -r "$summary_file" ]; then
    # Cap every line before it enters the staged (then redacted) file, so one
    # pathological log line cannot consume the whole 24 KB feedback budget.
    "$BB" tail -n "$summary_lines" "$summary_file" 2>/dev/null |
      "$BB" awk '{ print substr($0, 1, 240) }'
  else
    printf '(log unavailable)\n'
  fi
}

# Shared POSIX/BusyBox awk helper that classifies abp-dns filter list IDs from
# abp-dns.json without emitting config contents. Fail-closed: only known public
# subscription paths inside "filters" are marked "public"; personal rules,
# whitelist_filters, custom URLs and unreadable/missing configs are never "public".
LIST_SOURCE_AWK='
function reset_list_sources(src_map,   k) {
  for (k in src_map) delete src_map[k]
  src_map["personal"] = "personal"
}
function j_ws() {
  while (j_pos <= j_len && substr(j_text, j_pos, 1) ~ /[ \t\r\n]/) j_pos++
}
function j_str(is_key,   out, ch, hex) {
  if (j_pos > j_len || substr(j_text, j_pos, 1) != "\"") { j_err = 1; return "" }
  j_pos++
  out = ""
  while (j_pos <= j_len) {
    ch = substr(j_text, j_pos, 1)
    if (ch == "\"") { j_pos++; return out }
    if (ch == "\\") {
      j_pos++
      if (j_pos > j_len) { j_err = 1; return "" }
      ch = substr(j_text, j_pos, 1)
      if (ch == "\"" || ch == "\\" || ch == "/") { out = out ch; j_pos++ }
      else if (ch == "b") { out = out "\b"; j_pos++ }
      else if (ch == "f") { out = out "\f"; j_pos++ }
      else if (ch == "n") { out = out "\n"; j_pos++ }
      else if (ch == "r") { out = out "\r"; j_pos++ }
      else if (ch == "t") { out = out "\t"; j_pos++ }
      else if (ch == "u") {
        hex = substr(j_text, j_pos + 1, 4)
        if (length(hex) != 4 || hex !~ /^[0-9a-fA-F][0-9a-fA-F][0-9a-fA-F][0-9a-fA-F]$/) { j_err = 1; return "" }
        if (is_key) j_key_u = 1
        out = out "\\u" hex
        j_pos += 5
      } else {
        j_err = 1; return ""
      }
      continue
    }
    if (ch ~ /[\001-\037]/) { j_err = 1; return "" }
    out = out ch
    j_pos++
  }
  j_err = 1
  return ""
}
function j_num(   start, num) {
  start = j_pos
  while (j_pos <= j_len && substr(j_text, j_pos, 1) ~ /[0-9.eE+-]/) j_pos++
  num = substr(j_text, start, j_pos - start)
  if (num !~ /^-?(0|[1-9][0-9]*)(\.[0-9]+)?([eE][+-]?[0-9]+)?$/) { j_err = 1; return "" }
  return num
}
function j_val(depth, nest, arr_sec, elem_sec, src_map,   ch) {
  j_ws()
  if (j_err || j_pos > j_len) { j_err = 1; j_kind = ""; return "" }
  ch = substr(j_text, j_pos, 1)
  if (ch == "{") { j_obj(depth + 1, nest + 1, elem_sec, src_map); j_kind = "o"; return "" }
  if (ch == "[") { j_arr(depth, nest + 1, arr_sec, src_map); j_kind = "a"; return "" }
  if (ch == "\"") { j_kind = "s"; return j_str(0) }
  if (ch == "-" || (ch >= "0" && ch <= "9")) { j_kind = "n"; return j_num() }
  if (substr(j_text, j_pos, 4) == "true") { j_pos += 4; j_kind = "b"; return "true" }
  if (substr(j_text, j_pos, 5) == "false") { j_pos += 5; j_kind = "b"; return "false" }
  if (substr(j_text, j_pos, 4) == "null") { j_pos += 4; j_kind = "null"; return "null" }
  j_err = 1; j_kind = ""
  return ""
}
function j_arr(depth, nest, sec, src_map,   first, ch) {
  if (nest > 32 || substr(j_text, j_pos, 1) != "[") { j_err = 1; return }
  j_pos++
  j_ws()
  if (j_pos <= j_len && substr(j_text, j_pos, 1) == "]") { j_pos++; return }
  first = 1
  while (!j_err) {
    if (!first) {
      j_ws()
      if (j_pos > j_len) { j_err = 1; return }
      ch = substr(j_text, j_pos, 1)
      if (ch == "]") { j_pos++; return }
      if (ch != ",") { j_err = 1; return }
      j_pos++
    }
    first = 0
    j_val(depth, nest, "", sec, src_map)
    if (j_err) return
  }
}
function j_obj(depth, nest, sec, src_map,   first, ch, key, val, obj_id, obj_url, seen_id, seen_url, seen_filters, seen_wl, child_arr_sec, classified, lk) {
  if (nest > 32 || substr(j_text, j_pos, 1) != "{") { j_err = 1; return }
  j_pos++
  j_ws()
  if (j_pos <= j_len && substr(j_text, j_pos, 1) == "}") { j_pos++; return }
  obj_id = ""; obj_url = ""; seen_id = 0; seen_url = 0; seen_filters = 0; seen_wl = 0
  first = 1
  while (!j_err) {
    if (!first) {
      j_ws()
      if (j_pos > j_len) { j_err = 1; return }
      ch = substr(j_text, j_pos, 1)
      if (ch == "}") { j_pos++; break }
      if (ch != ",") { j_err = 1; return }
      j_pos++
    }
    first = 0
    j_ws()
    j_key_u = 0
    key = j_str(1)
    if (j_err) return
    # Go encoding/json accepts any case mapping and \u escapes for field names,
    # so a key using either could bypass the literal comparisons below.
    if (j_key_u) { j_err = 1; return }
    j_ws()
    if (j_pos > j_len || substr(j_text, j_pos, 1) != ":") { j_err = 1; return }
    j_pos++
    child_arr_sec = ""
    if (depth == 1) {
      lk = tolower(key)
      if (lk == "filters" || lk == "whitelist_filters") {
        if (key != lk) { j_err = 1; return }
        if (lk == "filters") {
          if (seen_filters) { j_err = 1; return }
          seen_filters = 1; child_arr_sec = "filters"
        } else {
          if (seen_wl) { j_err = 1; return }
          seen_wl = 1; child_arr_sec = "whitelist_filters"
        }
      }
    }
    if (depth == 2 && (sec == "filters" || sec == "whitelist_filters")) {
      lk = tolower(key)
      if ((lk == "id" || lk == "url") && key != lk) { j_err = 1; return }
    }
    val = j_val(depth, nest, child_arr_sec, "", src_map)
    if (j_err) return
    # filters / whitelist_filters must be an array or JSON null (Go nil slice).
    if (depth == 1 && child_arr_sec != "" && j_kind != "a" && j_kind != "null") { j_err = 1; return }
    if (depth == 2 && (sec == "filters" || sec == "whitelist_filters")) {
      if (key == "id") {
        if (seen_id) { j_err = 1; return }
        seen_id = 1
        if (j_kind != "n" || val !~ /^[0-9]+$/) { j_err = 1; return }
        obj_id = val
      } else if (key == "url") {
        if (seen_url) { j_err = 1; return }
        seen_url = 1
        if (j_kind != "s") { j_err = 1; return }
        obj_url = val
      }
    }
  }
  if (!j_err && depth == 2 && (sec == "filters" || sec == "whitelist_filters") && obj_id != "") {
    if (sec == "whitelist_filters") {
      classified = "whitelist"
    } else if (obj_url == "adblock-pro-user-rules.txt" || obj_url ~ /\/adblock-pro-user-rules\.txt$/) {
      classified = "personal"
    } else if (obj_url != "" && (obj_url in pub_urls)) {
      classified = "public"
    } else {
      classified = "unknown"
    }
    # Duplicate list IDs are treated as untrusted (fail-closed) rather than
    # letting a later entry override an earlier personal/whitelist source.
    if (obj_id in src_map) src_map[obj_id] = "unknown"
    else src_map[obj_id] = classified
  }
}
function load_list_sources(cfg_path, pub_path, src_map,   line, total, over, k) {
  reset_list_sources(src_map)
  for (k in pub_urls) delete pub_urls[k]
  if (pub_path != "") {
    while ((getline line < pub_path) > 0) {
      sub(/\r$/, "", line)
      if (line != "") pub_urls[line] = 1
    }
    close(pub_path)
  }
  if (cfg_path == "") return
  j_text = ""; total = 0; over = 0
  while ((getline line < cfg_path) > 0) {
    total += length(line) + 1
    if (total > 524288) { over = 1; break }
    j_text = j_text line "\n"
  }
  close(cfg_path)
  if (over) { j_text = ""; reset_list_sources(src_map); return }
  if (j_text == "") return
  j_len = length(j_text); j_pos = 1; j_err = 0; j_kind = ""
  j_ws()
  if (j_pos > j_len || substr(j_text, j_pos, 1) != "{") { j_err = 1 }
  else { j_obj(1, 1, "", src_map) }
  j_ws()
  if (j_err || j_pos <= j_len) reset_list_sources(src_map)
}
# Scan from the first character after rule=" for the real, unescaped closing
# quote. A backslash escapes the next character (so both \" and \\ work).
# Returns the 1-based quote position, or 0 when no closing quote exists.
function find_rule_close(line, val_start,   i, n, ch) {
  n = length(line)
  for (i = val_start; i <= n; i++) {
    ch = substr(line, i, 1)
    if (ch == "\\") { i++; continue }
    if (ch == "\"") return i
  }
  return 0
}
function extract_blocked_list(line,   rpos, close_pos, seg, lpos, lrest, sp, lid) {
  rpos = index(line, " rule=\"")
  if (rpos > 0) {
    close_pos = find_rule_close(line, rpos + 7)
    if (close_pos == 0) return "unknown"
    seg = substr(line, close_pos + 1)
    lpos = index(seg, " list=")
    if (lpos == 0) return "unknown"
    lrest = substr(seg, lpos + 6)
  } else {
    lpos = index(line, " list=")
    if (lpos == 0) return "unknown"
    lrest = substr(line, lpos + 6)
  }
  sp = index(lrest, " ")
  lid = (sp > 0) ? substr(lrest, 1, sp - 1) : lrest
  gsub(/[\t\r\n]/, "", lid)
  return (lid == "") ? "unknown" : lid
}
function redact_rule_field(line,   rpos, val_start, close_pos, tail, p1, p2, cut) {
  rpos = index(line, " rule=\"")
  if (rpos == 0) return line
  val_start = rpos + 7
  close_pos = find_rule_close(line, val_start)
  if (close_pos == 0) {
    # Unclosed quote: conservatively cut the rest of the rule text up to the
    # next " list="/" cname=" marker, or the end of the line.
    tail = substr(line, val_start)
    p1 = index(tail, " list=")
    p2 = index(tail, " cname=")
    cut = 0
    if (p1 > 0) cut = p1
    if (p2 > 0 && (cut == 0 || p2 < cut)) cut = p2
    if (cut > 0) return substr(line, 1, rpos + 6) "[redacted]\"" substr(tail, cut)
    return substr(line, 1, rpos + 6) "[redacted]\""
  }
  return substr(line, 1, rpos + 6) "[redacted]\"" substr(line, close_pos + 1)
}
'

# bin.log tail for --summary: same 30-line / 240-char cap as summary_log_tail,
# plus fail-closed redaction of rule="..." unless the list ID is verified public.
summary_bin_log_tail() {
  bin_file=$1 summary_lines=$2 summary_label=${3:-bin.log}
  printf '\n===== %s (last %s lines) =====\n' "$summary_label" "$summary_lines"
  if [ -r "$bin_file" ]; then
    "$BB" tail -n "$summary_lines" "$bin_file" 2>/dev/null | "$BB" awk -v cfg="$AGH/abp-dns.json" -v pubfile="$pub_allowlist" "$LIST_SOURCE_AWK"'
      BEGIN { load_list_sources(cfg, pubfile, src_map) }
      {
        line = $0
        if (line ~ /(^| )blocked /) {
          lid = extract_blocked_list(line)
          src = (lid in src_map) ? src_map[lid] : "unknown"
          if (src != "public") line = redact_rule_field(line)
        }
        print substr(line, 1, 240)
      }
    ' 2>/dev/null
  else
    printf '(log unavailable)\n'
  fi
}

# Deduplicated top blocked rules from recent bin.log entries so a single noisy
# ad domain spamming 30 lines in one second cannot hide other blocked rules.
# Fail-closed privacy: only verified public subscriptions keep raw rule text;
# personal, whitelist and unknown/unverified sources emit rule="[redacted]".
summary_bin_blocked_top() {
  bin_file=$1
  [ -r "$bin_file" ] || return 0
  top_rows=$("$BB" tail -n 500 "$bin_file" 2>/dev/null | "$BB" awk -v cfg="$AGH/abp-dns.json" -v pubfile="$pub_allowlist" "$LIST_SOURCE_AWK"'
    BEGIN { load_list_sources(cfg, pubfile, src_map) }
    / blocked / || /^blocked / {
      rpos = index($0, " rule=\"")
      if (rpos == 0) next
      val_start = rpos + 7
      close_pos = find_rule_close($0, val_start)
      if (close_pos <= val_start) next
      rule = substr($0, val_start, close_pos - val_start)
      list_id = extract_blocked_list($0)
      src = (list_id in src_map) ? src_map[list_id] : "unknown"
      if (src != "public") {
        rule = "[redacted]"
      } else {
        gsub(/[\t\r\n]/, " ", rule)
      }
      counts[list_id "\t" src "\t" rule]++
    }
    END {
      for (k in counts) {
        printf "%09d\t%s\n", counts[k], k
      }
    }
  ' 2>/dev/null | "$BB" sort -r 2>/dev/null | "$BB" head -n 15 | "$BB" awk -F '\t' '
    NF >= 4 {
      printf "%s\n", substr("count=" ($1 + 0) " list=" $2 " source=" $3 " rule=\"" $4 "\"", 1, 240)
    }
  ' 2>/dev/null)
  [ -n "$top_rows" ] || return 0
  printf '\n===== bin.log blocked rules (top 15 of last 500 lines) =====\n%s\n' "$top_rows"
}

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
        n = split("enable_iptables block_ipv6_dns enable_ipv6_dns block_dot_853 notice_enabled redir_port block_httpdns block_doh sni_block startup_timeout boot_start_delay boot_network_wait adg_user adg_group timezone ignore_dest_list ignore_src_list", keys, " ")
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
    if [ "${log##*/}" = "bin.log" ]; then
      "$BB" tail -n "$TAIL_LINES" "$log" 2>/dev/null | "$BB" awk -v cfg="$AGH/abp-dns.json" -v pubfile="$pub_allowlist" "$LIST_SOURCE_AWK"'
        BEGIN { load_list_sources(cfg, pubfile, src_map) }
        {
          line = $0
          if (line ~ /(^| )blocked /) {
            lid = extract_blocked_list(line)
            src = (lid in src_map) ? src_map[lid] : "unknown"
            if (src != "public") line = redact_rule_field(line)
          }
          print line
        }
      ' 2>/dev/null
    else
      "$BB" tail -n "$TAIL_LINES" "$log" 2>/dev/null
    fi
  done
  [ "$logs_found" -gt 0 ] || printf 'no log files found\n'
} > "$stage/logs.txt" 2>/dev/null

# 6b. Structured v2 facts for the feedback summary. Staged like every other
#     text file, so redact_file() and verify_stage() apply. Enum/count/state
#     values only: never full cmdlines, app lists, query logs, personal lists,
#     SSIDs, custom URLs, admin.auth, AI keys or public IPs.
{
  if [ -r "$PROC_ROOT/uptime" ]; then
    uptime_value=$("$BB" awk 'NR == 1 { print $1 }' "$PROC_ROOT/uptime" 2>/dev/null)
  else
    uptime_value=$("$BB" uptime 2>/dev/null)
  fi
  case "$uptime_value" in ''|*[!0-9.]*) uptime_value=unknown ;; esac

  printf '## v2 结构化状态（仅枚举/计数/状态）\n'
  printf 'rom_build_id=%s\n' "$(prop ro.build.display.id)"
  printf 'uptime_seconds=%s\n' "$uptime_value"
  boot_id=$(cat "$PROC_ROOT/sys/kernel/random/boot_id" 2>/dev/null)
  case "$boot_id" in ''|*[!A-Za-z0-9-]*) boot_id=unknown ;; esac
  printf 'boot_id=%s\n' "$boot_id"
  modules_update_dir=${ABP_MODULES_UPDATE_DIR:-/data/adb/modules_update/bindhosts_personal}
  if [ -d "$modules_update_dir" ]; then pending=yes; else pending=no; fi
  printf 'modules_update_pending=%s\n' "$pending"
  # Read-only watchdog identity check (mirrors bindhosts.sh --status): a held
  # lock alone may be a legacy AdGuardHome service.sh, so require the current
  # abp-dns boot marker. Never creates watchdog.lock.
  watchdog_running=0
  if [ -e "$STATE/watchdog.lock" ] &&
     ! "$BB" flock -n "$STATE/watchdog.lock" true 2>/dev/null &&
     [ -r "$AGH/run/watchdog.meta" ]; then
    watchdog_boot_id=$(cat "${ABP_BOOT_ID_FILE:-/proc/sys/kernel/random/boot_id}" 2>/dev/null | "$BB" tr -d '[:space:]')
    case "$watchdog_boot_id" in ''|*[!A-Za-z0-9-]*) watchdog_boot_id='' ;; esac
    if [ -n "$watchdog_boot_id" ] &&
       "$BB" grep -Fxq 'engine=abp-dns' "$AGH/run/watchdog.meta" 2>/dev/null; then
      meta_boot_id=$("$BB" awk -F= '$1 == "boot_id" { sub(/\r$/, "", $2); print $2; exit }' "$AGH/run/watchdog.meta" 2>/dev/null)
      [ "$meta_boot_id" = "$watchdog_boot_id" ] && watchdog_running=1
    fi
  fi
  printf 'watchdog_running=%s\n' "$watchdog_running"
  companion=unknown
  if command -v pm >/dev/null 2>&1; then
    if [ -n "$(pm path com.ccmra.adblockpro 2>/dev/null)" ]; then
      companion=yes
    elif pm list packages com.ccmra.adblockpro >/dev/null 2>&1; then
      companion=no
    fi
  fi
  companion_version=$(dumpsys package com.ccmra.adblockpro 2>/dev/null |
    "$BB" awk -F= '/versionName=/ { print $2; exit }')
  case "$companion_version" in ''|*[!A-Za-z0-9._-]*) companion_version=unknown ;; esac
  printf 'companion_app_installed=%s\ncompanion_app_version=%s\n' "$companion" "$companion_version"

  printf '\n### 进程与权限现场\n'
  printf 'agh_pid=%s\n' "${pid:-unknown}"
  expected=no
  if [ -n "$pid" ] && [ -r "$PROC_ROOT/$pid/cmdline" ]; then
    first_token=$("$BB" tr '\000' '\n' < "$PROC_ROOT/$pid/cmdline" 2>/dev/null | "$BB" head -n 1)
    pid_basename=${first_token##*/}
    case "$pid_basename" in *abp-dns*) expected=yes ;; esac
  else
    pid_basename='(not running)'
  fi
  printf 'agh_pid_basename=%s\nagh_pid_expected=%s\n' "$pid_basename" "$expected"
  found_core=0
  for cmdfile in "$PROC_ROOT"/[0-9]*/cmdline; do
    [ -r "$cmdfile" ] || continue
    first_token=$("$BB" tr '\000' '\n' < "$cmdfile" 2>/dev/null | "$BB" head -n 1)
    case "$first_token" in *abp-dns*|*AdGuardHome*) ;; *) continue ;; esac
    procpid=${cmdfile%/*}; procpid=${procpid##*/}
    proc_uid=unknown; proc_rss=unknown
    if [ -r "$PROC_ROOT/$procpid/status" ]; then
      proc_uid=$("$BB" awk '$1 == "Uid:" { print $2; exit }' "$PROC_ROOT/$procpid/status" 2>/dev/null)
      proc_rss=$("$BB" awk '$1 == "VmRSS:" { print $2; exit }' "$PROC_ROOT/$procpid/status" 2>/dev/null)
    fi
    case "$proc_uid" in ''|*[!0-9]*) proc_uid=unknown ;; esac
    case "$proc_rss" in ''|*[!0-9]*) proc_rss=unknown ;; esac
    printf 'core_process pid=%s uid=%s rss_kb=%s basename=%s\n' \
      "$procpid" "$proc_uid" "$proc_rss" "${first_token##*/}"
    found_core=1
  done
  [ "$found_core" = 1 ] || printf 'core_process=(none)\n'
  selinux_mode=$(getenforce 2>/dev/null)
  case "$selinux_mode" in Enforcing|Permissive|Disabled) ;; *) selinux_mode=unknown ;; esac
  printf 'selinux_mode=%s\n' "$selinux_mode"
  printf 'abp_dns_ls_lZ='
  if [ -r "$AGH/bin/abp-dns" ]; then
    "$BB" ls -lZ "$AGH/bin/abp-dns" 2>/dev/null ||
      "$BB" ls -l "$AGH/bin/abp-dns" 2>/dev/null || printf '(unavailable)\n'
  else
    printf '(binary missing)\n'
  fi
  if [ -w "$AGH" ]; then agh_writable=yes; else agh_writable=no; fi
  agh_space=$("$BB" df -k "$AGH" 2>/dev/null | "$BB" awk 'NR == 2 { print $4 }')
  case "$agh_space" in ''|*[!0-9]*) agh_space=unknown ;; esac
  printf 'agh_dir_writable=%s\nagh_dir_available_kb=%s\n' "$agh_writable" "$agh_space"

  printf '\n### 控制面与网络状态\n'
  if [ -S "$AGH/run/abp-dns.sock" ]; then uds=present; else uds=absent; fi
  printf 'uds_control_socket=%s\n' "$uds"
  # Local listener check only: never an external DNS probe or a network call.
  http_listener=no
  if [ -r "$PROC_ROOT/net/tcp" ]; then
    "$BB" awk '$4 == "0A" && $2 ~ /:0BB8$/ { found = 1 } END { exit !found }' "$PROC_ROOT/net/tcp" 2>/dev/null && http_listener=yes
  fi
  printf 'http_control_listener=%s\n' "$http_listener"
  private_dns=$("$BB" timeout 2 settings get global private_dns_mode 2>/dev/null)
  if [ "$private_dns" = null ]; then
    private_dns=$("$BB" timeout 2 settings get global private_dns_default_mode 2>/dev/null)
    [ "$private_dns" != null ] || private_dns=system_default
  fi
  case "$private_dns" in hostname) private_dns=custom_set ;; off|opportunistic|system_default) ;; *) private_dns=unknown ;; esac
  printf 'private_dns_mode=%s\n' "$private_dns"
  if command -v iptables >/dev/null 2>&1; then
    nat_rules=$(iptables -t nat -S 2>/dev/null | "$BB" grep -c 'ADGUARD_')
    mangle_rules=$(iptables -t mangle -S 2>/dev/null | "$BB" grep -c 'ADGUARD_')
  else
    nat_rules=$("$BB" iptables -t nat -S 2>/dev/null | "$BB" grep -c 'ADGUARD_')
    mangle_rules=$("$BB" iptables -t mangle -S 2>/dev/null | "$BB" grep -c 'ADGUARD_')
  fi
  case "$nat_rules" in ''|*[!0-9]*) nat_rules=0 ;; esac
  case "$mangle_rules" in ''|*[!0-9]*) mangle_rules=0 ;; esac
  printf 'module_nat_chain_rules=%s\nmodule_mangle_chain_rules=%s\n' "$nat_rules" "$mangle_rules"
  module_ip_rules=$("$BB" ip rule show 2>/dev/null | "$BB" awk '/lookup 236([ \t]|$)|fwmark 0x10000000([ \t\/]|$)/ { n++ } END { print n+0 }')
  module_ip6_rules=$("$BB" ip -6 rule show 2>/dev/null | "$BB" awk '/lookup 236([ \t]|$)|fwmark 0x10000000([ \t\/]|$)/ { n++ } END { print n+0 }')
  case "$module_ip_rules" in ''|*[!0-9]*) module_ip_rules=0 ;; esac
  case "$module_ip6_rules" in ''|*[!0-9]*) module_ip6_rules=0 ;; esac
  module_ip_rules=$((module_ip_rules + module_ip6_rules))
  printf 'module_ip_rules=%s\n' "$module_ip_rules"
  vpn_lines=$("$BB" ip -o link show 2>/dev/null | "$BB" awk '{ split($2, a, ":"); name = a[1]; if (name ~ /^(tun|ppp|wg|tap)/) printf "vpn_interface name=%s state=%s\n", name, ($0 ~ /state UP/ ? "UP" : "DOWN") }')
  printf 'vpn_interface_count=%s\n' "$(printf '%s\n' "$vpn_lines" | "$BB" awk 'NF { n++ } END { print n+0 }')"
  [ -z "$vpn_lines" ] || printf '%s\n' "$vpn_lines"
  # Any interface exposing tun_flags can trigger vpn-compat detection even when
  # its name is custom; list name and hex flags only (no addresses or secrets).
  if [ -d "$SYS_CLASS_NET" ]; then
    for tun_entry in "$SYS_CLASS_NET"/*; do
      [ -e "$tun_entry/tun_flags" ] || continue
      tun_name=${tun_entry##*/}
      tun_flags_raw=$(cat "$tun_entry/tun_flags" 2>/dev/null)
      tun_link_flags=$(cat "$tun_entry/flags" 2>/dev/null)
      printf 'tun_sysfs name=%s flags=%s tun_flags=%s\n' \
        "$tun_name" "$(hex_or_unknown "$tun_link_flags")" "$(hex_or_unknown "$tun_flags_raw")"
    done
  fi
  excluded=''
  if [ -r "$STATE/app-exclusions.txt" ]; then
    excluded=$("$BB" awk '!/^[[:space:]]*(#|$)/ { n++ } END { print n+0 }' "$STATE/app-exclusions.txt" 2>/dev/null)
  fi
  if [ -z "$excluded" ] || [ "$excluded" = 0 ]; then
    excluded=$("$BB" awk -F= '$1 == "per_app_exclude_uids" { value = $2; gsub(/["[:space:]]/, "", value); if (value != "") { n = split(value, a, ","); print n } }' "$SETTINGS" 2>/dev/null | "$BB" tail -n 1)
  fi
  case "$excluded" in ''|*[!0-9]*) excluded=0 ;; esac
  printf 'per_app_excluded_count=%s\n' "$excluded"
  vpn_compat_setting=unknown
  if [ -r "$STATE/vpn-compat" ]; then
    vpn_compat_raw=$(cat "$STATE/vpn-compat" 2>/dev/null | "$BB" tr -d '[:space:]')
    case "$vpn_compat_raw" in on|off) vpn_compat_setting=$vpn_compat_raw ;; esac
  fi
  vpn_compat_state=none
  if [ -r "$STATE/vpn-compat-state" ]; then
    vpn_state_raw=$(cat "$STATE/vpn-compat-state" 2>/dev/null | "$BB" tr -d '[:space:]')
    case "$vpn_state_raw" in none|vpn|netproxy_tun|netproxy_ebpf|resume_wait|unknown|error) vpn_compat_state=$vpn_state_raw ;; *) vpn_compat_state=unknown ;; esac
  fi
  wifi_pause_active=no
  [ ! -r "$AGH/run/wifi-pause" ] || wifi_pause_active=yes
  tproxy_table_236_route=unavailable
  tproxy_table_236_route6=unavailable
  if command -v ip >/dev/null 2>&1; then
    if route236=$("$BB" timeout 2 ip -4 route show table 236 2>/dev/null); then
      case "$route236" in
        *'local 0.0.0.0/0 '*|*'local default '*) tproxy_table_236_route=present ;;
        *) tproxy_table_236_route=absent ;;
      esac
    fi
    if route236_6=$("$BB" timeout 2 ip -6 route show table 236 2>/dev/null); then
      case "$route236_6" in
        *'local ::/0 '*|*'local default '*) tproxy_table_236_route6=present ;;
        *) tproxy_table_236_route6=absent ;;
      esac
    fi
  fi
  printf 'vpn_compat_setting=%s\nvpn_compat_state=%s\nwifi_pause_active=%s\ntproxy_table_236_route=%s\ntproxy_table_236_route6=%s\n' \
    "$vpn_compat_setting" "$vpn_compat_state" "$wifi_pause_active" "$tproxy_table_236_route" "$tproxy_table_236_route6"

  printf '\n### 时区、策略与统计\n'
  printf 'system_timezone=%s\n' "$(prop persist.sys.timezone)"
  stats_week=unknown; stats_queries=0; stats_blocked=0; stats_allowed=0
  if [ -r "$AGH/stats.json" ]; then
    stats_week=$("$BB" grep -o '"week"[[:space:]]*:[[:space:]]*"[^"]*"' "$AGH/stats.json" 2>/dev/null | "$BB" head -n 1 | "$BB" sed 's/.*"\([^"]*\)"$/\1/')
    # abp-dns persists total/blocked/allowed. num_dns_queries and
    # num_blocked_filtering only exist in a stats.json left by an older
    # release or written by the AdGuard Home API shape, so they are fallbacks.
    stats_queries=$(stats_field total)
    [ -n "$stats_queries" ] || stats_queries=$(stats_field num_dns_queries)
    stats_blocked=$(stats_field blocked)
    [ -n "$stats_blocked" ] || stats_blocked=$(stats_field num_blocked_filtering)
    stats_allowed=$(stats_field allowed)
  fi
  case "$stats_week" in ''|*[!A-Za-z0-9-]*) stats_week=unknown ;; esac
  case "$stats_queries" in ''|*[!0-9]*) stats_queries=0 ;; esac
  case "$stats_blocked" in ''|*[!0-9]*) stats_blocked=0 ;; esac
  case "$stats_allowed" in ''|*[!0-9]*) stats_allowed=0 ;; esac
  printf 'stats_week=%s\nstats_queries=%s\nstats_blocked=%s\nstats_allowed=%s\n' \
    "$stats_week" "$stats_queries" "$stats_blocked" "$stats_allowed"
  # Protocol type counts only; the config content (and any custom URL) is never emitted.
  up_doh=0; up_dot=0; up_quic=0
  if [ -r "$AGH/abp-dns.json" ]; then
    up_doh=$("$BB" grep -c 'https://' "$AGH/abp-dns.json" 2>/dev/null)
    up_dot=$("$BB" grep -c 'tls://' "$AGH/abp-dns.json" 2>/dev/null)
    up_quic=$("$BB" grep -c 'quic://' "$AGH/abp-dns.json" 2>/dev/null)
  fi
  case "$up_doh" in ''|*[!0-9]*) up_doh=0 ;; esac
  case "$up_dot" in ''|*[!0-9]*) up_dot=0 ;; esac
  case "$up_quic" in ''|*[!0-9]*) up_quic=0 ;; esac
  printf 'upstream_protocols doh=%s dot=%s quic=%s\n' "$up_doh" "$up_dot" "$up_quic"
  tproxy_mode=$("$BB" awk -F= '$1 == "per_app_dns_mode" { value = $2; gsub(/["[:space:]]/, "", value); print value }' "$SETTINGS" 2>/dev/null | "$BB" tail -n 1)
  case "$tproxy_mode" in redirect|tproxy) ;; '') tproxy_mode=default ;; *) tproxy_mode=unknown ;; esac
  dot_mode=$("$BB" awk -F= '$1 == "block_dot_853" { value = $2; gsub(/["[:space:]]/, "", value); print value }' "$SETTINGS" 2>/dev/null | "$BB" tail -n 1)
  case "$dot_mode" in '') dot_mode=off_default ;; *[!A-Za-z0-9_-]*) dot_mode=unknown ;; esac
  httpdns_mode=$("$BB" awk -F= '$1 == "block_httpdns" { value = $2; gsub(/["[:space:]]/, "", value); print value }' "$SETTINGS" 2>/dev/null | "$BB" tail -n 1)
  case "$httpdns_mode" in on|off) ;; '') httpdns_mode=off_default ;; *) httpdns_mode=unknown ;; esac
  doh_mode=$("$BB" awk -F= '$1 == "block_doh" { value = $2; gsub(/["[:space:]]/, "", value); print value }' "$SETTINGS" 2>/dev/null | "$BB" tail -n 1)
  case "$doh_mode" in on|off) ;; '') doh_mode=off_default ;; *) doh_mode=unknown ;; esac
  sni_block_mode=$("$BB" awk -F= '$1 == "sni_block" { value = $2; gsub(/["[:space:]]/, "", value); print value }' "$SETTINGS" 2>/dev/null | "$BB" tail -n 1)
  case "$sni_block_mode" in on|off) ;; '') sni_block_mode=off_default ;; *) sni_block_mode=unknown ;; esac
  doh_canary_mode=$("$BB" awk -F= '$1 == "block_doh_canary" { value = $2; gsub(/["[:space:]]/, "", value); print value }' "$SETTINGS" 2>/dev/null | "$BB" tail -n 1)
  case "$doh_canary_mode" in on|off|true|false) ;; '') doh_canary_mode=off_default ;; *) doh_canary_mode=unknown ;; esac
  ipv6_cfg_enable=$("$BB" awk -F= '$1 == "enable_ipv6_dns" { value = $2; gsub(/["[:space:]]/, "", value); print value }' "$SETTINGS" 2>/dev/null | "$BB" tail -n 1)
  ipv6_cfg_block=$("$BB" awk -F= '$1 == "block_ipv6_dns" { value = $2; gsub(/["[:space:]]/, "", value); print value }' "$SETTINGS" 2>/dev/null | "$BB" tail -n 1)
  if [ "$ipv6_cfg_enable" = true ] && [ "$ipv6_cfg_block" = true ]; then ipv6_mode=block
  elif [ "$ipv6_cfg_enable" = true ]; then ipv6_mode=redirect
  elif [ "$ipv6_cfg_enable" = false ] || [ "$ipv6_cfg_block" = false ]; then ipv6_mode=off
  else ipv6_mode=unknown
  fi
  subs_total=$(cat "$STATE/sources-v2.txt" "$STATE/rewrite-sources.txt" 2>/dev/null | "$BB" awk 'NF && !seen[$0]++ { n++ } END { print n+0 }')
  case "$subs_total" in ''|*[!0-9]*) subs_total=0 ;; esac
  subs_enabled=$("$BB" awk 'NF && !seen[$0]++ { n++ } END { print n+0 }' "$STATE/sources-applied.txt" 2>/dev/null)
  case "$subs_enabled" in ''|*[!0-9]*) subs_enabled=0 ;; esac
  if [ "$subs_enabled" -gt "$subs_total" ]; then subs_total=$subs_enabled; fi
  bl_count=$("$BB" awk 'NF { n++ } END { print n+0 }' "$STATE/blacklist.txt" 2>/dev/null)
  case "$bl_count" in ''|*[!0-9]*) bl_count=0 ;; esac
  wl_count=$("$BB" awk 'NF { n++ } END { print n+0 }' "$STATE/whitelist.txt" 2>/dev/null)
  case "$wl_count" in ''|*[!0-9]*) wl_count=0 ;; esac
  printf 'tproxy_mode=%s\ndns_policy_block_dot_853=%s\n' "$tproxy_mode" "$dot_mode"
  printf 'dns_policy_block_httpdns=%s\ndns_policy_block_doh=%s\ndns_policy_block_doh_canary=%s\ndns_policy_sni_block=%s\ndns_policy_ipv6_mode=%s\n' "$httpdns_mode" "$doh_mode" "$doh_canary_mode" "$sni_block_mode" "$ipv6_mode"
  printf 'subscriptions_enabled=%s\nsubscriptions_total=%s\n' "$subs_enabled" "$subs_total"
  printf 'blacklist_entries=%s\nwhitelist_entries=%s\n' "$bl_count" "$wl_count"
  # Aggregate category counts only from /control/stats over local UDS (never query logs or domains).
  sdk_counts=unavailable
  sdk_sock=${ABP_CONTROL_SOCK:-$AGH/run/abp-dns.sock}
  sdk_curl=${ABP_CURL:-${ABP_CURL_BIN:-}}
  if [ -n "$sdk_curl" ] && [ ! -x "$sdk_curl" ]; then sdk_curl=''; fi
  if [ -z "$sdk_curl" ] && [ -x "$AGH/bin/curl" ]; then sdk_curl=$AGH/bin/curl; fi
  if [ -z "$sdk_curl" ] && [ -x /system/bin/curl ]; then sdk_curl=/system/bin/curl; fi
  if [ -z "$sdk_curl" ] && command -v curl >/dev/null 2>&1; then sdk_curl=$(command -v curl); fi
  if [ -S "$sdk_sock" ] && [ -n "$sdk_curl" ]; then
    if sdk_raw=$("$BB" timeout 3 "$sdk_curl" --unix-socket "$sdk_sock" --noproxy '*' --silent --fail --connect-timeout 1 --max-time 2 http://localhost/control/stats 2>/dev/null) && [ -n "$sdk_raw" ]; then
      sdk_parsed=$(printf '%s' "$sdk_raw" | "$BB" awk '
        BEGIN { buf = "" }
        { buf = buf $0 }
        END {
          if (buf !~ /^[[:space:]]*\{.*\}[[:space:]]*$/) { print "unavailable"; exit }
          if (match(buf, /"unblocked_sdk_counts"[[:space:]]*:[[:space:]]*\{[^}]*\}/)) {
            seg = substr(buf, RSTART, RLENGTH)
            sub(/.*\{/, "", seg); sub(/}.*/, "", seg)
            out = ""; trunc = 0
            n = split(seg, items, ",")
            for (i = 1; i <= n; i++) {
              item = items[i]
              gsub(/[[:space:]"]/, "", item)
              if (item ~ /^[a-z0-9_]+:[0-9]+$/) {
                cand = (out == "" ? item : out "," item)
                # Keep full summary line safely under diag-log-redaction 240-char invariant.
                if (length(cand) <= 190) {
                  out = cand
                } else {
                  trunc = 1
                }
              }
            }
            if (out == "") print "none"
            else if (trunc) print out ",more"
            else print out
          } else {
            print "none"
          }
        }
      ' 2>/dev/null)
      [ -n "$sdk_parsed" ] && sdk_counts=$sdk_parsed
    fi
  fi
  printf 'unblocked_sdk_counts=%s\n' "$sdk_counts"
  # Privacy-safe integer counts only (never domains, UIDs, or package names).
  retry_storms_count=unavailable
  if [ -n "${sdk_raw:-}" ]; then
    rs_parsed=$(printf '%s' "$sdk_raw" | "$BB" awk '
      BEGIN { buf = "" }
      { buf = buf $0 }
      END {
        if (buf !~ /^[[:space:]]*\{.*\}[[:space:]]*$/) { print "unavailable"; exit }
        if (match(buf, /"retry_storms"[[:space:]]*:[[:space:]]*\[[^]]*\]/)) {
          arr = substr(buf, RSTART, RLENGTH)
          cnt = 0
          rest = arr
          while (match(rest, /\{[^}]*\}/)) {
            cnt++
            rest = substr(rest, RSTART + RLENGTH)
          }
          print cnt
        } else {
          print 0
        }
      }
    ' 2>/dev/null)
    case "$rs_parsed" in ''|*[!0-9]*) ;; *) retry_storms_count=$rs_parsed ;; esac
  fi
  printf 'retry_storms_count=%s\n' "$retry_storms_count"
  app_rules_uid_count=unavailable
  if [ -S "$sdk_sock" ] && [ -n "$sdk_curl" ]; then
    if ar_raw=$("$BB" timeout 3 "$sdk_curl" --unix-socket "$sdk_sock" --noproxy '*' --silent --fail --connect-timeout 1 --max-time 2 http://localhost/api/v1/filtering/app_rules 2>/dev/null) && [ -n "$ar_raw" ]; then
      ar_parsed=$(printf '%s' "$ar_raw" | "$BB" awk '
        BEGIN { buf = "" }
        { buf = buf $0 }
        END {
          if (buf !~ /^[[:space:]]*\{.*\}[[:space:]]*$/) { print "unavailable"; exit }
          if (match(buf, /"app_rules"[[:space:]]*:[[:space:]]*\{/)) {
            rest = substr(buf, RSTART + RLENGTH)
            # Extract balanced object body while respecting JSON strings so regex
            # rules containing "}" (e.g. /ad[0-9]{1,3}/) never truncate the count.
            body = ""; in_str = 0; esc = 0; depth = 1; n = length(rest)
            for (i = 1; i <= n; i++) {
              ch = substr(rest, i, 1)
              if (in_str) {
                if (esc) { esc = 0 }
                else if (ch == "\\") { esc = 1 }
                else if (ch == "\"") { in_str = 0; body = body ch }
                else if (depth == 1) { body = body ch }
                continue
              }
              if (ch == "\"") { in_str = 1; body = body ch; continue }
              if (ch == "{") { depth++; continue }
              if (ch == "}") { depth--; if (depth == 0) break; continue }
              if (ch == "[") { depth++; body = body ch; continue }
              if (ch == "]") { depth--; body = body ch; continue }
              if (depth == 1) body = body ch
            }
            cnt = 0
            while (match(body, /"[0-9]+"[[:space:]]*:[[:space:]]*\[/)) {
              cnt++
              body = substr(body, RSTART + RLENGTH)
            }
            print cnt
          } else {
            print 0
          }
        }
      ' 2>/dev/null)
      case "$ar_parsed" in ''|*[!0-9]*) ;; *) app_rules_uid_count=$ar_parsed ;; esac
    fi
  fi
  printf 'app_rules_uid_count=%s\n' "$app_rules_uid_count"
  # Privacy-safe aggregate upstream health & deduplicated rule counts from
  # /api/v1/status over local UDS (counts & ms only; never server URLs or IPs).
  upstream_health_summary=unavailable
  duplicate_rules_count=unavailable
  if [ -S "$sdk_sock" ] && [ -n "$sdk_curl" ]; then
    if st_raw=$("$BB" timeout 3 "$sdk_curl" --unix-socket "$sdk_sock" --noproxy '*' --silent --fail --connect-timeout 1 --max-time 2 http://localhost/api/v1/status 2>/dev/null) && [ -n "$st_raw" ]; then
      st_parsed=$(printf '%s' "$st_raw" | "$BB" awk '
        BEGIN { buf = "" }
        { buf = buf $0 }
        END {
          if (buf !~ /^[[:space:]]*\{.*\}[[:space:]]*$/) { print "unavailable unavailable"; exit }
          # Strip server string values first so IPv6 brackets (e.g. [2400::1])
          # or private DoH URLs can never break bracket matching or leak text.
          while (match(buf, /"server"[[:space:]]*:[[:space:]]*"/)) {
            pre = substr(buf, 1, RSTART - 1)
            j = RSTART + RLENGTH
            blen = length(buf)
            while (j <= blen) {
              ch = substr(buf, j, 1)
              if (ch == "\\") { j += 2; continue }
              if (ch == "\"") break
              j++
            }
            if (j > blen) { print "unavailable unavailable"; exit }
            buf = pre "\"s\":\"\"" substr(buf, j + 1)
          }
          dup = "unavailable"
          if (match(buf, /"duplicate_rules"[[:space:]]*:[[:space:]]*[0-9]+/)) {
            seg = substr(buf, RSTART, RLENGTH)
            sub(/^.*:[[:space:]]*/, "", seg)
            if (seg ~ /^[0-9]+$/) dup = seg
          }
          uh = "none"
          if (match(buf, /"upstream_health"[[:space:]]*:[[:space:]]*\[[^]]*\]/)) {
            arr = substr(buf, RSTART, RLENGTH)
            total = 0; pen = 0; min_ms = -1; max_ms = 0; fails = 0
            rest = arr
            while (match(rest, /\{[^}]*\}/)) {
              obj = substr(rest, RSTART, RLENGTH)
              rest = substr(rest, RSTART + RLENGTH)
              total++
              if (obj ~ /"penalized"[[:space:]]*:[[:space:]]*true/) pen++
              if (match(obj, /"avg_ms"[[:space:]]*:[[:space:]]*[0-9]+/)) {
                ms = substr(obj, RSTART, RLENGTH)
                sub(/^.*:[[:space:]]*/, "", ms)
                ms += 0
                if (ms > 0) {
                  if (min_ms < 0 || ms < min_ms) min_ms = ms
                  if (ms > max_ms) max_ms = ms
                }
              }
              if (match(obj, /"failures"[[:space:]]*:[[:space:]]*[0-9]+/)) {
                fc = substr(obj, RSTART, RLENGTH)
                sub(/^.*:[[:space:]]*/, "", fc)
                fails += (fc + 0)
              }
            }
            if (total > 0) {
              if (min_ms < 0) min_ms = 0
              uh = sprintf("total:%d,penalized:%d,min_ms:%d,max_ms:%d,failures:%d", total, pen, min_ms, max_ms, fails)
            }
          }
          printf "%s %s\n", dup, uh
        }
      ' 2>/dev/null)
      if [ -n "$st_parsed" ]; then
        duplicate_rules_count=${st_parsed%% *}
        upstream_health_summary=${st_parsed#* }
      fi
    fi
  fi
  printf 'duplicate_rules_count=%s\n' "$duplicate_rules_count"
  printf 'upstream_health_summary=%s\n' "$upstream_health_summary"
} > "$stage/summary-facts.txt" 2>/dev/null

# 6c. Redacted log tails, staged separately so the summary can shrink only
#     these lines when the 24 KB budget is tight. Every line is capped at 240
#     characters before redaction, and the whole file passes verify_stage().
{
  printf '## 日志尾部（脱敏，单行 ≤240 字符）\n'
  summary_log_tail service.log "$AGH/service.log" "$SUMMARY_SERVICE_LINES"
  summary_bin_log_tail "$AGH/bin.log" "$SUMMARY_BIN_LINES"
  [ ! -r "$AGH/bin.log.bak" ] || summary_bin_log_tail "$AGH/bin.log.bak" 15 bin.log.bak
  if [ -r "$AGH/history.log" ]; then
    hist_tail=$("$BB" grep -E '\[恢复\]|\[警告\]|接管|暂停|重启|熔断' "$AGH/history.log" 2>/dev/null |
      "$BB" grep -Ev 'https?://' | "$BB" tail -n 15 | "$BB" awk '{ print substr($0, 1, 240) }')
    if [ -n "$hist_tail" ]; then
      printf '\n===== history.log (transitions, last 15 lines) =====\n%s\n' "$hist_tail"
    fi
  fi
  summary_bin_blocked_top "$AGH/bin.log"
  [ ! -r "$AGH/debug.log" ] || summary_log_tail debug.log "$AGH/debug.log" "$SUMMARY_DEBUG_LINES"

  printf '\n## 最近一次 WebUI 任务（脱敏）\n'
  jobs_dir=$STATE/webui-jobs
  latest_job=$("$BB" ls -t "$jobs_dir"/*.log 2>/dev/null | "$BB" head -n 1)
  job_exit=unknown
  if [ -n "$latest_job" ] && [ -r "$latest_job" ]; then
    # webui-job.sh stores the exit code in <id>.done; if .done is missing,
    # empty, malformed (more than one line, internal whitespace, out of range)
    # or non-numeric, fall back to scanning inline JOB_DONE= in .log under the
    # same strict single-value validation.
    job_exit=''
    job_done="${latest_job%.log}.done"
    if [ -r "$job_done" ]; then
      job_exit=$("$BB" awk '
        { sub(/\r$/, "") }
        NR == 1 { first = $0; next }
        { more = 1 }
        END {
          if (more) exit
          sub(/^[ \t]+/, "", first)
          sub(/[ \t]+$/, "", first)
          if (first !~ /^[0-9][0-9]?[0-9]?$/) exit
          if ((first + 0) > 255) exit
          print first + 0
        }
      ' "$job_done" 2>/dev/null)
      case "$job_exit" in ''|*[!0-9]*) job_exit='' ;; esac
    fi
    if [ -z "$job_exit" ]; then
      job_exit=$("$BB" awk '
        { sub(/\r$/, "") }
        /^JOB_DONE=/ { last = substr($0, 10) }
        END {
          if (last == "") exit
          sub(/^[ \t]+/, "", last)
          sub(/[ \t]+$/, "", last)
          if (last !~ /^[0-9][0-9]?[0-9]?$/) exit
          if ((last + 0) > 255) exit
          print last + 0
        }
      ' "$latest_job" 2>/dev/null)
      case "$job_exit" in ''|*[!0-9]*) job_exit=unknown ;; esac
    fi
    printf 'job_exit_code=%s\n' "$job_exit"
    printf '===== %s (last %s lines) =====\n' "${latest_job##*/}" "$SUMMARY_JOB_LINES"
    "$BB" tail -n "$SUMMARY_JOB_LINES" "$latest_job" 2>/dev/null |
      "$BB" awk '{ print substr($0, 1, 240) }'
  else
    printf 'job_exit_code=unknown\n(no job log)\n'
  fi
} > "$stage/summary-logs.txt" 2>/dev/null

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
        padded = " " line
        for (i = 1; i <= nk; i++) {
          if (match(padded, "[^A-Za-z0-9]" ci(raw[i]) "[[:space:]]*[:=][[:space:]]*(\"[^\"]*\"|[^\"[:space:],;]+)")) {
            token = substr(padded, RSTART, RLENGTH)
            if (token !~ /\[redacted\]"?$/) { print "secret-value"; exit }
          }
        }
        if (match(padded, /[^A-Za-z0-9][Ss][Ss][Ii][Dd][[:space:]]*[:=][[:space:]]*("[^"]*"|[^"[:space:],;]+)/)) {
          token = substr(padded, RSTART, RLENGTH)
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

# 7c. Compact v2 plain-text summary for the in-app feedback form. The five
#     fact sections and the structured v2 block are never truncated; when the
#     24 KB budget is tight only whole lines of the redacted log tails are
#     dropped (newest lines kept). Header/meta fields describe the final size.
if [ "$SUMMARY" = 1 ]; then
  head_file=$stage/summary-head.txt
  logs_out=$stage/summary-logs-out.txt
  trunc_flag=$stage/summary-truncated
  final_file=$stage/summary-final.txt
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
    printf '\n'
    cat "$stage/summary-facts.txt" 2>/dev/null
  } | "$BB" awk '!/^diag_(ipv4|ipv6)_/ || !seen[$0]++' > "$head_file" 2>/dev/null
  used=$("$BB" wc -c < "$head_file" 2>/dev/null | "$BB" tr -d '[:space:]') || used=0
  case "$used" in ''|*[!0-9]*) used=$SUMMARY_MAX ;; esac
  # Reserve room for the meta header; only log lines are ever shrunk.
  budget=$((SUMMARY_MAX - used - 300))
  [ "$budget" -gt 0 ] || budget=0
  "$BB" awk -v budget="$budget" -v flag="$trunc_flag" '
    { lines[NR] = $0; len[NR] = length($0) + 1 }
    END {
      used = 0; start = NR + 1
      for (i = NR; i >= 1; i--) {
        if (used + len[i] > budget) break
        used += len[i]; start = i
      }
      printf "%s", (start > 1 ? "yes" : "no") > flag
      for (i = start; i <= NR; i++) print lines[i]
    }
  ' "$stage/summary-logs.txt" > "$logs_out" 2>/dev/null
  truncated=$(cat "$trunc_flag" 2>/dev/null)
  case "$truncated" in yes|no) ;; *) truncated=no ;; esac

  {
    printf '# AdBlock Pro 脱敏诊断摘要 v2\n'
    printf 'diagnostic_version=2\n'
    printf 'generated_at_utc=%s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
    printf 'generated_at_local=%s\n' "$(date '+%Y-%m-%d %H:%M:%S %z')"
    printf 'redaction_status=pass\n'
    printf 'truncated=%s\n' "$truncated"
    # Fixed-width placeholder keeps total_size_bytes exact after substitution.
    printf 'total_size_bytes=0000000000\n\n'
    cat "$head_file" 2>/dev/null
    cat "$logs_out" 2>/dev/null
  } > "$final_file" 2>/dev/null
  total=$("$BB" wc -c < "$final_file" 2>/dev/null | "$BB" tr -d '[:space:]') || total=0
  case "$total" in ''|*[!0-9]*) total=0 ;; esac
  "$BB" sed "s/total_size_bytes=0000000000/total_size_bytes=$(printf '%010d' "$total")/" \
    "$final_file" > "$final_file.tmp" 2>/dev/null && mv -f "$final_file.tmp" "$final_file"
  cat "$final_file" 2>/dev/null | "$BB" head -c "$SUMMARY_MAX" 2>/dev/null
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
