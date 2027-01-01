#!/system/bin/sh
# In-app feedback submission.
#
# The WebUI only collects four fields; this root helper builds the request,
# attaches a sanitized diagnostic summary on request and posts it through
# bin/curl. The companion App has no INTERNET permission, so the WebUI never
# performs network requests itself.
#
# Usage:
#   feedback-submit.sh submit  --kind KIND --description B64|- [--contact B64] [--diag 0|1]
#   feedback-submit.sh preview --kind KIND --description B64|- [--contact B64] [--diag 0|1]
#   feedback-submit.sh export  --kind KIND --description B64|- [--contact B64]
#
# --description and --contact are base64-encoded UTF-8 so quotes, newlines and
# shell metacharacters never reach the shell parser. `--description -` reads the
# base64 body from stdin, which keeps very long reports off the argv limit
# (Windows caps a command line at 32 KB; long feedback can exceed it).
#
# Output: one JSON line on stdout.
#   submit  -> {"ok":true,"id":"FB-..."} or {"ok":false,"error":"...","message":"..."}
#   preview -> plain-text preview of the exact payload fields (summary attached)
#   export  -> {"ok":true,"path":"/sdcard/Download/AdBlock Pro/..."}
#
# Security invariant: the diagnostic summary is produced by
# scripts/diag-export.sh --summary, which never opens admin.auth, AI API keys,
# query logs, personal allow/block lists or Wi-Fi SSIDs. If the summary cannot
# be generated the request is refused instead of sending unsanitized data.
umask 077
. "${0%/*}/compat.sh" || exit 1

AGH=${ABP_AGH_DIR:-/data/adb/adblockpro}
URL=${ABP_FEEDBACK_URL:-https://feedback.adblockpro.ccmra.top/submit}
BASE_URL=${ABP_FEEDBACK_BASE_URL:-${URL%/submit}}
MAX_BYTES=${ABP_FEEDBACK_MAX_BYTES:-65536}
case "$MAX_BYTES" in ''|*[!0-9]*) MAX_BYTES=65536 ;; esac
SUMMARY_MAX=${ABP_FEEDBACK_SUMMARY_MAX:-24576}
case "$SUMMARY_MAX" in ''|*[!0-9]*) SUMMARY_MAX=24576 ;; esac
TMP_BASE=${ABP_FEEDBACK_TMP_DIR:-${TMPDIR:-/data/local/tmp}}
DIAG_SCRIPT=$AGH/scripts/diag-export.sh
MODE=submit
KIND=''
DESC_B64=''
CONTACT_B64=''
FEEDBACK_ID=''
FEEDBACK_TOKEN=''
DIAG=1
TMP=''

usage() {
  printf 'usage: %s [submit|preview|export|status|reply] ...\n' "${0##*/}"
}

cleanup() {
  [ -z "$TMP" ] || rm -rf "$TMP"
}
trap 'cleanup' EXIT
trap 'cleanup; exit 130' INT TERM HUP

error_json() {
  printf '{"ok":false,"error":"%s","message":"%s"}\n' "$1" "$2"
}

while [ $# -gt 0 ]; do
  case "$1" in
    submit|preview|export|status|reply) MODE=$1 ;;
    --preview) MODE=preview ;;
    --kind) shift; KIND=${1:-} ;;
    --kind=*) KIND=${1#--kind=} ;;
    --description) shift; DESC_B64=${1:-} ;;
    --description=*) DESC_B64=${1#--description=} ;;
    --contact) shift; CONTACT_B64=${1:-} ;;
    --contact=*) CONTACT_B64=${1#--contact=} ;;
    --id) shift; FEEDBACK_ID=${1:-} ;;
    --id=*) FEEDBACK_ID=${1#--id=} ;;
    --token) shift; FEEDBACK_TOKEN=${1:-} ;;
    --token=*) FEEDBACK_TOKEN=${1#--token=} ;;
    --diag) shift; DIAG=${1:-1} ;;
    --diag=*) DIAG=${1#--diag=} ;;
    -h|--help) usage; exit 0 ;;
    *) usage >&2; exit 2 ;;
  esac
  shift
done

case "$DIAG" in 0|false|no|off) DIAG=0 ;; *) DIAG=1 ;; esac
case "$DIAG" in 1) DIAG_JSON=true ;; *) DIAG_JSON=false ;; esac
case "$MODE" in
  status|reply) ;;
  *)
    case "$KIND" in
      ad_leak) KIND_LABEL='广告漏拦' ;;
      false_positive) KIND_LABEL='页面误杀' ;;
      network_conflict) KIND_LABEL='断网或代理冲突' ;;
      other) KIND_LABEL='其他建议' ;;
      *) usage >&2; exit 2 ;;
    esac
    ;;
esac

mkdir -p "$TMP_BASE" 2>/dev/null
TMP=$("$BB" mktemp -d "$TMP_BASE/abp-feedback.XXXXXX" 2>/dev/null) || {
  error_json temp_failed '无法创建临时目录'
  exit 1
}

# Decode one base64 field into a file. Empty input produces an empty file; a
# lone "-" reads the base64 body from stdin instead of argv.
decode_field() {
  local value=$1 target=$2
  : > "$target" || return 1
  if [ "$value" = '-' ]; then
    "$BB" base64 -d > "$target" 2>/dev/null || return 1
    return 0
  fi
  [ -z "$value" ] || printf '%s' "$value" | "$BB" base64 -d > "$target" 2>/dev/null || return 1
  return 0
}

# Print one file as a JSON string body: backslashes, quotes, tabs and control
# characters are escaped; records are joined with a literal \n. No trailing
# newline escape is emitted.
json_escape_file() {
  "$BB" awk '
    BEGIN { ORS = ""; first = 1 }
    {
      if (!first) print "\\n"
      first = 0
      line = $0
      sub(/\r$/, "", line)
      out = ""
      for (i = 1; i <= length(line); i++) {
        c = substr(line, i, 1)
        if (c == "\\") out = out "\\\\"
        else if (c == "\"") out = out "\\\""
        else if (c == "\t") out = out "\\t"
        # A lone CR inside a line would make the JSON invalid (RFC 8259).
        else if (c == "\r") out = out "\\r"
        else if (c ~ /[\001-\010\013\014\016-\037\177]/) out = out ""
        else out = out c
      }
      print out
    }
  ' "$1"
}

validate_ticket_args() {
  case "$FEEDBACK_ID" in
    FB-[0-9]*-[A-Za-z0-9]*) ;;
    *) error_json invalid_receipt '反馈编号格式无效'; return 1 ;;
  esac
  [ "${#FEEDBACK_ID}" -le 43 ] || { error_json invalid_receipt '反馈编号格式无效'; return 1; }
  case "$FEEDBACK_TOKEN" in
    v1.[0-9]*.[0-9a-f]*)
      case "$FEEDBACK_TOKEN" in
        *[!A-Za-z0-9._-]*) error_json invalid_token '查询凭证格式无效'; return 1 ;;
      esac
      [ "${#FEEDBACK_TOKEN}" -le 80 ] || { error_json invalid_token '查询凭证格式无效'; return 1; }
      ;;
    *) error_json invalid_token '查询凭证格式无效'; return 1 ;;
  esac
  return 0
}

handle_ticket_http_status() {
  local rc=$1 status=$2 resp=$3
  if [ "$rc" -ne 0 ]; then
    error_json offline '网络不可用或超时，请稍后再试'
    return 1
  fi
  case "$status" in
    200)
      if "$BB" grep -Eq '"ok"[[:space:]]*:[[:space:]]*true' "$resp" 2>/dev/null; then
        "$BB" tr -d '\r\n' < "$resp"
        printf '\n'
        return 0
      fi
      error_json bad_response '服务返回格式无效'
      return 1
      ;;
    403) error_json invalid_reply_token '查询凭证无效或已失效'; return 1 ;;
    409) error_json issue_closed '该反馈已关闭，如需继续请新建反馈'; return 1 ;;
    429) error_json rate_limited '操作过于频繁或补充回复次数已达上限'; return 1 ;;
    ''|*[!0-9]*) error_json bad_response '服务返回格式无效'; return 1 ;;
    *) error_json "http_$status" "服务返回 HTTP $status"; return 1 ;;
  esac
}

# scripts/diag-export.sh --summary is the only producer of diagnostic content.
make_summary() {
  [ -r "$DIAG_SCRIPT" ] || return 1
  "$BB" sh "$DIAG_SCRIPT" --summary > "$TMP/summary.raw" 2>"$TMP/summary.err" || return 1
  size=$("$BB" wc -c < "$TMP/summary.raw" 2>/dev/null | "$BB" tr -d '[:space:]') || size=0
  case "$size" in ''|*[!0-9]*) return 1 ;; esac
  [ "$size" -gt 0 ] || return 1
  if [ "$size" -gt "$SUMMARY_MAX" ]; then
    "$BB" head -c "$SUMMARY_MAX" "$TMP/summary.raw" > "$TMP/summary.txt" 2>/dev/null || return 1
  else
    cp "$TMP/summary.raw" "$TMP/summary.txt" 2>/dev/null || return 1
  fi
  return 0
}

payload=$TMP/payload.json
build_payload() {
  {
    printf '{"schema_version":1,"category":"%s","description":"' "$KIND"
    json_escape_file "$TMP/description.txt"
    printf '","contact":"'
    json_escape_file "$TMP/contact.txt"
    printf '","include_diag":%s' "$DIAG_JSON"
    if [ "$DIAG" = 1 ]; then
      printf ',"diag_summary":"'
      json_escape_file "$TMP/summary.txt"
      printf '"'
    fi
    printf '}\n'
  } > "$payload" 2>/dev/null || return 1
  return 0
}

check_size() {
  size=$("$BB" wc -c < "$payload" 2>/dev/null | "$BB" tr -d '[:space:]') || size=0
  case "$size" in ''|*[!0-9]*) return 1 ;; esac
  [ "$size" -le "$MAX_BYTES" ]
}

print_preview() {
  printf '问题类型：%s\n\n' "$KIND_LABEL"
  printf '问题描述：\n'
  cat "$TMP/description.txt" 2>/dev/null
  printf '\n\n联系方式：'
  if [ -s "$TMP/contact.txt" ]; then
    printf '\n'
    cat "$TMP/contact.txt" 2>/dev/null
  else
    printf '（未填写）'
  fi
  printf '\n\n附带脱敏诊断摘要：'
  if [ "$DIAG" = 1 ]; then
    printf '是\n\n----- 脱敏诊断摘要 -----\n'
    cat "$TMP/summary.txt" 2>/dev/null
    printf '\n'
  else
    printf '否\n'
  fi
}

extract_receipt_id() {
  "$BB" awk '
    { body = body $0 "\n" }
    END {
      if (match(body, /"id"[[:space:]]*:[[:space:]]*"FB-[A-Za-z0-9-]+"/)) {
        token = substr(body, RSTART, RLENGTH)
        sub(/^.*"FB-/, "FB-", token)
        sub(/"$/, "", token)
        if (length(token) <= 43) print token
      }
    }
  ' "$1" 2>/dev/null
}

extract_reply_token() {
  "$BB" awk '
    { body = body $0 "\n" }
    END {
      if (match(body, /"reply_token"[[:space:]]*:[[:space:]]*"v1\.[0-9]+\.[0-9a-f]+"/)) {
        token = substr(body, RSTART, RLENGTH)
        sub(/^.*"v1\./, "v1.", token)
        sub(/"$/, "", token)
        if (length(token) <= 80) print token
      }
    }
  ' "$1" 2>/dev/null
}

post_payload() {
  curl=$(abp_find_curl 2>/dev/null) || {
    error_json no_curl 'curl 不可用，无法提交反馈'
    return 1
  }
  response=$TMP/response.json
  status=$("$curl" --silent --show-error --location \
    --connect-timeout 8 --max-time 15 \
    -H 'Content-Type: application/json' \
    -H 'X-ABP-Client: abp-feedback/1' \
    --data-binary "@$payload" \
    --output "$response" \
    --write-out '%{http_code}' \
    -- "$URL" 2>"$TMP/curl.err")
  rc=$?
  if [ "$rc" -ne 0 ]; then
    error_json offline '网络不可用或超时，内容已保留'
    return 1
  fi
  case "$status" in
    200|201|202|204) ;;
    429) error_json rate_limited '请求过于频繁，请稍后重试'; return 1 ;;
    ''|*[!0-9]*) error_json bad_response '服务返回格式无效'; return 1 ;;
    *) error_json "http_$status" "服务返回 HTTP $status"; return 1 ;;
  esac
  if "$BB" grep -Eq '"ok"[[:space:]]*:[[:space:]]*false' "$response" 2>/dev/null; then
    error_json server_rejected '服务拒绝了本次反馈，内容已保留'
    return 1
  fi
  id=$(extract_receipt_id "$response")
  reply_token=$(extract_reply_token "$response")
  case "$id" in
    FB-*)
      if [ -n "$reply_token" ]; then
        printf '{"ok":true,"id":"%s","reply_token":"%s"}\n' "$id" "$reply_token"
      else
        printf '{"ok":true,"id":"%s"}\n' "$id"
      fi
      return 0
      ;;
    *) error_json bad_response '服务未返回反馈编号'; return 1 ;;
  esac
}

export_bundle() {
  [ -r "$DIAG_SCRIPT" ] || {
    error_json export_failed '诊断导出脚本不可用'
    return 1
  }
  note=$TMP/user-note.txt
  {
    printf '## 用户反馈：%s\n\n' "$KIND_LABEL"
    cat "$TMP/description.txt" 2>/dev/null
    if [ -s "$TMP/contact.txt" ]; then
      printf '\n\n## 联系方式（用户填写）\n\n'
      cat "$TMP/contact.txt" 2>/dev/null
    fi
    printf '\n'
  } > "$note" 2>/dev/null || {
    error_json export_failed '无法写入本次描述'
    return 1
  }
  out=$(ABP_DIAG_NOTE_FILE="$note" "$BB" sh "$DIAG_SCRIPT" 2>"$TMP/export.err")
  rc=$?
  if [ "$rc" -ne 0 ]; then
    error_json export_failed '诊断包导出失败'
    return 1
  fi
  path=$(printf '%s\n' "$out" | "$BB" tail -n 1 2>/dev/null)
  case "$path" in
    /*) printf '{"ok":true,"path":"%s"}\n' "$path"; return 0 ;;
    *) error_json export_failed '未生成诊断包'; return 1 ;;
  esac
}

if [ "$MODE" = status ]; then
  validate_ticket_args || exit 1
  curl=$(abp_find_curl 2>/dev/null) || { error_json no_curl 'curl 不可用，无法查询反馈进度'; exit 1; }
  response=$TMP/response.json
  status=$("$curl" --silent --show-error --location \
    --connect-timeout 8 --max-time 15 \
    -H 'X-ABP-Client: abp-feedback/1' \
    --output "$response" \
    --write-out '%{http_code}' \
    -- "${BASE_URL}/status?id=${FEEDBACK_ID}&token=${FEEDBACK_TOKEN}" 2>"$TMP/curl.err")
  handle_ticket_http_status "$?" "$status" "$response"
  exit $?
fi

if [ "$MODE" = reply ]; then
  validate_ticket_args || exit 1
  decode_field "$DESC_B64" "$TMP/description.txt" || { error_json invalid_description '补充说明无法解码'; exit 1; }
  nonws=$("$BB" tr -d '[:space:]' < "$TMP/description.txt" 2>/dev/null | "$BB" wc -c 2>/dev/null | "$BB" tr -d '[:space:]') || nonws=0
  case "$nonws" in ''|*[!0-9]*) nonws=0 ;; esac
  [ "$nonws" -ge 2 ] || { error_json description_too_short '补充说明至少 2 个字'; exit 1; }
  payload=$TMP/reply.json
  {
    printf '{"id":"%s","token":"%s","message":"' "$FEEDBACK_ID" "$FEEDBACK_TOKEN"
    json_escape_file "$TMP/description.txt"
    printf '"}\n'
  } > "$payload" || { error_json payload_failed '无法生成补充内容'; exit 1; }
  check_size || { error_json payload_too_large '补充内容超过上限，请精简'; exit 1; }
  curl=$(abp_find_curl 2>/dev/null) || { error_json no_curl 'curl 不可用，无法发送补充说明'; exit 1; }
  response=$TMP/response.json
  status=$("$curl" --silent --show-error --location \
    --connect-timeout 8 --max-time 15 \
    -H 'Content-Type: application/json' \
    -H 'X-ABP-Client: abp-feedback/1' \
    --data-binary "@$payload" \
    --output "$response" \
    --write-out '%{http_code}' \
    -- "${BASE_URL}/reply" 2>"$TMP/curl.err")
  handle_ticket_http_status "$?" "$status" "$response"
  exit $?
fi

decode_field "$DESC_B64" "$TMP/description.txt" || {
  error_json invalid_description '问题描述无法解码'
  exit 1
}
decode_field "$CONTACT_B64" "$TMP/contact.txt" || {
  error_json invalid_contact '联系方式无法解码'
  exit 1
}

nonws=$("$BB" tr -d '[:space:]' < "$TMP/description.txt" 2>/dev/null | "$BB" wc -c 2>/dev/null | "$BB" tr -d '[:space:]') || nonws=0
case "$nonws" in ''|*[!0-9]*) nonws=0 ;; esac
[ "$nonws" -ge 6 ] || {
  error_json description_too_short '问题描述至少 6 个字'
  exit 1
}

if [ "$MODE" = export ]; then
  export_bundle
  exit $?
fi

if [ "$DIAG" = 1 ]; then
  make_summary || {
    error_json summary_failed '无法生成脱敏诊断摘要，已取消提交'
    exit 1
  }
else
  : > "$TMP/summary.txt"
fi

build_payload || {
  error_json payload_failed '无法生成反馈内容'
  exit 1
}
check_size || {
  error_json payload_too_large '反馈内容超过 64 KB，请精简描述'
  exit 1
}

if [ "$MODE" = preview ]; then
  print_preview
  exit 0
fi

post_payload
exit $?
