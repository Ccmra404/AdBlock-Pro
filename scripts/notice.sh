#!/system/bin/sh
# Static notice and poll channel.
#
# The channel is an ordinary JSON document published in the repository
# (docs/notice.json) and cached locally. The request carries no device
# identifiers, no telemetry headers and no credentials; only a constant
# User-Agent names the module.
#
# Schema (schema_version 1):
#   { "schema_version": 1,
#     "notices": [
#       { "id":            "2026-12-dns-maintenance",
#         "type":          "maintenance" | "poll",
#         "title":         "short headline (<= 120 chars)",
#         "body":          "optional detail (<= 1000 chars)",
#         "url":           "optional https:// link",
#         "priority":      "high" | "normal",   # optional, default "normal"
#         "min_version_code": 65,   # optional inclusive lower bound
#         "max_version_code": 99,   # optional inclusive upper bound
#         "expires_at":    "2027-01-31T00:00:00Z" } ] }   # optional, UTC only
#
# Commands:
#   notice.sh [list]        cached notices, refreshed when the TTL expired
#   notice.sh refresh       force one network refresh, then list
#   notice.sh dismiss <id>  hide one notice id locally, then list
#
# Usage notes:
#   - notice_enabled=off in settings.conf disables the channel entirely
#     (no network, empty result). An absent key keeps it enabled.
#   - Network failures never raise an error: the last good cache is used and
#     an empty result is printed when no cache exists.
#   - Only schema_version 1 documents are accepted; a corrupt download is
#     discarded and never replaces the cache.
#   - At most three unread notices are queued for the UI. "high" priority is
#     optional metadata; unknown values fall back to "normal".
umask 077
. "${0%/*}/compat.sh" || exit 1

AGH=${ABP_AGH_DIR:-/data/adb/adblockpro}
CACHE_DIR=${ABP_NOTICE_CACHE_DIR:-$AGH/notice}
SETTINGS=${ABP_SETTINGS_FILE:-$AGH/settings.conf}
if [ -n "${ABP_MODULE_PROP:-}" ]; then
  MODULE_PROP=$ABP_MODULE_PROP
elif [ -r /data/adb/modules_update/bindhosts_personal/module.prop ]; then
  MODULE_PROP=/data/adb/modules_update/bindhosts_personal/module.prop
else
  MODULE_PROP=/data/adb/modules/bindhosts_personal/module.prop
fi
NOTICE_URL_EXPLICIT=${ABP_NOTICE_URL:-}
NOTICE_URL=${ABP_NOTICE_URL:-https://raw.githubusercontent.com/Ccmra404/AdBlock-Pro/main/docs/notice.json}
NOTICE_FALLBACK_URLS='https://cdn.jsdelivr.net/gh/Ccmra404/AdBlock-Pro@main/docs/notice.json https://gcore.jsdelivr.net/gh/Ccmra404/AdBlock-Pro@main/docs/notice.json'
TTL=${ABP_NOTICE_TTL:-21600}
MAX_BYTES=${ABP_NOTICE_MAX_BYTES:-65536}
CACHE_JSON=$CACHE_DIR/notices.json
CACHE_STAMP=$CACHE_DIR/fetched-at
DISMISSED=$CACHE_DIR/dismissed
EMPTY='{"schema_version":1,"notices":[]}'

usage() {
  printf 'usage: %s [list|refresh|history|history-refresh|dismiss <id>]\n' "${0##*/}"
}

# Read one scalar key from settings.conf without executing the file.
read_setting() {
  [ -r "$SETTINGS" ] || return 1
  "$BB" awk -v key="$1" '
    { sub(/\r$/, "") }
    $0 ~ "^[[:blank:]]*" key "=" {
      value = $0
      sub(/^[^=]*=/, "", value)
      sub(/[[:blank:]]+#.*$/, "", value)
      sub(/^[[:blank:]]+/, "", value)
      sub(/[[:blank:]]+$/, "", value)
      sub(/^"|"$/, "", value)
      print value
      found = 1
      exit
    }
    END { exit !found }
  ' "$SETTINGS" 2>/dev/null
}

notice_disabled() {
  value=$(read_setting notice_enabled) || value=on
  value=$(printf '%s' "$value" | "$BB" tr 'A-Z' 'a-z')
  case "$value" in
    off|no|false|0|disabled) return 0 ;;
    *) return 1 ;;
  esac
}

now_epoch() {
  case "${ABP_NOTICE_NOW:-}" in
    ''|*[!0-9]*) date -u +%s ;;
    *) printf '%s\n' "${ABP_NOTICE_NOW}" ;;
  esac
}

read_version_code() {
  [ -r "$MODULE_PROP" ] || return 1
  "$BB" awk -F= '
    { sub(/\r$/, "") }
    /^versionCode=/ { value = $2; sub(/[[:blank:]]+$/, "", value); print value; found = 1; exit }
    END { exit !found }
  ' "$MODULE_PROP" 2>/dev/null
}

case "${TTL:-}" in ''|*[!0-9]*) TTL=21600 ;; esac
case "${MAX_BYTES:-}" in ''|*[!0-9]*) MAX_BYTES=65536 ;; esac

cache_fresh() {
  [ -s "$CACHE_JSON" ] || return 1
  [ -r "$CACHE_STAMP" ] || return 1
  stamp=$(cat "$CACHE_STAMP" 2>/dev/null) || return 1
  case "$stamp" in ''|*[!0-9]*) return 1 ;; esac
  now=$(now_epoch) || return 1
  # 32-bit shell arithmetic overflows in 2038; compare through the shared
  # awk helper. A stamp in the future means the clock moved backwards and is
  # treated as stale.
  if abp_timestamp_window_elapsed "$now" "$stamp" "$TTL" ge; then return 1; fi
}

cache_usable() {
  [ -s "$CACHE_JSON" ] || return 1
  cache_usable_file "$CACHE_JSON"
}

fetch_notices() {
  curl=$(abp_find_curl 2>/dev/null) || return 1
  mkdir -p "$CACHE_DIR" 2>/dev/null || return 1
  tmp=$CACHE_DIR/.notices.$$.tmp
  if [ -n "$NOTICE_URL_EXPLICIT" ]; then
    urls=$NOTICE_URL_EXPLICIT
  else
    urls="$NOTICE_URL $NOTICE_FALLBACK_URLS"
  fi
  for url in $urls; do
    rm -f "$tmp"
    "$curl" --silent --show-error --fail --location \
      --connect-timeout 4 --max-time 6 -A 'AdBlock-Pro-notice/1' \
      --output "$tmp" -- "$url" >/dev/null 2>&1 || { rm -f "$tmp"; continue; }
    size=$("$BB" wc -c < "$tmp" 2>/dev/null | "$BB" tr -d '[:space:]') || size=''
    case "$size" in ''|*[!0-9]*) rm -f "$tmp"; continue ;; esac
    [ "$size" -gt 0 ] && [ "$size" -le "$MAX_BYTES" ] || { rm -f "$tmp"; continue; }
    cache_usable_file "$tmp" || { rm -f "$tmp"; continue; }
    mv -f "$tmp" "$CACHE_JSON" || { rm -f "$tmp"; return 1; }
    now_epoch > "$CACHE_STAMP" 2>/dev/null || return 0
    return 0
  done
  rm -f "$tmp"
  return 1
}

cache_usable_file() {
  "$BB" awk '
    { if (first == "") { line = $0; sub(/^[[:blank:]]+/, "", line); first = substr(line, 1, 1) } body = body $0 "\n" }
    END { exit !(first == "{" && body ~ /"notices"[[:blank:]]*:/) }
  ' "$1" >/dev/null 2>&1
}

# Parse docs/notice.json with a small strict JSON reader, then filter by
# module version, expiry, dismissed ids and schema rules. Anything malformed
# is dropped instead of being forwarded to the UI.
filter_notices() {
  local file=$1 version_code=$2 now=$3 include_dismissed=${4:-0}
  "$BB" awk -v ver="$version_code" -v now="$now" -v dismissed_file="$DISMISSED" -v include_dismissed="$include_dismissed" '
    function fail() { bad = 1 }
    function skipws(   c) {
      while (pos <= len) {
        c = substr(src, pos, 1)
        if (c == " " || c == "\t" || c == "\n" || c == "\r") pos++
        else return
      }
    }
    function literal(word) {
      if (substr(src, pos, length(word)) != word) return 0
      pos += length(word)
      return 1
    }
    function hexval(h,   i, c, v, acc) {
      acc = 0
      for (i = 1; i <= 4; i++) {
        c = tolower(substr(h, i, 1))
        v = index("0123456789abcdef", c) - 1
        if (v < 0) return -1
        acc = acc * 16 + v
      }
      return acc
    }
    # \u escapes are limited to ASCII; publish UTF-8 text directly instead.
    function pstring(   out, c, e, hex, code) {
      if (substr(src, pos, 1) != "\"") { fail(); return "" }
      pos++
      out = ""
      while (pos <= len) {
        c = substr(src, pos, 1)
        if (c == "\"") { pos++; return out }
        if (c != "\\") { out = out c; pos++; continue }
        pos++
        if (pos > len) { fail(); return "" }
        e = substr(src, pos, 1)
        if (e == "n") out = out "\n"
        else if (e == "t") out = out "\t"
        else if (e == "r") out = out "\r"
        else if (e == "b") out = out "\b"
        else if (e == "f") out = out "\f"
        else if (e == "/" || e == "\\" || e == "\"") out = out e
        else if (e == "u") {
          hex = substr(src, pos + 1, 4)
          if (hex !~ /^[0-9A-Fa-f][0-9A-Fa-f][0-9A-Fa-f][0-9A-Fa-f]$/) { fail(); return "" }
          code = hexval(hex)
          pos += 4
          if (code >= 32 && code < 127) out = out sprintf("%c", code)
          else if (code == 10) out = out "\n"
          else if (code == 13) out = out "\r"
          else if (code == 9) out = out "\t"
          else { fail(); return "" }
        } else { fail(); return "" }
        pos++
      }
      fail()
      return ""
    }
    function pnumber(   rest, token) {
      rest = substr(src, pos)
      if (rest !~ /^-?[0-9]/) { fail(); return "" }
      match(rest, /^-?[0-9]+(\.[0-9]+)?([eE][-+]?[0-9]+)?/)
      token = substr(rest, 1, RLENGTH)
      pos += RLENGTH
      return token
    }
    function psink(   c) {
      skipws()
      c = substr(src, pos, 1)
      if (c == "\"") { pstring(); return }
      if (c == "{") {
        pos++
        while (!bad) {
          skipws()
          c = substr(src, pos, 1)
          if (c == "}") { pos++; return }
          if (c == ",") { pos++; continue }
          if (c != "\"") { fail(); return }
          pstring()
          if (bad) return
          skipws()
          if (substr(src, pos, 1) != ":") { fail(); return }
          pos++
          psink()
        }
        return
      }
      if (c == "[") {
        pos++
        while (!bad) {
          skipws()
          c = substr(src, pos, 1)
          if (c == "]") { pos++; return }
          if (c == ",") { pos++; continue }
          psink()
        }
        return
      }
      if (literal("true") || literal("false") || literal("null")) return
      pnumber()
    }
    function iso_epoch(s,   y, m, d, hh, mi, ss, y2, era, yoe, doy, doe) {
      if (s !~ /^[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]T[0-9][0-9]:[0-9][0-9]:[0-9][0-9]Z$/) return -1
      y = substr(s, 1, 4) + 0; m = substr(s, 6, 2) + 0; d = substr(s, 9, 2) + 0
      hh = substr(s, 12, 2) + 0; mi = substr(s, 15, 2) + 0; ss = substr(s, 18, 2) + 0
      if (m < 1 || m > 12 || d < 1 || d > 31 || hh > 23 || mi > 59 || ss > 59) return -1
      y2 = (m <= 2) ? y - 1 : y
      era = int(y2 / 400)
      yoe = y2 - era * 400
      doy = int((153 * (m + (m > 2 ? -3 : 9)) + 2) / 5) + d - 1
      doe = yoe * 365 + int(yoe / 4) - int(yoe / 100) + doy
      return (era * 146097 + doe - 719468) * 86400 + hh * 3600 + mi * 60 + ss
    }
    function json_escape(s,   i, c, out) {
      out = ""
      for (i = 1; i <= length(s); i++) {
        c = substr(s, i, 1)
        if (c == "\\") out = out "\\\\"
        else if (c == "\"") out = out "\\\""
        else if (c == "\n") out = out "\\n"
        else if (c ~ /[[:cntrl:]]/) out = out " "
        else out = out c
      }
      return out
    }
    function valid_notice(   epoch) {
      if (n_id !~ /^[A-Za-z0-9][A-Za-z0-9._-]*$/ || length(n_id) > 64) return 0
      if (n_type != "maintenance" && n_type != "poll") return 0
      if (n_title == "" || length(n_title) > 120) return 0
      if (length(n_body) > 1000) return 0
      if (has_url) {
        if (length(n_url) > 300) return 0
        if (n_url !~ /^https?:\/\/[^[:space:]]+$/) return 0
      }
      if (has_min) { if (n_min !~ /^[0-9]+$/ || length(n_min) > 10) return 0 }
      if (has_max) { if (n_max !~ /^[0-9]+$/ || length(n_max) > 10) return 0 }
      if (has_exp) {
        epoch = iso_epoch(n_exp)
        if (epoch < 0) return 0
        if (epoch <= now) return 0
      }
      return 1
    }
    function render(is_read,   out) {
      out = "{\"id\":\"" json_escape(n_id) "\",\"type\":\"" n_type "\",\"title\":\"" json_escape(n_title) "\""
      if (has_body) out = out ",\"body\":\"" json_escape(n_body) "\""
      if (has_url) out = out ",\"url\":\"" json_escape(n_url) "\""
      out = out ",\"priority\":\"" (n_priority == "high" ? "high" : "normal") "\""
      if (include_dismissed == 1) out = out ",\"read\":" (is_read ? "true" : "false")
      if (has_min) out = out ",\"min_version_code\":" (n_min + 0)
      if (has_max) out = out ",\"max_version_code\":" (n_max + 0)
      if (has_exp) out = out ",\"expires_at\":\"" n_exp "\""
      return out "}"
    }
    function pnotice(   key, c, v) {
      n_id = ""; n_type = ""; n_title = ""; n_body = ""; n_url = ""
      n_priority = "normal"; n_min = ""; n_max = ""; n_exp = ""
      has_body = 0; has_url = 0; has_min = 0; has_max = 0; has_exp = 0
      skipws()
      if (substr(src, pos, 1) != "{") { fail(); return }
      pos++
      while (!bad) {
        skipws()
        c = substr(src, pos, 1)
        if (c == "}") { pos++; break }
        if (c == ",") { pos++; continue }
        if (c != "\"") { fail(); return }
        key = pstring()
        if (bad) return
        skipws()
        if (substr(src, pos, 1) != ":") { fail(); return }
        pos++
        skipws()
        c = substr(src, pos, 1)
        if (key == "min_version_code" || key == "max_version_code") {
          if (c == "n") {
            if (!literal("null")) { fail(); return }
            v = ""
          } else {
            v = pnumber()
            if (bad) return
          }
          if (key == "min_version_code") { has_min = 1; n_min = v }
          else { has_max = 1; n_max = v }
        } else if (c == "\"") {
          v = pstring()
          if (bad) return
          if (key == "id") n_id = v
          else if (key == "type") n_type = v
          else if (key == "title") n_title = v
          else if (key == "body") { n_body = v; has_body = 1 }
          else if (key == "url") { n_url = v; has_url = 1 }
          else if (key == "priority") { n_priority = v }
          else if (key == "expires_at") { n_exp = v; has_exp = 1 }
          else if (key == "min_version_code" || key == "max_version_code") { fail(); return }
        } else {
          if (key == "id" || key == "type" || key == "title" || key == "body" || key == "url" || key == "priority" || key == "expires_at") { fail(); return }
          psink()
        }
      }
      if (bad) return
      if (!valid_notice()) return
      is_read = (n_id in dismissed) ? 1 : 0
      if (is_read && include_dismissed != 1) return
      if (n_id in seen) return
      if (ver >= 0) {
        if (has_min && (n_min + 0) > ver) return
        if (has_max && (n_max + 0) < ver) return
      }
      seen[n_id] = 1
      limit = (include_dismissed == 1) ? 10 : 3
      if (count >= limit) return
      count++
      rendered[count] = render(is_read)
    }
    function pnotices(   c) {
      skipws()
      if (substr(src, pos, 1) != "[") { fail(); return }
      pos++
      while (!bad) {
        skipws()
        c = substr(src, pos, 1)
        if (c == "]") { pos++; return }
        if (c == ",") { pos++; continue }
        if (c != "{") { fail(); return }
        pnotice()
      }
    }
    function parse(   c, key, v, schema) {
      skipws()
      if (substr(src, pos, 1) != "{") return 0
      pos++
      while (!bad) {
        skipws()
        c = substr(src, pos, 1)
        if (c == "}") { pos++; break }
        if (c == ",") { pos++; continue }
        if (c != "\"") { fail(); return 0 }
        key = pstring()
        if (bad) return 0
        skipws()
        if (substr(src, pos, 1) != ":") return 0
        pos++
        if (key == "schema_version") {
          skipws()
          v = pnumber()
          if (bad) return 0
          schema = v + 0
        } else if (key == "notices") {
          pnotices()
          if (bad) return 0
        } else {
          psink()
          if (bad) return 0
        }
      }
      if (bad) return 0
      skipws()
      if (pos <= len) return 0
      return schema == 1
    }
    { src = src $0 "\n" }
    END {
      len = length(src)
      pos = 1
      bad = 0
      count = 0
      if (dismissed_file != "") {
        while ((getline line < dismissed_file) > 0) {
          sub(/\r$/, "", line)
          if (line != "") dismissed[line] = 1
        }
        close(dismissed_file)
      }
      if (!parse()) { print "{\"schema_version\":1,\"notices\":[]}"; exit 0 }
      out = "{\"schema_version\":1,\"notices\":["
      for (i = 1; i <= count; i++) out = out (i > 1 ? "," : "") rendered[i]
      print out "]}"
    }
  ' "$file" 2>/dev/null || printf '%s\n' "$EMPTY"
}

list_notices() {
  force=${1:-0}
  include_dismissed=${2:-0}
  if notice_disabled; then
    printf '%s\n' "$EMPTY"
    return 0
  fi
  if [ "$force" = 1 ] || ! cache_fresh; then
    fetch_notices >/dev/null 2>&1 || true
  fi
  cache_usable || { printf '%s\n' "$EMPTY"; return 0; }
  version_code=$(read_version_code 2>/dev/null) || version_code=-1
  case "$version_code" in ''|*[!0-9]*) version_code=-1 ;; esac
  filter_notices "$CACHE_JSON" "$version_code" "$(now_epoch)" "$include_dismissed"
}

dismiss_notice() {
  id=$1
  case "$id" in ''|*[!A-Za-z0-9._-]*) return 2 ;; esac
  [ ${#id} -le 64 ] || return 2
  mkdir -p "$CACHE_DIR" 2>/dev/null || return 1
  tmp=$CACHE_DIR/.dismissed.$$.tmp
  { cat "$DISMISSED" 2>/dev/null; printf '\n'; printf '%s\n' "$id"; } |
    "$BB" awk 'NF && !seen[$0]++' | "$BB" tail -n 32 > "$tmp" || { rm -f "$tmp"; return 1; }
  mv -f "$tmp" "$DISMISSED"
}

case "${1:-list}" in
  list) list_notices 0 0 ;;
  refresh) list_notices 1 0 ;;
  history) list_notices 0 1 ;;
  history-refresh) list_notices 1 1 ;;
  dismiss)
    shift
    [ $# -ge 1 ] || { usage >&2; exit 2; }
    dismiss_notice "$1" || { printf '[AdBlock Pro] invalid notice id.\n' >&2; exit 2; }
    list_notices 0 0
    ;;
  -h|--help|help) usage ;;
  *) usage >&2; exit 2 ;;
esac
