#!/system/bin/sh
# Optional VPN/TUN compatibility for module-owned DNS interception.
AGH_DIR=${ABP_AGH_DIR:-/data/adb/adblockpro}
STATE_DIR=${ABP_STATE_DIR:-/data/adb/bindhosts_personal}
MOD_PATH=${ABP_MODULE_DIR:-/data/adb/modules/bindhosts_personal}
SYS_CLASS_NET=${ABP_SYS_CLASS_NET:-/sys/class/net}
PROC_ROOT=${ABP_PROC_ROOT:-/proc}
NETPROXY_DIR=${ABP_NETPROXY_DIR:-/data/adb/modules/netproxy}
umask 077

if [ -z "${BB:-}" ]; then
  . "$AGH_DIR/scripts/compat.sh" || exit 1
fi

# Serialize takeover transitions with tool.sh start/stop and explicit user
# changes. The five-second service monitor must never wait behind boot startup.
# Pure read-only queries bypass the transition lock so WebUI/App helpers stay
# responsive while a slow start is still holding it.
case "$1" in
  netproxy-status|current-wifi-ssid|proxy-conflict) readonly_query=1 ;;
  *) readonly_query=0 ;;
esac
if [ "$readonly_query" != 1 ] && [ "${ABP_DNS_TRANSITION_LOCKED:-0}" != 1 ]; then
  export ABP_DNS_TRANSITION_LOCKED=1
  if [ "$1" = watch ]; then
    "$BB" flock -n "$STATE_DIR/dns-transition.lock" "$BB" sh "$0" "$@" >/dev/null 2>&1 || exit 0
    exit 0
  fi
  exec "$BB" flock "$STATE_DIR/dns-transition.lock" "$BB" sh "$0" "$@"
fi

STATE_FILE=$STATE_DIR/vpn-compat-state
COUNT_FILE=$STATE_DIR/vpn-clear-count
# Trusted Wi-Fi is an independent pause reason. Keep it in its own state file
# so a VPN/proxy transition can never overwrite it (and vice versa). The run
# directory is runtime-only, like the local control socket.
PAUSE_DIR=${ABP_PAUSE_DIR:-$AGH_DIR/run}
WIFI_STATE_FILE=$PAUSE_DIR/wifi-pause
WIFI_COUNT_FILE=$PAUSE_DIR/wifi-clear-count
FIREWALL=$AGH_DIR/scripts/iptables.sh
# Experimental SNI observation must never survive a DNS pause. iptables.sh
# disable already removes it, but pause paths call this first so a partial
# disable failure cannot leave ADGUARD_SNI_OBS behind.
# Check whether our own abp-dns owns port 3000 before falling back to Basic Auth over HTTP.
our_core_port_3000_allowed() {
  local pid
  [ -r "$AGH_DIR/bin/agh.pid" ] || return 1
  pid=$(cat "$AGH_DIR/bin/agh.pid" 2>/dev/null)
  case "$pid" in ''|*[!0-9]*) return 1 ;; esac
  [ -r "$PROC_ROOT/$pid/cmdline" ] || return 1
  "$BB" tr '\000' ' ' < "$PROC_ROOT/$pid/cmdline" | "$BB" grep -Fq "$AGH_DIR/bin/abp-dns"
}

sni_block_api_post() {
  local payload=$1 sock curl_bin auth url
  sock=${ABP_CONTROL_SOCK:-$AGH_DIR/run/abp-dns.sock}
  url=${ABP_CONTROL_SNI_BLOCK_URL:-http://127.0.0.1:3000/api/v1/sni-block}
  for curl_bin in "${CURL:-}" "${ABP_CURL:-}" /data/adb/adblockpro/bin/curl /system/bin/curl "$(command -v curl 2>/dev/null)"; do
    [ -n "$curl_bin" ] && [ -x "$curl_bin" ] || continue
    if [ -n "$sock" ] && [ -S "$sock" ]; then
      "$curl_bin" --unix-socket "$sock" --noproxy '*' --silent --fail --connect-timeout 1 --max-time 3 \
        -H 'Content-Type: application/json' \
        -X POST --data-binary "$payload" "http://localhost/api/v1/sni-block" >/dev/null 2>&1
      return $?
    fi
    our_core_port_3000_allowed || return 1
    [ -r "$AGH_DIR/admin.auth" ] || return 1
    auth=$(cat "$AGH_DIR/admin.auth" 2>/dev/null) || return 1
    "$curl_bin" --noproxy '*' --basic --silent --fail --connect-timeout 1 --max-time 3 \
      --user "$auth" -H 'Content-Type: application/json' \
      -X POST --data-binary "$payload" "$url" >/dev/null 2>&1
    return $?
  done
  return 1
}

sni_firewall_cleanup() {
  "$BB" sh "$FIREWALL" disable-sni-block >/dev/null 2>&1 || true
  "$BB" sh "$FIREWALL" disable-sni-nfqueue >/dev/null 2>&1 || true
  sni_block_api_post '{"enabled":false}' >/dev/null 2>&1 || true
}

# Cleanup SNI firewall rules AND notify abp-dns whenever DNS takeover is torn
# down while abp-dns keeps running (e.g. takeover OFF or Wi-Fi pause).
disable_takeover_firewall() {
  local rc=0
  "$BB" sh "$FIREWALL" disable || rc=1
  if [ -f "$STATE_DIR/sni-observe" ]; then
    rm -f "$STATE_DIR/sni-observe" 2>/dev/null || true
    # Best-effort notify /sni-observe off over UDS if available.
    if [ -S "${ABP_CONTROL_SOCK:-$AGH_DIR/run/abp-dns.sock}" ]; then
      for curl_bin in "${CURL:-}" "${ABP_CURL:-}" /data/adb/adblockpro/bin/curl /system/bin/curl "$(command -v curl 2>/dev/null)"; do
        [ -n "$curl_bin" ] && [ -x "$curl_bin" ] || continue
        "$curl_bin" --unix-socket "${ABP_CONTROL_SOCK:-$AGH_DIR/run/abp-dns.sock}" --noproxy '*' \
          --silent --connect-timeout 1 --max-time 2 -H 'Content-Type: application/json' \
          -X POST --data-binary '{"enabled":false}' "http://localhost/api/v1/sni-observe" >/dev/null 2>&1 || true
        break
      done
    fi
  fi
  return "$rc"
}

# Re-arm optional zero-MitM SNI/QUIC enforcement after DNS takeover is active.
# Always fail-open: any error tears down SNI rules without impacting DNS.
sync_sni_block() {
  [ "${sni_block:-off}" = on ] || return 0
  if sni_block_api_post '{"enabled":true}'; then
    if ! "$BB" sh "$FIREWALL" enable-sni-block >/dev/null 2>&1; then
      "$BB" sh "$FIREWALL" disable-sni-block >/dev/null 2>&1 || true
      sni_block_api_post '{"enabled":false}' >/dev/null 2>&1 || true
    fi
  fi
  return 0
}
HISTORY=$AGH_DIR/history.log

read_switch() {
  local value
  value=$(cat "$1" 2>/dev/null)
  case "$value" in on|off) printf '%s' "$value" ;; *) printf 'unknown' ;; esac
}

write_atomic() {
  local file value
  file=$1 value=$2
  printf '%s\n' "$value" > "$file.tmp.$$" && chmod 600 "$file.tmp.$$" && mv -f "$file.tmp.$$" "$file"
}

current_state() {
  local state
  state=$(cat "$STATE_FILE" 2>/dev/null)
  case "$state" in vpn|netproxy_tun|netproxy_ebpf|unknown|resume_wait|error) printf '%s' "$state" ;; *) printf 'none' ;; esac
}

# Independent pause reason: trusted Wi-Fi. An unreadable/absent file means the
# reason is clear; vpn and wifi never share a state file.
wifi_state() {
  local state
  state=$(cat "$WIFI_STATE_FILE" 2>/dev/null)
  case "$state" in wifi|resume_wait|error) printf '%s' "$state" ;; *) printf 'none' ;; esac
}

ensure_pause_dir() {
  [ -d "$PAUSE_DIR" ] || "$BB" mkdir -p "$PAUSE_DIR" 2>/dev/null
}

write_wifi_atomic() {
  local file value
  file=$1 value=$2
  ensure_pause_dir || return 1
  printf '%s\n' "$value" > "$file.tmp.$$" && chmod 600 "$file.tmp.$$" && mv -f "$file.tmp.$$" "$file"
}

clear_wifi_pause() {
  rm -f "$WIFI_STATE_FILE" "$WIFI_COUNT_FILE"
}

# Strictly confirm the module redirect chain is gone before skipping a rebuild.
firewall_absent() {
  "$BB" sh "$FIREWALL" status >/dev/null 2>&1
  [ $? -eq 1 ]
}

# Strictly confirm main IPv4 DNS takeover (REDIRECT or TPROXY) is absent,
# ignoring auxiliary chains (e.g. SNI_BLK / HTTPDNS) that must not block recovery.
main_takeover_absent() {
  "$BB" sh "$FIREWALL" status-ipv4 >/dev/null 2>&1
  [ $? -eq 1 ]
}

# Revive the service watchdog after a soft reboot or vendor process kill so
# VPN/trusted-Wi-Fi bypass and auto-recovery never stall waiting for ticks.
ensure_watchdog() {
  local mod_dir=$MOD_PATH
  [ -d "$mod_dir" ] || mod_dir=/data/adb/modules_update/bindhosts_personal
  [ -r "$mod_dir/service.sh" ] || return 0
  [ -x "$AGH_DIR/scripts/detach.sh" ] || return 0
  "$BB" grep -Fq -- '--watchdog' "$mod_dir/service.sh" 2>/dev/null || return 0
  ABP_DNS_TRANSITION_LOCKED=0 "$BB" sh "$AGH_DIR/scripts/detach.sh" "$BB" \
    "$BB" sh "$mod_dir/service.sh" --watchdog >/dev/null 2>&1 &
}

log_transition() {
  local message
  message=$1
  "$BB" sh "${ABP_HISTORY_LOG_SCRIPT:-$AGH_DIR/scripts/history-log.sh}" \
    "$HISTORY" line "$(printf '%s [VPN 兼容] %s' "$(date '+%Y-%m-%d %H:%M:%S')" "$message")" || true
}

# Reuse each Root family's description API, only on state changes. A cosmetic
# failure must never affect DNS cleanup or automatic recovery.
describe_state() (
  . "$AGH_DIR/scripts/base.sh" || exit 1
  if ! core_ready; then
    update_description '🔴 DNS core/listeners not ready' '🔴 DNS 核心或监听未就绪'
    exit
  fi
  case "$1" in
    vpn) update_description '🟡 DNS running (VPN bypass)' '🟡 DNS 运行中（VPN 旁路）' ;;
    netproxy_tun|netproxy_ebpf) update_description '🟡 DNS running (NetProxy bypass)' '🟡 DNS 运行中（NetProxy 旁路）' ;;
    unknown) update_description '🟡 DNS running (proxy state unknown)' '🟡 DNS 运行中（代理状态未知）' ;;
    resume_wait) update_description '🟡 DNS running (waiting for proxy)' '🟡 DNS 运行中（等待代理稳定停止）' ;;
    wifi) update_description '🟡 DNS running (trusted Wi-Fi pause)' '🟡 DNS 运行中（可信 Wi-Fi 暂停）' ;;
    off) update_description '🟡 DNS running (takeover OFF)' '🟡 DNS 运行中（接管关闭）' ;;
    active)
      pid=$(cat "$AGH_DIR/bin/agh.pid")
      update_description "🟢 DNS filtering [PID: $pid]" "🟢 DNS 防护运行中 [PID: $pid]" ;;
    error) update_description '🔴 DNS redirection error' '🔴 DNS 重定向错误' ;;
  esac
) >/dev/null 2>&1

describe_safely() { describe_state "$1" || true; }

is_hex_uint() {
  local hex
  case "$1" in
    0x*|0X*) hex=${1#??} ;;
    *) return 1 ;;
  esac
  [ -n "$hex" ] || return 1
  case "$hex" in *[!0-9a-fA-F]*) return 1 ;; esac
  return 0
}

# Prefer the platform iproute2 binary (also lets tests inject a mock on PATH)
# and fall back to the BusyBox ip applet. Callers fail open when neither can
# provide route state.
ip_route_show_dev() {
  local family=$1 dev=$2
  if command -v ip >/dev/null 2>&1; then
    if [ "$family" = 6 ]; then
      ip -6 route show table all dev "$dev" 2>/dev/null
    else
      ip route show table all dev "$dev" 2>/dev/null
    fi
  elif [ "$family" = 6 ]; then
    "$BB" ip -6 route show table all dev "$dev" 2>/dev/null
  else
    "$BB" ip route show table all dev "$dev" 2>/dev/null
  fi
}

# Return codes: 0 active proxy route, 1 no default/half-space route, 2 route
# state unreadable (detect_tunnel treats that as active to avoid missing real
# proxies). Treat single-family failure (e.g. IPv6 disabled) as non-fatal when
# the other family is readable, so IPv4-only devices still filter OEM tunnels.
tunnel_route_active() {
  local name=$1 family out readable=0
  for family in 4 6; do
    if out=$(ip_route_show_dev "$family" "$name"); then
      readable=1
      printf '%s\n' "$out" | "$BB" awk '
        {
          sub(/\r$/, "")
          sub(/^[ \t]+/, "")
          if ($1 == "unreachable" || $1 == "prohibit" || $1 == "blackhole" || $1 == "throw") next
          dst = ($1 == "unicast" ? $2 : $1)
          if (dst == "default" || dst == "0.0.0.0/0" || dst == "0.0.0.0/1" ||
              dst == "128.0.0.0/1" || dst == "::/0" || dst == "::/1" ||
              dst == "8000::/1") { found = 1; exit }
        }
        END { exit !found }
      ' && return 0
    fi
  done
  [ "$readable" = 1 ] && return 1
  return 2
}

# Android VpnService normally exposes a tun* interface; kernel WireGuard
# exposes wg*; root-mode TUN proxies (Mihomo/sing-box/Tailscale/etc.) may use
# custom names such as Meta, sing-tun, utun0 or tailscale0, all of which expose
# sysfs tun_flags via drivers/net/tun.c. Read tun_flags when present so L3 TUN
# (IFF_TUN = 0x0001) is matched while L2 TAP (IFF_TAP = 0x0002) is ignored;
# fall back to interface name prefixes only when tun_flags is absent.
# Known system/OEM virtual interfaces (clatd v4-*/clat*, dummy, tunnel
# placeholders) never count as VPNs even when they expose tun_flags. Other
# custom-named L3 TUNs only count when they also carry default/half-space
# routes, so OEM accelerator interfaces without VPN route semantics are ignored.
# Return codes: 0 active, 1 absent, 2 unknown (sysfs could not be read).
detect_tunnel() {
  local names name flags tun_flags unknown is_tunnel standard_name route_rc
  detected_tunnel_name=''
  [ -d "$SYS_CLASS_NET" ] || return 2
  names=$(ls -1 "$SYS_CLASS_NET" 2>/dev/null) || return 2
  unknown=0
  for name in $names; do
    case "$name" in
      lo|dummy*|tunl*|sit*|ip6tnl*|gre*|v4-*|clat*) continue ;;
    esac
    standard_name=0
    case "$name" in
      tun*|utun*|wg*|tailscale*) standard_name=1 ;;
    esac
    is_tunnel=0
    if [ -e "$SYS_CLASS_NET/$name/tun_flags" ]; then
      tun_flags=$(cat "$SYS_CLASS_NET/$name/tun_flags" 2>/dev/null) || { unknown=1; continue; }
      is_hex_uint "$tun_flags" || { unknown=1; continue; }
      # IFF_TUN (0x0001) marks L3 TUN; IFF_TAP (0x0002) marks L2 TAP.
      [ $((tun_flags & 1)) -ne 0 ] && [ $((tun_flags & 2)) -eq 0 ] && is_tunnel=1
    elif [ "$standard_name" = 1 ]; then
      is_tunnel=1
    fi
    [ "$is_tunnel" = 1 ] || continue
    # Only treat a tunnel as active when its sysfs flags include IFF_UP; if the
    # state cannot be read, fail open instead of assuming the VPN is absent.
    flags=$(cat "$SYS_CLASS_NET/$name/flags" 2>/dev/null) || { unknown=1; continue; }
    is_hex_uint "$flags" || { unknown=1; continue; }
    [ $((flags & 1)) -ne 0 ] || continue
    if [ "$standard_name" = 0 ]; then
      tunnel_route_active "$name"
      route_rc=$?
      [ "$route_rc" -eq 1 ] && continue
    fi
    detected_tunnel_name=$name
    return 0
  done
  [ "$unknown" -eq 1 ] && return 2
  return 1
}

netproxy_status() {
  local status
  [ -x "$NETPROXY_DIR/netproxyctl" ] || { echo not_installed; return 0; }
  status=$("$AGH_DIR/bin/adblock-bootstrap" netproxy-status "$NETPROXY_DIR/netproxyctl" 2>/dev/null) ||
    { echo unknown; return 0; }
  case "$status" in tun|ebpf|ebpf_direct|stopped) printf '%s\n' "$status" ;; *) echo unknown ;; esac
}

netfilter_cmds() {
  local cmd resolved fam key seen='
'
  for cmd in iptables iptables-legacy iptables-nft ip6tables ip6tables-legacy ip6tables-nft; do
    resolved=$(command -v "$cmd" 2>/dev/null) || continue
    [ -n "$resolved" ] || continue
    # Multi-call binaries (e.g. xtables-multi / Android ip6tables -> iptables)
    # share one inode and dispatch on argv[0]; dedupe per address family.
    case "$cmd" in ip6tables*) fam=v6 ;; *) fam=v4 ;; esac
    if "$BB" readlink -f "$resolved" >/dev/null 2>&1; then
      resolved=$("$BB" readlink -f "$resolved" 2>/dev/null || printf '%s' "$resolved")
    elif command -v readlink >/dev/null 2>&1; then
      resolved=$(readlink -f "$resolved" 2>/dev/null || printf '%s' "$resolved")
    fi
    key="$fam:$resolved"
    case "$seen" in *"
$key
"*) continue ;; esac
    seen="$seen$key
"
    printf '%s\n' "$cmd"
  done
}

# Match active rules reachable from OUTPUT or PREROUTING while excluding
# module-owned chains, negated port tests, and comment strings.
# Note: native nftables rules created via `nft` are invisible to *-nft -S.
detect_tproxy() {
  local cmds=$1 cmd out seen_cmd=0 seen_ok=0
  [ -n "$cmds" ] || cmds=$(netfilter_cmds)
  for cmd in $cmds; do
    seen_cmd=1
    out=$("$cmd" -w 1 -t mangle -S 2>/dev/null) || continue
    seen_ok=1
    printf '%s\n' "$out" | "$BB" awk '
      function strip_comments(line, out, pos, rest, endq) {
        out = ""
        while ((pos = index(line, "\"")) > 0) {
          out = out substr(line, 1, pos - 1) " "
          rest = substr(line, pos + 1)
          while ((endq = index(rest, "\"")) > 0 && endq > 1 && substr(rest, endq - 1, 1) == "\\") {
            rest = substr(rest, endq + 1)
          }
          if (endq == 0) return out
          line = substr(rest, endq + 1)
        }
        return out line
      }
      function has_target(line, target, n, tok, i) {
        n = split(line, tok, /[[:space:]]+/)
        for (i = 1; i < n; i++) {
          if ((tok[i] == "-j" || tok[i] == "--jump") && tok[i + 1] == target) return 1
        }
        return 0
      }
      function jump_target(line, n, tok, i) {
        n = split(line, tok, /[[:space:]]+/)
        for (i = 1; i < n; i++) {
          if (tok[i] == "-j" || tok[i] == "--jump" || tok[i] == "-g" || tok[i] == "--goto") return tok[i + 1]
        }
        return ""
      }
      {
        sub(/\r$/, "")
        if ($1 != "-A") next
        chain = $2
        if (chain == "ADGUARD_TPROXY_DNS" || chain == "ADGUARD_TPROXY_DNS6") next
        line = strip_comments($0)
        rc++
        rchain[rc] = chain
        rline[rc] = line
        tgt = jump_target(line)
        if (tgt != "" && tgt != "ADGUARD_TPROXY_DNS" && tgt != "ADGUARD_TPROXY_DNS6") {
          ec++
          efrom[ec] = chain
          eto[ec] = tgt
        }
      }
      END {
        reach["OUTPUT"] = 1
        reach["PREROUTING"] = 1
        changed = 1
        while (changed) {
          changed = 0
          for (i = 1; i <= ec; i++) {
            if ((efrom[i] in reach) && !(eto[i] in reach)) {
              reach[eto[i]] = 1
              changed = 1
            }
          }
        }
        for (i = 1; i <= rc; i++) {
          if ((rchain[i] in reach) && has_target(rline[i], "TPROXY")) exit 0
        }
        exit 1
      }
    ' && return 0
  done
  [ "$seen_cmd" -eq 1 ] && [ "$seen_ok" -eq 0 ] && return 2
  return 1
}

# Detect third-party NAT port-53 REDIRECT/DNAT rules reachable from OUTPUT or
# PREROUTING across default, legacy and nftables backends.
# Return codes: 0 active, 1 absent, 2 unknown (no backend readable).
detect_nat_dns_hijack() {
  local cmds=$1 cmd out seen_cmd=0 seen_ok=0
  [ -n "$cmds" ] || cmds=$(netfilter_cmds)
  for cmd in $cmds; do
    seen_cmd=1
    out=$("$cmd" -w 1 -t nat -S 2>/dev/null) || continue
    seen_ok=1
    printf '%s\n' "$out" | "$BB" awk '
      function strip_comments(line, out, pos, rest, endq) {
        out = ""
        while ((pos = index(line, "\"")) > 0) {
          out = out substr(line, 1, pos - 1) " "
          rest = substr(line, pos + 1)
          while ((endq = index(rest, "\"")) > 0 && endq > 1 && substr(rest, endq - 1, 1) == "\\") {
            rest = substr(rest, endq + 1)
          }
          if (endq == 0) return out
          line = substr(rest, endq + 1)
        }
        return out line
      }
      function matches_port_53(line, n, tok, i, spec, m, parts, j, r, lo, hi) {
        n = split(line, tok, /[[:space:]]+/)
        for (i = 1; i < n; i++) {
          if (tok[i] == "--dport" || tok[i] == "--dports") {
            if (i > 1 && tok[i - 1] == "!") continue
            spec = tok[i + 1]
            m = split(spec, parts, ",")
            for (j = 1; j <= m; j++) {
              if (parts[j] == "53") return 1
              if (parts[j] ~ /^[0-9]+:[0-9]+$/) {
                split(parts[j], r, ":")
                lo = r[1] + 0; hi = r[2] + 0
                if (lo <= 53 && hi >= 53) return 1
              }
            }
          }
        }
        return 0
      }
      function has_nat_target(line, n, tok, i) {
        n = split(line, tok, /[[:space:]]+/)
        for (i = 1; i < n; i++) {
          if ((tok[i] == "-j" || tok[i] == "--jump") && (tok[i + 1] == "REDIRECT" || tok[i + 1] == "DNAT")) return 1
        }
        return 0
      }
      function jump_target(line, n, tok, i) {
        n = split(line, tok, /[[:space:]]+/)
        for (i = 1; i < n; i++) {
          if (tok[i] == "-j" || tok[i] == "--jump" || tok[i] == "-g" || tok[i] == "--goto") return tok[i + 1]
        }
        return ""
      }
      function is_own_chain(c) {
        return c == "ADGUARD_REDIRECT_DNS" || c == "ADGUARD_REDIRECT_DNS6" || c == "ADGUARD_HOTSPOT_DNS"
      }
      {
        sub(/\r$/, "")
        if ($1 != "-A") next
        chain = $2
        if (is_own_chain(chain) || chain == "POSTROUTING" || chain == "INPUT") next
        line = strip_comments($0)
        rc++
        rchain[rc] = chain
        rline[rc] = line
        tgt = jump_target(line)
        if (tgt != "" && !is_own_chain(tgt)) {
          ec++
          efrom[ec] = chain
          eto[ec] = tgt
        }
      }
      END {
        reach["OUTPUT"] = 1
        reach["PREROUTING"] = 1
        changed = 1
        while (changed) {
          changed = 0
          for (i = 1; i <= ec; i++) {
            if ((efrom[i] in reach) && !(eto[i] in reach)) {
              reach[eto[i]] = 1
              changed = 1
            }
          }
        }
        for (i = 1; i <= rc; i++) {
          if ((rchain[i] in reach) && matches_port_53(rline[i]) && has_nat_target(rline[i])) exit 0
        }
        exit 1
      }
    ' && return 0
  done
  [ "$seen_cmd" -eq 1 ] && [ "$seen_ok" -eq 0 ] && return 2
  return 1
}

# Prefer the bounded Go detector (immune to BusyBox timeout/awk quirks).
# Fall back to shell probing when the helper is absent or older than #252.
probe_bootstrap_proxy_conflict() {
  local bin="$AGH_DIR/bin/adblock-bootstrap" out
  [ -x "$bin" ] || return 1
  out=$("$bin" proxy-conflict 2>/dev/null) || return 1
  case "$out" in
    tproxy|nat_dns|none|unknown) printf '%s\n' "$out"; return 0 ;;
    *) return 1 ;;
  esac
}

proxy_conflict() {
  local helper_out cmds tp rc
  if helper_out=$(probe_bootstrap_proxy_conflict); then
    printf '%s\n' "$helper_out"
    return 0
  fi
  cmds=$(netfilter_cmds)
  detect_tproxy "$cmds"; tp=$?
  [ "$tp" != 0 ] || { echo tproxy; return 0; }
  detect_nat_dns_hijack "$cmds"; rc=$?
  [ "$rc" != 0 ] || { echo nat_dns; return 0; }
  if [ "$tp" -eq 2 ] && [ "$rc" -eq 2 ]; then
    echo unknown
  else
    echo none
  fi
}

# Unified Go detector for the 5-second watchdog hot path: inspects /sys/class/net
# tunnels, parallel netfilter proxy conflicts, and NetProxy status in one process.
# Falls back to the shell pipeline when adblock-bootstrap is absent or older.
probe_bootstrap_vpn() {
  local bin="$AGH_DIR/bin/adblock-bootstrap" out
  bootstrap_takeover_absent=0
  [ -x "$bin" ] || return 1
  out=$("$bin" vpn-probe --sys-class-net "$SYS_CLASS_NET" --netproxy-ctl "$NETPROXY_DIR/netproxyctl" --report-takeover 2>/dev/null) ||
    out=$("$bin" vpn-probe --sys-class-net "$SYS_CLASS_NET" --netproxy-ctl "$NETPROXY_DIR/netproxyctl" 2>/dev/null) || return 1
  case "$out" in
    'active|vpn|'*)
      pause_reason=vpn
      detected_tunnel_name=${out#active|vpn|}
      return 0 ;;
    'active|vpn')
      pause_reason=vpn
      detected_tunnel_name=''
      return 0 ;;
    'active|netproxy_tun'|'active|netproxy_ebpf')
      pause_reason=${out#active|}
      detected_tunnel_name=''
      return 0 ;;
    'absent|takeover_absent')
      detected_tunnel_name=''
      bootstrap_takeover_absent=1
      return 10 ;;
    absent)
      detected_tunnel_name=''
      return 10 ;;
    unknown)
      detected_tunnel_name=''
      return 11 ;;
    *) return 1 ;;
  esac
}

detect_proxy() {
  local tunnel np_status helper_out cmds vp_rc
  probe_bootstrap_vpn
  vp_rc=$?
  case "$vp_rc" in
    0) return 0 ;;
    10) return 1 ;;
    11) return 2 ;;
  esac
  detect_tunnel; tunnel=$?
  [ "$tunnel" != 0 ] || { pause_reason=vpn; return 0; }
  if helper_out=$(probe_bootstrap_proxy_conflict); then
    case "$helper_out" in
      tproxy|nat_dns) pause_reason=vpn; return 0 ;;
    esac
  else
    cmds=$(netfilter_cmds)
    # Treat single-table read failures (e.g. kernels without mangle) as absent
    # here to avoid permanently pausing DNS takeover when no tunnel is active.
    if detect_tproxy "$cmds" || detect_nat_dns_hijack "$cmds"; then
      pause_reason=vpn
      return 0
    fi
  fi
  np_status=$(netproxy_status)
  case "$np_status" in
    tun|ebpf) pause_reason="netproxy_$np_status"; return 0 ;;
    ebpf_direct) return "$tunnel" ;;
    unknown) return 2 ;;
    *) return "$tunnel" ;;
  esac
}

# Android exposes the connected SSID through `cmd wifi status`; no location
# permission is needed because the query runs as root. Prefer the platform
# binary but allow an injected command for tests and diagnostics.
wifi_status_output() {
  local bin=${ABP_CMD_WIFI:-/system/bin/cmd}
  [ -n "$bin" ] && [ -x "$bin" ] || return 1
  "$bin" wifi status 2>/dev/null
}

# Parse the first `SSID:` field. Quoted SSIDs may contain spaces and UTF-8;
# backslash-escaped quotes are unescaped. Disconnected states expose
# <unknown ssid> or an empty value and must never match a trusted entry.
parse_wifi_ssid() {
  "$BB" awk '
    { sub(/\r$/, "") }
    {
      field = index($0, "SSID:")
      if (field == 0) next
      rest = substr($0, field + 5)
      sub(/^[ \t]+/, "", rest)
      if (substr(rest, 1, 1) == "\"") {
        rest = substr(rest, 2)
        out = ""
        length_rest = length(rest)
        for (i = 1; i <= length_rest; i++) {
          c = substr(rest, i, 1)
          if (c == "\\") {
            escaped = substr(rest, i + 1, 1)
            if (escaped == "\"" || escaped == "\\") { out = out escaped; i++; continue }
            out = out c
            continue
          }
          if (c == "\"") break
          out = out c
        }
        print out
        exit
      }
      comma = index(rest, ",")
      if (comma > 0) rest = substr(rest, 1, comma - 1)
      sub(/[ \t]+$/, "", rest)
      print rest
      exit
    }
  '
}

current_wifi_ssid() {
  local output ssid
  output=$(wifi_status_output) || return 1
  [ -n "$output" ] || return 1
  ssid=$(printf '%s\n' "$output" | parse_wifi_ssid)
  case "$ssid" in ''|'<unknown ssid>'|'<unknown>'|'unknown') return 1 ;; esac
  printf '%s' "$ssid"
}

trusted_wifi_list() {
  [ -r "$AGH_DIR/settings.conf" ] || return 1
  load_dns_settings || return 1
  printf '%s' "${trusted_wifi_ssids-}"
}

# Empty (or quotes-only) list means the feature is disabled: no SSID query and
# no extra state files, so a default install pays nothing for this feature.
trusted_wifi_configured() {
  local list
  list=$(trusted_wifi_list) || return 1
  [ -n "$list" ] || return 1
  printf '%s' "$list" | "$BB" awk '
    {
      gsub(/\r/, "")
      count = split($0, entries, ",")
      for (i = 1; i <= count; i++) {
        entry = entries[i]
        sub(/^[ \t]+/, "", entry); sub(/[ \t]+$/, "", entry)
        if (length(entry) >= 2) {
          first = substr(entry, 1, 1); last = substr(entry, length(entry), 1)
          if ((first == "\"" && last == "\"") || (first == "\047" && last == "\047")) entry = substr(entry, 2, length(entry) - 2)
        }
        if (entry != "") { found = 1; exit }
      }
    }
    END { exit !found }
  '
}

# Comma or newline separated entries; surrounding whitespace and optional
# shell-style quotes are trimmed before an exact, case-sensitive comparison.
trusted_wifi_contains() {
  local ssid=$1 list
  [ -n "$ssid" ] || return 1
  list=$(trusted_wifi_list) || return 1
  [ -n "$list" ] || return 1
  printf '%s' "$list" | "$BB" awk -v target="$ssid" '
    {
      gsub(/\r/, "")
      count = split($0, entries, ",")
      for (i = 1; i <= count; i++) {
        entry = entries[i]
        sub(/^[ \t]+/, "", entry); sub(/[ \t]+$/, "", entry)
        if (length(entry) >= 2) {
          first = substr(entry, 1, 1); last = substr(entry, length(entry), 1)
          if ((first == "\"" && last == "\"") || (first == "\047" && last == "\047")) entry = substr(entry, 2, length(entry) - 2)
        }
        if (entry == target) { found = 1; exit }
      }
    }
    END { exit !found }
  '
}

# Pause takeover because the device joined a trusted network. Mirrors
# set_pause(): only touch the firewall when it is not confirmed absent.
set_wifi_pause() {
  local previous
  previous=$(wifi_state)
  if ! write_wifi_atomic "$WIFI_STATE_FILE" wifi; then
    log_transition '无法保存可信 Wi-Fi 暂停状态；未确认 DNS 重定向状态。'
    sni_firewall_cleanup
    "$BB" sh "$FIREWALL" disable >/dev/null 2>&1 || true
    describe_safely error
    return 1
  fi
  rm -f "$WIFI_COUNT_FILE"
  if [ "$previous" = wifi ] && firewall_absent; then
    return 0
  fi
  sni_firewall_cleanup
  if ! "$BB" sh "$FIREWALL" disable >/dev/null; then
    write_wifi_atomic "$WIFI_STATE_FILE" error || true
    [ "$previous" = error ] || log_transition '移除 DNS 重定向失败（可信 Wi-Fi 暂停）；兼容状态异常，请检查防火墙。'
    [ "$previous" = error ] || describe_safely error
    return 1
  fi
  case "$previous" in
    wifi|resume_wait) ;;
    *)
      describe_safely wifi
      log_transition '已进入可信 Wi-Fi，已暂停本模块 DNS 重定向；过滤核心继续运行。'
      ;;
  esac
  return 0
}

# Advance the trusted-Wi-Fi pause state once per watchdog tick.
# 0 = Wi-Fi keeps takeover paused, 1 = not involved, 3 = pause just cleared and
# the caller may resume once no other reason is active.
evaluate_wifi_pause() {
  local previous ssid count
  previous=$(wifi_state)
  if ! trusted_wifi_configured; then
    case "$previous" in
      none) return 1 ;;
      *) clear_wifi_pause; log_transition '已离开可信 Wi-Fi，可信 Wi-Fi 暂停已解除。'; return 3 ;;
    esac
  fi
  ssid=$(current_wifi_ssid 2>/dev/null) || ssid=''
  if [ -n "$ssid" ] && trusted_wifi_contains "$ssid"; then
    set_wifi_pause || true
    return 0
  fi
  case "$previous" in
    wifi)
      write_wifi_atomic "$WIFI_COUNT_FILE" 1 || return 0
      write_wifi_atomic "$WIFI_STATE_FILE" resume_wait || return 0
      firewall_absent || "$BB" sh "$FIREWALL" disable >/dev/null 2>&1 || true
      return 0
      ;;
    resume_wait|error)
      count=$(cat "$WIFI_COUNT_FILE" 2>/dev/null)
      case "$count" in ''|*[!0-9]*) count=0 ;; esac
      count=$((count + 1))
      if [ "$count" -ge 3 ]; then
        clear_wifi_pause
        log_transition '已离开可信 Wi-Fi，可信 Wi-Fi 暂停已解除。'
        return 3
      fi
      write_wifi_atomic "$WIFI_COUNT_FILE" "$count" || return 0
      return 0
      ;;
  esac
  return 1
}

set_pause() {
  local reason previous firewall_state count
  reason=$1
  previous=$(current_state)
  # Avoid rewriting state and rebuilding firewall chains every five seconds
  # when the interface and bypass are already in the expected state.
  if [ "$previous" = "$reason" ]; then
    "$BB" sh "$FIREWALL" status >/dev/null 2>&1
    firewall_state=$?
    if [ "$firewall_state" -eq 1 ]; then
      count=$(cat "$COUNT_FILE" 2>/dev/null)
      [ "$count" = 0 ] || write_atomic "$COUNT_FILE" 0 || return 1
      return 0
    fi
  fi
  write_atomic "$COUNT_FILE" 0 || return 1
  if ! write_atomic "$STATE_FILE" "$reason"; then
    log_transition '无法保存自动暂停状态；未确认 DNS 重定向状态。'
    sni_firewall_cleanup
    "$BB" sh "$FIREWALL" disable >/dev/null 2>&1 || true
    describe_safely error
    return 1
  fi
  sni_firewall_cleanup
  if ! "$BB" sh "$FIREWALL" disable >/dev/null; then
    write_atomic "$STATE_FILE" error || true
    [ "$previous" = error ] || log_transition '移除 DNS 重定向失败；兼容状态异常，请检查防火墙。'
    [ "$previous" = error ] || describe_safely error
    return 1
  fi
  if [ "$reason" != "$previous" ]; then
    describe_safely "$reason"
    case "$reason" in
      vpn)
        if [ -n "${detected_tunnel_name:-}" ]; then
          log_transition "检测到 TUN/VPN 接口（${detected_tunnel_name}），已暂停本模块 DNS 重定向；过滤核心继续运行。"
        else
          log_transition '检测到 TUN/VPN 接口，已暂停本模块 DNS 重定向；过滤核心继续运行。'
        fi
        ;;
      netproxy_tun|netproxy_ebpf) log_transition "检测到 NetProxy (${reason#netproxy_})，已暂停本模块 DNS 重定向；过滤核心继续运行。" ;;
      unknown) log_transition '无法确认代理状态，已暂时旁路 DNS 重定向以保持联网。' ;;
    esac
  fi
}

clear_pause() {
  local reason previous wifi_previous
  reason=${1:-auto}
  previous=$(current_state)
  wifi_previous=$(wifi_state)
  rm -f "$STATE_FILE" "$COUNT_FILE" "$WIFI_STATE_FILE" "$WIFI_COUNT_FILE"
  case "$reason:$wifi_previous" in
    auto:wifi|auto:resume_wait|wifi:wifi|wifi:resume_wait) log_transition '可信 Wi-Fi 已离开，已按用户偏好恢复 DNS 重定向。' ;;
  esac
  case "$reason:$previous" in
    heal:*) log_transition '检测到本模块 DNS 接管规则丢失，已自动恢复 DNS 重定向。' ;;
    auto:vpn|auto:netproxy_*|auto:unknown|auto:resume_wait|auto:error) log_transition '代理状态已连续稳定，已按用户偏好恢复 DNS 重定向。' ;;
    manual:vpn|manual:netproxy_*|manual:unknown|manual:resume_wait|manual:error) log_transition '已按用户设置关闭 VPN 自动旁路，并按 DNS 接管偏好应用规则。' ;;
    takeover-off:vpn|takeover-off:netproxy_*|takeover-off:unknown|takeover-off:resume_wait|takeover-off:error) log_transition '已按用户设置关闭 DNS 接管；自动恢复状态已清除。' ;;
  esac
}

load_dns_settings() {
  # Settings contain readonly paths; repeated sourcing can terminate ash.
  [ "${dns_settings_loaded:-0}" = 1 ] && return 0
  . "$AGH_DIR/settings.conf" || return 1
  dns_settings_loaded=1
}

# The network (or VPN) just came back and DNS takeover resumes. Answers cached
# while the network was down may be stale, so ask the resolver for a silent
# cache clear. This is best effort by design: a missing credential, curl or
# control API must never block the restoration of DNS redirection.
silent_cache_clear() {
  local cache_url curl auth sock
  sock=${ABP_CONTROL_SOCK:-$AGH_DIR/run/abp-dns.sock}
  cache_url=${ABP_CONTROL_CACHE_URL:-http://127.0.0.1:3000/control/cache_clear}
  # Deliberately not abp_find_curl: sourcing compat.sh here would re-run
  # BusyBox discovery in the middle of a takeover transition.
  for curl in "${CURL:-}" /data/adb/adblockpro/bin/curl /system/bin/curl "$(command -v curl 2>/dev/null)"; do
    [ -n "$curl" ] && [ -x "$curl" ] || continue
    if [ -n "$sock" ] && [ -S "$sock" ]; then
      "$curl" --unix-socket "$sock" --noproxy '*' --silent --fail --connect-timeout 1 --max-time 2 \
        -H 'Content-Type: application/json' \
        -X POST --data-binary '{}' "http://localhost/control/cache_clear" >/dev/null 2>&1 || true
      return 0
    fi
    [ -r "$AGH_DIR/admin.auth" ] || return 0
    auth=$(cat "$AGH_DIR/admin.auth" 2>/dev/null) || return 0
    "$curl" --noproxy '*' --basic --silent --fail --connect-timeout 1 --max-time 2 \
      --user "$auth" -H 'Content-Type: application/json' \
      -X POST --data-binary '{}' "$cache_url" >/dev/null 2>&1 || true
    return 0
  done
  return 0
}

# Push updated excluded UIDs to the running abp-dns core when per-app TPROXY
# owns the kernel policy rules (pref 9000). Without this, excluding an app in
# Settings would not take effect on IPv4 port-53 DNS until the next restart.
sync_tproxy_exclusions() {
  local app_filter uids_raw uid json_uids sock curl_bin url auth http_code
  [ "${per_app_dns_mode:-redirect}" = tproxy ] || return 0
  app_filter=$AGH_DIR/scripts/app-filter.sh
  uids_raw=''
  if [ -r "$app_filter" ]; then
    uids_raw=$("$BB" sh "$app_filter" uids) || return 1
  fi
  json_uids=''
  for uid in $uids_raw; do
    case "$uid" in ''|*[!0-9]*) return 1 ;; esac
    [ -z "$json_uids" ] && json_uids=$uid || json_uids="$json_uids,$uid"
  done
  sock=${ABP_CONTROL_SOCK:-$AGH_DIR/run/abp-dns.sock}
  url=${ABP_TPROXY_EXCLUDE_URL:-http://127.0.0.1:3000/control/tproxy/exclude_uids}
  for curl_bin in ${ABP_CURL:-} "$AGH_DIR/bin/curl" /system/bin/curl curl; do
    [ -n "$curl_bin" ] || continue
    command -v "$curl_bin" >/dev/null 2>&1 || [ -x "$curl_bin" ] || continue
    if [ -S "$sock" ]; then
      http_code=$("$curl_bin" --noproxy '*' --unix-socket "$sock" --silent --connect-timeout 1 --max-time 3 \
        -H 'Content-Type: application/json' -X POST --data-binary "{\"uids\":[$json_uids]}" \
        -o /dev/null -w '%{http_code}' "http://localhost/control/tproxy/exclude_uids" 2>/dev/null) || http_code=000
    else
      [ -r "$AGH_DIR/admin.auth" ] || return 0
      auth=$(cat "$AGH_DIR/admin.auth" 2>/dev/null) || return 0
      http_code=$("$curl_bin" --noproxy '*' --basic --silent --connect-timeout 1 --max-time 3 \
        --user "$auth" -H 'Content-Type: application/json' -X POST --data-binary "{\"uids\":[$json_uids]}" \
        -o /dev/null -w '%{http_code}' "$url" 2>/dev/null) || http_code=000
    fi
    case "$http_code" in
      200) return 0 ;;
      404)
        log_transition '当前核心不支持在线热更新分应用 TPROXY 规则，请重启核心后使应用排除生效。'
        return 0
        ;;
      *) return 1 ;;
    esac
  done
  return 0
}

dns_listener_ready() {
  local port_hex
  [ -r "$AGH_DIR/settings.conf" ] || return 1
  # The configured port is sourced from the trusted module settings file.
  load_dns_settings || return 1
  case "${redir_port:-}" in ''|*[!0-9]*) return 1 ;; esac
  [ "$redir_port" -ge 1 ] && [ "$redir_port" -le 65535 ] || return 1
  port_hex=$(printf '%04X' "$redir_port") || return 1
  "$BB" awk -v pat=":$port_hex\$" 'NR > 1 && $2 ~ pat && $4 == "07" { found=1 } END { exit !found }' \
    "$PROC_ROOT/net/udp" "$PROC_ROOT/net/udp6" 2>/dev/null || return 1
  "$BB" awk -v pat=":$port_hex\$" 'NR > 1 && $2 ~ pat && $4 == "0A" { found=1 } END { exit !found }' \
    "$PROC_ROOT/net/tcp" "$PROC_ROOT/net/tcp6" 2>/dev/null
}

core_ready() {
  local pid
  pid=$(cat "$AGH_DIR/bin/agh.pid" 2>/dev/null)
  case "$pid" in ''|*[!0-9]*) return 1 ;; esac
  [ -r "$PROC_ROOT/$pid/cmdline" ] || return 1
  "$BB" tr '\000' ' ' < "$PROC_ROOT/$pid/cmdline" | "$BB" grep -Fq "$AGH_DIR/bin/abp-dns" || return 1
  dns_listener_ready
}

module_disabled_or_removed() {
  local mod_dir=$MOD_PATH
  if [ ! -d "$mod_dir" ] && [ -z "${ABP_MODULE_DIR:-}" ] && [ -d /data/adb/modules_update/bindhosts_personal ]; then
    mod_dir=/data/adb/modules_update/bindhosts_personal
  fi
  [ -f "$mod_dir/disable" ] || [ -f "$mod_dir/remove" ]
}

apply_redirect() {
  ! module_disabled_or_removed || return 1
  load_dns_settings || { describe_safely error; return 1; }
  # An independent pause reason outranks the saved takeover preference. Return
  # 3 so callers can distinguish "left paused" from a firewall failure.
  case "$(wifi_state)" in
    wifi|resume_wait)
      firewall_absent || disable_takeover_firewall >/dev/null 2>&1 || true
      describe_safely wifi
      return 3
      ;;
    error)
      firewall_absent || disable_takeover_firewall >/dev/null 2>&1 || true
      describe_safely error
      return 3
      ;;
  esac
  case "${enable_iptables:-true}" in
    true) ;;
    false)
      disable_takeover_firewall || { describe_safely error; return 1; }
      clear_pause scope
      describe_safely off
      return 0 ;;
    *)
      "$BB" sh "$FIREWALL" disable >/dev/null 2>&1 || true
      write_atomic "$STATE_FILE" error || true
      describe_safely error
      return 1 ;;
  esac
  core_ready || { describe_safely error; return 1; }
  ABP_RESTORING_REDIRECT=1 "$BB" sh "$FIREWALL" enable || {
    "$BB" sh "$FIREWALL" disable >/dev/null 2>&1 || true
    write_atomic "$STATE_FILE" error || true
    log_transition '恢复 DNS 重定向失败；核心保持运行，等待后续重试。'
    describe_safely error
    return 1
  }
  # Preserve the warm DNS cache snapshot just restored on a clean start; clear
  # only when resuming after a VPN/Wi-Fi/network transition or manual recovery.
  [ "${1:-}" = start ] || silent_cache_clear
  sync_sni_block
  [ "${1:-}" = scope ] || sync_tproxy_exclusions || true
  clear_pause "${1:-auto}"
  describe_safely active
}

start_guard() {
  local detected previous pause_reason
  [ "$(read_switch "$STATE_DIR/dns-takeover")" = on ] || { echo ready; return 0; }
  evaluate_wifi_pause
  [ "$?" = 0 ] && { echo paused-wifi; return 0; }
  [ "$(read_switch "$STATE_DIR/vpn-compat")" = on ] || { echo ready; return 0; }
  detect_proxy; detected=$?
  case "$detected" in
    0)
      set_pause "$pause_reason" || return 1
      case "$pause_reason" in netproxy_*) echo paused-netproxy ;; *) echo paused-vpn ;; esac
      ;;
    1)
      previous=$(current_state)
      case "$previous" in
        vpn|netproxy_tun|netproxy_ebpf|unknown|resume_wait|error)
          write_atomic "$STATE_FILE" resume_wait || return 1
          write_atomic "$COUNT_FILE" 0 || return 1
          describe_safely resume_wait
          echo resume-wait
          ;;
        *) echo ready ;;
      esac
      ;;
    *) set_pause unknown || return 1; echo paused-unknown ;;
  esac
}

watch() {
  local detected previous count pause_reason wifi_result wifi_previous compat_mode
  [ "$(read_switch "$STATE_DIR/dns-takeover")" = on ] || {
    previous=$(current_state)
    wifi_previous=$(wifi_state)
    if [ "$("$BB" sh "$FIREWALL" status 2>/dev/null)" != absent ]; then
      disable_takeover_firewall >/dev/null 2>&1 || { describe_safely error; exit 1; }
    fi
    clear_pause takeover-off
    if [ "$previous" != none ] || [ "$wifi_previous" != none ]; then describe_safely off; fi
    exit 0
  }
  evaluate_wifi_pause
  wifi_result=$?
  # Trusted Wi-Fi keeps takeover paused while VPN/proxy reasons are tracked
  # independently. Never resume here just because the proxy is absent.
  [ "$wifi_result" != 0 ] || return 0
  compat_mode=$(read_switch "$STATE_DIR/vpn-compat")
  if [ "$compat_mode" != on ]; then
    case "$(current_state)" in
      none) ;;
      *)
        apply_redirect retry
        return
        ;;
    esac
    if [ "$wifi_result" = 3 ]; then
      apply_redirect wifi
    elif [ "$compat_mode" = off ] && [ "$wifi_result" = 1 ] && [ "$("$BB" sh "$FIREWALL" status 2>/dev/null)" = absent ]; then
      if load_dns_settings && [ "${enable_iptables:-true}" = true ]; then
        apply_redirect heal || true
      fi
    fi
    return
  fi
  detect_proxy; detected=$?
  case "$detected" in
    0) set_pause "$pause_reason" ;;
    2) set_pause unknown ;;
    1)
      previous=$(current_state)
      case "$previous" in vpn|netproxy_tun|netproxy_ebpf|unknown|resume_wait|error)
        count=$(cat "$COUNT_FILE" 2>/dev/null)
        case "$count" in ''|*[!0-9]*) count=0 ;; esac
        count=$((count + 1))
        printf '%s\n' "$count" > "$COUNT_FILE.tmp.$$" && chmod 600 "$COUNT_FILE.tmp.$$" && mv -f "$COUNT_FILE.tmp.$$" "$COUNT_FILE" || exit 1
        if [ "$count" -ge 3 ]; then
          apply_redirect || { printf '0\n' > "$COUNT_FILE"; }
        else
          write_atomic "$STATE_FILE" resume_wait || return 1
          [ "$previous" = resume_wait ] || describe_safely resume_wait
        fi
        ;;
      *)
        if [ "$wifi_result" = 3 ]; then
          apply_redirect wifi
        elif [ "${bootstrap_takeover_absent:-0}" = 1 ]; then
          if load_dns_settings && [ "${enable_iptables:-true}" = true ]; then
            apply_redirect heal || true
          fi
        fi
        ;;
      esac
      ;;
  esac
}

set_mode() {
  local mode redirect_result guard
  mode=$1
  case "$mode" in on|off) ;; *) echo '[!] Expected on or off.' >&2; return 1 ;; esac
  write_atomic "$STATE_DIR/vpn-compat" "$mode" || return 1
  if [ "$mode" = on ]; then
    ensure_watchdog
    # Keep the opt-in enabled on a transient detection/cleanup failure so the
    # watchdog can retry and avoid restoring redirects under an active VPN.
    guard=$(start_guard) || { write_atomic "$STATE_FILE" error || true; return 1; }
    printf '%s\n' "$guard"
    if [ "$(read_switch "$STATE_DIR/dns-takeover")" = on ]; then
      case "$guard" in
        resume-wait)
          apply_redirect manual || true
          ;;
        ready)
          if main_takeover_absent; then
            apply_redirect manual || true
          fi
          ;;
      esac
    fi
  else
    if [ "$(read_switch "$STATE_DIR/dns-takeover")" = on ]; then
      # Exit code 3 means an independent pause reason (trusted Wi-Fi) still
      # holds takeover down; it is not a failure of this setting change.
      apply_redirect manual
      redirect_result=$?
      case "$redirect_result" in
        0|3) ;;
        *) write_atomic "$STATE_DIR/vpn-compat" on; return 1 ;;
      esac
    else
      clear_pause manual
      describe_safely off
    fi
  fi
  echo "[+] VPN/TUN compatibility $mode."
}

set_takeover() {
  local desired previous detected pause_reason
  desired=$1
  case "$desired" in on|off) ;; *) echo '[!] Expected on or off.' >&2; return 1 ;; esac
  if [ "$desired" = off ]; then
    # Persist explicit user intent first. If firewall cleanup transiently
    # fails, watch() will keep retrying cleanup and must never auto-resume.
    write_atomic "$STATE_DIR/dns-takeover" off || return 1
    disable_takeover_firewall || { write_atomic "$STATE_FILE" error || true; describe_safely error; return 1; }
    clear_pause takeover-off
    describe_safely off
    echo '[+] DNS redirection disabled; AdGuard Home remains available.'
    return 0
  fi
  previous=$(read_switch "$STATE_DIR/dns-takeover")
  case "$previous" in on|off) ;; *) echo '[!] DNS takeover preference is unreadable.' >&2; return 1 ;; esac
  core_ready || { echo '[!] AdGuard Home and both DNS listeners must be ready.' >&2; return 1; }
  evaluate_wifi_pause >/dev/null 2>&1
  case "$(wifi_state)" in
    wifi|resume_wait)
      write_atomic "$STATE_DIR/dns-takeover" on || return 1
      describe_safely wifi
      echo '[+] DNS takeover preference saved; redirection stays paused while trusted Wi-Fi is active.'
      return 0
      ;;
    error)
      write_atomic "$STATE_DIR/dns-takeover" on || return 1
      describe_safely error
      echo '[+] DNS takeover preference saved; redirection is paused by an unconfirmed cleanup.'
      return 0
      ;;
  esac
  if [ "$(read_switch "$STATE_DIR/vpn-compat")" = on ]; then
    detect_proxy; detected=$?
    case "$detected" in
      0) set_pause "$pause_reason" || return 1; write_atomic "$STATE_DIR/dns-takeover" on || return 1; describe_safely "$pause_reason"; echo '[+] DNS takeover preference saved; redirection is paused while the proxy is active.'; return 0 ;;
      2) set_pause unknown || return 1; write_atomic "$STATE_DIR/dns-takeover" on || return 1; describe_safely unknown; echo '[+] DNS takeover preference saved; redirection is paused until proxy state is readable.'; return 0 ;;
    esac
  fi
  ABP_RESTORING_REDIRECT=1 "$BB" sh "$FIREWALL" enable || { "$BB" sh "$FIREWALL" disable >/dev/null 2>&1 || true; describe_safely error; return 1; }
  write_atomic "$STATE_DIR/dns-takeover" on || { "$BB" sh "$FIREWALL" disable >/dev/null 2>&1 || true; write_atomic "$STATE_DIR/dns-takeover" "$previous" || true; return 1; }
  sync_sni_block
  sync_tproxy_exclusions || true
  clear_pause manual
  ensure_watchdog
  describe_safely active
  echo '[+] DNS redirection enabled after TCP and UDP listener checks.'
}

# Scope changes must not resume a paused core or override VPN/takeover intent.
refresh() {
  local takeover guard firewall_enabled
  load_dns_settings || return 1
  takeover=$(read_switch "$STATE_DIR/dns-takeover")
  firewall_enabled=${enable_iptables:-true}
  if [ "$takeover" != on ] || [ "$firewall_enabled" != true ] ||
     module_disabled_or_removed || ! core_ready; then
    disable_takeover_firewall || { describe_safely error; return 1; }
    [ "$takeover" != unknown ] || { describe_safely error; echo '[!] DNS 接管偏好无法读取；未启用重定向。' >&2; return 1; }
    case "$firewall_enabled" in true|false) ;; *) describe_safely error; echo '[!] DNS 防火墙设置无效；未启用重定向。' >&2; return 1 ;; esac
    clear_pause scope
    describe_safely off
    echo '[+] 应用排除设置已保存；当前未启用 DNS 重定向。'
    return 0
  fi
  if [ "$(read_switch "$STATE_DIR/vpn-compat")" = on ]; then
    guard=$(start_guard) || return 1
    case "$guard" in
      ready) ;;
      paused-vpn|paused-netproxy|paused-unknown|resume-wait)
        if [ "$guard" = resume-wait ]; then
          "$BB" sh "$FIREWALL" disable || { describe_safely error; return 1; }
        fi
        echo '[+] 应用排除设置已保存；VPN 兼容旁路期间暂不接管 DNS。'
        return 0 ;;
      paused-wifi)
        echo '[+] 应用排除设置已保存；可信 Wi-Fi 暂停期间暂不接管 DNS。'
        return 0 ;;
      *) return 1 ;;
    esac
  fi
  evaluate_wifi_pause >/dev/null 2>&1
  case "$(wifi_state)" in
    wifi|resume_wait)
      firewall_absent || "$BB" sh "$FIREWALL" disable || { describe_safely error; return 1; }
      describe_safely wifi
      echo '[+] 应用排除设置已保存；可信 Wi-Fi 暂停期间暂不接管 DNS。'
      return 0
      ;;
    error)
      firewall_absent || "$BB" sh "$FIREWALL" disable || { describe_safely error; return 1; }
      describe_safely error
      echo '[!] 可信 Wi-Fi 暂停状态异常；暂不接管 DNS。' >&2
      return 1
      ;;
  esac
  apply_redirect scope || return 1
  sync_tproxy_exclusions || return 1
  ensure_watchdog
  echo '[+] 应用排除设置已应用，无需更新订阅规则。'
}

case "$1" in
  netproxy-status) netproxy_status ;;
  proxy-conflict) proxy_conflict ;;
  current-wifi-ssid) current_wifi_ssid ;;
  detect)
    detect_proxy; rc=$?
    case "$rc" in 0) echo active ;; 1) echo absent ;; *) echo unknown ;; esac
    ;;
  start-guard) start_guard ;;
  start-redirect) apply_redirect start ;;
  watch) watch ;;
  set-mode) set_mode "$2" ;;
  set-takeover) set_takeover "$2" ;;
  refresh) refresh ;;
  *) echo "Usage: $0 {detect|proxy-conflict|netproxy-status|current-wifi-ssid|start-guard|start-redirect|watch|set-mode on|off|set-takeover on|off|refresh}" >&2; exit 2 ;;
esac
