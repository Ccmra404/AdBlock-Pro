#!/system/bin/sh
MODDIR=${0%/*}
AGH=/data/adb/adblockpro
STATE=/data/adb/bindhosts_personal
API=http://127.0.0.1:3000/control
CONTROL_SOCK=$AGH/run/abp-dns.sock
AUTH_FILE=$AGH/admin.auth
BOOTSTRAP=${ABP_BOOTSTRAP:-$AGH/bin/adblock-bootstrap}
HISTORY=$STATE/dns-history
OBS_DIR=$STATE/observations
# Experimental on-demand SNI observation: 5353 is the NFQUEUE number shared
# with scripts/iptables.sh and the resolver's observe endpoint.
SNI_NFQUEUE_NUM=5353
sni_observe_state=$STATE/sni-observe
. "$MODDIR/scripts/compat.sh" || exit 1
if [ "${ABP_ASH_REEXEC:-0}" != 1 ] && [ -n "${KSH_VERSION:-}" ] && [ -x "${BB:-}" ]; then
  export ABP_ASH_REEXEC=1
  exec "$BB" sh "$0" "$@"
fi
USER_FILTER=$AGH/bin/userfilters/adblock-pro-user-rules.txt
SHARED_FILTER=$AGH/bin/userfilters/adblock-pro-shared-app-rules.txt
RULE_STORE=$AGH/scripts/rule-store.sh
umask 077
. "$AGH/settings.conf" 2>/dev/null
redir_port=${redir_port:-5591}

is_protocol_listening() {
  files=$1
  expected_state=$2
  port_hex=$(printf '%04X' "$redir_port")
  for file in $files; do
    [ -r "$file" ] || continue
    "$BB" awk -v pat=":$port_hex\$" -v expected="$expected_state" \
      'NR > 1 && $2 ~ pat && $4 == expected { found=1 } END { exit !found }' "$file" && return 0
  done
  return 1
}

is_dns_listening() {
  is_protocol_listening '/proc/net/udp /proc/net/udp6' 07 &&
    is_protocol_listening '/proc/net/tcp /proc/net/tcp6' 0A
}

is_our_process() {
  pid=$1
  case "$pid" in ''|*[!0-9]*) return 1 ;; esac
  [ -r "/proc/$pid/cmdline" ] || return 1
  "$BB" tr '\000' ' ' < "/proc/$pid/cmdline" | "$BB" grep -Fq "$AGH/bin/abp-dns"
}

api() {
  method=$1; path=$2; body=${3-}; timeout=${4:-20}
  [ "$method" != GET ] || timeout=${3:-20}
  if [ -z "${CURL:-}" ]; then CURL=$(abp_find_curl) || return 1; fi
  if [ -n "${CONTROL_SOCK:-}" ] && [ -S "$CONTROL_SOCK" ]; then
    if [ "$method" = GET ]; then
      "$CURL" --unix-socket "$CONTROL_SOCK" --noproxy '*' --silent --show-error --fail --connect-timeout 3 --max-time "$timeout" \
        "http://localhost/control$path"
    else
      "$CURL" --unix-socket "$CONTROL_SOCK" --noproxy '*' --silent --show-error --fail --connect-timeout 3 --max-time "$timeout" \
        -H 'Content-Type: application/json' -X "$method" \
        --data-binary "$body" "http://localhost/control$path"
    fi
    return $?
  fi
  api_http_fallback_allowed || return 1
  [ -r "$AUTH_FILE" ] || { echo '[!] Local API credentials are missing.' >&2; return 1; }
  if [ "$method" = GET ]; then
    "$CURL" --noproxy '*' --basic --silent --show-error --fail --connect-timeout 3 --max-time "$timeout" \
      --user "$(cat "$AUTH_FILE")" "$API$path"
  else
    "$CURL" --noproxy '*' --basic --silent --show-error --fail --connect-timeout 3 --max-time "$timeout" \
      --user "$(cat "$AUTH_FILE")" -H 'Content-Type: application/json' -X "$method" \
      --data-binary "$body" "$API$path"
  fi
}

# Never send local admin.auth Basic Auth credentials to 127.0.0.1:3000 when our
# own abp-dns process is not running; another AdGuardHome module may own port
# 3000 and respond with a misleading HTTP 401.
api_http_fallback_allowed() {
  local pid=''
  case "${API:-}" in
    http://127.0.0.1:3000/*|http://127.0.0.1:3000) ;;
    *) return 0 ;;
  esac
  [ -n "${AGH:-}" ] && [ -x "$AGH/bin/abp-dns" ] || return 0
  command -v is_our_process >/dev/null 2>&1 || return 0
  [ ! -r "$AGH/bin/agh.pid" ] || pid=$(cat "$AGH/bin/agh.pid" 2>/dev/null)
  if is_our_process "$pid"; then
    return 0
  fi
  if [ -r "$AGH/bin.log" ] && grep -qi 'address already in use' "$AGH/bin.log" 2>/dev/null; then
    echo '[!] abp-dns 未运行：监听端口已被其他进程占用（如其他 AdGuardHome 模块），请先停用冲突模块并重启手机，或修改 settings.conf 中的 redir_port。' >&2
  else
    echo '[!] abp-dns 未运行，已跳过向本地 3000 端口发送管理凭据。' >&2
  fi
  return 1
}

# Native (non AdGuard-compatible) status endpoint. Used only for read-only
# extras such as the upstream cache size; failure never blocks the status page.
native_api() {
  path=$1; timeout=${2:-4}
  if [ -z "${CURL:-}" ]; then CURL=$(abp_find_curl) || return 1; fi
  if [ -n "${CONTROL_SOCK:-}" ] && [ -S "$CONTROL_SOCK" ]; then
    "$CURL" --unix-socket "$CONTROL_SOCK" --noproxy '*' --silent --show-error --fail --connect-timeout 3 --max-time "$timeout" \
      "http://localhost/api/v1$path"
    return $?
  fi
  api_http_fallback_allowed 2>/dev/null || return 1
  [ -r "$AUTH_FILE" ] || return 1
  "$CURL" --noproxy '*' --basic --silent --show-error --fail --connect-timeout 3 --max-time "$timeout" \
    --user "$(cat "$AUTH_FILE")" "${API%/control}/api/v1$path"
}

# Native control API mutation. The SNI observe endpoint lives under /api/v1,
# not the AdGuard-compatible /control prefix, and accepts a JSON body.
native_api_post() {
  path=$1; body=$2; timeout=${3:-8}
  if [ -z "${CURL:-}" ]; then CURL=$(abp_find_curl) || return 1; fi
  if [ -n "${CONTROL_SOCK:-}" ] && [ -S "$CONTROL_SOCK" ]; then
    "$CURL" --unix-socket "$CONTROL_SOCK" --noproxy '*' --silent --show-error --fail --connect-timeout 3 --max-time "$timeout" \
      -H 'Content-Type: application/json' -X POST \
      --data-binary "$body" "http://localhost/api/v1$path"
    return $?
  fi
  api_http_fallback_allowed || return 1
  [ -r "$AUTH_FILE" ] || return 1
  "$CURL" --noproxy '*' --basic --silent --show-error --fail --connect-timeout 3 --max-time "$timeout" \
    --user "$(cat "$AUTH_FILE")" -H 'Content-Type: application/json' -X POST \
    --data-binary "$body" "${API%/control}/api/v1$path"
}

json_cache_entries() {
  value=$(printf '%s' "$1" | "$BB" grep -Eo '"cache_entries"[[:space:]]*:[[:space:]]*[0-9]+' | "$BB" head -n 1 | "$BB" cut -d: -f2 | "$BB" tr -d '[:space:]')
  case "$value" in ''|*[!0-9]*) return 1 ;; esac
  printf '%s' "$value"
}

# Debug-only report: never print API responses, credentials or DNS names.
observe_debug_diagnostics() {
  local version core pid exe route status
  version=$("$BB" sed -n 's/^version=//p' "$MODDIR/module.prop" 2>/dev/null | "$BB" head -n 1)
  case "$version" in ''|*[!A-Za-z0-9._+-]*) version=unknown ;; esac
  core=$("$AGH/bin/abp-dns" -version 2>/dev/null | "$BB" head -n 1 | "$BB" tr -d '\r')
  case "$core" in 'abp-dns '*) core="AdBlockPro DNS ${core#abp-dns }" ;; abp-dns*) core="AdBlockPro DNS" ;; *) core=unknown ;; esac
  printf '[诊断] module_version=%s\n[诊断] core_file_version=%s\n' "$version" "$core"
  pid=$(cat "$AGH/bin/agh.pid" 2>/dev/null)
  case "$pid" in ''|*[!0-9]*) exe=unavailable ;; *)
    exe=$(readlink "/proc/$pid/exe" 2>/dev/null)
    case "$exe" in "$AGH/bin/abp-dns") exe=current ;; *' (deleted)') exe=replaced ;; *) exe=unavailable ;; esac ;;
  esac
  printf '[诊断] running_core_file=%s\n' "$exe"
  if [ -z "${CURL:-}" ]; then CURL=$(abp_find_curl 2>/dev/null) || CURL=''; fi
  for route in /status /querylog_info /querylog/config; do
    status=unavailable
    if [ -n "$CURL" ]; then
      if [ -n "${CONTROL_SOCK:-}" ] && [ -S "$CONTROL_SOCK" ]; then
        status=$("$CURL" --unix-socket "$CONTROL_SOCK" --noproxy '*' --silent --connect-timeout 2 --max-time 3 -o /dev/null -w '%{http_code}' "http://localhost/control$route" 2>/dev/null) || status=unavailable
      elif [ -r "$AUTH_FILE" ] && { ! command -v api_http_fallback_allowed >/dev/null 2>&1 || api_http_fallback_allowed 2>/dev/null; }; then
        status=$("$CURL" --noproxy '*' --basic --silent --connect-timeout 2 --max-time 3 -o /dev/null -w '%{http_code}' --user "$(cat "$AUTH_FILE")" "$API$route" 2>/dev/null) || status=unavailable
      fi
      case "$status" in [0-9][0-9][0-9]) ;; *) status=unavailable ;; esac
    fi
    printf '[诊断] api=%s http=%s\n' "$route" "$status"
  done
}

json_top_bool() {
  # Subscription objects also contain enabled; only read the API's root field.
  "$BB" awk -v key="$1" '
    { json=json $0 "\n" }
    END {
      for (i=1; i<=length(json); i++) {
        c=substr(json,i,1)
        if (quoted) {
          if (escaped) { escaped=0; continue }
          if (c=="\\") { escaped=1; continue }
          if (c!="\"") continue
          quoted=0
          if (depth==1 && substr(json,start,i-start)==key) {
            rest=substr(json,i+1)
            if (rest ~ /^[[:space:]]*:[[:space:]]*(true|false)[[:space:]]*[,}]/) {
              sub(/^[[:space:]]*:[[:space:]]*/, "", rest)
              value=(rest ~ /^true/) ? "true" : "false"; found++
            }
          }
        } else if (c=="\"") { quoted=1; start=i+1 }
        else if (c=="{" || c=="[") depth++
        else if (c=="}" || c=="]") depth--
      }
      if (found!=1 || quoted || depth!=0) exit 1
      print value
    }'
}

querylog_config() {
  querylog_json=$(api GET /querylog/config 5 2>/dev/null) || querylog_json=$(api GET /querylog_info 5) || return 1
  querylog_interval=$(printf '%s' "$querylog_json" | "$BB" grep -Eo '"interval"[[:space:]]*:[[:space:]]*[0-9]+' | "$BB" head -n 1 | "$BB" cut -d: -f2 | "$BB" tr -d '[:space:]')
  querylog_enabled=$(printf '%s' "$querylog_json" | "$BB" grep -Eo '"enabled"[[:space:]]*:[[:space:]]*(true|false)' | "$BB" head -n 1 | "$BB" cut -d: -f2 | "$BB" tr -d '[:space:]')
  querylog_anonymize=$(printf '%s' "$querylog_json" | "$BB" grep -Eo '"anonymize_client_ip"[[:space:]]*:[[:space:]]*(true|false)' | "$BB" head -n 1 | "$BB" cut -d: -f2 | "$BB" tr -d '[:space:]')
  case "$querylog_interval" in ''|*[!0-9]*) return 1 ;; esac
  case "$querylog_enabled" in true|false) ;; *) return 1 ;; esac
  case "$querylog_anonymize" in true|false) ;; *) return 1 ;; esac
}

set_querylog_config() {
  if current_querylog=$(api GET /querylog/config 5 2>/dev/null); then
    querylog_body=$(printf '%s' "$current_querylog" | "$BOOTSTRAP" querylog-update-body "$1" "$2" "$3") || return 1
    api PUT /querylog/config/update "$querylog_body" 8 >/dev/null
  else
    api POST /querylog_config "{\"interval\":$1,\"enabled\":$2,\"anonymize_client_ip\":$3}" 8 >/dev/null
  fi
}

restore_querylog_config() {
  cfg_enabled=$1
  cfg_anonymize=$2
  case "$cfg_enabled" in true|false) ;; *) return 1 ;; esac
  case "$cfg_anonymize" in true|false) ;; *) return 1 ;; esac
  json="$AGH/abp-dns.json"
  [ -f "$json" ] || return 1
  tmp="$json.observe.$$"
  if [ -n "${BOOTSTRAP:-}" ] && [ -x "$BOOTSTRAP" ]; then
    "$BOOTSTRAP" querylog-config-patch "$cfg_enabled" "$cfg_anonymize" < "$json" > "$tmp" || { rm -f "$tmp"; return 1; }
    chmod 600 "$tmp" && mv "$tmp" "$json"
    return $?
  fi
  "$BB" awk -v enabled="$cfg_enabled" -v anon="$cfg_anonymize" '
    /"querylog"[[:space:]]*:[[:space:]]*\{/ {
      match($0, /"querylog"[[:space:]]*:[[:space:]]*\{/)
      head=substr($0,1,RSTART+RLENGTH-1)
      rest=substr($0,RSTART+RLENGTH)
      if (rest ~ /"enabled"[[:space:]]*:/ && rest ~ /"anonymize_client_ip"[[:space:]]*:/) {
        sub(/"enabled"[[:space:]]*:[[:space:]]*(true|false)/, "\"enabled\": " enabled, rest)
        sub(/"anonymize_client_ip"[[:space:]]*:[[:space:]]*(true|false)/, "\"anonymize_client_ip\": " anon, rest)
        print head rest
        seen=1; seen_anonymize=1
        next
      }
      in_querylog=1; print; next
    }
    in_querylog && /^[[:space:]]*\},?[[:space:]]*$/ { in_querylog=0; print; next }
    in_querylog && /^[[:space:]]*"enabled"[[:space:]]*:/ { sub(/"enabled"[[:space:]]*:[[:space:]]*(true|false)/, "\"enabled\": " enabled); print; seen++; next }
    in_querylog && /^[[:space:]]*"anonymize_client_ip"[[:space:]]*:/ { sub(/"anonymize_client_ip"[[:space:]]*:[[:space:]]*(true|false)/, "\"anonymize_client_ip\": " anon); print; seen_anonymize++; next }
    { print }
    END { if (seen != 1 || seen_anonymize != 1) exit 2 }
  ' "$json" > "$tmp" || { rm -f "$tmp"; return 1; }
  chmod 600 "$tmp" && mv "$tmp" "$json"
}

# DNS engine policy stays owned by abp-dns (abp-dns.json) and the firewall
# settings (settings.conf). The WebUI only needs these four documented keys;
# never round-trip the rest of the configuration through the UI.
dns_policy_json=$AGH/abp-dns.json
dns_policy_settings=$AGH/settings.conf

read_dns_policy() {
  dns_block_mode=ip
  dns_optimistic_cache=on
  dns_block_doh_canary=off
  dns_block_dot_853=off
  dns_aaaa_policy=off
  dns_block_doh=off
  if [ -s "$dns_policy_json" ]; then
    if [ -n "${BOOTSTRAP:-}" ] && [ -x "$BOOTSTRAP" ] &&
      policy_out=$("$BOOTSTRAP" dns-policy-read < "$dns_policy_json" 2>/dev/null); then
      value=$(printf '%s\n' "$policy_out" | "$BB" sed -n 's/^block_mode=//p' | "$BB" head -n 1)
      case "$value" in ip|nxdomain|refused) dns_block_mode=$value ;; esac
      value=$(printf '%s\n' "$policy_out" | "$BB" sed -n 's/^optimistic_cache=//p' | "$BB" head -n 1)
      case "$value" in on|off) dns_optimistic_cache=$value ;; esac
      value=$(printf '%s\n' "$policy_out" | "$BB" sed -n 's/^block_doh_canary=//p' | "$BB" head -n 1)
      case "$value" in on|off) dns_block_doh_canary=$value ;; esac
      value=$(printf '%s\n' "$policy_out" | "$BB" sed -n 's/^aaaa_policy=//p' | "$BB" head -n 1)
      case "$value" in off|ipv4_preferred|nodata_all) dns_aaaa_policy=$value ;; esac
    else
      value=$("$BB" grep -Eo '"block_mode"[[:space:]]*:[[:space:]]*"[^"]*"' "$dns_policy_json" 2>/dev/null | "$BB" head -n 1 | "$BB" cut -d: -f2 | "$BB" tr -d '[:space:]"')
      case "$value" in ip|nxdomain|refused) dns_block_mode=$value ;; esac
      value=$("$BB" grep -Eo '"optimistic_cache"[[:space:]]*:[[:space:]]*(true|false)' "$dns_policy_json" 2>/dev/null | "$BB" head -n 1 | "$BB" cut -d: -f2 | "$BB" tr -d '[:space:]')
      case "$value" in false) dns_optimistic_cache=off ;; esac
      value=$("$BB" grep -Eo '"block_doh_canary"[[:space:]]*:[[:space:]]*(true|false)' "$dns_policy_json" 2>/dev/null | "$BB" head -n 1 | "$BB" cut -d: -f2 | "$BB" tr -d '[:space:]')
      case "$value" in true) dns_block_doh_canary=on ;; esac
      value=$("$BB" grep -Eo '"aaaa_policy"[[:space:]]*:[[:space:]]*"[^"]*"' "$dns_policy_json" 2>/dev/null | "$BB" head -n 1 | "$BB" cut -d: -f2 | "$BB" tr -d '[:space:]"')
      case "$value" in off|ipv4_preferred|nodata_all) dns_aaaa_policy=$value ;; esac
    fi
  fi
  if [ -r "$dns_policy_settings" ]; then
    value=$("$BB" sed -n 's/^block_dot_853=//p' "$dns_policy_settings" 2>/dev/null | "$BB" tail -n 1)
    case "$value" in on) dns_block_dot_853=on ;; esac
    value=$("$BB" sed -n 's/^[[:blank:]]*block_doh=//p' "$dns_policy_settings" 2>/dev/null | "$BB" tail -n 1 | "$BB" tr -d '[:space:]"')
    case "$value" in on) dns_block_doh=on ;; esac
  fi
}

print_dns_policy() {
  available=0
  [ -s "$dns_policy_json" ] && available=1
  printf 'available=%s\nblock_mode=%s\noptimistic_cache=%s\nblock_doh_canary=%s\nblock_dot_853=%s\naaaa_policy=%s\nblock_doh=%s\n' \
    "$available" "$dns_block_mode" "$dns_optimistic_cache" "$dns_block_doh_canary" "$dns_block_dot_853" "$dns_aaaa_policy" "$dns_block_doh"
}

# Replace or insert the DNS policy keys inside the "dns" object. The
# generated abp-dns.json has one property per line; buffering one line keeps
# commas valid when a key has to be appended before the closing brace.
write_dns_policy_json() {
  mode=$1 optimistic=$2 canary=$3 destination=$4 aaaa_policy=${5:-off}
  if [ -n "${BOOTSTRAP:-}" ] && [ -x "$BOOTSTRAP" ]; then
    "$BOOTSTRAP" dns-policy-patch "$mode" "$optimistic" "$canary" "$aaaa_policy" < "$dns_policy_json" > "$destination"
    return $?
  fi
  "$BB" awk -v mode="$mode" -v optimistic="$optimistic" -v canary="$canary" -v aaaa_policy="$aaaa_policy" '
    function flush_pending() { if (pending != "") { print pending; pending="" } }
    BEGIN { in_dns=0; seen_mode=0; seen_optimistic=0; seen_canary=0; seen_aaaa=0; pending="" }
    {
      line=$0
      if (!in_dns) {
        if (line ~ /^[[:space:]]*"dns"[[:space:]]*:[[:space:]]*\{/) { in_dns=1; flush_pending(); pending=line; next }
        flush_pending(); print line; next
      }
      if (line ~ /^[[:space:]]*"block_mode"[[:space:]]*:/) { seen_mode=1; flush_pending(); pending="    \"block_mode\": \"" mode "\","; next }
      if (line ~ /^[[:space:]]*"optimistic_cache"[[:space:]]*:/) { seen_optimistic=1; flush_pending(); pending="    \"optimistic_cache\": " optimistic ","; next }
      if (line ~ /^[[:space:]]*"block_doh_canary"[[:space:]]*:/) { seen_canary=1; flush_pending(); pending="    \"block_doh_canary\": " canary ","; next }
      if (line ~ /^[[:space:]]*"aaaa_policy"[[:space:]]*:/) { seen_aaaa=1; flush_pending(); pending="    \"aaaa_policy\": \"" aaaa_policy "\","; next }
      if (line ~ /^[[:space:]]*\},?[[:space:]]*$/) {
        missing=0
        if (!seen_mode) missing++
        if (!seen_optimistic) missing++
        if (!seen_canary) missing++
        if (!seen_aaaa) missing++
        if (missing > 0 && pending != "" && pending !~ /,[[:space:]]*$/ && pending !~ /[{[]$/) pending=pending ","
        if (missing == 0 && pending ~ /,[[:space:]]*$/) sub(/,[[:space:]]*$/, "", pending)
        flush_pending()
        count=0
        if (!seen_mode) added[++count]="    \"block_mode\": \"" mode "\""
        if (!seen_optimistic) added[++count]="    \"optimistic_cache\": " optimistic
        if (!seen_canary) added[++count]="    \"block_doh_canary\": " canary
        if (!seen_aaaa) added[++count]="    \"aaaa_policy\": \"" aaaa_policy "\""
        for (i=1; i<=count; i++) print added[i] (i < count ? "," : "")
        print line
        in_dns=0
        next
      }
      flush_pending(); pending=line; next
    }
    END { flush_pending() }
  ' "$dns_policy_json" > "$destination"
}

write_dns_policy_settings() {
  dot_value=$1 doh_value=$2 destination=$3
  "$BB" awk -v dot="$dot_value" -v doh="$doh_value" '
    BEGIN { done_dot=0; done_doh=0 }
    /^[[:blank:]]*block_dot_853=/ { if (!done_dot) { print "block_dot_853=" dot; done_dot=1 }; next }
    /^[[:blank:]]*block_doh=/ { if (!done_doh) { print "block_doh=" doh; done_doh=1 }; next }
    { print }
    END {
      if (!done_dot) print "block_dot_853=" dot
      if (!done_doh) print "block_doh=" doh
    }
  ' "$dns_policy_settings" > "$destination"
}

dns_core_running() {
  pid=''
  [ ! -r "$AGH/bin/agh.pid" ] || pid=$(cat "$AGH/bin/agh.pid" 2>/dev/null)
  is_our_process "$pid"
}

apply_dns_policy() {
  mode=$1 optimistic=$2 canary=$3 dot=$4
  if [ "$#" -lt 6 ]; then
    read_dns_policy
  fi
  if [ "$#" -ge 5 ]; then
    aaaa_policy=$5
  else
    aaaa_policy=$dns_aaaa_policy
  fi
  if [ "$#" -ge 6 ]; then
    doh=$6
  else
    doh=$dns_block_doh
  fi
  case "$mode" in ip|nxdomain|refused) ;; *) echo '[!] 拦截响应模式无效。' >&2; return 1 ;; esac
  case "$optimistic" in on|off) ;; *) echo '[!] 乐观缓存设置无效。' >&2; return 1 ;; esac
  case "$canary" in on|off) ;; *) echo '[!] DoH Canary 设置无效。' >&2; return 1 ;; esac
  case "$dot" in on|off) ;; *) echo '[!] DoT 阻断设置无效。' >&2; return 1 ;; esac
  case "$aaaa_policy" in off|ipv4_preferred|nodata_all) ;; *) echo '[!] AAAA 策略无效。' >&2; return 1 ;; esac
  case "$doh" in on|off) ;; *) echo '[!] DoH 阻断设置无效。' >&2; return 1 ;; esac
  [ -s "$dns_policy_json" ] || { echo '[!] 找不到 DNS 配置，策略未更改。' >&2; return 1; }
  [ -r "$dns_policy_settings" ] || { echo '[!] 找不到运行设置，策略未更改。' >&2; return 1; }
  optimistic_json=false
  [ "$optimistic" != on ] || optimistic_json=true
  canary_json=false
  [ "$canary" != on ] || canary_json=true

  work=$AGH/.dns-policy.$$
  rm -rf "$work"
  mkdir "$work" || { echo '[!] 无法创建策略临时目录。' >&2; return 1; }
  trap 'rm -rf "$work"' EXIT INT TERM HUP
  cp -p "$dns_policy_json" "$work/abp-dns.json.before" &&
    cp -p "$dns_policy_settings" "$work/settings.conf.before" || {
      echo '[!] 无法备份当前策略，未做任何更改。' >&2
      return 1
    }
  write_dns_policy_json "$mode" "$optimistic_json" "$canary_json" "$work/abp-dns.json" "$aaaa_policy" &&
    write_dns_policy_settings "$dot" "$doh" "$work/settings.conf" || {
      echo '[!] 无法写入新策略，未做任何更改。' >&2
      return 1
    }
  chmod 600 "$work/abp-dns.json" "$work/settings.conf" || return 1
  # Round-trip the six values instead of trusting a text edit. A hand-written
  # or minified file that this one-line-per-key editor cannot patch must fail
  # closed rather than report a save that did not happen.
  "$BB" grep -Eq "\"block_mode\"[[:space:]]*:[[:space:]]*\"$mode\"" "$work/abp-dns.json" &&
    "$BB" grep -Eq "\"optimistic_cache\"[[:space:]]*:[[:space:]]*$optimistic_json(,|[[:space:]]*$)" "$work/abp-dns.json" &&
    "$BB" grep -Eq "\"block_doh_canary\"[[:space:]]*:[[:space:]]*$canary_json(,|[[:space:]]*$)" "$work/abp-dns.json" &&
    "$BB" grep -Eq "\"aaaa_policy\"[[:space:]]*:[[:space:]]*\"$aaaa_policy\"" "$work/abp-dns.json" &&
    "$BB" grep -Eq "^block_dot_853=$dot$" "$work/settings.conf" &&
    "$BB" grep -Eq "^block_doh=$doh$" "$work/settings.conf" || {
      echo '[!] 无法把策略写入当前配置，未做任何更改。' >&2
      return 1
    }
  if [ -x "$AGH/bin/abp-dns" ]; then
    "$AGH/bin/abp-dns" -check-config -config "$work/abp-dns.json" >/dev/null 2>&1 || {
      echo '[!] 新的 DNS 配置无效，未做任何更改。' >&2
      return 1
    }
  fi

  restart=0
  dns_core_running && restart=1
  if [ "$restart" = 1 ]; then
    "$AGH/scripts/tool.sh" stop >/dev/null 2>&1 || {
      echo '[!] 无法停止 DNS 核心，策略未更改。' >&2
      return 1
    }
  fi
  if ! mv "$work/abp-dns.json" "$dns_policy_json" ||
    ! mv "$work/settings.conf" "$dns_policy_settings"; then
    cp -p "$work/abp-dns.json.before" "$dns_policy_json" 2>/dev/null
    cp -p "$work/settings.conf.before" "$dns_policy_settings" 2>/dev/null
    [ "$restart" != 1 ] || "$AGH/scripts/tool.sh" start >/dev/null 2>&1 || :
    echo '[!] 无法安装新策略，已恢复原策略。' >&2
    return 1
  fi
  if [ "$restart" = 1 ] && ! "$AGH/scripts/tool.sh" start >/dev/null 2>&1; then
    cp -p "$work/abp-dns.json.before" "$dns_policy_json" 2>/dev/null
    cp -p "$work/settings.conf.before" "$dns_policy_settings" 2>/dev/null
    "$AGH/scripts/tool.sh" start >/dev/null 2>&1 || :
    echo '[!] DNS 核心未能使用新策略启动，已恢复原策略。' >&2
    return 1
  fi
  echo '[+] DNS 引擎策略已保存；解析服务运行时会自动重启以生效。'
}

sni_observe_on() {
  # API first so the resolver is ready to drain the queue, then install the
  # firewall jump. A firewall failure rolls the API state back immediately.
  if ! native_api_post /sni-observe "{\"enabled\":true,\"queue\":$SNI_NFQUEUE_NUM}" 8 >/dev/null; then
    echo '[!] 无法通知 DNS 核心开启 SNI 观察。' >&2
    return 1
  fi
  if ! "$BB" sh "$AGH/scripts/iptables.sh" enable-sni-nfqueue >/dev/null 2>&1; then
    native_api_post /sni-observe '{"enabled":false}' 5 >/dev/null 2>&1 || true
    echo '[!] 当前内核不支持 SNI 观察（NFQUEUE 不可用）。' >&2
    return 1
  fi
  printf '%s\n' "$SNI_NFQUEUE_NUM" > "$sni_observe_state.tmp.$$" 2>/dev/null &&
    chmod 600 "$sni_observe_state.tmp.$$" 2>/dev/null &&
    mv -f "$sni_observe_state.tmp.$$" "$sni_observe_state" 2>/dev/null ||
    rm -f "$sni_observe_state.tmp.$$"
  echo '[+] SNI 观察已开启。'
}

sni_observe_off() {
  # Firewall cleanup comes first: stop queueing before telling the core to stop
  # observing, so no packet is left waiting on a queue nobody drains.
  "$BB" sh "$AGH/scripts/iptables.sh" disable-sni-nfqueue >/dev/null 2>&1 || true
  rm -f "$sni_observe_state"
  if ! native_api_post /sni-observe '{"enabled":false}' 5 >/dev/null; then
    echo '[!] 已移除 SNI 防火墙规则，但未能通知 DNS 核心停止观察。' >&2
    return 1
  fi
  echo '[+] SNI 观察已关闭。'
}

# Idempotent guard used by observation teardown and crash recovery. Only runs
# when sni_observe_on left a marker, so normal DNS observation is untouched.
sni_observe_cleanup() {
  [ ! -f "$sni_observe_state" ] || sni_observe_off >/dev/null 2>&1 || true
}

observe_restore() {
  local observe_id=$1 observe_meta observe_interval observe_enabled observe_anonymize pid
  case "$observe_id" in ''|*[!0-9]*) return 1 ;; esac
  observe_meta="$OBS_DIR/$observe_id.meta"
  [ -r "$observe_meta" ] || return 0
  observe_interval=$(sed -n '1p' "$observe_meta")
  observe_enabled=$(sed -n '2p' "$observe_meta")
  observe_anonymize=$(sed -n '3p' "$observe_meta")
  case "$observe_interval" in ''|*[!0-9]*) return 1 ;; esac
  case "$observe_enabled" in true|false) ;; *) return 1 ;; esac
  case "$observe_anonymize" in true|false) ;; *) return 1 ;; esac
  [ "$observe_enabled" = true ] && return 0
  if set_querylog_config "$observe_interval" false "$observe_anonymize"; then return 0; fi
  pid=''; [ ! -r "$AGH/bin/agh.pid" ] || pid=$(cat "$AGH/bin/agh.pid")
  is_our_process "$pid" && return 1
  restore_querylog_config false "$observe_anonymize"
}

observe_abort() {
  local observe_abort_status=0
  [ "${observe_restored:-0}" = 1 ] || observe_restore "${observe_id:-}" || observe_abort_status=1
  rm -f "$OBS_DIR/active" "$OBS_DIR/${observe_id:-}.result" "$OBS_DIR/${observe_id:-}.result.tmp" "$OBS_DIR/${observe_id:-}.page.tmp" "$OBS_DIR/${observe_id:-}.meta" || observe_abort_status=1
  sni_observe_cleanup
  return "$observe_abort_status"
}

observe_capture() (
  observe_seconds=$1
  observe_id=$2
  observe_package=${3:-}
  case "$observe_seconds" in 5|10|15|30|60|90) ;; *) echo '[!] Invalid observation duration.' >&2; return 1 ;; esac
  case "$observe_id" in ''|*[!0-9]*) echo '[!] Invalid observation ID.' >&2; return 1 ;; esac
  [ ${#observe_id} -le 20 ] || { echo '[!] Invalid observation ID.' >&2; return 1; }
  if [ -n "$observe_package" ]; then
    [ ${#observe_package} -le 255 ] && printf '%s\n' "$observe_package" | "$BB" grep -Eq '^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+$' || {
      echo '[!] Invalid application package.' >&2; return 1;
    }
    observe_activity=$(cmd package resolve-activity --brief --user 0 -a android.intent.action.MAIN -c android.intent.category.LAUNCHER "$observe_package" 2>/dev/null | "$BB" tail -n 1)
    case "$observe_activity" in "$observe_package/"*) ;; *) echo '[!] 应用未安装或没有可启动入口，请重新选择。' >&2; return 1 ;; esac
  fi
  abp_mkdir_p "$OBS_DIR" || return 1
  chmod 700 "$OBS_DIR" 2>/dev/null
  # Android mksh closes descriptors opened by exec before starting BusyBox.
  observe_capture_locked 9>"$OBS_DIR/observe.lock"
)

observe_capture_locked() (
  if ! "$BB" flock -n 9; then echo '[!] A DNS observation is already active.' >&2; return 1; fi
  recover_observation_locked || return 1
  [ ! -f "$MODDIR/debug-build" ] || observe_debug_diagnostics
  # abp-dns keeps query logs in memory only; there is no disk logging to stop.
  querylog_config || { echo '[!] Cannot read the current DNS query-log settings.' >&2; return 1; }
  observe_meta="$OBS_DIR/$observe_id.meta"
  printf '%s\n%s\n%s\n%s\n%s\n' "$querylog_interval" "$querylog_enabled" "$querylog_anonymize" "$(date +%s)" "$observe_seconds" > "$observe_meta.tmp" || return 1
  chmod 600 "$observe_meta.tmp" && mv "$observe_meta.tmp" "$observe_meta" || { rm -f "$observe_meta.tmp"; return 1; }
  printf '%s\n' "$observe_id" > "$OBS_DIR/active.tmp" && chmod 600 "$OBS_DIR/active.tmp" && mv "$OBS_DIR/active.tmp" "$OBS_DIR/active" || { rm -f "$observe_meta" "$OBS_DIR/active.tmp"; return 1; }
  observe_restored=0
  trap 'observe_abort >/dev/null 2>&1' EXIT
  trap 'exit 1' HUP INT TERM
  if [ "$querylog_enabled" = false ]; then
    # Keep the temporary query-log client field anonymized even if the
    # user's normal query-log preference is not; restore it on every exit.
    set_querylog_config "$querylog_interval" true true || {
      echo '[!] Could not temporarily enable DNS query logging.' >&2
      return 1
    }
  fi
  observe_started_at=$(date +%s)
  # Only keep a short, private API snapshot for the WebUI to parse locally.
  # The normal operation log never receives DNS queries or client addresses.
  echo "[进度] OBSERVE_START_EPOCH=$observe_started_at"
  if [ -n "$observe_package" ]; then
    echo "[进度] 正在打开选定应用，共观察 $observe_seconds 秒。"
    # Android's activity service may reject a Root-private file descriptor.
    # Capture both streams through a pipe, not the worker's on-disk log.
    if ! observe_launch_output=$(am force-stop --user 0 "$observe_package" 2>&1) ||
       ! observe_launch_output=$(am start --user 0 -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$observe_activity" 2>&1) ||
       printf '%s\n' "$observe_launch_output" | "$BB" grep -q '^Error:'; then
      echo '[!] 应用启动失败，正在恢复原查询日志设置。' >&2; return 1;
    fi
  else
    echo "[进度] 正在观察设备 DNS 域名，共 $observe_seconds 秒；请现在打开目标应用。"
  fi
  sleep "$observe_seconds" 9>&-
  observe_result="$OBS_DIR/$observe_id.result"
  observe_page="$OBS_DIR/$observe_id.page.tmp"
  # Bound WebView memory use while reading a busy device's query log.
  observe_page_size=200
  observe_max_pages=10
  observe_offset=0
  observe_cursor=''
  observe_last_cursor=''
  observe_requested_cursor=''
  observe_pages=0
  observe_truncated=0
  : > "$observe_result.tmp" || return 1
  while [ "$observe_pages" -lt "$observe_max_pages" ]; do
    observe_requested_cursor=''
    if [ "$observe_pages" -gt 0 ] && [ -n "$observe_cursor" ] && [ "$observe_cursor" != "$observe_last_cursor" ]; then
      observe_encoded_cursor=$(printf '%s' "$observe_cursor" | sed 's/+/%2B/g')
      observe_query_path="/querylog?limit=$observe_page_size&older_than=$observe_encoded_cursor"
      observe_requested_cursor=$observe_cursor
      observe_last_cursor=$observe_cursor
    else
      observe_query_path="/querylog?limit=$observe_page_size&offset=$observe_offset"
    fi
    if ! api GET "$observe_query_path" 8 > "$observe_page"; then
      if [ "$observe_pages" -eq 0 ]; then
        rm -f "$observe_result.tmp" "$observe_page"
        observe_restore "$observe_id" || { echo '[!] Query-log restoration failed; it will be retried after service startup.' >&2; return 1; }
        observe_restored=1
        rm -f "$OBS_DIR/active"
        echo '[!] Could not read the DNS query log.' >&2
        return 1
      fi
      observe_truncated=1
      break
    fi
    if ! "$BB" grep -q '"data"' "$observe_page"; then
      if [ "$observe_pages" -eq 0 ]; then
        rm -f "$observe_result.tmp" "$observe_page"
        observe_restore "$observe_id" || { echo '[!] Query-log restoration failed; it will be retried after service startup.' >&2; return 1; }
        observe_restored=1
        rm -f "$OBS_DIR/active"
        echo '[!] abp-dns returned an unexpected query-log response.' >&2
        return 1
      fi
      observe_truncated=1
      break
    fi
    observe_entries=$("$BB" grep -Eo '"question"[[:space:]]*:' "$observe_page" | wc -l | tr -d '[:space:]')
    case "$observe_entries" in ''|*[!0-9]*) observe_entries=0 ;; esac
    observe_next_cursor=$("$BB" grep -Eo '"oldest"[[:space:]]*:[[:space:]]*"[^"]*"' "$observe_page" | "$BB" head -n 1 | "$BB" sed -E 's/^"oldest"[[:space:]]*:[[:space:]]*"([^"]*)".*$/\1/')
    if [ "$observe_entries" -ge "$observe_page_size" ] && [ -n "$observe_requested_cursor" ] && { [ -z "$observe_next_cursor" ] || [ "$observe_next_cursor" = "$observe_requested_cursor" ]; }; then
      observe_truncated=1
      break
    fi
    [ -n "$observe_next_cursor" ] && observe_cursor=$observe_next_cursor
    if [ "$observe_pages" -gt 0 ]; then printf '\n__ABP_PAGE__\n' >> "$observe_result.tmp" || return 1; fi
    cat "$observe_page" >> "$observe_result.tmp" || return 1
    observe_pages=$((observe_pages + 1))
    observe_offset=$((observe_offset + observe_page_size))
    rm -f "$observe_page"
    [ "$observe_entries" -ge "$observe_page_size" ] || break
    if [ "$observe_pages" -ge "$observe_max_pages" ]; then
      observe_truncated=1
      break
    fi
  done
  rm -f "$observe_page"
  if [ "$observe_pages" -eq 0 ]; then
    printf '{"data":[]}' > "$observe_result.tmp" || return 1
  fi
  printf '\n__ABP_META__truncated=%s\n' "$observe_truncated" >> "$observe_result.tmp" || return 1
  chmod 600 "$observe_result.tmp" && mv "$observe_result.tmp" "$observe_result" || { rm -f "$observe_result.tmp"; return 1; }
  observe_restore "$observe_id" || { echo '[!] Query-log restoration failed; it will be retried after service startup.' >&2; return 1; }
  observe_restored=1
  rm -f "$OBS_DIR/active"
  sni_observe_cleanup
  trap - EXIT HUP INT TERM
  echo '[结果] DNS 域名观察完成；原查询日志设置已恢复。'
  [ "$observe_truncated" = 0 ] || echo '[提醒] 查询记录已达读取上限或后续分页失败；本次结果可能不完整。'
  # A result that is never opened is removed after ten minutes.
  "$BB" sh "$AGH/scripts/detach.sh" "$BB" "$BB" sh -c 'sleep 600; rm -f "$1" "$2" "$3"' \
    observe-cleanup "$observe_result" "$observe_meta" "$observe_page" 9>&- >/dev/null 2>&1 &
)

recover_observation_locked() {
  local observe_id job_log
  # Remove the directory lock left by older releases after a crash.
  rmdir "$OBS_DIR/lock" 2>/dev/null || :
  [ -r "$OBS_DIR/active" ] || return 0
  observe_id=$(cat "$OBS_DIR/active" 2>/dev/null)
  case "$observe_id" in ''|*[!0-9]*) rm -f "$OBS_DIR/active"; return 1 ;; esac
  observe_restore "$observe_id" || { echo '[!] Could not restore DNS query-log settings after an interrupted observation.' >&2; return 1; }
  rm -f "$OBS_DIR/active" "$OBS_DIR/$observe_id.meta" "$OBS_DIR/$observe_id.result" "$OBS_DIR/$observe_id.result.tmp" "$OBS_DIR/$observe_id.page.tmp" || return 1
  sni_observe_cleanup
  job_log="$STATE/webui-jobs/$observe_id.log"
  if [ -f "$job_log" ] && [ ! -f "$STATE/webui-jobs/$observe_id.done" ]; then
    echo '[!] Observation was interrupted; original query-log settings were restored.' >> "$job_log"
    printf '1\n' > "$STATE/webui-jobs/$observe_id.done.tmp" && mv "$STATE/webui-jobs/$observe_id.done.tmp" "$STATE/webui-jobs/$observe_id.done"
  fi
}

recover_observation() (
  [ -d "$OBS_DIR" ] || return 0
  {
    "$BB" flock -n 9 || return 0
    recover_observation_locked
  } 9>"$OBS_DIR/observe.lock"
)

valid_domain() {
  [ ${#1} -le 253 ] && printf '%s\n' "$1" | "$BB" grep -Eiq '^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+$'
}

# System Private DNS sends queries past the module. The value is device state,
# never cached: "hostname" also covers ROMs that store the specifier itself.
read_private_dns_mode() {
  local mode
  command -v settings >/dev/null 2>&1 || { printf 'unknown\n'; return 0; }
  mode=$(settings get global private_dns_mode 2>/dev/null | "$BB" tr -d '[:space:]')
  case "$mode" in
    off|opportunistic|hostname) printf '%s\n' "$mode" ;;
    ''|null) printf 'unknown\n' ;;
    *) printf 'hostname\n' ;;
  esac
}

disable_private_dns() {
  command -v settings >/dev/null 2>&1 || { echo '[!] settings 命令不可用，无法关闭系统私人 DNS。' >&2; exit 1; }
  settings put global private_dns_mode off >/dev/null 2>&1 ||
    { echo '[!] 关闭系统私人 DNS 失败，请检查 Root 权限。' >&2; exit 1; }
  [ "$(read_private_dns_mode)" = off ] ||
    { echo '[!] 已尝试关闭系统私人 DNS，但未能确认生效；请在系统设置中复核。' >&2; exit 1; }
  echo '[+] 已关闭系统私人 DNS；加密 DNS 不再绕过模块解析。'
}

# Package names come from the WebUI: reject separators and path traversal.
valid_package_name() {
  case "$1" in
    ''|*[!A-Za-z0-9_.]*) return 1 ;;
    android|com.android.systemui) return 1 ;;
    *..*) return 1 ;;
  esac
  [ ${#1} -le 200 ] || return 1
  printf '%s\n' "$1" | "$BB" grep -Eq '^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$'
}

# Only cache directories are cleared; files, databases and preferences stay.
clear_app_cache() {
  local pkg=$1 path parent cleared=0 skipped=''
  valid_package_name "$pkg" || { echo '[!] 包名无效，未执行任何操作。' >&2; return 1; }
  for path in "/data/user/0/$pkg/cache" "/data/user/0/$pkg/code_cache" "/sdcard/Android/data/$pkg/cache"; do
    parent=${path%/*}
    # A linked app directory or cache directory could resolve outside this app.
    if [ -L "$parent" ] || [ -L "$path" ]; then skipped="$skipped $path"; continue; fi
    [ -d "$path" ] || continue
    rm -rf "$path"/* "$path"/.[!.]* "$path"/..?* 2>/dev/null || { echo "[!] 无法清理 $path" >&2; return 1; }
    cleared=1
  done
  if ! am force-stop --user 0 "$pkg" >/dev/null 2>&1; then
    echo '[!] 缓存已清理，但强制停止应用失败。' >&2
    return 1
  fi
  [ "$cleared" = 1 ] || echo "[提醒] 未找到 $pkg 的缓存目录，仅执行了强制停止。"
  [ -z "$skipped" ] || echo "[提醒] 已跳过指向其他位置的缓存目录：$skipped"
  echo "[+] 已清理 $pkg 的缓存并强制停止应用；登录状态、文件和数据库未改动。"
}

# Number of rules the running core actually loaded. The authoritative field is
# the top-level "active_rules_count" (0 is a valid answer, not "missing"); older
# cores only report per-list metadata, so the fallback sums the enabled entries
# of "filters" and never touches "whitelist_filters" or disabled lists.
# BusyBox awk only: no jq, no GNU awk extensions.
rules_count() {
  printf '%s' "$1" | "$BB" awk '
    { json = json $0 "\n" }
    END {
      seen = 0; active = 0; total = 0
      filters_depth = 0; element = 0; enabled = 0; count = 0
      depth = 0; quoted = 0; escaped = 0; start = 1
      for (i = 1; i <= length(json); i++) {
        c = substr(json, i, 1)
        if (quoted) {
          if (escaped) { escaped = 0; continue }
          if (c == "\\") { escaped = 1; continue }
          if (c != "\"") continue
          quoted = 0
          # Only a string followed by ":" is a key; string values are ignored.
          key = substr(json, start, i - start)
          window = substr(json, i + 1, 64)
          if (window !~ /^[[:space:]]*:/) continue
          if (depth == 1 && key == "active_rules_count") {
            value = window
            sub(/^[[:space:]]*:[[:space:]]*/, "", value)
            sub(/[^0-9].*$/, "", value)
            if (value != "") { active = value + 0; seen = 1 }
          } else if (depth == 1 && (key == "filters" || key == "rewrite_filters")) {
            if (window ~ /^[[:space:]]*:[[:space:]]*\[/) filters_depth = 2
          } else if (filters_depth && depth == 3) {
            if (key == "enabled") {
              enabled = (window ~ /^[[:space:]]*:[[:space:]]*true/)
            } else if (key == "rules_count") {
              value = window
              sub(/^[[:space:]]*:[[:space:]]*/, "", value)
              sub(/[^0-9].*$/, "", value)
              count = value + 0
            }
          }
          continue
        }
        if (c == "\"") { quoted = 1; start = i + 1; continue }
        if (c == "{" || c == "[") {
          depth++
          if (c == "{" && filters_depth && depth == 3) { element = 1; enabled = 0; count = 0 }
          continue
        }
        if (c == "}" || c == "]") {
          if (c == "}" && element && depth == 3) {
            if (enabled) total += count
            element = 0
          }
          depth--
          if (depth < 2) filters_depth = 0
        }
      }
      # %.0f keeps very large counts as plain digits on every awk; "print"
      # could switch to exponent notation for a non-integral internal value.
      printf "%.0f\n", (seen ? active : total)
    }'
}

history_text() {
  [ -d "$HISTORY" ] || return 0
  first=1
  for archive in $($BB ls -1t "$HISTORY"/*.tar.gz 2>/dev/null | $BB head -n 3); do
    [ -f "$archive" ] || continue
    key=${archive##*/}; key=${key%.tar.gz}
    count=${key#*-}
    [ "$first" = 1 ] || printf ','
    printf '%s:%s' "$key" "$count"
    first=0
  done
}

read_redirect_state() {
  local redirect_state redirect_rc
  redirect_state=$("$BB" sh "$AGH/scripts/iptables.sh" status-ipv4 2>/dev/null)
  redirect_rc=$?
  # A generic shell/query failure can also exit 1: require both signals.
  case "$redirect_state:$redirect_rc" in
    present:0) redirected=1 ;;
    absent:1) redirected=0 ;;
    *) redirected=unknown ;;
  esac
}

# Strictly read-only: never creates $STATE/watchdog.lock or any other file.
# A legacy AdGuardHome service.sh may hold watchdog.lock after a module update,
# so require both a held lock and the current abp-dns boot marker.
watchdog_running() {
  local lock="$STATE/watchdog.lock" meta="$AGH/run/watchdog.meta" boot_id meta_boot_id
  [ -e "$lock" ] || { printf '0'; return; }
  if "$BB" flock -n "$lock" true 2>/dev/null; then
    printf '0'
    return
  fi
  [ -r "$meta" ] || { printf '0'; return; }
  boot_id=$(cat "${ABP_BOOT_ID_FILE:-/proc/sys/kernel/random/boot_id}" 2>/dev/null | "$BB" tr -d '[:space:]')
  case "$boot_id" in ''|*[!A-Za-z0-9-]*) printf '0'; return ;; esac
  "$BB" grep -Fxq 'engine=abp-dns' "$meta" 2>/dev/null || { printf '0'; return; }
  meta_boot_id=$("$BB" awk -F= '$1 == "boot_id" { sub(/\r$/, "", $2); print $2; exit }' "$meta" 2>/dev/null)
  if [ "$meta_boot_id" = "$boot_id" ]; then printf '1'; else printf '0'; fi
}

# Strictly read-only: prints "tripped|reason" ("0|" when absent/healthy).
read_watchdog_fuse() {
  local fuse="${ABP_WATCHDOG_FUSE_FILE:-$AGH/run/watchdog-fuse.json}" helper="$AGH/bin/adblock-bootstrap" out='' head_json='' reason=''
  [ -r "$fuse" ] || { printf '0|\n'; return 0; }
  if [ -x "$helper" ]; then
    out=$("$helper" watchdog status --state "$fuse" --json 2>/dev/null) || out=''
    case "$out" in '{'*) ;; *) out='' ;; esac
  fi
  [ -n "$out" ] || out=$(cat "$fuse" 2>/dev/null) || { printf '0|\n'; return 0; }
  # Strip stderr_tail before matching so child stderr text cannot spoof state/reason.
  head_json=$(printf '%s' "$out" | "$BB" tr '\r\n' '  ' | "$BB" sed 's/"stderr_tail"[[:space:]]*:.*$//')
  if printf '%s' "$head_json" | "$BB" grep -Eq '"tripped"[[:space:]]*:[[:space:]]*true'; then
    reason=$(printf '%s' "$head_json" | "$BB" sed -n 's/.*"reason"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' | "$BB" head -n 1)
    case "$reason" in ''|*[!A-Za-z0-9._\ -]*) reason=crash_loop ;; esac
    printf '1|%s\n' "$reason"
  else
    printf '0|\n'
  fi
}

classify_dns_health() {
  local proxy_active=0
  case "$vpn_compat_state" in vpn|netproxy_tun|netproxy_ebpf) proxy_active=1 ;; esac
  state=degraded
  if [ "$running" != 1 ]; then health=stopped; state=paused
  elif [ "$listening" != 1 ]; then health=listener_failed
  elif [ "$api_ok" != 0 ]; then health=api_failed
  elif [ "$redirected" = unknown ]; then health=takeover_state_unknown
  elif [ "$takeover" = off ] && [ "$redirected" = 0 ]; then health=takeover_off; state=bypassed
  elif [ "$takeover" = off ]; then health=takeover_cleanup_pending
  elif [ "$takeover" != on ]; then health=takeover_unknown
  elif [ "$proxy_active" = 1 ] && [ "$redirected" = 0 ]; then health=vpn_paused; state=bypassed
  elif [ "$proxy_active" = 1 ]; then health=vpn_compat_error
  elif [ "$vpn_compat_state" = unknown ] && [ "$redirected" = 0 ]; then health=vpn_state_unknown; state=bypassed
  elif [ "$vpn_compat_state" = unknown ] && [ "$redirected" != 0 ]; then health=vpn_compat_error
  elif [ "$vpn_compat_state" = resume_wait ] && [ "$redirected" = 0 ]; then health=vpn_resume_wait; state=bypassed
  elif [ "$vpn_compat_state" = error ]; then health=vpn_compat_error
  elif [ "${wifi_pause:-none}" = wifi ] && [ "$redirected" = 0 ]; then health=wifi_paused; state=bypassed
  elif [ "${wifi_pause:-none}" = wifi ]; then health=wifi_compat_error
  elif [ "${wifi_pause:-none}" = resume_wait ] && [ "$redirected" = 0 ]; then health=wifi_resume_wait; state=bypassed
  elif [ "${wifi_pause:-none}" = error ]; then health=wifi_compat_error
  elif [ "$redirected" != 1 ]; then health=takeover_failed
  else health=active; state=active
  fi
}

status() {
  filter_json='{}'; stats_json='{}'; native_json='{}'
  dns_cache_entries=0
  api_ok=1
  mem_lines=''
  status_tmp=''
  pid_stats=''; pid_redir=''; pid_mem=''; pid_native=''
  pid=''; [ ! -r "$AGH/bin/agh.pid" ] || pid=$(cat "$AGH/bin/agh.pid")
  running=0
  if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null && [ -r "/proc/$pid/cmdline" ] && "$BB" tr '\000' ' ' < "/proc/$pid/cmdline" | "$BB" grep -Fq "$AGH/bin/abp-dns"; then running=1; fi
  if [ "$running" = 1 ]; then
    [ -n "${CURL:-}" ] || CURL=$(abp_find_curl 2>/dev/null) || CURL=''
    if [ -d "$STATE" ] && [ -w "$STATE" ] && mkdir "$STATE/.abp-status.$$" 2>/dev/null; then
      status_tmp="$STATE/.abp-status.$$"
      trap 'rm -rf "$status_tmp"' EXIT INT TERM HUP
      ( api GET /stats 3 > "$status_tmp/stats" 2>/dev/null || printf '{}' > "$status_tmp/stats" ) &
      pid_stats=$!
      (
        rs=$("$BB" sh "$AGH/scripts/iptables.sh" status-ipv4 2>/dev/null)
        rc=$?
        printf '%s:%s\n' "$rs" "$rc" > "$status_tmp/redir"
      ) &
      pid_redir=$!
      ( "$BB" sh "$AGH/scripts/memory.sh" quick "$pid" | "$BB" sed 's/^mem_rss/dns_rss/;s/^mem_pss/dns_pss/;s/^mem_/dns_mem_/' > "$status_tmp/mem" 2>/dev/null ) &
      pid_mem=$!
      ( native_api /status 4 > "$status_tmp/native" 2>/dev/null || printf '{}' > "$status_tmp/native" ) &
      pid_native=$!
      filter_json=$(api GET /filtering/status 4) && api_ok=0 || filter_json='{}'
    else
      filter_json=$(api GET /filtering/status 4) && api_ok=0 || filter_json='{}'
      stats_json=$(api GET /stats 3) || stats_json='{}'
      native_json=$(native_api /status 4 2>/dev/null) || native_json='{}'
    fi
  fi
  listening_udp=0; is_protocol_listening '/proc/net/udp /proc/net/udp6' 07 && listening_udp=1
  listening_tcp=0; is_protocol_listening '/proc/net/tcp /proc/net/tcp6' 0A && listening_tcp=1
  listening=0; [ "$listening_udp" = 1 ] && [ "$listening_tcp" = 1 ] && listening=1
  if [ -n "$pid_redir" ]; then
    wait "$pid_redir" 2>/dev/null || true
    case "$(cat "$status_tmp/redir" 2>/dev/null)" in
      present:0) redirected=1 ;;
      absent:1) redirected=0 ;;
      *) redirected=unknown ;;
    esac
  else
    read_redirect_state
  fi
  if [ -n "$pid_stats" ]; then
    wait "$pid_stats" 2>/dev/null || true
    stats_json=$(cat "$status_tmp/stats" 2>/dev/null)
    [ -n "$stats_json" ] || stats_json='{}'
  fi
  if [ -n "$pid_native" ]; then
    wait "$pid_native" 2>/dev/null || true
    native_json=$(cat "$status_tmp/native" 2>/dev/null)
  fi
  dns_cache_entries=$(json_cache_entries "$native_json") || dns_cache_entries=0
  case "$dns_cache_entries" in ''|*[!0-9]*) dns_cache_entries=0 ;; esac
  takeover=$(cat "$STATE/dns-takeover" 2>/dev/null); case "$takeover" in on|off) ;; *) takeover=unknown ;; esac
  vpn_compat=$(cat "$STATE/vpn-compat" 2>/dev/null); case "$vpn_compat" in on|off) ;; *) vpn_compat=off ;; esac
  vpn_compat_state=$(cat "$STATE/vpn-compat-state" 2>/dev/null); case "$vpn_compat_state" in vpn|netproxy_tun|netproxy_ebpf|unknown|resume_wait|error) ;; *) vpn_compat_state=none ;; esac
  wifi_pause=$(cat "${ABP_WIFI_PAUSE_FILE:-$AGH/run/wifi-pause}" 2>/dev/null); case "$wifi_pause" in wifi|resume_wait|error) ;; *) wifi_pause=none ;; esac
  classify_dns_health
  mode=$(cat "$STATE/blocking-mode" 2>/dev/null); case "$mode" in light|balanced|strict) ;; *) mode=balanced ;; esac
  auto=$(cat "$STATE/auto-update" 2>/dev/null); case "$auto" in on|off) ;; *) auto=on ;; esac
  last_update=$(cat "$STATE/last-update" 2>/dev/null); case "$last_update" in ''|*[!0-9]*) last_update=0 ;; esac
  # Native updates replace the executable without notifying the module.
  core_binary="$AGH/bin/abp-dns"
  core_id=$("$BB" stat -c '%d:%i:%s:%Y:%Z' "$core_binary" 2>/dev/null)
  version_cache="$STATE/engine-version"
  version=''
  if [ -n "$core_id" ] && [ -r "$version_cache" ]; then
    {
      IFS= read -r cached_id
      if [ "$cached_id" = "$core_id" ]; then IFS= read -r version; fi
    } < "$version_cache"
  fi
  if [ -z "$version" ]; then
    version=$("$core_binary" --version 2>/dev/null | "$BB" head -n 1 | "$BB" tr -d '\r')
    if [ -n "$core_id" ] && [ -n "$version" ]; then
      printf '%s\n%s\n' "$core_id" "$version" > "$version_cache.tmp.$$" &&
        mv -f "$version_cache.tmp.$$" "$version_cache"
    fi
  fi
  [ -n "$version" ] || version=unknown
  # Present the engine under its product name instead of the binary name.
  case "$version" in 'abp-dns '*) version="AdBlockPro DNS ${version#abp-dns }" ;; abp-dns*) version="AdBlockPro DNS" ;; esac
  module_version=$($BB grep '^version=' "$MODDIR/module.prop" | $BB cut -d= -f2-)
  [ -n "$module_version" ] || module_version=unknown
  module_source_urls=''
  module_source_map=''
  if [ -r "$STATE/sources-applied.txt" ]; then
    module_source_urls=$($BB awk 'NF { printf "%s%s", separator, $0; separator="|" }' "$STATE/sources-applied.txt")
    while IFS= read -r source_url; do
      [ -n "$source_url" ] || continue
      mapped_filter=$(source_file "$source_url")
      [ -z "$module_source_map" ] || module_source_map="$module_source_map|"
      module_source_map="$module_source_map$source_url$(printf '\t')$mapped_filter"
    done < "$STATE/sources-applied.txt"
  fi
  count=0
  [ "$api_ok" -ne 0 ] || count=$(rules_count "$filter_json")
  filtering_enabled=$(printf '%s' "$filter_json" | json_top_bool enabled)
  case "$filtering_enabled" in true|false) ;; *) filtering_enabled=unknown ;; esac
  autostart=$(cat "$STATE/autostart" 2>/dev/null); case "$autostart" in on|off) ;; *) autostart=on ;; esac
  # Unlike the state files above, the notice switch lives in settings.conf so a
  # backup keeps it; an absent key (older install) means enabled.
  notice_setting=$(printf '%s' "${notice_enabled-}" | "$BB" tr -d '[:space:]"' | "$BB" tr 'A-Z' 'a-z')
  case "$notice_setting" in off|no|false|0|disabled) notice_setting=off ;; *) notice_setting=on ;; esac
  printf 'state=%s blocked=%s mode=%s\n' "$state" "$count" "$mode"
  printf 'filtering_enabled=%s\ndns_takeover=%s\nvpn_compat=%s\nvpn_compat_state=%s\nwifi_pause=%s\nautostart=%s\nnotice_enabled=%s\n' "$filtering_enabled" "$takeover" "$vpn_compat" "$vpn_compat_state" "$wifi_pause" "$autostart" "$notice_setting"
  printf 'device_brand=%s\n' "$(device_brand)"
  printf 'dns_core_running=%s\ndns_health=%s\ndns_cache_entries=%s\n' "$running" "$health" "$dns_cache_entries"
  printf 'watchdog_running=%s\n' "$(watchdog_running)"
  fuse_info=$(read_watchdog_fuse)
  printf 'watchdog_tripped=%s\nwatchdog_fuse_reason=%s\n' "${fuse_info%%|*}" "${fuse_info#*|}"
  [ "$running" = 1 ] || pid=''
  if [ -n "$pid_mem" ]; then
    wait "$pid_mem" 2>/dev/null || true
    cat "$status_tmp/mem" 2>/dev/null
  else
    "$BB" sh "$AGH/scripts/memory.sh" quick "$pid" | "$BB" sed 's/^mem_rss/dns_rss/;s/^mem_pss/dns_pss/;s/^mem_/dns_mem_/'
  fi
  if [ -n "$status_tmp" ]; then
    rm -rf "$status_tmp"
    trap - EXIT INT TERM HUP
  fi
  printf 'module=version=%s / %s\nupdate_due=no\nauto_update=%s\nlast_update=%s\n' "$module_version" "$version" "$auto" "$last_update"
  printf 'history=%s\n' "$(history_text)"
  printf 'module_source_urls=%s\n' "$module_source_urls"
  printf 'module_source_map=%s\n' "$module_source_map"
  printf 'dns_filter_json=%s\n' "$(printf '%s' "$filter_json" | $BB tr '\r\n' '  ')"
  printf 'dns_stats_json=%s\n' "$(printf '%s' "$stats_json" | $BB tr '\r\n' '  ')"
  printf 'dns_listener=%s\ndns_listener_udp=%s\ndns_listener_tcp=%s\ndns_redirect=%s\n' "$listening" "$listening_udp" "$listening_tcp" "$redirected"
  # Per-app TPROXY preference plus a live kernel capability probe. The WebUI
  # disables the switch unless tproxy_supported=1 so it can never advertise a
  # mode the kernel would silently downgrade.
  per_app_tproxy_setting=$(printf '%s' "${per_app_tproxy:-off}" | "$BB" tr -d '[:space:]"')
  case "$per_app_tproxy_setting" in on|off) ;; *) per_app_tproxy_setting=off ;; esac
  per_app_dns_setting=$(printf '%s' "${per_app_dns_mode:-redirect}" | "$BB" tr -d '[:space:]"')
  case "$per_app_dns_setting" in tproxy|redirect) ;; *) per_app_dns_setting=redirect ;; esac
  tproxy_supported=0
  # The netlink probe mutates the policy rule table, so cache the result until
  # the core binary changes instead of probing on every refresh.
  cap_cache="$STATE/tproxy-capability"
  cap_key="$core_id"
  cap_cached=0
  if [ -n "$core_id" ] && [ -r "$cap_cache" ]; then
    {
      IFS= read -r cached_cap_key
      IFS= read -r cached_cap
    } < "$cap_cache"
    if [ "$cached_cap_key" = "$cap_key" ]; then
      case "$cached_cap" in 0|1) tproxy_supported=$cached_cap; cap_cached=1 ;; esac
    fi
  fi
  if [ "$cap_cached" != 1 ]; then
    tproxy_supported=0
    if [ -x "$AGH/bin/abp-dns" ] &&
      "$AGH/bin/abp-dns" -probe-netlink-rule >/dev/null 2>&1; then tproxy_supported=1; fi
    if [ -n "$core_id" ]; then
      printf '%s\n%s\n' "$cap_key" "$tproxy_supported" > "$cap_cache.tmp.$$" 2>/dev/null &&
        mv -f "$cap_cache.tmp.$$" "$cap_cache" 2>/dev/null || rm -f "$cap_cache.tmp.$$"
    fi
  fi
  printf 'per_app_tproxy=%s\nper_app_dns_mode=%s\ntproxy_supported=%s\n' "$per_app_tproxy_setting" "$per_app_dns_setting" "$tproxy_supported"
  # SNI observation capability is kernel state; cache it per boot so the 30s
  # status poll never rebuilds a probe chain repeatedly.
  sni_supported=0
  sni_cap_cache="$STATE/sni-capability"
  sni_boot_id=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)
  case "$sni_boot_id" in ''|*[!A-Za-z0-9._-]*) sni_boot_id=unknown ;; esac
  sni_cached=0
  if [ -r "$sni_cap_cache" ]; then
    {
      IFS= read -r sni_cached_key
      IFS= read -r sni_cached_value
    } < "$sni_cap_cache"
    if [ "$sni_cached_key" = "$sni_boot_id" ]; then
      case "$sni_cached_value" in 0|1) sni_supported=$sni_cached_value; sni_cached=1 ;; esac
    fi
  fi
  if [ "$sni_cached" != 1 ]; then
    sni_supported=0
    "$BB" sh "$AGH/scripts/iptables.sh" sni-capable >/dev/null 2>&1 && sni_supported=1
    printf '%s\n%s\n' "$sni_boot_id" "$sni_supported" > "$sni_cap_cache.tmp.$$" 2>/dev/null &&
      mv -f "$sni_cap_cache.tmp.$$" "$sni_cap_cache" 2>/dev/null || rm -f "$sni_cap_cache.tmp.$$"
  fi
  printf 'sni_supported=%s\n' "$sni_supported"
  sni_block_supported=0
  sni_block_cap_cache="$STATE/sni-block-capability"
  sni_block_cached=0
  if [ -r "$sni_block_cap_cache" ]; then
    {
      IFS= read -r sni_block_cached_key
      IFS= read -r sni_block_cached_value
    } < "$sni_block_cap_cache"
    if [ "$sni_block_cached_key" = "$sni_boot_id" ]; then
      case "$sni_block_cached_value" in 0|1) sni_block_supported=$sni_block_cached_value; sni_block_cached=1 ;; esac
    fi
  fi
  if [ "$sni_block_cached" != 1 ]; then
    sni_block_supported=0
    "$BB" sh "$AGH/scripts/iptables.sh" sni-block-capable >/dev/null 2>&1 && sni_block_supported=1
    printf '%s\n%s\n' "$sni_boot_id" "$sni_block_supported" > "$sni_block_cap_cache.tmp.$$" 2>/dev/null &&
      mv -f "$sni_block_cap_cache.tmp.$$" "$sni_block_cap_cache" 2>/dev/null || rm -f "$sni_block_cap_cache.tmp.$$"
  fi
  sni_block_setting=$(printf '%s' "${sni_block:-off}" | "$BB" tr -d '[:space:]"' | "$BB" tr 'A-Z' 'a-z')
  case "$sni_block_setting" in on) sni_block_setting=on ;; *) sni_block_setting=off ;; esac
  printf 'sni_block_supported=%s\nsni_block=%s\n' "$sni_block_supported" "$sni_block_setting"
  printf 'private_dns_mode=%s\n' "$(read_private_dns_mode)"
  httpdns_setting=$(printf '%s' "${block_httpdns:-off}" | "$BB" tr -d '[:space:]"' | "$BB" tr 'A-Z' 'a-z')
  case "$httpdns_setting" in on) httpdns_setting=on ;; *) httpdns_setting=off ;; esac
  printf 'block_httpdns=%s\n' "$httpdns_setting"
  case "${enable_ipv6_dns:-false}:${block_ipv6_dns:-false}" in
    true:true) ipv6_dns_mode=block ;;
    true:*) ipv6_dns_mode=redirect ;;
    *) ipv6_dns_mode=off ;;
  esac
  printf 'ipv6_dns_mode=%s\n' "$ipv6_dns_mode"
}

save_snapshot() {
  filter_json=$(api GET /filtering/status) || return 1
  count=$(rules_count "$filter_json")
  stamp=$(date '+%Y%m%d%H%M%S')
  key="$stamp-$count"
  stage="$HISTORY/.stage.$$"
  # $stage/bin must exist before the userfilters copy below: cp -R cannot
  # create the parent of its destination.
  abp_mkdir_p "$stage" "$stage/state" "$stage/bin" || return 1
  cp "$AGH/abp-dns.json" "$stage/abp-dns.json" || { rm -rf "$stage"; return 1; }
  [ ! -d "$AGH/dns-cache" ] || cp -R "$AGH/dns-cache" "$stage/dns-cache" || { rm -rf "$stage"; return 1; }
  [ ! -d "$AGH/bin/userfilters" ] || cp -R "$AGH/bin/userfilters" "$stage/bin/userfilters" || { rm -rf "$stage"; return 1; }
  for file in sources-v2.txt rewrite-sources.txt source-names.tsv removed-sources.txt sources-pending-add.txt sources-pending-replace.tsv sources-pending-remove.txt sources-local-v2 sources.txt custom-sources.txt disabled-sources.txt sources-applied.txt user-filter-applied shared-app-domains.txt blocking-mode blacklist.txt whitelist.txt auto-update last-update; do
    [ ! -f "$STATE/$file" ] || cp "$STATE/$file" "$stage/state/$file" || { rm -rf "$stage"; return 1; }
  done
  [ ! -f "$STATE/profiles-initialized" ] || cp "$STATE/profiles-initialized" "$stage/state/profiles-initialized" || { rm -rf "$stage"; return 1; }
  [ ! -d "$STATE/profiles" ] || cp -R "$STATE/profiles" "$stage/state/profiles" || { rm -rf "$stage"; return 1; }
  abp_mkdir_p "$HISTORY" || { rm -rf "$stage"; return 1; }
  tar -czf "$HISTORY/$key.tar.gz" -C "$stage" . || { rm -rf "$stage"; return 1; }
  rm -rf "$stage"
  LAST_SNAPSHOT=$key
  old=$($BB ls -1t "$HISTORY"/*.tar.gz 2>/dev/null | $BB tail -n +4)
  [ -z "$old" ] || printf '%s\n' "$old" | while IFS= read -r file; do [ -z "$file" ] || rm -f "$file"; done
}

# Older snapshots can predate abp-dns.json and only carry the archived AdGuard
# Home YAML. Rebuild the JSON before the resolver starts, so a rollback never
# leaves the module with a yaml-only configuration. The migration is idempotent:
# an existing abp-dns.json is never modified.
migrate_restored_snapshot() {
  snapshot_dir=$1
  [ ! -s "$snapshot_dir/abp-dns.json" ] || return 0
  snapshot_legacy=''
  for snapshot_candidate in "$snapshot_dir/AdGuardHome.yaml" "$snapshot_dir/bin/AdGuardHome.yaml"; do
    [ ! -s "$snapshot_candidate" ] || { snapshot_legacy=$snapshot_candidate; break; }
  done
  [ -n "$snapshot_legacy" ] || return 0
  [ -x "$AGH/bin/abp-dns" ] || return 1
  snapshot_legacy_cache=''
  for snapshot_candidate in "$snapshot_dir/bin/data/filters" "$snapshot_dir/data/filters"; do
    [ ! -d "$snapshot_candidate" ] || { snapshot_legacy_cache=$snapshot_candidate; break; }
  done
  if [ -n "$snapshot_legacy_cache" ]; then
    snapshot_migrated=$("$AGH/bin/abp-dns" -migrate-legacy -legacy-yaml "$snapshot_legacy" \
      -legacy-cache "$snapshot_legacy_cache" -seed-defaults \
      -cache-dir "$AGH/dns-cache" -cache-out "$snapshot_dir/dns-cache" \
      -config "$snapshot_dir/abp-dns.json" -listen "127.0.0.1:$redir_port" \
      -control-listen 127.0.0.1:3000 2>&1)
  else
    snapshot_migrated=$("$AGH/bin/abp-dns" -migrate-legacy -legacy-yaml "$snapshot_legacy" \
      -seed-defaults -cache-dir "$AGH/dns-cache" -cache-out "$snapshot_dir/dns-cache" \
      -config "$snapshot_dir/abp-dns.json" -listen "127.0.0.1:$redir_port" \
      -control-listen 127.0.0.1:3000 2>&1)
  fi
  snapshot_migrated_status=$?
  [ "$snapshot_migrated_status" -eq 0 ] || return 1
  # Keep the diagnostic output (unmappable legacy fields) in the history log.
  [ -z "$snapshot_migrated" ] ||
    abp_append_history "$AGH/history.log" line "$(printf '%s [旧快照迁移] %s' "$(date '+%Y-%m-%d %H:%M:%S')" "$snapshot_migrated")" || true
  [ -s "$snapshot_dir/abp-dns.json" ]
}

restore_snapshot() {
  key=$1
  archive="$HISTORY/$key.tar.gz"
  [ -f "$archive" ] || { echo '[!] Snapshot not found.' >&2; return 1; }
  restore="$HISTORY/.restore.$$"
  abp_mkdir_p "$restore" || return 1
  tar -xzf "$archive" -C "$restore" || { rm -rf "$restore"; return 1; }
  if ! migrate_restored_snapshot "$restore"; then
    rm -rf "$restore"
    echo '[!] 旧快照缺少 abp-dns 配置且迁移失败；回滚中止，现有配置未更改。' >&2
    return 1
  fi
  [ -s "$restore/abp-dns.json" ] || {
    rm -rf "$restore"
    echo '[!] 快照缺少 abp-dns 配置；回滚中止。' >&2
    return 1
  }
  # Never overwrite a live resolver's configuration if safe stop failed.
  "$AGH/scripts/tool.sh" stop || { rm -rf "$restore"; echo '[!] Cannot stop DNS safely; rollback aborted.' >&2; return 1; }
  cp "$restore/abp-dns.json" "$AGH/abp-dns.json" || { rm -rf "$restore"; return 1; }
  rm -rf "$AGH/dns-cache" "$AGH/bin/userfilters"
  [ ! -d "$restore/dns-cache" ] || cp -R "$restore/dns-cache" "$AGH/dns-cache" || { rm -rf "$restore"; return 1; }
  [ ! -d "$restore/bin/userfilters" ] || cp -R "$restore/bin/userfilters" "$AGH/bin/userfilters" || { rm -rf "$restore"; return 1; }
  for file in sources-v2.txt rewrite-sources.txt source-names.tsv removed-sources.txt sources-pending-add.txt sources-pending-replace.tsv sources-pending-remove.txt sources-local-v2 sources.txt custom-sources.txt disabled-sources.txt sources-applied.txt user-filter-applied shared-app-domains.txt blocking-mode blacklist.txt whitelist.txt auto-update last-update; do
    rm -f "$STATE/$file"
    [ ! -f "$restore/state/$file" ] || cp "$restore/state/$file" "$STATE/$file" || { rm -rf "$restore"; return 1; }
  done
  rm -f "$STATE/profiles-initialized"
  [ ! -f "$restore/state/profiles-initialized" ] || cp "$restore/state/profiles-initialized" "$STATE/profiles-initialized" || { rm -rf "$restore"; return 1; }
  rm -rf "$STATE/profiles"
  [ ! -d "$restore/state/profiles" ] || cp -R "$restore/state/profiles" "$STATE/profiles" || { rm -rf "$restore"; return 1; }
  rm -rf "$restore"
  "$AGH/scripts/tool.sh" start
}

update_failed() {
  message=$1
  printf '%s\n' "$message" >&2
  if [ "${AUTO_UPDATE:-0}" = 1 ] && { [ -f "$MODDIR/disable" ] || [ -f "$MODDIR/remove" ] ||
     ! is_our_process "$(cat "$AGH/bin/agh.pid" 2>/dev/null)"; }; then
    echo '[提醒] 自动更新期间核心已停止或模块已禁用；保留规则快照，不自动重启核心。' >&2
    return 1
  fi
  if [ -n "${LAST_SNAPSHOT:-}" ]; then
    echo '[恢复] 更新未完成，正在恢复更新前的规则与配置。' >&2
    restore_snapshot "$LAST_SNAPSHOT" || { echo '[!] 自动恢复失败；请从规则管理中手动恢复历史版本。' >&2; return 1; }
    echo '[恢复] 已恢复更新前的规则与配置。' >&2
  fi
  return 1
}

source_name() {
  custom_name=''
  [ ! -f "$STATE/source-names.tsv" ] || custom_name=$($BB awk -F '\t' -v url="$1" '$1==url { print substr($0,index($0,"\t")+1); exit }' "$STATE/source-names.tsv")
  [ -z "$custom_name" ] || { printf '%s' "$custom_name"; return; }
  case "$1" in
    https://edgeone.gh-proxy.org/https://raw.githubusercontent.com/lingeringsound/10007_auto/master/reward) printf '10007 保留广告奖励（EdgeOne）' ;;
    https://lingeringsound.github.io/10007_auto/reward|https://cdn.jsdelivr.net/gh/lingeringsound/10007_auto@master/reward|https://gcore.jsdelivr.net/gh/lingeringsound/10007_auto@master/reward|https://raw.githubusercontent.com/lingeringsound/10007_auto/master/reward) printf '10007 保留广告奖励' ;;
    https://lingeringsound.github.io/10007_auto/adb.txt|https://cdn.jsdelivr.net/gh/lingeringsound/10007_auto@master/adb.txt|https://gcore.jsdelivr.net/gh/lingeringsound/10007_auto@master/adb.txt) printf '10007 基础广告规则' ;;
    https://raw.githubusercontent.com/lingeringsound/10007_auto/master/adb.txt) printf '10007 基础广告规则' ;;
    https://cdn.uura.cn/AWAvenue/AWAvenue-Ads-Rule.txt) printf '秋风 AdGuard 全规则' ;;
    https://script.cx.ms/awavenue/AWAvenue-Ads-Rule-Adguard.txt) printf '秋风 AdGuard 全规则（CXPLAY 镜像）' ;;
    https://gcore.jsdelivr.net/gh/TG-Twilight/AWAvenue-Ads-Rule@main/AWAvenue-Ads-Rule.txt) printf '秋风 AdGuard 全规则' ;;
    https://raw.githubusercontent.com/TG-Twilight/AWAvenue-Ads-Rule/main/AWAvenue-Ads-Rule.txt) printf '秋风广告规则' ;;
    https://raw.githubusercontent.com/TG-Twilight/AWAvenue-Ads-Rule/main/Filters/AWAvenue-Ads-Rule-Adguard-Only.Ads.txt) printf '秋风纯广告' ;;
    https://anti-ad.net/easylist.txt) printf 'anti-AD EasyList' ;;
    https://adguardteam.github.io/HostlistsRegistry/assets/filter_29.txt) printf 'AdRules DNS' ;;
    https://adguardteam.github.io/AdGuardSDNSFilter/Filters/filter.txt) printf 'AdGuard DNS' ;;
    shared) printf '共享抓包规则' ;;
    https://gcore.jsdelivr.net/gh/8680/GOODBYEADS@master/data/rules/dns.txt|https://ghfast.top/raw.githubusercontent.com/8680/GOODBYEADS/master/data/rules/dns.txt|https://raw.githubusercontent.com/8680/GOODBYEADS/master/data/rules/dns.txt) printf 'GOODBYEADS DNS（含配套放行）' ;;
    *) host=${1#https://}; host=${host%%/*}; printf '%s' "$host" ;;
  esac
}
source_mirror_urls() {
  case "$1" in
    https://anti-ad.net/easylist.txt)
      printf '%s\n' 'https://gcore.jsdelivr.net/gh/privacy-protection-tools/anti-AD@master/anti-ad-easylist.txt' 'https://cdn.jsdelivr.net/gh/privacy-protection-tools/anti-AD@master/anti-ad-easylist.txt' 'https://raw.githubusercontent.com/privacy-protection-tools/anti-AD/master/anti-ad-easylist.txt' ;;
    https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/light.txt)
      printf '%s\n' 'https://gcore.jsdelivr.net/gh/hagezi/dns-blocklists@main/adblock/light.txt' 'https://cdn.jsdelivr.net/gh/hagezi/dns-blocklists@main/adblock/light.txt' ;;
    https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/pro.mini.txt)
      printf '%s\n' 'https://gcore.jsdelivr.net/gh/hagezi/dns-blocklists@main/adblock/pro.mini.txt' ;;
    https://gcore.jsdelivr.net/gh/8680/GOODBYEADS@master/data/rules/dns.txt|https://gcore.jsdelivr.net/gh/8680/GOODBYEADS@master/data/rules/allow.txt)
      printf '%s\n' "https://edgeone.gh-proxy.org/https://raw.githubusercontent.com/8680/GOODBYEADS/master/data/rules/${1##*/}" "https://cdn.jsdelivr.net/gh/8680/GOODBYEADS@master/data/rules/${1##*/}" "https://raw.githubusercontent.com/8680/GOODBYEADS/master/data/rules/${1##*/}" ;;
    https://ghfast.top/raw.githubusercontent.com/8680/GOODBYEADS/master/data/rules/dns.txt|https://ghfast.top/raw.githubusercontent.com/8680/GOODBYEADS/master/data/rules/allow.txt)
      printf '%s\n' "https://${1#https://ghfast.top/}" "https://gcore.jsdelivr.net/gh/8680/GOODBYEADS@master/data/rules/${1##*/}" "https://cdn.jsdelivr.net/gh/8680/GOODBYEADS@master/data/rules/${1##*/}" ;;
    https://raw.githubusercontent.com/8680/GOODBYEADS/master/data/rules/dns.txt|https://raw.githubusercontent.com/8680/GOODBYEADS/master/data/rules/allow.txt)
      printf '%s\n' "https://gcore.jsdelivr.net/gh/8680/GOODBYEADS@master/data/rules/${1##*/}" "https://edgeone.gh-proxy.org/${1}" "https://cdn.jsdelivr.net/gh/8680/GOODBYEADS@master/data/rules/${1##*/}" ;;
    https://edgeone.gh-proxy.org/https://raw.githubusercontent.com/lingeringsound/10007_auto/master/reward)
      printf '%s\n' 'https://lingeringsound.github.io/10007_auto/reward' 'https://cdn.jsdelivr.net/gh/lingeringsound/10007_auto@master/reward' 'https://raw.githubusercontent.com/lingeringsound/10007_auto/master/reward' 'https://gcore.jsdelivr.net/gh/lingeringsound/10007_auto@master/reward' ;;
    https://lingeringsound.github.io/10007_auto/reward)
      printf '%s\n' 'https://edgeone.gh-proxy.org/https://raw.githubusercontent.com/lingeringsound/10007_auto/master/reward' 'https://cdn.jsdelivr.net/gh/lingeringsound/10007_auto@master/reward' 'https://raw.githubusercontent.com/lingeringsound/10007_auto/master/reward' 'https://gcore.jsdelivr.net/gh/lingeringsound/10007_auto@master/reward' ;;
    https://gcore.jsdelivr.net/gh/lingeringsound/10007_auto@master/reward)
      printf '%s\n' 'https://edgeone.gh-proxy.org/https://raw.githubusercontent.com/lingeringsound/10007_auto/master/reward' 'https://lingeringsound.github.io/10007_auto/reward' 'https://cdn.jsdelivr.net/gh/lingeringsound/10007_auto@master/reward' 'https://raw.githubusercontent.com/lingeringsound/10007_auto/master/reward' 'https://gcore.jsdelivr.net/gh/lingeringsound/10007_auto@master/reward' ;;
    https://lingeringsound.github.io/10007_auto/adb.txt)
      printf '%s\n' 'https://cdn.jsdelivr.net/gh/lingeringsound/10007_auto@master/adb.txt' 'https://raw.githubusercontent.com/lingeringsound/10007_auto/master/adb.txt' 'https://gcore.jsdelivr.net/gh/lingeringsound/10007_auto@master/adb.txt' ;;
    https://cdn.jsdelivr.net/gh/lingeringsound/10007_auto@master/adb.txt)
      printf '%s\n' 'https://lingeringsound.github.io/10007_auto/adb.txt' 'https://raw.githubusercontent.com/lingeringsound/10007_auto/master/adb.txt' 'https://gcore.jsdelivr.net/gh/lingeringsound/10007_auto@master/adb.txt' ;;
    https://raw.githubusercontent.com/lingeringsound/10007_auto/master/adb.txt|https://gcore.jsdelivr.net/gh/lingeringsound/10007_auto@master/adb.txt)
      printf '%s\n' 'https://lingeringsound.github.io/10007_auto/adb.txt' 'https://cdn.jsdelivr.net/gh/lingeringsound/10007_auto@master/adb.txt' ;;
    https://cdn.jsdelivr.net/gh/lingeringsound/10007_auto@master/reward)
      printf '%s\n' 'https://raw.githubusercontent.com/lingeringsound/10007_auto/master/reward' 'https://gcore.jsdelivr.net/gh/lingeringsound/10007_auto@master/reward' ;;
    https://raw.githubusercontent.com/lingeringsound/10007_auto/master/reward)
      printf '%s\n' 'https://cdn.jsdelivr.net/gh/lingeringsound/10007_auto@master/reward' 'https://gcore.jsdelivr.net/gh/lingeringsound/10007_auto@master/reward' ;;
    https://cdn.uura.cn/AWAvenue/AWAvenue-Ads-Rule.txt)
      printf '%s\n' 'https://script.cx.ms/awavenue/AWAvenue-Ads-Rule-Adguard.txt' 'https://gcore.jsdelivr.net/gh/TG-Twilight/AWAvenue-Ads-Rule@main/AWAvenue-Ads-Rule.txt' 'https://raw.githubusercontent.com/TG-Twilight/AWAvenue-Ads-Rule/main/AWAvenue-Ads-Rule.txt' 'https://ghfast.top/https://raw.githubusercontent.com/TG-Twilight/AWAvenue-Ads-Rule/main/AWAvenue-Ads-Rule.txt' ;;
    https://script.cx.ms/awavenue/AWAvenue-Ads-Rule-Adguard.txt)
      printf '%s\n' 'https://cdn.uura.cn/AWAvenue/AWAvenue-Ads-Rule.txt' 'https://gcore.jsdelivr.net/gh/TG-Twilight/AWAvenue-Ads-Rule@main/AWAvenue-Ads-Rule.txt' 'https://raw.githubusercontent.com/TG-Twilight/AWAvenue-Ads-Rule/main/AWAvenue-Ads-Rule.txt' 'https://ghfast.top/https://raw.githubusercontent.com/TG-Twilight/AWAvenue-Ads-Rule/main/AWAvenue-Ads-Rule.txt' ;;
    https://gcore.jsdelivr.net/gh/TG-Twilight/AWAvenue-Ads-Rule@main/AWAvenue-Ads-Rule.txt)
      printf '%s\n' 'https://script.cx.ms/awavenue/AWAvenue-Ads-Rule-Adguard.txt' 'https://cdn.uura.cn/AWAvenue/AWAvenue-Ads-Rule.txt' 'https://raw.githubusercontent.com/TG-Twilight/AWAvenue-Ads-Rule/main/AWAvenue-Ads-Rule.txt' ;;
    https://raw.githubusercontent.com/TG-Twilight/AWAvenue-Ads-Rule/main/AWAvenue-Ads-Rule.txt)
      printf '%s\n' 'https://script.cx.ms/awavenue/AWAvenue-Ads-Rule-Adguard.txt' 'https://cdn.uura.cn/AWAvenue/AWAvenue-Ads-Rule.txt' 'https://gcore.jsdelivr.net/gh/TG-Twilight/AWAvenue-Ads-Rule@main/AWAvenue-Ads-Rule.txt' ;;
    https://raw.githubusercontent.com/TG-Twilight/AWAvenue-Ads-Rule/main/Filters/AWAvenue-Ads-Rule-Adguard-Only.Ads.txt)
      printf 'https://gcore.jsdelivr.net/gh/TG-Twilight/AWAvenue-Ads-Rule@main/Filters/AWAvenue-Ads-Rule-Adguard-Only.Ads.txt' ;;
    https://adguardteam.github.io/AdGuardSDNSFilter/Filters/filter.txt)
      printf '%s\n' 'https://gcore.jsdelivr.net/gh/AdguardTeam/AdGuardSDNSFilter@gh-pages/Filters/filter.txt' 'https://raw.githubusercontent.com/AdguardTeam/AdGuardSDNSFilter/gh-pages/Filters/filter.txt' ;;
    *) return 1 ;;
  esac
}
source_cache_key() {
  key=$(printf '%s' "$1" | "$BB" sha256sum 2>/dev/null | "$BB" awk '{print $1}')
  case "$key" in ''|*[!a-fA-F0-9]*) key=$(printf '%s' "$1" | cksum | "$BB" awk '{print $1 "-" $2}') ;; esac
  printf '%s' "$key"
}
source_file() {
  if [ "$1" = shared ]; then printf '%s' "$SHARED_FILTER"; return; fi
  key=$(source_cache_key "$1")
  printf '%s/adblock-pro-source-%s.txt' "$AGH/bin/userfilters" "$key"
}

# Normalized device brand (lowercase ASCII) used to match brand-tagged catalog
# recommendations. Falls back to the manufacturer and never fails.
device_brand() {
  brand=$("$BB" getprop ro.product.brand 2>/dev/null)
  brand=$(printf '%s' "$brand" | "$BB" tr '[:upper:]' '[:lower:]' | "$BB" tr -cd 'a-z0-9')
  if [ -z "$brand" ]; then
    brand=$("$BB" getprop ro.product.manufacturer 2>/dev/null)
    brand=$(printf '%s' "$brand" | "$BB" tr '[:upper:]' '[:lower:]' | "$BB" tr -cd 'a-z0-9')
  fi
  [ -n "$brand" ] || brand=unknown
  printf '%s' "$brand"
}

remove_line() {
  remove_line_file=$1; remove_line_value=$2
  [ -f "$remove_line_file" ] || return 0
  remove_line_tmp="$remove_line_file.tmp.$$"
  "$BB" grep -Fvx "$remove_line_value" "$remove_line_file" > "$remove_line_tmp"
  remove_line_rc=$?
  [ "$remove_line_rc" -le 1 ] || { rm -f "$remove_line_tmp"; return 1; }
  chmod 600 "$remove_line_tmp" && mv "$remove_line_tmp" "$remove_line_file"
}
post_remove_source() {
  local remove_url=$1 remove_list=${2:-block} status_file="$STATE/.filter-status-remove.$$" body result post_rc check_rc
  body=$("$BOOTSTRAP" filtering-remove-body "$remove_url" "$remove_list") || return 1
  result=$(api POST /filtering/remove_url "$body" 8 2>&1)
  post_rc=$?
  api GET /filtering/status 8 > "$status_file" || { printf '%s\n' "$result" >&2; rm -f "$status_file"; return 1; }
  "$BOOTSTRAP" filtering-check-status < "$status_file" >/dev/null || { rm -f "$status_file"; return 1; }
  filtering_set_body "$status_file" "$remove_url" "$remove_list" refresh >/dev/null 2>&1
  check_rc=$?
  rm -f "$status_file"
  case "$check_rc" in
    3) return 0 ;;
    0) [ "$post_rc" -ne 0 ] && printf '%s\n' "$result" >&2; return 1 ;;
    *) printf '[!] Unable to verify whether abp-dns removed the subscription.\n' >&2; return 1 ;;
  esac
}
filtering_set_body() {
  local filtering_status_file=$1 filtering_target_url=$2 filtering_target_list=$3 filtering_field=$4 filtering_value=${5-}
  if [ "$filtering_field" = refresh ]; then
    "$BOOTSTRAP" filtering-set-body "$filtering_target_url" "$filtering_target_list" refresh < "$filtering_status_file"
  else
    "$BOOTSTRAP" filtering-set-body "$filtering_target_url" "$filtering_target_list" "$filtering_field" "$filtering_value" < "$filtering_status_file"
  fi
}
filtering_is_enabled() {
  local filtering_status_file=$1 filtering_target_url=$2 filtering_target_list=$3
  "$BOOTSTRAP" filtering-is-enabled "$filtering_target_url" "$filtering_target_list" < "$filtering_status_file"
}
post_filtering_set() {
  local status_file=$1 url=$2 list=$3 field=$4 value=${5-} body
  body=$(filtering_set_body "$status_file" "$url" "$list" "$field" "$value") || return $?
  api POST /filtering/set_url "$body" 20 >/dev/null
}
filtering_copy_body() {
  local status_file=$1 source_url=$2 target_url=$3 list=$4
  "$BOOTSTRAP" filtering-copy-body "$source_url" "$target_url" "$list" < "$status_file"
}
post_filtering_copy_set() {
  local status_file=$1 source_url=$2 target_url=$3 list=$4 body
  body=$(filtering_copy_body "$status_file" "$source_url" "$target_url" "$list") || return $?
  api POST /filtering/set_url "$body" 20 >/dev/null
}
post_filtering_copy_add() {
  local status_file=$1 source_url=$2 target_url=$3 list=$4 body result add_rc
  body=$("$BOOTSTRAP" filtering-add-body "$source_url" "$target_url" "$list" < "$status_file") || return $?
  result=$(api POST /filtering/add_url "$body" 20 2>&1)
  add_rc=$?
  if [ "$add_rc" -ne 0 ]; then
    case "$result" in *"already added"*|*"already exists"*) ;; *) printf '%s\n' "$result" >&2; return 1 ;; esac
  fi
}
post_filtering_add() {
  local name=$1 url=$2 list=$3 body result
  body=$("$BOOTSTRAP" filtering-new-body "$name" "$url" "$list") || return 1
  result=$(api POST /filtering/add_url "$body" 20 2>&1) || {
    case "$result" in *"already added"*|*"already exists"*) return 0 ;; *) printf '%s\n' "$result" >&2; return 1 ;; esac
  }
}
valid_subscription_action_url() {
  local suffix
  case "$1" in
    https://*|http://*)
      [ ${#1} -le 2048 ] || return 1
      case "$1" in *[[:space:]]*|*'|'*|*'"'*|*"'"*|*'`'*|*'$('* ) return 1 ;; esac
      return 0
      ;;
    "$AGH/bin/userfilters/adblock-pro-source-"*.txt)
      suffix=${1#"$AGH/bin/userfilters/adblock-pro-source-"}
      case "$suffix" in *.txt) suffix=${suffix%.txt} ;; *) return 1 ;; esac
      case "$suffix" in ''|*[!a-fA-F0-9-]*) return 1 ;; esac
      return 0
      ;;
    *) return 1 ;;
  esac
}
valid_subscription_name() {
  local subscription_name_length subscription_name_lines subscription_name_clean_length
  subscription_name_length=$(printf '%s' "$1" | wc -c | tr -d '[:space:]')
  [ "$subscription_name_length" -ge 1 ] && [ "$subscription_name_length" -le 192 ] || return 1
  subscription_name_lines=$(printf '%s' "$1" | wc -l | tr -d '[:space:]')
  [ "$subscription_name_lines" -eq 0 ] || return 1
  subscription_name_clean_length=$(printf '%s' "$1" | "$BB" tr -d '[:cntrl:]' | wc -c | tr -d '[:space:]')
  [ "$subscription_name_clean_length" = "$subscription_name_length" ]
}
subscription_set_action() {
  local url=$1 list=$2 field=$3 value=$4 status_file rc
  valid_subscription_action_url "$url" || { echo '[!] Invalid subscription URL.' >&2; return 1; }
  case "$list" in block|allow|rewrite) ;; *) echo '[!] Invalid subscription type.' >&2; return 1 ;; esac
  case "$field" in
    enabled) case "$value" in true|false) ;; *) echo '[!] Invalid enabled state.' >&2; return 1 ;; esac ;;
    name) valid_subscription_name "$value" || { echo '[!] Invalid subscription name.' >&2; return 1; } ;;
    *) echo '[!] Unsupported subscription change.' >&2; return 1 ;;
  esac
  status_file="$STATE/.filter-status-set.$$"
  api GET /filtering/status 8 > "$status_file" || { rm -f "$status_file"; echo '[!] abp-dns API is unavailable.' >&2; return 1; }
  "$BOOTSTRAP" filtering-check-status < "$status_file" >/dev/null || { rm -f "$status_file"; echo '[!] abp-dns returned an invalid filter list.' >&2; return 1; }
  filtering_set_body "$status_file" "$url" "$list" "$field" "$value" > "$status_file.body" 2>/dev/null
  rc=$?
  if [ "$rc" -ne 0 ]; then rm -f "$status_file" "$status_file.body"; echo '[!] Subscription is no longer present in abp-dns; refresh the list.' >&2; return 1; fi
  api POST /filtering/set_url "$(cat "$status_file.body")" 20 >/dev/null || { rm -f "$status_file" "$status_file.body"; return 1; }
  api GET /filtering/status 8 > "$status_file" || { rm -f "$status_file" "$status_file.body"; return 1; }
  "$BOOTSTRAP" filtering-check-status < "$status_file" >/dev/null || { rm -f "$status_file" "$status_file.body"; return 1; }
  filtering_set_body "$status_file" "$url" "$list" refresh >/dev/null 2>&1
  rc=$?
  rm -f "$status_file" "$status_file.body"
  [ "$rc" -eq 0 ] || { echo '[!] Subscription changed during the operation; refresh the list.' >&2; return 1; }
  echo '[+] abp-dns subscription updated.'
}
subscription_remove_action() {
  local url=$1 list=$2
  valid_subscription_action_url "$url" || { echo '[!] Invalid subscription URL.' >&2; return 1; }
  case "$list" in block|allow|rewrite) ;; *) echo '[!] Invalid subscription type.' >&2; return 1 ;; esac
  post_remove_source "$url" "$list" || return 1
  echo '[+] abp-dns subscription removed; updates will not restore it automatically.'
}
subscription_cleanup_action() {
  local source_url=$1 rm_filter
  case "$source_url" in https://*) [ ${#source_url} -le 2048 ] || { echo '[!] Invalid source URL.' >&2; return 1; } ;; *) echo '[!] Invalid source URL.' >&2; return 1 ;; esac
  rm_filter=$(source_file "$source_url")
  post_remove_source "$rm_filter" block || return 1
  post_remove_source "$rm_filter" rewrite || return 1
  echo '[+] Verified abp-dns subscription is removed.'
}
download_candidate() {
  candidate_url=$1; candidate_output=$2
  if [ ! -s "$AGH/certs/cacert.pem" ]; then echo '[!] 模块 CA 证书包缺失，无法安全下载 HTTPS 规则。' >&2; return 1; fi
  # GOODBYEADS includes multi-megabyte files. Allow slow transfers to finish,
  # but abandon connections that make virtually no progress for 30 seconds.
  case "$4" in
    large)
      candidate_max_time=${3:-200}; set -- --speed-limit 1024 --speed-time 30 ;;
    *) candidate_max_time=20; set -- ;;
  esac
  if "$CURL" --cacert "$AGH/certs/cacert.pem" --silent --show-error --fail --location --proto '=https' --proto-redir '=https' \
    --connect-timeout 10 --max-time "$candidate_max_time" "$@" --max-filesize 52428800 "$candidate_url" -o "$candidate_output"; then
    :
  else
    curl_status=$?
    rm -f "$candidate_output"
    if [ "$curl_status" -eq 60 ] && [ "${ABP_TLS_WARNING_SHOWN:-0}" != 1 ]; then
      echo '[!] HTTPS 证书链验证失败（curl 60）；未关闭证书校验。请确认设备时间、模块 CA 证书包和当前网络是否进行 HTTPS 解密。' >&2
      ABP_TLS_WARNING_SHOWN=1
    fi
    return 1
  fi
  bytes=$(wc -c < "$candidate_output" 2>/dev/null); case "$bytes" in ''|*[!0-9]*) bytes=0 ;; esac
  [ "$bytes" -gt 0 ] && [ "$bytes" -le 52428800 ] || { rm -f "$candidate_output"; return 1; }
  # The bundled curl has no gzip decoder; do not install compressed bytes as rules.
  if [ "$(head -c 2 "$candidate_output")" = "$(printf '\037\213')" ]; then
    echo '[提醒] 规则源返回压缩内容，无法直接使用，将尝试其他镜像。' >&2
    rm -f "$candidate_output"; return 1
  fi
  first=$(head -c 512 "$candidate_output" | "$BB" tr '[:upper:]' '[:lower:]')
  case "$first" in *'<!doctype html'*|*'<html'*|*'<head'*) rm -f "$candidate_output"; return 1 ;; esac
}
download_source() {
  url=$1; output=$2; name=$3
  [ -n "${CURL:-}" ] || CURL=$(abp_find_curl) || return 1
  source_budget=20; source_started=; source_policy=normal
  case "$url" in
    https://gcore.jsdelivr.net/gh/8680/GOODBYEADS@master/data/rules/dns.txt|https://gcore.jsdelivr.net/gh/8680/GOODBYEADS@master/data/rules/allow.txt|https://ghfast.top/raw.githubusercontent.com/8680/GOODBYEADS/master/data/rules/dns.txt|https://ghfast.top/raw.githubusercontent.com/8680/GOODBYEADS/master/data/rules/allow.txt|https://raw.githubusercontent.com/8680/GOODBYEADS/master/data/rules/dns.txt|https://raw.githubusercontent.com/8680/GOODBYEADS/master/data/rules/allow.txt|https://anti-ad.net/easylist.txt|https://adguardteam.github.io/AdGuardSDNSFilter/Filters/filter.txt|https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/light.txt|https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/pro.mini.txt)
      source_budget=200; source_policy=large
      if read -r source_started _ 2>/dev/null < /proc/uptime; then
        source_started=${source_started%%.*}
        case "$source_started" in ''|*[!0-9]*) source_started= ;; esac
      else source_started=; fi
      echo '[提醒] 规则文件较大，慢速网络下下载可能需要几分钟。' ;;
  esac
  echo "[进度] 下载规则源：$name"
  source_candidates=''
  if [ -f "$AGH/scripts/source-registry.sh" ]; then
    source_candidates=$(ABP_STATE_DIR="$STATE" ABP_AGH_DIR="$AGH" ABP_MODULE_DIR="$MODDIR" "$BB" sh "$AGH/scripts/source-registry.sh" urls "$url" 2>/dev/null) || source_candidates=''
  fi
  [ -n "$source_candidates" ] || source_candidates="$url $(source_mirror_urls "$url" 2>/dev/null)"
  source_first=1
  for mirror in $source_candidates; do
    source_remaining=$source_budget
    if [ -n "$source_started" ] && read -r source_now _ 2>/dev/null < /proc/uptime; then
      source_now=${source_now%%.*}
      case "$source_now" in ''|*[!0-9]*) source_now=$source_started ;; esac
      source_remaining=$((source_budget - source_now + source_started))
      [ "$source_remaining" -gt 0 ] || break
    fi
    candidate_host=${mirror#https://}; candidate_host=${candidate_host%%/*}
    if [ "$source_first" = 1 ]; then echo "[进度] 尝试规则源：$candidate_host";
    else echo "[提醒] 原地址失败，正在尝试 HTTPS 镜像：$candidate_host"; fi
    if download_candidate "$mirror" "$output" "$source_remaining" "$source_policy"; then
      [ "$source_first" = 1 ] || echo "[+] 已通过 HTTPS 镜像下载：$name"
      return 0
    fi
    source_first=0
  done
  echo "[!] 下载失败：$name。原地址和可用镜像均未成功；现有规则会保留。" >&2
  rm -f "$output"
  return 1
}
download_rule_source() (
  # A paired source stays one local filter, so existing removal/rollback covers both.
  source_url=$1; target=$2; label=$3
  download_source "$source_url" "$target" "$label" || return 1
  case "$source_url" in
    https://gcore.jsdelivr.net/gh/8680/GOODBYEADS@master/data/rules/dns.txt|https://ghfast.top/raw.githubusercontent.com/8680/GOODBYEADS/master/data/rules/dns.txt|https://raw.githubusercontent.com/8680/GOODBYEADS/master/data/rules/dns.txt) ;;
    *) return 0 ;;
  esac
  allow_url=${source_url%/dns.txt}/allow.txt
  allow_file="$target.allow"
  download_source "$allow_url" "$allow_file" 'GOODBYEADS 配套放行' || { rm -f "$target" "$allow_file"; return 1; }
  # Keep modifiers intact: removing a browser-only modifier can broaden an exception.
  if ! "$BB" awk '
    { sub(/\r$/, "") }
    /^[[:space:]]*($|!|#)/ || /^\[Adblock[^]]*\]$/ { next }
    substr($0,1,2) != "@@" { invalid=1 }
    /^@@\|\|[a-zA-Z0-9][a-zA-Z0-9.*_-]*\^(\$important)?$/ { dns_allow=1 }
    END { exit (invalid || !dns_allow) }
  ' "$allow_file"; then
    echo '[!] GOODBYEADS 放行文件格式异常；未应用本次订阅，现有规则保留。' >&2
    rm -f "$target" "$allow_file"; return 1
  fi
  printf '\n! GOODBYEADS companion exceptions (unsupported DNS syntax is ignored by abp-dns)\n' >> "$target" &&
    cat "$allow_file" >> "$target" || { rm -f "$target" "$allow_file"; return 1; }
  rm -f "$allow_file"
)
sync_sources() {
  config="$MODDIR/webui-config.sh"
  desired="$STATE/.desired-sources.$$"
  raw="$STATE/.sources-raw.$$"
  work="$STATE/.source-downloads.$$"
  entries="$STATE/.source-entries.$$"
  applied="$STATE/sources-applied.txt"
  applied_next="$STATE/sources-applied.next.$$"
  pending="$STATE/sources-pending-add.txt"
  pending_next="$STATE/sources-pending-add.next.$$"
  replace_pending="$STATE/sources-pending-replace.tsv"
  replace_pending_next="$work/sources-pending-replace.next"
  replace_rows="$work/sources-pending-replace.rows"
  status_file="$work/filter-status.json"
  fresh_status="$work/filter-status-current.json"
  marker="$STATE/sources-local-v2"
  "$BB" sh "$config" list-sources > "$raw" || { rm -f "$raw" "$desired"; return 1; }
  if [ -s "$STATE/sources-pending-remove.txt" ]; then
    "$BB" awk -F '\t' '
      FILENAME == ARGV[1] { if ($0 != "") blocked[$0] = 1; next }
      $1 == "source" && $5 == "enabled" && $4 != "shared" && !($4 in blocked) { print $4 "\t" $3 "\t" ($8 == "rewrite" ? "rewrite" : "block") }
    ' "$STATE/sources-pending-remove.txt" "$raw" > "$desired" || { rm -f "$raw" "$desired"; return 1; }
  else
    "$BB" awk -F '\t' '$1=="source" && $5=="enabled" && $4!="shared" { print $4 "\t" $3 "\t" ($8 == "rewrite" ? "rewrite" : "block") }' "$raw" > "$desired" || { rm -f "$raw" "$desired"; return 1; }
  fi
  rm -f "$raw"
  abp_mkdir_p "$work" "$AGH/bin/userfilters" || { rm -f "$desired"; return 1; }
  api GET /filtering/status 8 > "$status_file" || { rm -rf "$work"; rm -f "$desired"; return 1; }
  "$BOOTSTRAP" filtering-check-status < "$status_file" >/dev/null || {
    echo '[!] abp-dns returned an invalid filter list; subscription state was not changed.' >&2
    rm -rf "$work"; rm -f "$desired"; return 1
  }
  : > "$entries"
  if [ -f "$applied" ]; then cp "$applied" "$applied_next" || { rm -rf "$work"; rm -f "$desired" "$entries"; return 1; }
  else : > "$applied_next"; fi
  if [ -f "$pending" ]; then cp "$pending" "$pending_next" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next"; return 1; }
  else : > "$pending_next"; fi
  if [ -f "$replace_pending" ]; then cp "$replace_pending" "$replace_pending_next" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
  else : > "$replace_pending_next"; fi
  if [ -s "$STATE/sources-pending-remove.txt" ]; then
    cp "$STATE/sources-pending-remove.txt" "$work/pending-remove.rows" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next" "$replace_pending_next"; return 1; }
    while IFS= read -r pending_rm_url; do
      [ -n "$pending_rm_url" ] || continue
      rm_filter=$(source_file "$pending_rm_url")
      rm_present=0
      for rm_kind in block rewrite; do
        filtering_is_enabled "$status_file" "$rm_filter" "$rm_kind" >/dev/null 2>&1
        rm_rc=$?
        if [ "$rm_rc" -eq 0 ]; then
          if ! post_remove_source "$rm_filter" "$rm_kind"; then
            rm_present=1
            echo "[!] 订阅删除补偿失败（仍保留删除记录，将在后续更新继续重试）：$pending_rm_url" >&2
          fi
        elif [ "$rm_rc" -ne 3 ]; then
          rm_present=1
          echo "[!] 无法确认 abp-dns 是否已移除订阅（保留删除记录）：$pending_rm_url" >&2
        fi
      done
      if [ "$rm_present" = 0 ]; then
        if ABP_CONFIG_LOCKED=1 "$BB" sh "$config" remove-source "$pending_rm_url" >/dev/null 2>&1; then
          remove_line "$applied_next" "$pending_rm_url" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next" "$replace_pending_next"; return 1; }
          remove_line "$pending_next" "$pending_rm_url" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next" "$replace_pending_next"; return 1; }
        else
          echo "[!] 模块目录清理失败（仍保留删除记录，将在后续更新继续重试）：$pending_rm_url" >&2
        fi
      fi
    done < "$work/pending-remove.rows"
    rm -f "$work/pending-remove.rows"
  fi
  while IFS="$(printf '\t')" read -r url name list_kind; do
    [ -n "$url" ] || continue
    [ "$list_kind" = rewrite ] || list_kind=block
    filter=$(source_file "$url")
    mode=''
    source_url=''
    filter_enabled=$(filtering_is_enabled "$status_file" "$filter" "$list_kind" 2>/dev/null)
    rc=$?
    case "$rc" in
      0) mode=local ;;
      3)
        filtering_is_enabled "$status_file" "$url" "$list_kind" >/dev/null 2>&1
        direct_rc=$?
        if [ "$direct_rc" -eq 0 ]; then
          if [ -f "$marker" ] || ! "$BB" grep -Fxq "$url" "$applied" 2>/dev/null; then
            # abp-dns owns direct subscriptions. Never convert or rewrite them.
            printf '%s\n' "$url" >> "$applied_next" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
            remove_line "$pending_next" "$url" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
            continue
          fi
          source_url=$url
          mode=migrate
        elif [ "$direct_rc" -eq 3 ]; then
          filtering_is_enabled "$status_file" "$url" allow >/dev/null 2>&1
          allow_rc=$?
          if [ "$allow_rc" -eq 0 ]; then
            remove_line "$pending_next" "$url" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
            continue
          elif [ "$allow_rc" -ne 3 ]; then
            rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1
          fi
          if "$BB" grep -Fxq "$url" "$pending_next" 2>/dev/null; then mode=create
          else
            echo "[提醒] $name 已从 abp-dns 移除；更新不会重新添加。"
            continue
          fi
        else
          rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1
        fi
        ;;
      *) rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1 ;;
    esac
    if [ "$mode" = local ]; then
      case "$filter_enabled" in true|false) ;; *) rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1 ;; esac
      if [ "$filter_enabled" != true ]; then
        printf '%s\n' "$url" >> "$applied_next" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
        remove_line "$pending_next" "$url" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
        continue
      fi
    elif [ "$mode" = migrate ]; then
      filter_enabled=$(filtering_is_enabled "$status_file" "$source_url" "$list_kind" 2>/dev/null)
      rc=$?
      if [ "$rc" -eq 3 ]; then continue; fi
      [ "$rc" -eq 0 ] || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
      if [ "$filter_enabled" != true ]; then
        # Keep an explicitly disabled legacy remote subscription as-is.
        printf '%s\n' "$url" >> "$applied_next" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
        remove_line "$pending_next" "$url" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
        continue
      fi
    fi
    key=$(source_cache_key "$url")
    temp="$work/$key.txt"
    download_rule_source "$url" "$temp" "$name" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 2; }
    printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$url" "$filter" "$name" "$temp" "$mode" "$list_kind" "$source_url" >> "$entries" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
  done < "$desired"
  while IFS="$(printf '\t')" read -r url filter name temp mode list_kind source_url; do
    [ -n "$url" ] || continue
    [ "$list_kind" = rewrite ] || list_kind=block
    api GET /filtering/status 8 > "$fresh_status" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
    "$BOOTSTRAP" filtering-check-status < "$fresh_status" >/dev/null || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
    if [ "$mode" = migrate ]; then
      filter_enabled=$(filtering_is_enabled "$fresh_status" "$source_url" "$list_kind" 2>/dev/null)
      rc=$?
      if [ "$rc" -eq 3 ]; then continue; fi
      [ "$rc" -eq 0 ] || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
      if [ "$filter_enabled" != true ]; then continue; fi
      chmod 600 "$temp" && mv -f "$temp" "$filter" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
      echo "[进度] 迁移规则来源：$name"
      post_filtering_copy_add "$fresh_status" "$source_url" "$filter" "$list_kind" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
      post_filtering_copy_set "$fresh_status" "$source_url" "$filter" "$list_kind" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
      post_remove_source "$source_url" "$list_kind" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
    elif [ "$mode" = create ]; then
      filtering_is_enabled "$fresh_status" "$filter" "$list_kind" >/dev/null 2>&1
      rc=$?
      if [ "$rc" -eq 3 ]; then
        # A removal made in abp-dns while the source was downloading wins.
        filtering_is_enabled "$fresh_status" "$url" "$list_kind" >/dev/null 2>&1
        direct_rc=$?
        if [ "$direct_rc" -eq 0 ]; then remove_line "$pending_next" "$url" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }; continue; fi
        [ "$direct_rc" -eq 3 ] || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
        filtering_is_enabled "$fresh_status" "$url" allow >/dev/null 2>&1
        allow_rc=$?
        if [ "$allow_rc" -eq 0 ]; then remove_line "$pending_next" "$url" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }; continue; fi
        [ "$allow_rc" -eq 3 ] || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
        chmod 600 "$temp" && mv -f "$temp" "$filter" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
        echo "[进度] 注册本地规则：$name"
        post_filtering_add "$name" "$filter" "$list_kind" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
      elif [ "$rc" -eq 0 ]; then
        printf '%s\n' "$url" >> "$applied_next" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
        remove_line "$pending_next" "$url" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
        continue
      else
        rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1
      fi
    else
      filter_enabled=$(filtering_is_enabled "$fresh_status" "$filter" "$list_kind" 2>/dev/null)
      rc=$?
      if [ "$rc" -eq 3 ]; then continue; fi
      [ "$rc" -eq 0 ] || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
      if [ "$filter_enabled" != true ]; then
        printf '%s\n' "$url" >> "$applied_next" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
        continue
      fi
      chmod 600 "$temp" && mv -f "$temp" "$filter" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
      echo "[进度] 更新本地规则：$name"
      post_filtering_set "$fresh_status" "$filter" "$list_kind" refresh || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
    fi
    printf '%s\n' "$url" >> "$applied_next" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
    remove_line "$pending_next" "$url" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next"; return 1; }
  done < "$entries"
  cp "$replace_pending_next" "$replace_rows" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next" "$replace_pending_next"; return 1; }
  while IFS="$(printf '\t')" read -r old_url new_url; do
    [ -n "$old_url" ] && [ -n "$new_url" ] || continue
    replacement_row=$(printf '%s\t%s' "$old_url" "$new_url")
    if [ "$old_url" = "$new_url" ]; then
      remove_line "$replace_pending_next" "$replacement_row" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next" "$replace_pending_next"; return 1; }
      continue
    fi
    "$BB" grep -Fxq "$new_url" "$applied_next" 2>/dev/null || continue
    new_filter=$(source_file "$new_url")
    api GET /filtering/status 8 > "$fresh_status" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next" "$replace_pending_next"; return 1; }
    "$BOOTSTRAP" filtering-check-status < "$fresh_status" >/dev/null || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next" "$replace_pending_next"; return 1; }
    new_kind=block
    new_enabled=$(filtering_is_enabled "$fresh_status" "$new_filter" block 2>/dev/null)
    new_enabled_rc=$?
    if [ "$new_enabled_rc" -eq 3 ]; then
      new_enabled=$(filtering_is_enabled "$fresh_status" "$new_filter" rewrite 2>/dev/null)
      new_enabled_rc=$?
      [ "$new_enabled_rc" -ne 0 ] || new_kind=rewrite
    fi
    if [ "$new_enabled_rc" -eq 3 ]; then
      new_enabled=$(filtering_is_enabled "$fresh_status" "$new_url" block 2>/dev/null)
      new_enabled_rc=$?
    fi
    if [ "$new_enabled_rc" -eq 3 ]; then
      new_enabled=$(filtering_is_enabled "$fresh_status" "$new_url" rewrite 2>/dev/null)
      new_enabled_rc=$?
      [ "$new_enabled_rc" -ne 0 ] || new_kind=rewrite
    fi
    [ "$new_enabled_rc" -eq 3 ] && continue
    [ "$new_enabled_rc" -eq 0 ] || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next" "$replace_pending_next"; return 1; }
    [ "$new_enabled" = true ] || { echo "[提醒] 新订阅尚未启用，暂时保留旧订阅：$old_url"; continue; }
    if ! "$BB" grep -Fxq "$old_url" "$applied" 2>/dev/null; then
      remove_line "$replace_pending_next" "$replacement_row" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next" "$replace_pending_next"; return 1; }
      continue
    fi
    old_filter=$(source_file "$old_url")
    old_kind=$new_kind
    filtering_is_enabled "$fresh_status" "$old_filter" "$old_kind" >/dev/null 2>&1
    old_filter_rc=$?
    if [ "$old_filter_rc" -eq 3 ]; then
      other_kind=rewrite; [ "$old_kind" = rewrite ] && other_kind=block
      filtering_is_enabled "$fresh_status" "$old_filter" "$other_kind" >/dev/null 2>&1
      old_filter_rc=$?
      [ "$old_filter_rc" -ne 0 ] || old_kind=$other_kind
    fi
    if [ "$old_filter_rc" -eq 0 ]; then
      post_remove_source "$old_filter" "$old_kind" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next" "$replace_pending_next"; return 1; }
      remove_line "$applied_next" "$old_url" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next" "$replace_pending_next"; return 1; }
      echo "[进度] 已替换模块本地订阅：$old_url"
    elif [ "$old_filter_rc" -eq 3 ]; then
      filtering_is_enabled "$fresh_status" "$old_url" "$old_kind" >/dev/null 2>&1
      old_direct_rc=$?
      if [ "$old_direct_rc" -eq 0 ]; then
        echo "[提醒] 旧订阅由 abp-dns 直接管理，保留原订阅：$old_url"
      elif [ "$old_direct_rc" -eq 3 ]; then
        remove_line "$applied_next" "$old_url" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next" "$replace_pending_next"; return 1; }
      else
        rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next" "$replace_pending_next"; return 1
      fi
    else
      rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next" "$replace_pending_next"; return 1
    fi
    remove_line "$replace_pending_next" "$replacement_row" || { rm -rf "$work"; rm -f "$desired" "$entries" "$applied_next" "$pending_next" "$replace_pending_next"; return 1; }
  done < "$replace_rows"
  rm -f "$replace_rows"
  "$BB" sort -u "$applied_next" -o "$applied_next" && chmod 600 "$applied_next" && mv "$applied_next" "$applied" || { rm -rf "$work"; rm -f "$desired" "$entries" "$pending_next"; return 1; }
  chmod 600 "$pending_next" && mv "$pending_next" "$pending" || { rm -rf "$work"; rm -f "$desired" "$entries" "$replace_pending_next"; return 1; }
  chmod 600 "$replace_pending_next" && mv "$replace_pending_next" "$replace_pending" || { rm -rf "$work"; rm -f "$desired" "$entries"; return 1; }
  printf 'local-v2\n' > "$marker.tmp" && chmod 600 "$marker.tmp" && mv "$marker.tmp" "$marker" || { rm -rf "$work"; rm -f "$desired" "$entries"; return 1; }
  rm -rf "$work"; rm -f "$desired" "$entries"
}
write_personal_filter() {
  filter_dir="$AGH/bin/userfilters"
  abp_mkdir_p "$filter_dir" || return 1
  tmp="$USER_FILTER.tmp.$$"
  printf '! AdBlock Pro personal allow and block rules\n' > "$tmp" || return 1
  for kind in blacklist whitelist; do
    [ -f "$STATE/$kind.txt" ] || continue
    input_tmp="$tmp.input"
    # Preserve the existing read-loop handling of incomplete last lines while
    # avoiding a separate tr and grep process for every stored domain.
    if ! (while IFS= read -r domain; do printf '%s\n' "$domain" || exit 1; done < "$STATE/$kind.txt") > "$input_tmp"; then
      rm -f "$tmp" "$input_tmp"; return 1
    fi
    if ! "$BB" awk -v kind="$kind" '
      function valid(d, labels,n,i) {
        if (length(d)>253 || index(d,".")==0) return 0
        n=split(d,labels,/\./)
        for (i=1; i<=n; i++)
          if (length(labels[i])>63 || labels[i] !~ /^[a-z0-9]([a-z0-9-]*[a-z0-9])?$/) return 0
        return 1
      }
      {
        domain=tolower($0)
        if (domain=="" || substr(domain,1,1)=="#") next
        if (!valid(domain)) {
          printf "[!] Invalid domain in %s.txt: %s\n", kind, domain > "/dev/stderr"
          exit 1
        }
        if (kind=="blacklist") print "||" domain "^"
        else print "@@||" domain "^"
      }
    ' "$input_tmp" >> "$tmp"; then
      rm -f "$tmp" "$input_tmp"; return 1
    fi
    rm -f "$input_tmp"
  done
  rules_tmp="$tmp.sorted"
  $BB awk '!/^[[:space:]]*(!|#|$)/ { print }' "$tmp" | $BB sort -u > "$rules_tmp" || { rm -f "$tmp" "$rules_tmp"; return 1; }
  printf '! AdBlock Pro personal allow and block rules\n' > "$tmp" || { rm -f "$tmp" "$rules_tmp"; return 1; }
  cat "$rules_tmp" >> "$tmp" || { rm -f "$tmp" "$rules_tmp"; return 1; }
  rm -f "$rules_tmp"
  chmod 600 "$tmp" && mv "$tmp" "$USER_FILTER" || { rm -f "$tmp"; return 1; }
  USER_RULE_COUNT=$($BB awk '!/^[[:space:]]*(!|#|$)/ { n++ } END { print n+0 }' "$USER_FILTER")
}

ensure_shared_filter() {
  selected=$("$BB" sh "$MODDIR/webui-config.sh" list-sources 2>/dev/null) || return 1
  if ! printf '%s\n' "$selected" | "$BB" awk -F '\t' '$1=="source" && $4=="shared" && $5=="enabled" { found=1 } END { exit !found }'; then
    post_remove_source "$SHARED_FILTER"
    return $?
  fi
  "$BB" sh "$RULE_STORE" init || return 1
  shared_json=$(api GET /filtering/status 4) || return 1
  if ! printf '%s' "$shared_json" | "$BB" grep -Eo '"url"[[:space:]]*:[[:space:]]*"[^"]*"' | "$BB" cut -d '"' -f4 | "$BB" grep -Fxq "$SHARED_FILTER"; then
    body=$(printf '{"name":"AdBlock Pro 共享抓包规则","url":"%s","whitelist":false}' "$SHARED_FILTER")
    result=$(api POST /filtering/add_url "$body" 8 2>&1) || {
      case "$result" in *"already added"*|*"already exists"*) ;; *) printf '%s\n' "$result" >&2; return 1 ;; esac
    }
  fi
  # This is a fixed base filter, so reconcile its enabled state on startup and update.
  body=$(printf '{"url":"%s","whitelist":false,"data":{"name":"AdBlock Pro 共享抓包规则","url":"%s","enabled":true}}' "$SHARED_FILTER" "$SHARED_FILTER")
  api POST /filtering/set_url "$body" 8 >/dev/null || { echo '[!] Cannot enable the bundled shared rule filter.' >&2; return 1; }
}

sync_shared_rules() {
  LAST_SNAPSHOT=
  api GET /status 4 >/dev/null || return 1
  save_snapshot || return 1
  echo '[进度] 同步公开共享抓包规则'
  if [ -f "$AGH/scripts/source-registry.sh" ]; then
    ABP_STATE_DIR="$STATE" ABP_AGH_DIR="$AGH" ABP_MODULE_DIR="$MODDIR" "$BB" sh "$AGH/scripts/source-registry.sh" refresh || echo '[提醒] 在线线路清单未更新，继续使用原有线路。' >&2
  fi
  "$BB" sh "$RULE_STORE" sync || return 1
  ensure_shared_filter && api POST /filtering/refresh '{"whitelist":false}' 30 >/dev/null || {
    update_failed '[!] 共享规则应用失败，正在保留上一版配置。'; return 1;
  }
  echo '[成功] 共享抓包规则已同步并应用；本机个人名单保留。'
}

sync_personal_filter() {
  marker="$STATE/user-filter-applied"
  write_personal_filter || return 1
  rule_count=$USER_RULE_COUNT
  if [ "$rule_count" -eq 0 ]; then
    if [ -f "$marker" ]; then
      post_remove_source "$USER_FILTER" || return 1
      rm -f "$marker"
    fi
    return 0
  fi

  escaped=$(printf '%s' "$USER_FILTER" | $BB sed 's/\\/\\\\/g; s/"/\\"/g')
  name='AdBlock Pro 个人黑白名单'
  if [ ! -f "$marker" ]; then
    body=$(printf '{"name":"%s","url":"%s","whitelist":false}' "$name" "$escaped")
    result=$(api POST /filtering/add_url "$body" 20 2>&1)
    rc=$?
    if [ "$rc" -ne 0 ]; then
      case "$result" in *"already added"*|*"already exists"*) ;; *) printf '%s\n' "$result" >&2; return 1 ;; esac
    fi
  fi
  body=$(printf '{"url":"%s","whitelist":false,"data":{"name":"%s","url":"%s","enabled":true}}' "$escaped" "$name" "$escaped")
  api POST /filtering/set_url "$body" 20 >/dev/null || return 1
  printf '%s\n' "$USER_FILTER" > "$marker.tmp" && chmod 600 "$marker.tmp" && mv "$marker.tmp" "$marker"
}

set_personal_filter_enabled() {
  body=$(printf '{"url":"%s","whitelist":false,"data":{"name":"AdBlock Pro 个人黑白名单","url":"%s","enabled":%s}}' "$USER_FILTER" "$USER_FILTER" "$1")
  api POST /filtering/set_url "$body" 20 >/dev/null
}

apply_personal_rules() {
  local personal_json personal_present personal_backup personal_had_file personal_added personal_removed
  personal_json=$(api GET /filtering/status 4) || {
    echo '[!] DNS 服务未响应；名单已保存，启动服务后可重试应用。' >&2; return 1;
  }
  personal_present=0
  if printf '%s' "$personal_json" | "$BB" grep -Eo '"url"[[:space:]]*:[[:space:]]*"[^"]*"' | "$BB" cut -d '"' -f4 | "$BB" grep -Fxq "$USER_FILTER"; then personal_present=1; fi
  personal_backup="$USER_FILTER.previous.$$"
  personal_had_file=0; personal_added=0; personal_removed=0
  if [ -f "$USER_FILTER" ]; then
    cp -p "$USER_FILTER" "$personal_backup" || return 1
    personal_had_file=1
  elif [ "$personal_present" = 1 ]; then
    echo '[!] 现有个人规则文件缺失，未更改正在使用的过滤器。' >&2; return 1
  fi
  if apply_personal_filter_change; then
    rm -f "$personal_backup"
    echo '[成功] 个人名单已应用；未下载或更新其他订阅，未更改过滤开关。'
    return 0
  fi
  echo '[!] 个人名单应用失败；保留已保存的名单供重试，正在恢复原过滤器。' >&2
  if [ "$personal_had_file" = 1 ]; then
    mv "$personal_backup" "$USER_FILTER" || { echo '[!] 原规则文件恢复失败，请查看日志后重试。' >&2; return 1; }
  else
    rm -f "$USER_FILTER"
  fi
  rm -f "$STATE/user-filter-applied.tmp"
  if [ "$personal_present" = 1 ]; then
    if [ "$personal_removed" = 1 ]; then
      api POST /filtering/add_url "{\"name\":\"AdBlock Pro 个人黑白名单\",\"url\":\"$USER_FILTER\",\"whitelist\":false}" 20 >/dev/null || return 1
    fi
    set_personal_filter_enabled false && set_personal_filter_enabled true || {
      echo '[!] 原个人过滤器未能重新加载；abp-dns 仍保留，请重试应用。' >&2; return 1;
    }
  elif [ "$personal_added" = 1 ]; then
    post_remove_source "$USER_FILTER" || return 1
  fi
  return 1
}

apply_personal_filter_change() {
  write_personal_filter || return 1
  if [ "$USER_RULE_COUNT" -eq 0 ]; then
    if [ "$personal_present" = 1 ]; then
      post_remove_source "$USER_FILTER" || return 1
      personal_removed=1
    fi
    rm -f "$STATE/user-filter-applied"
    return $?
  fi
  if [ "$personal_present" = 1 ]; then
    # AGH only rereads this local file when its enabled state changes.
    set_personal_filter_enabled false || return 1
  else
    api POST /filtering/add_url "{\"name\":\"AdBlock Pro 个人黑白名单\",\"url\":\"$USER_FILTER\",\"whitelist\":false}" 20 >/dev/null || return 1
    personal_added=1
  fi
  set_personal_filter_enabled true || return 1
  printf '%s\n' "$USER_FILTER" > "$STATE/user-filter-applied.tmp" &&
    chmod 600 "$STATE/user-filter-applied.tmp" && mv "$STATE/user-filter-applied.tmp" "$STATE/user-filter-applied"
}

update_rules() {
  local sync_result
  LAST_SNAPSHOT=
  echo '[进度] 检查 abp-dns 服务状态'
  api GET /status 4 >/dev/null || { echo '[!] DNS 服务没有响应；现有规则未更改。' >&2; return 1; }
  save_snapshot || { echo '[!] 无法保存更新前的规则快照。' >&2; return 1; }
  echo '[进度] 应用来源与黑白名单配置'
  selected_sources=$("$BB" sh "$MODDIR/webui-config.sh" list-sources) || { update_failed '[!] 无法读取已选规则来源。'; return 1; }
  if [ -f "$AGH/scripts/source-registry.sh" ] && printf '%s\n' "$selected_sources" | "$BB" awk -F '\t' '$1=="source" && $5=="enabled" && ($2=="10007" || $2=="awa-full" || $2=="goodbyeads" || $2=="shared") { found=1 } END { exit !found }'; then
    ABP_STATE_DIR="$STATE" ABP_AGH_DIR="$AGH" ABP_MODULE_DIR="$MODDIR" "$BB" sh "$AGH/scripts/source-registry.sh" refresh || echo '[提醒] 在线线路清单未更新，继续使用原有线路。' >&2
  fi
  if printf '%s\n' "$selected_sources" | "$BB" awk -F '\t' '$1=="source" && $4=="shared" && $5=="enabled" { found=1 } END { exit !found }'; then
    "$BB" sh "$RULE_STORE" sync || echo '[提醒] 共享库同步失败，继续使用随包或上次有效快照。'
  fi
  sync_sources
  sync_result=$?
  if [ "$sync_result" -ne 0 ]; then
    if [ "$sync_result" -eq 2 ]; then
      echo '[!] 规则源下载失败；订阅配置未更改，abp-dns 保持运行。' >&2
      return 1
    fi
    update_failed '[!] 规则来源配置失败。'
    return 1
  fi
  sync_personal_filter || { update_failed '[!] 个人黑白名单同步失败。'; return 1; }
  echo '[进度] 下载并校验规则源'
  api POST /filtering/refresh '{"kind":"all"}' 180 || { update_failed '[!] 规则下载或校验失败。'; return 1; }
  filter_json=$(api GET /filtering/status) || { update_failed '[!] 无法读取更新后的规则状态。'; return 1; }
  count=$(rules_count "$filter_json")
  enabled_filter_count=$(printf '%s' "$filter_json" | "$BOOTSTRAP" filtering-enabled-count) || { update_failed '[!] 无法确认 abp-dns 当前启用的订阅。'; return 1; }
  case "$enabled_filter_count" in ''|*[!0-9]*) update_failed '[!] abp-dns 返回了无效的订阅状态。'; return 1 ;; esac
  if [ "$count" -eq 0 ] && { [ "$enabled_filter_count" -gt 0 ] || [ "${USER_RULE_COUNT:-0}" -gt 0 ]; }; then
    update_failed '[!] 更新后没有可用过滤规则。'; return 1
  fi
  date '+%s' > "$STATE/last-update.tmp" && mv "$STATE/last-update.tmp" "$STATE/last-update" || { update_failed '[!] 无法记录规则更新时间。'; return 1; }
  echo "[成功] 规则更新完成，规则数：$count"
}

auto_update_rules() {
  local now last attempt selected update_output update_result
  [ ! -f "$MODDIR/disable" ] && [ ! -f "$MODDIR/remove" ] || return 0
  [ ! -f "$STATE/auto-update" ] || [ "$(cat "$STATE/auto-update")" = on ] || return 0
  is_our_process "$(cat "$AGH/bin/agh.pid" 2>/dev/null)" && is_dns_listening || return 0
  now=$(date '+%s')
  case "$now" in ''|*[!0-9]*) return 1 ;; esac
  [ ${#now} -le 12 ] || return 1
  last=$(cat "$STATE/last-update" 2>/dev/null)
  attempt=$(cat "$STATE/auto-update-attempt" 2>/dev/null)
  case "$last" in ''|*[!0-9]*|0[0-9]*) last=0 ;; esac
  case "$attempt" in ''|*[!0-9]*|0[0-9]*) attempt=0 ;; esac
  [ ${#last} -le 11 ] || last=0
  [ ${#attempt} -le 11 ] || attempt=0
  abp_timestamp_window_elapsed "$now" "$last" 86400 ge &&
    abp_timestamp_window_elapsed "$now" "$attempt" 3600 ge || return 0
  selected=$("$BB" sh "$MODDIR/webui-config.sh" list-sources) || return 1
  filter_json=$(api GET /filtering/status 4) || return 1
  enabled_filter_count=$(printf '%s' "$filter_json" | "$BOOTSTRAP" filtering-enabled-count) || return 1
  case "$enabled_filter_count" in ''|*[!0-9]*) return 1 ;; esac
  if [ "$enabled_filter_count" -eq 0 ] && ! printf '%s\n' "$selected" | "$BB" awk -F '\t' '$1=="source" && $5=="enabled" { found=1 } END { exit !found }'; then return 0; fi
  printf '%s\n' "$now" > "$STATE/auto-update-attempt.tmp" &&
    chmod 600 "$STATE/auto-update-attempt.tmp" && mv "$STATE/auto-update-attempt.tmp" "$STATE/auto-update-attempt" || return 1
  abp_append_history "$AGH/history.log" line "$(printf '%s [自动更新] 下载已启用的规则来源。' "$(date '+%Y-%m-%d %H:%M:%S')")" || true
  update_output=$AGH/.history-update-output
  rm -f "$update_output"
  AUTO_UPDATE=1 update_rules > "$update_output" 2>&1
  update_result=$?
  [ ! -f "$update_output" ] || abp_append_history "$AGH/history.log" file "$update_output" || true
  rm -f "$update_output"
  return "$update_result"
}

diagnose() {
  if [ -f "$MODDIR/debug-build" ]; then
    debug_stage="$STATE/debug/lifecycle-service"
    debug_boot=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)
    debug_recorded=$(sed -n 's/^boot_id=//p' "$debug_stage" 2>/dev/null)
    debug_migration=$(sed -n 's/^migration=//p' "$debug_stage" 2>/dev/null)
    debug_version=$(sed -n 's/^version=//p' "$debug_stage" 2>/dev/null)
    active_version=$(sed -n 's/^version=//p' "$MODDIR/module.prop" 2>/dev/null)
    case "$debug_migration" in started|ok|failed|missing) ;; *) debug_migration=unknown ;; esac
    debug_stage_state=not_recorded
    if [ -n "$debug_recorded" ]; then
      debug_stage_state=previous_boot
      if [ "$debug_boot" = "$debug_recorded" ]; then
        debug_stage_state=previous_version
        [ -z "$active_version" ] || [ "$debug_version" != "$active_version" ] || debug_stage_state=current_boot
      fi
    fi
    pending=no
    [ ! -d /data/adb/modules_update/bindhosts_personal ] || pending=yes
    printf 'diag_debug_service_stage=%s\ndiag_debug_migration=%s\ndiag_debug_update_pending=%s\n' "$debug_stage_state" "$debug_migration" "$pending"
  fi
  root_uid=$(id -u 2>/dev/null); case "$root_uid" in ''|*[!0-9]*) root_uid=unknown ;; esac
  pid=''; [ ! -r "$AGH/bin/agh.pid" ] || pid=$(cat "$AGH/bin/agh.pid")
  running=0
  if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null && [ -r "/proc/$pid/cmdline" ] && "$BB" tr '\000' ' ' < "/proc/$pid/cmdline" | "$BB" grep -Fq "$AGH/bin/abp-dns"; then running=1; fi
  listening_udp=0; is_protocol_listening '/proc/net/udp /proc/net/udp6' 07 && listening_udp=1
  listening_tcp=0; is_protocol_listening '/proc/net/tcp /proc/net/tcp6' 0A && listening_tcp=1
  listening=0; [ "$listening_udp" = 1 ] && [ "$listening_tcp" = 1 ] && listening=1
  read_redirect_state
  api GET /status 4 >/dev/null 2>&1; api_ok=$?
  filter_json=$(api GET /filtering/status 4 2>/dev/null); filter_ok=$?
  count=0; [ "$filter_ok" -ne 0 ] || count=$(rules_count "$filter_json")
  takeover=$(cat "$STATE/dns-takeover" 2>/dev/null); case "$takeover" in on|off) ;; *) takeover=unknown ;; esac
  vpn_compat=$(cat "$STATE/vpn-compat" 2>/dev/null); case "$vpn_compat" in on|off) ;; *) vpn_compat=off ;; esac
  vpn_compat_state=$(cat "$STATE/vpn-compat-state" 2>/dev/null); case "$vpn_compat_state" in vpn|netproxy_tun|netproxy_ebpf|unknown|resume_wait|error) ;; *) vpn_compat_state=none ;; esac
  wifi_pause=$(cat "${ABP_WIFI_PAUSE_FILE:-$AGH/run/wifi-pause}" 2>/dev/null); case "$wifi_pause" in wifi|resume_wait|error) ;; *) wifi_pause=none ;; esac
  classify_dns_health
  case "$state" in active) state=ready ;; paused) state=stopped ;; esac
  printf 'diag_root_uid=%s\ndiag_service_state=%s\ndiag_agh_binary_readable=%s\ndiag_loaded_rule_count=%s\n' \
    "$root_uid" "$state" "$([ -x "$AGH/bin/abp-dns" ] && echo yes || echo no)" "$count"
  printf 'diag_dns_listener=%s\ndiag_dns_listener_udp=%s\ndiag_dns_listener_tcp=%s\ndiag_dns_api=%s\ndiag_dns_takeover=%s\ndiag_dns_redirect=%s\ndiag_vpn_compat=%s\ndiag_vpn_compat_state=%s\ndiag_wifi_pause=%s\n' \
    "$listening" "$listening_udp" "$listening_tcp" "$([ "$api_ok" = 0 ] && echo yes || echo no)" "$takeover" "$redirected" "$vpn_compat" "$vpn_compat_state" "$wifi_pause"
  if [ -f "$AGH/scripts/network-diagnostics.sh" ]; then
    "$BB" sh "$AGH/scripts/network-diagnostics.sh" || echo '[提醒] 网络诊断未完成，不能据此确认网络状态。'
  else echo '[提醒] 网络诊断组件缺失，请完整更新模块。'; fi
  if [ "$running" = 1 ]; then
    sc_json=$(native_api_post /self-check '{}' 10 2>/dev/null) || sc_json=''
    if [ -n "$sc_json" ]; then
      printf '%s\n' "$sc_json" | "$BB" awk '
        function field_str(key,   pat, seg) {
          pat = "\"" key "\"[[:space:]]*:[[:space:]]*\"[^\"]*\""
          if (!match(buf, pat)) return ""
          seg = substr(buf, RSTART, RLENGTH)
          sub(/^[^:]*:[[:space:]]*"/, "", seg); sub(/"$/, "", seg); return seg
        }
        function field_num(key,   pat, seg) {
          pat = "\"" key "\"[[:space:]]*:[[:space:]]*[0-9]+"
          if (!match(buf, pat)) return 0
          seg = substr(buf, RSTART, RLENGTH)
          sub(/^[^:]*:[[:space:]]*/, "", seg); return seg + 0
        }
        { buf = buf $0 }
        END {
          v = field_str("verdict")
          if (v == "") exit
          ms = field_num("latency_ms")
          bok = field_num("bootstrap_ok"); btot = field_num("bootstrap_total")
          uok = field_num("upstream_ok"); utot = field_num("upstream_total")
          fok = field_num("fallback_ok"); ftot = field_num("fallback_total")
          printf "diag_self_check=%s\n", v
          if (v == "ok") {
            printf "[连通自检] 本地监听 (%d ms)、引导 DNS (%d/%d)、主上游 (%d/%d) 全部正常。\n", ms, bok, btot, uok, utot
          } else if (v == "bootstrap_blocked") {
            printf "[连通自检] 本地监听正常，但引导 DNS 超时或被拦截 (%d/%d)，当前网络可能阻断 53 端口；建议补充纯 IP 上游或启用明文兜底。\n", bok, btot
          } else if (v == "degraded_with_fallback") {
            printf "[连通自检] 主上游异常 (%d/%d)，备用上游可用 (%d/%d)，建议检查主 DoH/DoT 节点。\n", uok, utot, fok, ftot
          } else if (v == "upstream_failed") {
            printf "[连通自检] 本地与引导 DNS 正常，但上游 DNS 全部不可达 (%d/%d)，请检查网络/代理或切换上游。\n", uok, utot
          } else if (v == "local_listener_failed") {
            printf "[连通自检] 本地 DNS 监听无响应，请查看核心日志或重启核心。\n"
          }
        }
      ' 2>/dev/null || true
    fi
  fi
  printf 'diag_root_family=%s\ndiag_busybox=%s\n' "$(abp_root_family)" "$BB"
  printf 'diag_dns_core_running=%s\ndiag_dns_health=%s\n' "$running" "$health"
  # Only during explicit diagnosis; no additional overhead in 30s status polls.
  [ "$running" = 1 ] || pid=''
  [ ! -f "$AGH/scripts/footprint.sh" ] || "$BB" sh "$AGH/scripts/footprint.sh" "$pid"
}

# Root-side trusted Wi-Fi management. The Android app never needs location
# permission: SSIDs live in settings.conf, and vpn-compat.sh reads them from
# the existing five-second watchdog. Commas or newlines separate entries.
normalize_trusted_wifi() {
  printf '%s' "$1" | "$BB" tr '\n' ',' | "$BB" awk -F ',' '
    {
      out = ""
      for (i = 1; i <= NF; i++) {
        entry = $i
        sub(/^[ \t]+/, "", entry); sub(/[ \t]+$/, "", entry)
        if (length(entry) >= 2) {
          first = substr(entry, 1, 1); last = substr(entry, length(entry), 1)
          if ((first == "\"" && last == "\"") || (first == "\047" && last == "\047")) entry = substr(entry, 2, length(entry) - 2)
        }
        if (entry == "") continue
        if (out != "") out = out ","
        out = out entry
      }
      print out
    }'
}

# Per-app TPROXY preference lives in settings.conf so a config backup keeps it.
# Enabling it rewrites BOTH keys atomically: per_app_tproxy drives the mangle
# chain in iptables.sh while per_app_dns_mode tells the resolver to hold the
# transparent listener. A kernel without netlink dport rules (or /dev/net/tun)
# keeps the stable global redirect instead of black-holing DNS.
set_per_app_tproxy() {
  local mode=$1 dns_mode tproxy_supported=0 tproxy_tmp
  case "$mode" in on|off) ;; *) echo '[!] Expected on or off.' >&2; return 1 ;; esac
  [ -r "$AGH/settings.conf" ] || { echo '[!] Runtime settings are missing.' >&2; return 1; }
  [ -x "$AGH/bin/abp-dns" ] &&
    "$AGH/bin/abp-dns" -probe-netlink-rule >/dev/null 2>&1 && tproxy_supported=1
  if [ "$mode" = on ] && [ "$tproxy_supported" != 1 ]; then
    # Refuse to persist a mode the kernel cannot honour; the switch is also
    # disabled in the WebUI, so this only guards a stale or manual request.
    mode=off
  fi
  [ "$mode" = on ] && dns_mode=tproxy || dns_mode=redirect
  tproxy_tmp=$AGH/settings.conf.tmp.$$
  "$BB" grep -v -e '^[[:blank:]]*per_app_tproxy=' -e '^[[:blank:]]*per_app_dns_mode=' "$AGH/settings.conf" > "$tproxy_tmp" 2>/dev/null || true
  printf 'per_app_tproxy=%s\nper_app_dns_mode=%s\n' "$mode" "$dns_mode" >> "$tproxy_tmp" &&
    chmod 600 "$tproxy_tmp" && mv -f "$tproxy_tmp" "$AGH/settings.conf" ||
    { rm -f "$tproxy_tmp"; echo '[!] Cannot save the per-app TPROXY setting.' >&2; return 1; }
  if [ "$tproxy_supported" = 1 ]; then
    [ "$mode" = on ] && echo '[+] 已启用分应用精准接管（TPROXY）。' || echo '[+] 已切换为全局重定向接管。'
  else
    echo '[提醒] 当前内核不支持分应用 TPROXY，已自动使用全局重定向。' >&2
  fi
}

set_httpdns() {
  local mode=$1 httpdns_tmp
  case "$mode" in on|off) ;; *) echo '[!] Expected on or off.' >&2; return 1 ;; esac
  [ -r "$AGH/settings.conf" ] || { echo '[!] Runtime settings are missing.' >&2; return 1; }
  httpdns_tmp=$AGH/settings.conf.tmp.$$
  "$BB" awk -v value="$mode" '
    BEGIN { done=0 }
    /^[[:blank:]]*block_httpdns=/ { if (!done) { print "block_httpdns=" value; done=1 }; next }
    { print }
    END { if (!done) print "block_httpdns=" value }
  ' "$AGH/settings.conf" > "$httpdns_tmp" &&
    chmod 600 "$httpdns_tmp" && mv -f "$httpdns_tmp" "$AGH/settings.conf" ||
    { rm -f "$httpdns_tmp"; echo '[!] Cannot save the HTTPDNS fallback setting.' >&2; return 1; }
  if pause_active; then
    echo "[+] HTTPDNS fast fallback $mode (paused during VPN/Wi-Fi bypass)."
    return 0
  fi
  read_redirect_state
  if [ "$redirected" = 1 ]; then
    "$BB" sh "$AGH/scripts/iptables.sh" enable || {
      echo '[!] HTTPDNS setting saved, but applying firewall rules failed.' >&2
      return 1
    }
  fi
  echo "[+] HTTPDNS fast fallback $mode."
}

pause_active() {
  local vpn_compat vpn_state wifi_state
  vpn_compat=$(cat "$STATE/vpn-compat" 2>/dev/null)
  vpn_state=$(cat "$STATE/vpn-compat-state" 2>/dev/null)
  wifi_state=$(cat "$AGH/run/wifi-pause" 2>/dev/null)
  case "$wifi_state" in wifi|resume_wait|error) return 0 ;; esac
  if [ "$vpn_compat" != off ]; then
    case "$vpn_state" in vpn|netproxy_tun|netproxy_ebpf|unknown|resume_wait|error) return 0 ;; esac
  fi
  return 1
}

set_sni_block() {
  local mode=$1 sni_tmp sni_bak
  case "$mode" in on|off) ;; *) echo '[!] Expected on or off.' >&2; return 1 ;; esac
  [ -r "$AGH/settings.conf" ] || { echo '[!] Runtime settings are missing.' >&2; return 1; }
  if [ "$mode" = on ]; then
    "$BB" sh "$AGH/scripts/iptables.sh" sni-block-capable >/dev/null 2>&1 || {
      echo '[!] 当前内核不支持零 MitM SNI/QUIC 防绕过（需要 NFQUEUE + connbytes + mark REJECT）。' >&2
      return 1
    }
  fi
  sni_tmp=$AGH/settings.conf.tmp.$$
  sni_bak=$AGH/settings.conf.bak.$$
  cp -p "$AGH/settings.conf" "$sni_bak" 2>/dev/null || sni_bak=''
  "$BB" awk -v value="$mode" '
    BEGIN { done=0 }
    /^[[:blank:]]*sni_block=/ { if (!done) { print "sni_block=" value; done=1 }; next }
    { print }
    END { if (!done) print "sni_block=" value }
  ' "$AGH/settings.conf" > "$sni_tmp" &&
    chmod 600 "$sni_tmp" && mv -f "$sni_tmp" "$AGH/settings.conf" ||
    { rm -f "$sni_tmp" "$sni_bak"; echo '[!] Cannot save the SNI anti-bypass setting.' >&2; return 1; }
  if [ "$mode" = on ]; then
    if ! pause_active; then
      read_redirect_state
      if [ "$redirected" = 1 ]; then
        if ! native_api_post /sni-block '{"enabled":true}' 8 >/dev/null 2>&1; then
          [ -n "$sni_bak" ] && mv -f "$sni_bak" "$AGH/settings.conf" 2>/dev/null || rm -f "$sni_bak"
          echo '[!] DNS 核心未响应 SNI 开启请求，已保留原设置。' >&2
          return 1
        fi
        if ! "$BB" sh "$AGH/scripts/iptables.sh" enable-sni-block >/dev/null 2>&1; then
          native_api_post /sni-block '{"enabled":false}' 5 >/dev/null 2>&1 || true
          [ -n "$sni_bak" ] && mv -f "$sni_bak" "$AGH/settings.conf" 2>/dev/null || rm -f "$sni_bak"
          echo '[!] SNI 防火墙规则安装失败，已恢复原设置。' >&2
          return 1
        fi
      fi
    fi
    rm -f "$sni_bak"
    echo '[+] Zero-MitM SNI/QUIC anti-bypass enabled.'
  else
    rm -f "$sni_bak"
    "$BB" sh "$AGH/scripts/iptables.sh" disable-sni-block >/dev/null 2>&1 || true
    native_api_post /sni-block '{"enabled":false}' 5 >/dev/null 2>&1 || true
    echo '[+] Zero-MitM SNI/QUIC anti-bypass disabled.'
  fi
}

set_ipv6_dns() {
  local mode=$1 enable_v6=false block_v6=false ipv6_tmp port_hex pid need_restart=0
  case "$mode" in
    off) enable_v6=false; block_v6=false ;;
    redirect) enable_v6=true; block_v6=false ;;
    block) enable_v6=true; block_v6=true ;;
    *) echo '[!] Expected off, redirect, or block.' >&2; return 1 ;;
  esac
  [ -r "$AGH/settings.conf" ] || { echo '[!] Runtime settings are missing.' >&2; return 1; }
  ipv6_tmp=$AGH/settings.conf.tmp.$$
  "$BB" awk -v ev="$enable_v6" -v bv="$block_v6" '
    BEGIN { done_e=0; done_b=0 }
    /^[[:blank:]]*enable_ipv6_dns=/ { if (!done_e) { print "enable_ipv6_dns=" ev; done_e=1 }; next }
    /^[[:blank:]]*block_ipv6_dns=/ { if (!done_b) { print "block_ipv6_dns=" bv; done_b=1 }; next }
    { print }
    END {
      if (!done_b) print "block_ipv6_dns=" bv
      if (!done_e) print "enable_ipv6_dns=" ev
    }
  ' "$AGH/settings.conf" > "$ipv6_tmp" &&
    chmod 600 "$ipv6_tmp" && mv -f "$ipv6_tmp" "$AGH/settings.conf" ||
    { rm -f "$ipv6_tmp"; echo '[!] Cannot save the IPv6 DNS setting.' >&2; return 1; }

  # redirect mode needs abp-dns listening on [::1]:$redir_port (plus
  # [::1]:$tproxy_port when TPROXY is active). Restart whenever switching between
  # block/off (-tproxy-listen6 off) and redirect changes needed IPv6 sockets.
  pid=''; [ ! -r "$AGH/bin/agh.pid" ] || pid=$(cat "$AGH/bin/agh.pid")
  if is_our_process "$pid" && [ -x "$AGH/scripts/tool.sh" ]; then
    port_hex=$(printf '%04X' "${redir_port:-5591}" 2>/dev/null)
    tproxy_hex=$(printf '%04X' "${tproxy_port:-5592}" 2>/dev/null)
    if [ "$mode" = redirect ]; then
      if [ ! -r /proc/net/udp6 ] || ! "$BB" awk -v p=":$port_hex\$" 'NR > 1 && $2 ~ p && $4 == "07" { f=1 } END { exit !f }' /proc/net/udp6 2>/dev/null; then
        need_restart=1
      elif [ -r "/proc/$pid/cmdline" ] && "$BB" tr '\000' ' ' < "/proc/$pid/cmdline" 2>/dev/null | "$BB" grep -Fq -- '-tproxy-listen6 off'; then
        need_restart=1
      fi
    elif [ -r /proc/net/udp6 ] && "$BB" awk -v p=":$tproxy_hex\$" 'NR > 1 && $2 ~ p && $4 == "07" { f=1 } END { exit !f }' /proc/net/udp6 2>/dev/null; then
      need_restart=1
    fi
  fi
  if [ "$need_restart" = 1 ]; then
    "$AGH/scripts/tool.sh" stop || {
      echo '[!] IPv6 DNS setting saved, but stopping DNS core for IPv6 listener failed.' >&2
      return 1
    }
    "$AGH/scripts/tool.sh" start || {
      echo '[!] IPv6 DNS setting saved, but restarting DNS core failed.' >&2
      return 1
    }
  else
    if pause_active; then
      echo "[+] IPv6 DNS mode set to $mode (paused during VPN/Wi-Fi bypass)."
      return 0
    fi
    read_redirect_state
    if [ "$redirected" = 1 ]; then
      "$BB" sh "$AGH/scripts/iptables.sh" enable || {
        echo '[!] IPv6 DNS setting saved, but applying firewall rules failed.' >&2
        return 1
      }
    fi
  fi
  echo "[+] IPv6 DNS mode set to $mode."
}

case "$1" in
  --render-user-rules)
    write_personal_filter || exit 1
    printf '[+] Rendered %s personal rules.\n' "$USER_RULE_COUNT"
    ;;
  --ensure-shared) ensure_shared_filter ;;
  --apply-personal)
    if [ "${ABP_UPDATE_LOCKED:-0}" != 1 ]; then
      export ABP_UPDATE_LOCKED=1
      exec "$BB" flock -n "$STATE/update.lock" /system/bin/sh "$0" --apply-personal
    fi
    apply_personal_rules
    ;;
  --sync-shared)
    if [ "${ABP_UPDATE_LOCKED:-0}" != 1 ]; then
      export ABP_UPDATE_LOCKED=1
      exec "$BB" flock -n "$STATE/update.lock" /system/bin/sh "$0" --sync-shared
    fi
    sync_shared_rules
    ;;
  --dns-policy-info)
    read_dns_policy
    print_dns_policy
    ;;
  --dns-policy)
    if [ "${ABP_UPDATE_LOCKED:-0}" != 1 ]; then
      export ABP_UPDATE_LOCKED=1
      exec "$BB" flock -n "$STATE/update.lock" "$BB" sh "$0" "$@"
    fi
    printf '%s\n' "$2" | "$BB" grep -Eq '^(ip|nxdomain|refused):(on|off):(on|off):(on|off)(:(off|ipv4_preferred|nodata_all)(:(on|off))?)?$' || {
      echo '[!] Invalid DNS policy payload.' >&2
      exit 1
    }
    old_ifs=$IFS
    IFS=:
    set -- $2
    IFS=$old_ifs
    if [ "$#" -ge 6 ]; then
      apply_dns_policy "$1" "$2" "$3" "$4" "$5" "$6"
    elif [ "$#" -ge 5 ]; then
      apply_dns_policy "$1" "$2" "$3" "$4" "$5"
    else
      apply_dns_policy "$1" "$2" "$3" "$4"
    fi
    ;;
  --status) status ;;
  --get-trusted-wifi) printf '%s\n' "${trusted_wifi_ssids-}" ;;
  --current-wifi-ssid)
    ABP_AGH_DIR=$AGH ABP_STATE_DIR=$STATE "$BB" sh "$AGH/scripts/vpn-compat.sh" current-wifi-ssid
    ;;
  --set-trusted-wifi)
    [ "$#" -ge 2 ] || { echo '[!] Usage: bindhosts.sh --set-trusted-wifi <ssids>' >&2; exit 1; }
    [ -r "$AGH/settings.conf" ] || { echo '[!] Runtime settings are missing.' >&2; exit 1; }
    trusted_list=$(normalize_trusted_wifi "$2")
    trusted_escaped=$(printf '%s' "$trusted_list" | "$BB" sed 's/[\\"$`]/\\&/g')
    trusted_tmp=$AGH/settings.conf.tmp.$$
    "$BB" grep -v '^trusted_wifi_ssids=' "$AGH/settings.conf" > "$trusted_tmp" 2>/dev/null || true
    printf 'trusted_wifi_ssids="%s"\n' "$trusted_escaped" >> "$trusted_tmp" &&
      chmod 600 "$trusted_tmp" && mv -f "$trusted_tmp" "$AGH/settings.conf" ||
      { rm -f "$trusted_tmp"; echo '[!] Cannot save the trusted Wi-Fi list.' >&2; exit 1; }
    echo '[+] Trusted Wi-Fi list saved; the DNS watchdog applies it without location permission.'
    ;;
  --device-brand) device_brand; echo ;;
  --disable-private-dns) disable_private_dns ;;
  --clear-app-cache) clear_app_cache "$2" ;;
  --clear-cache)
    api POST /cache_clear '{}' 8 >/dev/null || { echo '[!] DNS 缓存清理失败：本地 API 不可用。' >&2; exit 1; }
    echo '[+] DNS 缓存已清理。'
    ;;
  --reset-stats)
    native_api_post /stats-reset '{}' 5 >/dev/null || { echo '[!] 统计数据重置失败：本地 API 不可用。' >&2; exit 1; }
    echo '[+] 统计数据已重置。'
    ;;
  --subscription-set) subscription_set_action "$2" "$3" "$4" "$5" ;;
  --subscription-remove) subscription_remove_action "$2" "$3" ;;
  --subscription-cleanup) subscription_cleanup_action "$2" ;;
  --pause) "$AGH/scripts/tool.sh" stop ;;
  --dns-save|--dns-restore)
    if [ "${ABP_UPDATE_LOCKED:-0}" != 1 ]; then
      export ABP_UPDATE_LOCKED=1
      exec "$BB" flock -n "$STATE/update.lock" "$BB" sh "$0" "$@"
    fi
    case "$2" in ''|*[!A-Za-z0-9+/=]*) exit 1;; esac
    [ ${#2} -le 24000 ] || exit 1
    printf '%s' "$2" | "$BB" base64 -d | "$AGH/bin/adblock-bootstrap" dns "${1#--dns-}"
    dns_result=$?
    if [ "$dns_result" = 3 ]; then
      "$AGH/scripts/iptables.sh" disable || echo '[!] 本模块 DNS 接管清理未确认，请查看环境诊断。' >&2
    fi
    exit "$dns_result"
    ;;
  --resume)
    # start now reconciles a running resolver's listener and firewall state;
    # avoid an unnecessary DNS interruption when merely resuming.
    "$AGH/scripts/tool.sh" start && ensure_shared_filter
    ;;
  --auto-update)
    if [ "${ABP_UPDATE_LOCKED:-0}" != 1 ]; then
      abp_mkdir_p "$STATE/webui-jobs" || exit 1
      export ABP_UPDATE_LOCKED=1
      exec "$BB" flock -n "$STATE/webui-jobs/worker.lock" "$BB" flock -n "$STATE/update.lock" "$BB" sh "$0" --auto-update
    fi
    auto_update_rules
    ;;
  --update)
    if [ "${ABP_UPDATE_LOCKED:-0}" != 1 ]; then
      export ABP_UPDATE_LOCKED=1
      exec "$BB" flock -n "$STATE/update.lock" /system/bin/sh "$0" --update
    fi
    update_rules
    ;;
  --rollback-history)
    key=$2
    case "$key" in [0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9]-[0-9]*) ;; *) echo '[!] Invalid history key.' >&2; exit 1 ;; esac
    restore_snapshot "$key"
    ;;
  --rollback)
    latest=$($BB ls -1t "$HISTORY"/*.tar.gz 2>/dev/null | $BB head -n 1)
    [ -n "$latest" ] || { echo '[!] No saved snapshot.' >&2; exit 1; }
    key=${latest##*/}; key=${key%.tar.gz}
    exec /system/bin/sh "$0" --rollback-history "$key"
    ;;
  --diagnose) diagnose ;;
  --storage-report) "$BB" sh "$AGH/scripts/footprint.sh" ;;
  --notice)
    # Thin pass-through for the WebUI: the channel's fetch stays in
    # scripts/notice.sh (bin/curl), never in the App.
    shift
    exec "$BB" sh "$AGH/scripts/notice.sh" "$@"
    ;;
  --feedback)
    # In-app feedback submission stays in scripts/feedback-submit.sh (bin/curl),
    # so the App never needs network access itself.
    shift
    exec "$BB" sh "$AGH/scripts/feedback-submit.sh" "$@"
    ;;
  --set-notice)
    case "$2" in on|off) ;; *) echo '[!] Expected on or off.' >&2; exit 1 ;; esac
    [ -r "$AGH/settings.conf" ] || { echo '[!] Runtime settings are missing.' >&2; exit 1; }
    notice_tmp=$AGH/settings.conf.tmp.$$
    "$BB" grep -v '^[[:blank:]]*notice_enabled=' "$AGH/settings.conf" > "$notice_tmp" 2>/dev/null || true
    printf 'notice_enabled=%s\n' "$2" >> "$notice_tmp" &&
      chmod 600 "$notice_tmp" && mv -f "$notice_tmp" "$AGH/settings.conf" ||
      { rm -f "$notice_tmp"; echo '[!] Cannot save the notice setting.' >&2; exit 1; }
    echo "[+] Maintenance notices and polls $2."
    ;;
  --set-per-app-tproxy)
    set_per_app_tproxy "$2" || exit 1
    # Rebuild the takeover so the new mode applies: stop clears the old chain,
    # then start re-reads settings.conf and installs the matching rules.
    "$AGH/scripts/tool.sh" stop || exit 1
    "$AGH/scripts/tool.sh" start
    ;;
  --set-httpdns|--set-sni-block|--set-ipv6-dns)
    if [ "${ABP_DNS_TRANSITION_LOCKED:-0}" != 1 ] && [ -n "${STATE:-}" ] &&
       { command -v flock >/dev/null 2>&1 || "$BB" flock --version >/dev/null 2>&1; }; then
      export ABP_DNS_TRANSITION_LOCKED=1
      exec "$BB" flock "$STATE/dns-transition.lock" "$BB" sh "$0" "$@"
    fi
    case "$1" in
      --set-httpdns) set_httpdns "$2" || exit 1 ;;
      --set-sni-block) set_sni_block "$2" || exit 1 ;;
      --set-ipv6-dns) set_ipv6_dns "$2" || exit 1 ;;
    esac
    ;;
  --observe) observe_capture "$2" "$3" "${4:-}" ;;
  --sni-observe)
    case "$2" in
      on) sni_observe_on ;;
      off) sni_observe_off ;;
      *) echo '[!] Expected on or off.' >&2; exit 1 ;;
    esac
    ;;
  --recover-observation) recover_observation ;;
  --filtering)
    case "$2" in on) enabled=true ;; off) enabled=false ;; *) echo '[!] Expected on or off.' >&2; exit 1 ;; esac
    filtering=$(api GET /filtering/status 4) || { echo '[!] abp-dns API is unavailable.' >&2; exit 1; }
    interval=$(printf '%s' "$filtering" | "$BB" grep -Eo '"interval"[[:space:]]*:[[:space:]]*[0-9]+' | "$BB" head -n 1 | "$BB" cut -d: -f2 | "$BB" tr -d '[:space:]')
    case "$interval" in ''|*[!0-9]*) echo '[!] Cannot read filter update interval.' >&2; exit 1 ;; esac
    api POST /filtering/config "{\"enabled\":$enabled,\"interval\":$interval}" 8 || exit 1
    takeover=$(cat "$STATE/dns-takeover" 2>/dev/null || echo '')
    vpn_compat_state=$(cat "$STATE/vpn-compat-state" 2>/dev/null || echo none)
    wifi_pause=$(cat "${ABP_WIFI_PAUSE_FILE:-$AGH/run/wifi-pause}" 2>/dev/null || echo none)
    if [ "$takeover" = on ] && [ "${vpn_compat_state:-none}" = none ] && [ "${wifi_pause:-none}" = none ]; then
      pid=''; [ ! -r "$AGH/bin/agh.pid" ] || pid=$(cat "$AGH/bin/agh.pid" 2>/dev/null || echo '')
      if [ "$2" = off ]; then
        "$BB" sh -c 'MOD_PATH="$1"; AGH_DIR=/data/adb/adblockpro; . "$AGH_DIR/scripts/base.sh" && update_description "🟡 DNS running (filtering paused)" "🟡 DNS 运行中（过滤已暂停）"' sh "$MODDIR" >/dev/null 2>&1 || true
      elif is_our_process "$pid"; then
        "$BB" sh -c 'MOD_PATH="$1"; AGH_DIR=/data/adb/adblockpro; . "$AGH_DIR/scripts/base.sh" && update_description "🟢 DNS filtering [PID: $2]" "🟢 DNS 防护运行中 [PID: $2]"' sh "$MODDIR" "$pid" >/dev/null 2>&1 || true
      fi
    fi
    echo "[+] DNS filtering $2; DNS resolver remains available."
    ;;
  --takeover)
    case "$2" in
      on)
        pid=''; [ ! -r "$AGH/bin/agh.pid" ] || pid=$(cat "$AGH/bin/agh.pid")
        is_our_process "$pid" || { echo '[!] abp-dns is not running.' >&2; exit 1; }
        is_dns_listening || { echo '[!] Both TCP and UDP DNS listeners must be ready before redirecting.' >&2; exit 1; }
        ;;
      off) ;;
      *) echo '[!] Expected on or off.' >&2; exit 1 ;;
    esac
    "$BB" sh "$AGH/scripts/vpn-compat.sh" set-takeover "$2" || exit 1
    ;;
  --restart)
    "$AGH/scripts/tool.sh" stop || exit 1
    "$AGH/scripts/tool.sh" start
    ;;
  --factory-reset)
    exec "$BB" sh "$AGH/scripts/factory-reset.sh" "${2:-}"
    ;;
  --backup-export)
    exec "$BB" sh "$AGH/scripts/config-backup.sh" backup
    ;;
  --backup-restore)
    printf '%s\n' "$2" | "$BB" grep -Eq '^AdBlock-Pro-config-[0-9]{8}-[0-9]{6}(-[0-9]{1,10})?\.tar\.gz$' || { echo '[!] Invalid backup filename.' >&2; exit 1; }
    exec "$BB" sh "$AGH/scripts/config-backup.sh" restore "$2"
    ;;
  --check-domain)
    domain=$(printf '%s' "$2" | $BB tr '[:upper:]' '[:lower:]')
    valid_domain "$domain" || { echo '[!] Invalid domain.' >&2; exit 1; }
    api GET "/filtering/check_host?name=$domain" 15
    ;;
  --set-auto-update)
    case "$2" in on) interval=24 ;; off) interval=0 ;; *) exit 1 ;; esac
    pid=''; [ ! -r "$AGH/bin/agh.pid" ] || pid=$(cat "$AGH/bin/agh.pid")
    if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null && [ -r "/proc/$pid/cmdline" ] && "$BB" tr '\000' ' ' < "/proc/$pid/cmdline" | "$BB" grep -Fq "$AGH/bin/abp-dns"; then
      filtering=$(api GET /filtering/status 4) || exit 1
      enabled=$(printf '%s' "$filtering" | json_top_bool enabled)
      case "$enabled" in true|false) ;; *) echo '[!] Cannot read the current filtering state.' >&2; exit 1 ;; esac
      api POST /filtering/config "{\"enabled\":$enabled,\"interval\":$interval}" 5
    fi
    ;;
  *) echo '[!] Unsupported action.' >&2; exit 1 ;;
esac
