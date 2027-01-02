#!/system/bin/sh
. /data/adb/adblockpro/settings.conf
. /data/adb/adblockpro/scripts/base.sh

iptables_w="iptables -w 64"
ip6tables_w="ip6tables -w 64"
APP_FILTER=${ABP_APP_FILTER:-/data/adb/adblockpro/scripts/app-filter.sh}
APP_EXCLUSIONS=${ABP_APP_EXCLUSIONS:-/data/adb/bindhosts_personal/app-exclusions.txt}
# The resolver installs the uidrange/dport policy rules itself over
# NETLINK_ROUTE, because Android's iproute2 rejects `ip rule ... dport`.
ABP_DNS_BIN=${ABP_DNS_BIN:-${AGH_DIR:-/data/adb/adblockpro}/bin/abp-dns}
ABP_BOOTSTRAP_BIN=${ABP_BOOTSTRAP_BIN:-${AGH_DIR:-/data/adb/adblockpro}/bin/adblock-bootstrap}
# Keys added after a user installed keep their documented default here.
block_dot_853=${block_dot_853:-off}
block_httpdns=${block_httpdns:-off}
block_doh=${block_doh:-off}
STATE_DIR=${ABP_STATE_DIR:-/data/adb/bindhosts_personal}
PROC_DIR=${ABP_PROC_DIR:-/proc}
BLOCK_DOT_CHAIN=ADGUARD_BLOCK_DOT
BLOCK_HTTPDNS_CHAIN=ADGUARD_BLOCK_HTTPDNS
BLOCK_DOH_CHAIN=ADGUARD_BLOCK_DOH
# Known domestic HTTPDNS endpoints (Alibaba, Tencent DNSPod / Enterprise, Baidu, Volcengine).
# Only TCP 80/443 and UDP 443 are rejected so SDKs fall back to port-53 DNS.
HTTPDNS_IPV4_LIST='203.107.1.1 203.107.1.33 203.107.1.34 203.107.1.97 119.29.29.29 119.29.29.98 119.29.29.99 43.132.43.43 43.132.55.55 180.76.76.200 180.184.1.1 180.184.2.2'
HTTPDNS_IPV6_LIST='2400:3200::1 2400:3200:baba::1 2402:4e00:: 2402:4e00:1:: 2400:da00::6666'
# Well-known public DoH endpoints (Alibaba, Tencent DNSPod, Cloudflare, Google, Quad9).
# Only TCP/UDP 443 are rejected (never port 80 or 53, never abp-dns itself) so apps
# fall back to local DNS without disrupting abp-dns's own DoH upstreams.
DOH_IPV4_LIST='223.5.5.5 223.6.6.6 1.12.12.12 120.53.53.53 1.1.1.1 1.0.0.1 8.8.8.8 8.8.4.4 9.9.9.9 149.112.112.112'
DOH_IPV6_LIST='2400:3200::1 2400:3200:baba::1 2402:4e00:: 2402:4e00:1:: 2606:4700:4700::1111 2606:4700:4700::1001 2001:4860:4860::8888 2001:4860:4860::8844 2620:fe::fe 2620:fe::9'
# Removed before release; retained only so an earlier test build is cleaned up.
HOTSPOT_CHAIN=ADGUARD_HOTSPOT_DNS
# Per-app TPROXY is an experimental opt-in; any missing kernel/tool piece
# falls back to the stable REDIRECT chain.
per_app_tproxy=${per_app_tproxy:-off}
DEV_NET_TUN=${ABP_DEV_TUN:-/dev/net/tun}
TPROXY_CHAIN=ADGUARD_TPROXY_DNS
TPROXY_CHAIN6=ADGUARD_TPROXY_DNS6
# Dedicated probe chain keeps a capability test from failing when
# ADGUARD_TPROXY_DNS already exists across a soft reboot.
TPROXY_PROBE_CHAIN=ADGUARD_TPROXY_PROBE
TPROXY_PROBE_CHAIN6=ADGUARD_TPROXY_PROBE6
TPROXY_TABLE=236
# High bit outside Android netd's low 20 fwmark bits (0x000FFFFF, where 0x20000
# is protectedFromVpn) and distinct from abp-dns DefaultBypassMark (0x20000000).
TPROXY_MARK=0x10000000
# On-demand NFQUEUE SNI observation (experimental, default OFF). The chain is
# only installed while the user explicitly starts SNI observation, so normal
# DNS filtering never depends on the nfnetlink_queue kernel module.
SNI_NFQ_CHAIN=ADGUARD_SNI_OBS
SNI_NFQ_NUM=5353
# Optional fail-open SNI/QUIC anti-bypass enforcement (default OFF). Uses a
# dedicated queue (5595) and marks only matched blocked packets with
# SNI_BLOCK_MARK so filter/OUTPUT immediately sends TCP RST / ICMP reject
# without ever touching allowed packets' netd routing marks.
SNI_BLOCK_CHAIN=ADGUARD_SNI_BLK
SNI_BLOCK_REJ_CHAIN=ADGUARD_SNI_REJ
SNI_BLOCK_NFQ_NUM=5595
SNI_BLOCK_MARK=0x40000000
SNI_BYPASS_MARK=0x20000000
# Probe chain keeps a capability test from touching an active observation chain.
SNI_PROBE_CHAIN=ADGUARD_SNI_PROBE

load_app_exclusions() {
  local uid uid_high uid_low
  app_excluded_uids=
  [ -e "$APP_EXCLUSIONS" ] || return 0
  [ -f "$APP_EXCLUSIONS" ] && [ -r "$APP_EXCLUSIONS" ] || return 1
  [ -s "$APP_EXCLUSIONS" ] || return 0
  [ -x "$APP_FILTER" ] || return 1
  app_excluded_uids=$("$BB" sh "$APP_FILTER" uids) || return 1
  [ -n "$app_excluded_uids" ] || return 0
  while IFS= read -r uid; do
    case "$uid" in ''|*[!0-9]*) return 1 ;; esac
    [ ${#uid} -le 10 ] || return 1
    # Android mksh uses signed 32-bit arithmetic. Compare at most five digits
    # at a time so the intended unsigned UID limit cannot overflow.
    if [ ${#uid} -eq 10 ]; then
      uid_high=${uid%?????}
      uid_low=${uid#?????}
      [ "$uid_high" -lt 42949 ] || {
        [ "$uid_high" -eq 42949 ] && [ "$uid_low" -le 67294 ]
      } || return 1
    fi
  done <<EOF
$app_excluded_uids
EOF
}

add_app_exclusions() {
  local command=$1 table=$2 chain=$3 uid
  for uid in $app_excluded_uids; do
    $command -t "$table" -A "$chain" -m owner --uid-owner "$uid" -j RETURN || return 1
  done
}

check_ipv6_table_support() {
  # 0: readable, 1: explicitly unsupported, 2: unknown (including missing tools).
  # A generic query failure must never hide legacy IPv6 redirects.
  local table=$1 snapshot
  command -v ip6tables >/dev/null 2>&1 || return 2
  snapshot=$($ip6tables_w -t "$table" -S OUTPUT 2>&1) && return 0
  case "$snapshot" in
    *"-A OUTPUT "*) return 2 ;;
    *"can't initialize ip6tables table "*": Table does not exist"* | \
    *"can't initialize ip6tables table "*": Address family not supported by protocol"* | \
    *"can't initialize ip6tables table "*": Protocol not supported"*) return 1 ;;
    *) return 2 ;;
  esac
}

check_ipv6_nat_support() {
  check_ipv6_table_support nat
}

check_ipv6_filter_support() {
  check_ipv6_table_support filter
}

count_chain_jumps() {
  local command=$1 table=$2 chain=$3 builtin=${4:-OUTPUT} snapshot rule policy=0 count=0
  snapshot=$($command -t "$table" -S "$builtin" 2>/dev/null) || return 1
  # Require a complete, recognisable built-in listing, not empty output
  # from a broken wrapper. -C exit codes cannot prove absence on every backend.
  while IFS= read -r rule; do
    case "$rule" in
      "-P $builtin ACCEPT"|"-P $builtin DROP")
        [ "$policy" = 0 ] || return 1
        policy=1 ;;
      "-A $builtin "*)
        # User-chain targets have no target options and are last in -S output.
        # Matching the suffix avoids mistaking quoted comments for jumps.
        case "$rule" in
          *" -j $chain"|*" --jump $chain"|*" -g $chain"|*" --goto $chain") count=$((count + 1)) ;;
        esac ;;
      '') ;;
      *) return 1 ;;
    esac
  done <<EOF
$snapshot
EOF
  [ "$policy" = 1 ] || return 1
  printf '%s\n' "$count"
}

ipv4_redirect_status() {
  local count
  count=$(count_chain_jumps "$iptables_w" nat ADGUARD_REDIRECT_DNS) || return 2
  [ "$count" -eq 0 ] || return 0
  count=$(count_chain_jumps "$iptables_w" mangle "$TPROXY_CHAIN" PREROUTING 2>/dev/null) || count=0
  if [ "$count" -ne 0 ]; then
    # A mangle TPROXY jump without its local route table drops or misses traffic.
    if command -v ip >/dev/null 2>&1; then
      ip -4 route show table "$TPROXY_TABLE" 2>/dev/null | "$BB" grep -Eq '^local (0\.0\.0\.0/0|default) ' || return 1
    fi
    return 0
  fi
  return 1
}

ipv4_backend_diagnostic() {
  local version
  version=$(iptables --version 2>&1) || { printf 'unknown\n'; return 0; }
  case "$version" in
    *nf_tables*) printf 'nf_tables\n' ;;
    *legacy*) printf 'legacy\n' ;;
    *'iptables v'*) printf 'legacy\n' ;;
    *) printf 'unknown\n' ;;
  esac
}

ipv4_output_position_diagnostic() {
  local snapshot rule policy=0 index=0 pos=absent
  snapshot=$($iptables_w -t nat -S OUTPUT 2>/dev/null) || { printf 'unknown\n'; return 0; }
  while IFS= read -r rule; do
    case "$rule" in
      '-P OUTPUT ACCEPT'|'-P OUTPUT DROP')
        [ "$policy" = 0 ] || { printf 'unknown\n'; return 0; }
        policy=1 ;;
      '-A OUTPUT '*)
        index=$((index + 1))
        case "$rule" in
          *' -j ADGUARD_REDIRECT_DNS'|*' --jump ADGUARD_REDIRECT_DNS'|*' -g ADGUARD_REDIRECT_DNS'|*' --goto ADGUARD_REDIRECT_DNS')
            if [ "$pos" = absent ]; then
              [ "$index" -eq 1 ] && pos=first || pos=not_first
            fi ;;
        esac ;;
      '') ;;
      *) printf 'unknown\n'; return 0 ;;
    esac
  done <<EOF
$snapshot
EOF
  [ "$policy" = 1 ] || { printf 'unknown\n'; return 0; }
  printf '%s\n' "$pos"
}

ipv4_chain_counters_diagnostic() {
  local pos=$1 listing
  listing=$($iptables_w -t nat -L ADGUARD_REDIRECT_DNS -v -n -x 2>/dev/null) || {
    if [ "$pos" = absent ]; then
      printf 'diag_ipv4_owner_bypass_pkts=absent\ndiag_ipv4_redirect_pkts=absent\n'
    else
      printf 'diag_ipv4_owner_bypass_pkts=unknown\ndiag_ipv4_redirect_pkts=unknown\n'
    fi
    return 0
  }
  printf '%s\n' "$listing" | "$BB" awk '
    /^Chain ADGUARD_REDIRECT_DNS([[:space:]]|\(|$)/ { header=1; next }
    header && $1 ~ /^[0-9]+$/ {
      pkts = $1 + 0
      if ($3 == "RETURN" && ($0 ~ /owner (UID|GID) match/ || $0 ~ /--uid-owner/)) {
        owner_pkts += pkts; owner_seen = 1
      } else if ($3 == "REDIRECT" && ($0 ~ /dpt:53([[:space:]]|$)/ || $0 ~ /--dport 53([[:space:]]|$)/)) {
        redir_pkts += pkts; redir_seen = 1
      }
    }
    END {
      if (!header) {
        print "diag_ipv4_owner_bypass_pkts=unknown"
        print "diag_ipv4_redirect_pkts=unknown"
      } else {
        printf "diag_ipv4_owner_bypass_pkts=%s\n", owner_seen ? sprintf("%.0f", owner_pkts) : "unknown"
        printf "diag_ipv4_redirect_pkts=%s\n", redir_seen ? sprintf("%.0f", redir_pkts) : "unknown"
      }
    }'
}

ipv6_table_diagnostic() {
  local table=$1 chain=$2 field=$3 builtin=${4:-OUTPUT} count table_state=unknown jump_state=unknown
  check_ipv6_table_support "$table"
  case "$?" in
    0)
      if count=$(count_chain_jumps "$ip6tables_w" "$table" "$chain" "$builtin"); then
        table_state=readable; jump_state=absent
        [ "$count" -eq 0 ] || jump_state=present
      fi ;;
    1) table_state=unsupported; jump_state=unsupported ;;
  esac
  printf 'diag_ipv6_%s_table=%s\ndiag_ipv6_%s=%s\n' "$table" "$table_state" "$field" "$jump_state"
}

# Read-only: 0 = an owned jump exists, 1 = confirmed absent, 2 = unknown.
# A visible jump takes precedence over an unreadable table so cleanup is tried.
redirect_status() {
  local count table chain present=0 unknown=0
  ipv4_redirect_status
  case "$?" in 0) present=1 ;; 1) ;; *) unknown=1 ;; esac
  for chain in "$BLOCK_DOT_CHAIN" "$BLOCK_HTTPDNS_CHAIN" "$BLOCK_DOH_CHAIN" "$SNI_BLOCK_REJ_CHAIN"; do
    count=$(count_chain_jumps "$iptables_w" filter "$chain" OUTPUT 2>/dev/null) && [ "$count" -gt 0 ] && present=1
  done
  for chain in "$SNI_NFQ_CHAIN" "$SNI_BLOCK_CHAIN"; do
    count=$(count_chain_jumps "$iptables_w" mangle "$chain" OUTPUT 2>/dev/null) && [ "$count" -gt 0 ] && present=1
  done
  count=$(count_chain_jumps "$ip6tables_w" mangle "$TPROXY_CHAIN6" PREROUTING 2>/dev/null) && [ "$count" -gt 0 ] && present=1
  for chain in "$SNI_NFQ_CHAIN" "$SNI_BLOCK_CHAIN"; do
    count=$(count_chain_jumps "$ip6tables_w" mangle "$chain" OUTPUT 2>/dev/null) && [ "$count" -gt 0 ] && present=1
  done
  for table in nat filter; do
    check_ipv6_table_support "$table"
    case "$?" in
      0)
        if [ "$table" = nat ]; then
          count=$(count_chain_jumps "$ip6tables_w" "$table" ADGUARD_REDIRECT_DNS6) && {
            [ "$count" -eq 0 ] || present=1
          } || unknown=1
        else
          for chain in ADGUARD_BLOCK_DNS "$BLOCK_DOT_CHAIN" "$BLOCK_HTTPDNS_CHAIN" "$BLOCK_DOH_CHAIN" "$SNI_BLOCK_REJ_CHAIN"; do
            count=$(count_chain_jumps "$ip6tables_w" "$table" "$chain") && {
              [ "$count" -eq 0 ] || present=1
            } || unknown=1
          done
        fi ;;
      1) ;; # Explicitly unsupported, not a generic query error.
      *) unknown=1 ;;
    esac
  done
  [ "$present" = 0 ] || return 0
  [ "$unknown" = 0 ] || return 2
  return 1
}

# Remove every jump before rewriting a chain. This also repairs older installs
# that accidentally accumulated duplicate OUTPUT jumps.
remove_chain_jumps() {
  local command=$1 table=$2 chain=$3 builtin=${4:-OUTPUT} count previous=
  while :; do
    count=$(count_chain_jumps "$command" "$table" "$chain" "$builtin") || return 1
    [ "$count" -ne 0 ] || return 0
    # Do not loop forever or claim cleanup if a wrapper reports a no-op delete.
    [ -z "$previous" ] || [ "$count" -lt "$previous" ] || return 1
    previous=$count
    # Delete only our exact unconditional jump. Conditional/goto leftovers
    # require manual recovery; never delete an unrelated rule by index.
    $command -t "$table" -D "$builtin" -j "$chain" >/dev/null 2>&1 || return 1
  done
}

disable_iptables_chain() {
  local command=$1 chain=$2 table=${3:-nat} builtin=${4:-OUTPUT}
  remove_chain_jumps "$command" "$table" "$chain" "$builtin" || return 1
  if $command -t "$table" -L "$chain" >/dev/null 2>&1; then
    $command -t "$table" -F "$chain" >/dev/null 2>&1 || return 1
    $command -t "$table" -X "$chain" >/dev/null 2>&1 || return 1
  fi
  return 0
}

enable_iptables_chain() {
  local command=$1 chain=$2 subnet target
  # Always rebuild the chain. An existing chain may contain only a partial
  # rule set left by a failed installation or an interrupted command.
  remove_chain_jumps "$command" nat "$chain" || return 1
  if $command -t nat -L "$chain" >/dev/null 2>&1; then
    $command -t nat -F "$chain" >/dev/null 2>&1 || return 1
  else
    $command -t nat -N "$chain" >/dev/null 2>&1 || return 1
  fi

  if ! $command -t nat -A "$chain" -m owner --uid-owner "$adg_user" --gid-owner "$adg_group" -j RETURN; then
    disable_iptables_chain "$command" "$chain"; return 1
  fi
  if ! add_app_exclusions "$command" nat "$chain"; then
    disable_iptables_chain "$command" "$chain"; return 1
  fi

  for subnet in $ignore_dest_list; do
    if ! $command -t nat -A "$chain" -d "$subnet" -j RETURN >/dev/null 2>&1; then
      log "Cannot bypass destination $subnet" "无法绕过目标网段 $subnet"
      disable_iptables_chain "$command" "$chain"; return 1
    fi
  done
  for subnet in $ignore_src_list; do
    if ! $command -t nat -A "$chain" -s "$subnet" -j RETURN >/dev/null 2>&1; then
      log "Cannot bypass source $subnet" "无法绕过来源网段 $subnet"
      disable_iptables_chain "$command" "$chain"; return 1
    fi
  done

  # The IPv6 listener binds [::1]:$redir_port (tool.sh passes -listen6), so the
  # IPv6 chain must send DNS there explicitly. REDIRECT would rewrite it to the
  # interface address and miss that listener; DNAT to [::1] reaches it, and
  # conntrack still restores the original source for the reply.
  case "$command" in
    *ip6tables*) target="DNAT --to-destination [::1]:$redir_port" ;;
    *) target="REDIRECT --to-ports $redir_port" ;;
  esac
  if ! $command -t nat -A "$chain" -p udp --dport 53 -j $target ||
     ! $command -t nat -A "$chain" -p tcp --dport 53 -j $target ||
     ! $command -t nat -I OUTPUT -j "$chain"; then
    disable_iptables_chain "$command" "$chain"
    return 1
  fi
  log "Applied $chain DNS redirection" "已启用 $chain DNS 重定向"
  return 0
}

# 0: the kernel and tools support per-app TPROXY, 1: fall back to REDIRECT.
# Every probe cleans up after itself so a failed capability check never leaves
# a chain or a policy rule behind.
tproxy_capable_family() {
  local command=$1 probe_chain=$2 on_ip=$3 netlink_flag=$4
  command -v ip >/dev/null 2>&1 || return 1
  $command -t mangle -F "$probe_chain" >/dev/null 2>&1 || true
  $command -t mangle -X "$probe_chain" >/dev/null 2>&1 || true
  if ! $command -t mangle -N "$probe_chain" >/dev/null 2>&1; then
    return 1
  fi
  if ! $command -t mangle -A "$probe_chain" -p udp --dport 53 \
      -j TPROXY --on-ip "$on_ip" --on-port "${tproxy_port:-5592}" --tproxy-mark "$TPROXY_MARK/$TPROXY_MARK" >/dev/null 2>&1; then
    $command -t mangle -F "$probe_chain" >/dev/null 2>&1
    $command -t mangle -X "$probe_chain" >/dev/null 2>&1
    return 1
  fi
  $command -t mangle -F "$probe_chain" >/dev/null 2>&1
  $command -t mangle -X "$probe_chain" >/dev/null 2>&1
  # uidrange + dport policy rules carry locally generated queries. Android's
  # iproute2 cannot add them, so the core adds them over NETLINK_ROUTE; probe
  # that path through the installed binary.
  if [ -x "$ABP_DNS_BIN" ]; then
    "$ABP_DNS_BIN" "$netlink_flag" >/dev/null 2>&1 || return 1
  fi
  return 0
}

tproxy_capable() {
  tproxy_capable_family "$iptables_w" "$TPROXY_PROBE_CHAIN" 127.0.0.1 -probe-netlink-rule
}

tproxy6_capable() {
  command -v ip6tables >/dev/null 2>&1 || return 1
  check_ipv6_table_support mangle
  [ "$?" -eq 0 ] || return 1
  tproxy_capable_family "$ip6tables_w" "$TPROXY_PROBE_CHAIN6" ::1 -probe-netlink-rule6
}

enable_per_app_tproxy6() {
  disable_per_app_tproxy6 >/dev/null 2>&1
  if ! $ip6tables_w -t mangle -N "$TPROXY_CHAIN6"; then
    disable_per_app_tproxy6; return 1
  fi
  if ! $ip6tables_w -t mangle -A "$TPROXY_CHAIN6" -i lo -p udp --dport 53 -j TPROXY --on-ip ::1 --on-port "${tproxy_port:-5592}" --tproxy-mark "$TPROXY_MARK/$TPROXY_MARK" ||
     ! $ip6tables_w -t mangle -A "$TPROXY_CHAIN6" -i lo -p tcp --dport 53 -j TPROXY --on-ip ::1 --on-port "${tproxy_port:-5592}" --tproxy-mark "$TPROXY_MARK/$TPROXY_MARK" ||
     ! $ip6tables_w -t mangle -I PREROUTING -j "$TPROXY_CHAIN6"; then
    disable_per_app_tproxy6; return 1
  fi
  ip -6 route replace local ::/0 dev lo table "$TPROXY_TABLE" || {
    disable_per_app_tproxy6; return 1; }
  log "Applied IPv6 per-app TPROXY DNS takeover" "已启用 IPv6 分应用 TPROXY DNS 接管"
  return 0
}

enable_per_app_tproxy() {
  local uid
  # Rebuild from a clean state so a partial earlier attempt cannot linger.
  disable_per_app_tproxy >/dev/null 2>&1
  disable_iptables_chain "$iptables_w" ADGUARD_REDIRECT_DNS >/dev/null 2>&1

  # The mangle jump must exist before the proxy table carries any traffic,
  # otherwise the first queries after the routing change are black-holed.
  # Locally generated queries are looped back through lo by the core's policy
  # Only loopback DNS is proxied here; forwarded traffic keeps its normal path.
  # UID exclusions are enforced by abp-dns (-tproxy-exclude-uids) / ip rule;
  # xt_owner (-m owner) is invalid in mangle PREROUTING.
  if ! $iptables_w -t mangle -N "$TPROXY_CHAIN"; then
    disable_per_app_tproxy; return 1
  fi
  if ! $iptables_w -t mangle -A "$TPROXY_CHAIN" -i lo -p udp --dport 53 -j TPROXY --on-ip 127.0.0.1 --on-port "${tproxy_port:-5592}" --tproxy-mark "$TPROXY_MARK/$TPROXY_MARK" ||
     ! $iptables_w -t mangle -A "$TPROXY_CHAIN" -i lo -p tcp --dport 53 -j TPROXY --on-ip 127.0.0.1 --on-port "${tproxy_port:-5592}" --tproxy-mark "$TPROXY_MARK/$TPROXY_MARK" ||
     ! $iptables_w -t mangle -I PREROUTING -j "$TPROXY_CHAIN"; then
    disable_per_app_tproxy; return 1
  fi

  # The core routes third-party app UIDs into this table over NETLINK_ROUTE.
  # A local route to lo re-injects those packets so PREROUTING can TPROXY
  # them; without the route the table lookup fails open to the main table.
  ip route replace local 0.0.0.0/0 dev lo src 127.0.0.1 table "$TPROXY_TABLE" || {
    disable_per_app_tproxy; return 1; }
  log "Applied per-app TPROXY DNS takeover" "已启用分应用 TPROXY DNS 接管"
  return 0
}

cleanup_legacy_tproxy_rules() {
  local attempts=0
  command -v ip >/dev/null 2>&1 || return 0
  # Table 100 and the priority 11000/12000 rules come from older builds and
  # must not survive upgrades. Always scope deletion by table so Android netd
  # rules at the same priorities (e.g. `iif lo oif rmnet_data* lookup rmnet_data*`
  # and `iif tun* lookup local_network`) are never deleted.
  ip route del local 0.0.0.0/0 dev lo table 100 >/dev/null 2>&1 || true
  ip rule del priority 12000 table 236 >/dev/null 2>&1 || true
  ip rule del priority 12000 table 100 >/dev/null 2>&1 || true
  while [ "$attempts" -lt 64 ] && ip rule del priority 11000 table main >/dev/null 2>&1; do
    attempts=$((attempts + 1))
  done
  return 0
}

# Prefer Go net-reconcile for both the IPv4 backbone (REDIRECT / TPROXY / off)
# and outer chains (DoT / HTTPDNS / DoH / IPv6) with seamless fallback to the
# shell path when the helper is absent, older, or fails.
bootstrap_ipv6_filter_flag() {
  command -v ip6tables >/dev/null 2>&1 || return 1
  check_ipv6_filter_support
  case "$?" in 1) return 1 ;; esac
  return 0
}

bootstrap_net_reconcile() {
  local mode=$1 uid subnet ip out rc
  [ -x "$ABP_BOOTSTRAP_BIN" ] || return 1
  case "$mode" in
    off)
      set -- net-reconcile --mode off --iptables-bin iptables --ip-bin ip
      ;;
    redirect)
      set -- net-reconcile --mode redirect \
        --redir-port "${redir_port:-5591}" \
        --adg-user "$adg_user" \
        --adg-group "$adg_group" \
        --iptables-bin iptables --ip-bin ip
      for uid in $app_excluded_uids; do
        set -- "$@" --exclude-uid "$uid"
      done
      for subnet in $ignore_dest_list; do
        set -- "$@" --ignore-dest "$subnet"
      done
      for subnet in $ignore_src_list; do
        set -- "$@" --ignore-src "$subnet"
      done
      ;;
    tproxy)
      set -- net-reconcile --mode tproxy \
        --tproxy-port "${tproxy_port:-5592}" \
        --iptables-bin iptables --ip-bin ip
      ;;
    dot-on)
      set -- net-reconcile --mode dot-on \
        --adg-user "$adg_user" \
        --adg-group "$adg_group" \
        --iptables-bin iptables --ip6tables-bin ip6tables
      for uid in $app_excluded_uids; do
        set -- "$@" --exclude-uid "$uid"
      done
      if bootstrap_ipv6_filter_flag; then
        set -- "$@" --ipv6-filter
      fi
      ;;
    dot-off|httpdns-off|doh-off)
      set -- net-reconcile --mode "$mode" \
        --iptables-bin iptables --ip6tables-bin ip6tables
      if bootstrap_ipv6_filter_flag; then
        set -- "$@" --ipv6-filter
      fi
      ;;
    httpdns-on)
      set -- net-reconcile --mode httpdns-on \
        --adg-user "$adg_user" \
        --adg-group "$adg_group" \
        --iptables-bin iptables --ip6tables-bin ip6tables
      for uid in $app_excluded_uids; do
        set -- "$@" --exclude-uid "$uid"
      done
      for ip in $HTTPDNS_IPV4_LIST; do
        set -- "$@" --target-ipv4 "$ip"
      done
      if bootstrap_ipv6_filter_flag; then
        set -- "$@" --ipv6-filter
        for ip in $HTTPDNS_IPV6_LIST; do
          set -- "$@" --target-ipv6 "$ip"
        done
      fi
      ;;
    doh-on)
      set -- net-reconcile --mode doh-on \
        --adg-user "$adg_user" \
        --adg-group "$adg_group" \
        --iptables-bin iptables --ip6tables-bin ip6tables
      for uid in $app_excluded_uids; do
        set -- "$@" --exclude-uid "$uid"
      done
      for ip in $DOH_IPV4_LIST; do
        set -- "$@" --target-ipv4 "$ip"
      done
      if bootstrap_ipv6_filter_flag; then
        set -- "$@" --ipv6-filter
        for ip in $DOH_IPV6_LIST; do
          set -- "$@" --target-ipv6 "$ip"
        done
      fi
      ;;
    ipv6-block)
      set -- net-reconcile --mode ipv6-block \
        --adg-user "$adg_user" \
        --adg-group "$adg_group" \
        --ip6tables-bin ip6tables
      for uid in $app_excluded_uids; do
        set -- "$@" --exclude-uid "$uid"
      done
      ;;
    ipv6-block-off|ipv6-redirect-off)
      set -- net-reconcile --mode "$mode" --ip6tables-bin ip6tables
      ;;
    ipv6-redirect)
      set -- net-reconcile --mode ipv6-redirect \
        --redir-port "${redir_port:-5591}" \
        --adg-user "$adg_user" \
        --adg-group "$adg_group" \
        --ip6tables-bin ip6tables
      for uid in $app_excluded_uids; do
        set -- "$@" --exclude-uid "$uid"
      done
      for subnet in $ignore_dest_list; do
        set -- "$@" --ignore-dest "$subnet"
      done
      for subnet in $ignore_src_list; do
        set -- "$@" --ignore-src "$subnet"
      done
      ;;
    *) return 1 ;;
  esac
  out=$("$ABP_BOOTSTRAP_BIN" "$@" 2>&1)
  rc=$?
  if [ "$rc" -ne 0 ]; then
    out=$(printf '%s' "$out" | "$BB" tr '\r\n' '  ' | "$BB" cut -c1-160)
    case ${#out} in
      0) log "net-reconcile $mode exited $rc; falling back to shell" "net-reconcile $mode 退出码 $rc，回退到 Shell" ;;
      *) log "net-reconcile $mode exited $rc ($out); falling back to shell" "net-reconcile $mode 退出码 $rc，回退到 Shell" ;;
    esac
  fi
  return "$rc"
}

bootstrap_outer_sync() {
  local dot_state=$1 httpdns_state=$2 doh_state=$3 uid out rc
  [ -x "$ABP_BOOTSTRAP_BIN" ] || return 1
  set -- net-reconcile --mode outer-sync \
    --dot "$dot_state" \
    --httpdns "$httpdns_state" \
    --doh "$doh_state" \
    --adg-user "$adg_user" \
    --adg-group "$adg_group" \
    --iptables-bin iptables --ip6tables-bin ip6tables
  for uid in $app_excluded_uids; do
    set -- "$@" --exclude-uid "$uid"
  done
  if bootstrap_ipv6_filter_flag; then
    set -- "$@" --ipv6-filter
  fi
  out=$("$ABP_BOOTSTRAP_BIN" "$@" 2>&1)
  rc=$?
  if [ "$rc" -ne 0 ]; then
    out=$(printf '%s' "$out" | "$BB" tr '\r\n' '  ' | "$BB" cut -c1-160)
    case ${#out} in
      0) log "net-reconcile outer-sync exited $rc; falling back to per-chain" "net-reconcile outer-sync 退出码 $rc，回退到逐链应用" ;;
      *) log "net-reconcile outer-sync exited $rc ($out); falling back to per-chain" "net-reconcile outer-sync 退出码 $rc，回退到逐链应用" ;;
    esac
  fi
  return "$rc"
}

disable_per_app_tproxy() {
  if command -v ip >/dev/null 2>&1; then
    # Remove the route first: once DNS leaves the proxy table, the mangle jump
    # can be removed without black-holing queries.
    ip route del local 0.0.0.0/0 dev lo src 127.0.0.1 table "$TPROXY_TABLE" >/dev/null 2>&1
    ip route del local 0.0.0.0/0 dev lo table "$TPROXY_TABLE" >/dev/null 2>&1
    cleanup_legacy_tproxy_rules
  fi
  if $iptables_w -t mangle -L "$TPROXY_CHAIN" >/dev/null 2>&1; then
    disable_iptables_chain "$iptables_w" "$TPROXY_CHAIN" mangle PREROUTING || return 1
  fi
  return 0
}

disable_per_app_tproxy6() {
  if command -v ip >/dev/null 2>&1; then
    ip -6 route del local ::/0 dev lo table "$TPROXY_TABLE" >/dev/null 2>&1
  fi
  command -v ip6tables >/dev/null 2>&1 || return 0
  check_ipv6_table_support mangle
  case "$?" in 1) return 0 ;; esac
  if $ip6tables_w -t mangle -L "$TPROXY_CHAIN6" >/dev/null 2>&1; then
    disable_iptables_chain "$ip6tables_w" "$TPROXY_CHAIN6" mangle PREROUTING || return 1
  elif $ip6tables_w -t mangle -S PREROUTING >/dev/null 2>&1; then
    remove_chain_jumps "$ip6tables_w" mangle "$TPROXY_CHAIN6" PREROUTING || return 1
  fi
  return 0
}

# Probe the exact rule shape used by SNI observation: mangle/NFQUEUE plus the
# connbytes first-packet match and --queue-bypass. The probe uses its own chain
# and removes it immediately, so enabling or checking never disturbs live rules.
sni_nfqueue_capable() {
  if ! $iptables_w -t mangle -N "$SNI_PROBE_CHAIN" >/dev/null 2>&1 &&
     ! $iptables_w -t mangle -L "$SNI_PROBE_CHAIN" >/dev/null 2>&1; then
    return 1
  fi
  $iptables_w -t mangle -F "$SNI_PROBE_CHAIN" >/dev/null 2>&1
  if ! $iptables_w -t mangle -A "$SNI_PROBE_CHAIN" -p tcp --dport 443 \
      -m connbytes --connbytes 0:4 --connbytes-dir original --connbytes-mode packets \
      -j NFQUEUE --queue-num "$SNI_NFQ_NUM" --queue-bypass >/dev/null 2>&1; then
    $iptables_w -t mangle -F "$SNI_PROBE_CHAIN" >/dev/null 2>&1
    $iptables_w -t mangle -X "$SNI_PROBE_CHAIN" >/dev/null 2>&1
    return 1
  fi
  $iptables_w -t mangle -F "$SNI_PROBE_CHAIN" >/dev/null 2>&1
  $iptables_w -t mangle -X "$SNI_PROBE_CHAIN" >/dev/null 2>&1
  return 0
}

# Install the observation chain for one address family. When SNI blocking
# (ADGUARD_SNI_BLK, queue 5595) is already active, append ADGUARD_SNI_OBS after
# it instead of inserting ahead of it: NFQUEUE NF_ACCEPT skips subsequent rules
# in mangle OUTPUT, so inserting ADGUARD_SNI_OBS first would shadow blocking.
sni_nfqueue_enable_family() {
  local command=$1 blk_count=0
  remove_chain_jumps "$command" mangle "$SNI_NFQ_CHAIN" || return 1
  if $command -t mangle -L "$SNI_NFQ_CHAIN" >/dev/null 2>&1; then
    $command -t mangle -F "$SNI_NFQ_CHAIN" >/dev/null 2>&1 || return 1
  else
    $command -t mangle -N "$SNI_NFQ_CHAIN" >/dev/null 2>&1 || return 1
  fi
  if ! $command -t mangle -A "$SNI_NFQ_CHAIN" -p tcp --dport 443 \
      -m connbytes --connbytes 0:4 --connbytes-dir original --connbytes-mode packets \
      -j NFQUEUE --queue-num "$SNI_NFQ_NUM" --queue-bypass >/dev/null 2>&1 ||
     ! $command -t mangle -A "$SNI_NFQ_CHAIN" -p udp --dport 443 \
      -m connbytes --connbytes 0:4 --connbytes-dir original --connbytes-mode packets \
      -j NFQUEUE --queue-num "$SNI_NFQ_NUM" --queue-bypass >/dev/null 2>&1; then
    $command -t mangle -F "$SNI_NFQ_CHAIN" >/dev/null 2>&1
    $command -t mangle -X "$SNI_NFQ_CHAIN" >/dev/null 2>&1
    return 1
  fi
  blk_count=$(count_chain_jumps "$command" mangle "$SNI_BLOCK_CHAIN" OUTPUT 2>/dev/null) || blk_count=0
  if [ "$blk_count" -gt 0 ]; then
    $command -t mangle -A OUTPUT -j "$SNI_NFQ_CHAIN" >/dev/null 2>&1 || {
      $command -t mangle -F "$SNI_NFQ_CHAIN" >/dev/null 2>&1
      $command -t mangle -X "$SNI_NFQ_CHAIN" >/dev/null 2>&1
      return 1
    }
  elif ! $command -t mangle -I OUTPUT -j "$SNI_NFQ_CHAIN" >/dev/null 2>&1; then
    $command -t mangle -F "$SNI_NFQ_CHAIN" >/dev/null 2>&1
    $command -t mangle -X "$SNI_NFQ_CHAIN" >/dev/null 2>&1
    return 1
  fi
  return 0
}

enable_sni_nfqueue() {
  sni_nfqueue_enable_family "$iptables_w" || {
    disable_sni_nfqueue >/dev/null 2>&1
    return 1
  }
  # IPv6 is best-effort: a kernel without the IPv6 mangle table still allows
  # IPv4 SNI observation, and must never block the whole feature.
  if command -v ip6tables >/dev/null 2>&1; then
    check_ipv6_table_support mangle
    case "$?" in
      0) sni_nfqueue_enable_family "$ip6tables_w" >/dev/null 2>&1 || true ;;
    esac
  fi
  return 0
}

disable_mangle_chain() {
  local command=$1 chain=$2
  if $command -t mangle -S OUTPUT >/dev/null 2>&1; then
    disable_iptables_chain "$command" "$chain" mangle OUTPUT || return 1
  else
    disable_iptables_chain "$command" "$chain" mangle OUTPUT >/dev/null 2>&1 || true
  fi
  return 0
}

disable_sni_nfqueue() {
  local rc=0
  disable_mangle_chain "$iptables_w" "$SNI_NFQ_CHAIN" || rc=1
  # Always attempt IPv6 cleanup unless the table is explicitly unsupported;
  # an unreadable-but-present jump must not be left behind.
  if command -v ip6tables >/dev/null 2>&1; then
    check_ipv6_table_support mangle
    case "$?" in
      1) ;;
      *) disable_mangle_chain "$ip6tables_w" "$SNI_NFQ_CHAIN" || rc=1 ;;
    esac
  fi
  return $rc
}

# Probe the exact rule shape required by SNI/QUIC enforcement: mangle
# connbytes + NFQUEUE --queue-bypass AND filter mark + REJECT.
sni_block_capable() {
  sni_nfqueue_capable || return 1
  if ! $iptables_w -t filter -N "$SNI_PROBE_CHAIN" >/dev/null 2>&1 &&
     ! $iptables_w -t filter -L "$SNI_PROBE_CHAIN" >/dev/null 2>&1; then
    return 1
  fi
  $iptables_w -t filter -F "$SNI_PROBE_CHAIN" >/dev/null 2>&1
  if ! $iptables_w -t filter -A "$SNI_PROBE_CHAIN" -m mark --mark "$SNI_BLOCK_MARK/$SNI_BLOCK_MARK" \
      -p tcp -j REJECT --reject-with tcp-reset >/dev/null 2>&1 ||
     ! $iptables_w -t filter -A "$SNI_PROBE_CHAIN" -m mark --mark "$SNI_BLOCK_MARK/$SNI_BLOCK_MARK" \
      -p udp -j REJECT --reject-with icmp-port-unreachable >/dev/null 2>&1; then
    $iptables_w -t filter -F "$SNI_PROBE_CHAIN" >/dev/null 2>&1
    $iptables_w -t filter -X "$SNI_PROBE_CHAIN" >/dev/null 2>&1
    return 1
  fi
  $iptables_w -t filter -F "$SNI_PROBE_CHAIN" >/dev/null 2>&1
  $iptables_w -t filter -X "$SNI_PROBE_CHAIN" >/dev/null 2>&1
  return 0
}

sni_block_disable_family() {
  local command=$1 rc=0
  disable_mangle_chain "$command" "$SNI_BLOCK_CHAIN" || rc=1
  disable_iptables_chain "$command" "$SNI_BLOCK_REJ_CHAIN" filter OUTPUT || rc=1
  return $rc
}

sni_block_enable_family() {
  local command=$1 udp_reject=$2
  remove_chain_jumps "$command" mangle "$SNI_BLOCK_CHAIN" || return 1
  remove_chain_jumps "$command" filter "$SNI_BLOCK_REJ_CHAIN" || return 1

  if $command -t filter -L "$SNI_BLOCK_REJ_CHAIN" >/dev/null 2>&1; then
    $command -t filter -F "$SNI_BLOCK_REJ_CHAIN" >/dev/null 2>&1 || return 1
  else
    $command -t filter -N "$SNI_BLOCK_REJ_CHAIN" >/dev/null 2>&1 || return 1
  fi
  # Persist the block bit into conntrack when xt_connmark is available so
  # TCP retransmissions past connbytes 0:4 can never escape enforcement.
  if $command -t filter -A "$SNI_BLOCK_REJ_CHAIN" -m mark --mark "$SNI_BLOCK_MARK/$SNI_BLOCK_MARK" \
      -j CONNMARK --set-xmark "$SNI_BLOCK_MARK/$SNI_BLOCK_MARK" >/dev/null 2>&1; then
    $command -t filter -A "$SNI_BLOCK_REJ_CHAIN" -m connmark --mark "$SNI_BLOCK_MARK/$SNI_BLOCK_MARK" \
      -p tcp ! --tcp-flags RST RST -j REJECT --reject-with tcp-reset >/dev/null 2>&1 || true
    $command -t filter -A "$SNI_BLOCK_REJ_CHAIN" -m connmark --mark "$SNI_BLOCK_MARK/$SNI_BLOCK_MARK" \
      -p udp -j REJECT --reject-with "$udp_reject" >/dev/null 2>&1 || true
  fi
  if ! $command -t filter -A "$SNI_BLOCK_REJ_CHAIN" -m mark --mark "$SNI_BLOCK_MARK/$SNI_BLOCK_MARK" \
      -p tcp ! --tcp-flags RST RST -j REJECT --reject-with tcp-reset >/dev/null 2>&1 ||
     ! $command -t filter -A "$SNI_BLOCK_REJ_CHAIN" -m mark --mark "$SNI_BLOCK_MARK/$SNI_BLOCK_MARK" \
      -p udp -j REJECT --reject-with "$udp_reject" >/dev/null 2>&1 ||
     ! $command -t filter -I OUTPUT -j "$SNI_BLOCK_REJ_CHAIN" >/dev/null 2>&1; then
    sni_block_disable_family "$command" >/dev/null 2>&1
    return 1
  fi

  if $command -t mangle -L "$SNI_BLOCK_CHAIN" >/dev/null 2>&1; then
    $command -t mangle -F "$SNI_BLOCK_CHAIN" >/dev/null 2>&1 || { sni_block_disable_family "$command" >/dev/null 2>&1; return 1; }
  else
    $command -t mangle -N "$SNI_BLOCK_CHAIN" >/dev/null 2>&1 || { sni_block_disable_family "$command" >/dev/null 2>&1; return 1; }
  fi
  if ! $command -t mangle -A "$SNI_BLOCK_CHAIN" -o lo -j RETURN >/dev/null 2>&1 ||
     ! $command -t mangle -A "$SNI_BLOCK_CHAIN" -m owner --uid-owner "$adg_user" --gid-owner "$adg_group" -j RETURN >/dev/null 2>&1 ||
     ! $command -t mangle -A "$SNI_BLOCK_CHAIN" -m mark --mark "$SNI_BYPASS_MARK/$SNI_BYPASS_MARK" -j RETURN >/dev/null 2>&1 ||
     ! add_app_exclusions "$command" mangle "$SNI_BLOCK_CHAIN" >/dev/null 2>&1 ||
     ! $command -t mangle -A "$SNI_BLOCK_CHAIN" -p tcp --dport 443 \
      -m connbytes --connbytes 0:4 --connbytes-dir original --connbytes-mode packets \
      -j NFQUEUE --queue-num "$SNI_BLOCK_NFQ_NUM" --queue-bypass >/dev/null 2>&1 ||
     ! $command -t mangle -A "$SNI_BLOCK_CHAIN" -p udp --dport 443 \
      -m connbytes --connbytes 0:4 --connbytes-dir original --connbytes-mode packets \
      -j NFQUEUE --queue-num "$SNI_BLOCK_NFQ_NUM" --queue-bypass >/dev/null 2>&1 ||
     ! $command -t mangle -I OUTPUT -j "$SNI_BLOCK_CHAIN" >/dev/null 2>&1; then
    sni_block_disable_family "$command" >/dev/null 2>&1
    return 1
  fi
  return 0
}

enable_sni_block() {
  load_app_exclusions || return 1
  sni_block_enable_family "$iptables_w" icmp-port-unreachable || {
    disable_sni_block >/dev/null 2>&1
    return 1
  }
  if command -v ip6tables >/dev/null 2>&1; then
    check_ipv6_table_support mangle
    if [ "$?" -eq 0 ]; then
      check_ipv6_filter_support
      if [ "$?" -eq 0 ]; then
        sni_block_enable_family "$ip6tables_w" icmp6-port-unreachable >/dev/null 2>&1 || true
      fi
    fi
  fi
  return 0
}

disable_sni_block() {
  local rc=0
  sni_block_disable_family "$iptables_w" || rc=1
  if command -v ip6tables >/dev/null 2>&1; then
    check_ipv6_table_support mangle
    case "$?" in
      1) ;;
      *) disable_mangle_chain "$ip6tables_w" "$SNI_BLOCK_CHAIN" || rc=1 ;;
    esac
    check_ipv6_filter_support
    case "$?" in
      1) ;;
      *) disable_iptables_chain "$ip6tables_w" "$SNI_BLOCK_REJ_CHAIN" filter OUTPUT || rc=1 ;;
    esac
  fi
  return $rc
}

add_block_ipv6_dns() {
  local chain=ADGUARD_BLOCK_DNS
  if bootstrap_net_reconcile ipv6-block; then
    return 0
  fi
  # Legacy mode is opt-in. Avoid silently blocking IPv6 when incomplete.
  remove_chain_jumps "$ip6tables_w" filter "$chain" || return 1
  if $ip6tables_w -t filter -L "$chain" >/dev/null 2>&1; then
    $ip6tables_w -t filter -F "$chain" >/dev/null 2>&1 || return 1
  else
    $ip6tables_w -t filter -N "$chain" >/dev/null 2>&1 || return 1
  fi
  if ! $ip6tables_w -t filter -A "$chain" -m owner --uid-owner "$adg_user" --gid-owner "$adg_group" -j RETURN; then
    disable_iptables_chain "$ip6tables_w" "$chain" filter; return 1
  fi
  if ! add_app_exclusions "$ip6tables_w" filter "$chain"; then
    disable_iptables_chain "$ip6tables_w" "$chain" filter; return 1
  fi
  # Reject immediately rather than silently waiting for a DROP timeout.
  if ! $ip6tables_w -t filter -A "$chain" -p udp --dport 53 -j REJECT --reject-with icmp6-port-unreachable ||
     ! $ip6tables_w -t filter -A "$chain" -p tcp --dport 53 -j REJECT --reject-with tcp-reset ||
     ! $ip6tables_w -t filter -I OUTPUT -j "$chain"; then
    disable_iptables_chain "$ip6tables_w" "$chain" filter
    return 1
  fi
}

del_block_ipv6_dns() {
  check_ipv6_filter_support
  case "$?" in 0) ;; 1) return 0 ;; *) return 1 ;; esac
  if bootstrap_net_reconcile ipv6-block-off; then
    return 0
  fi
  disable_iptables_chain "$ip6tables_w" ADGUARD_BLOCK_DNS filter
}

enable_ipv6_iptables() {
  check_ipv6_nat_support
  case "$?" in
  1)
    # GKI kernels lack ip6table_nat; use native IPv6 TPROXY when active.
    if [ "$per_app_tproxy" = on ] && tproxy6_capable; then
      if ! ipv6_listener_ready "${tproxy_port:-5592}"; then
        disable_per_app_tproxy6 >/dev/null 2>&1
        log "IPv6 TPROXY listener is not ready; IPv6 DNS TPROXY skipped" \
          "IPv6 TPROXY 监听尚未就绪，已跳过 IPv6 DNS TPROXY"
        return 0
      fi
      enable_per_app_tproxy6
      return $?
    fi
    disable_per_app_tproxy6 >/dev/null 2>&1
    # The nat table cannot redirect. Blocking is only safe on a dual-stack
    # device; on an IPv6-only network dropping port 53 removes every resolver.
    if ! ipv4_default_route_present; then
      log "IPv6 NAT is unavailable and there is no IPv4 route; IPv6 DNS left untouched" \
        "IPv6 NAT 不可用且没有 IPv4 路由，IPv6 DNS 保持原样"
      del_block_ipv6_dns >/dev/null 2>&1
      return 0
    fi
    log "IPv6 NAT is unavailable; blocking IPv6 DNS on this dual-stack network" \
      "IPv6 NAT 不可用；双栈网络下改为阻断 IPv6 DNS"
    add_block_ipv6_dns
    return $?
    ;;
  0) ;;
  *) return 1 ;;
  esac

  disable_per_app_tproxy6 >/dev/null 2>&1
  if ! ipv6_listener_ready; then
    # Never point IPv6 DNS at a socket nobody listens on; also drop a stale jump.
    disable_ipv6_iptables >/dev/null 2>&1
    log "IPv6 listener is not ready; IPv6 DNS redirect skipped" \
      "IPv6 监听尚未就绪，已跳过 IPv6 DNS 重定向"
    return 0
  fi
  if bootstrap_net_reconcile ipv6-redirect; then
    log "Applied ADGUARD_REDIRECT_DNS6 DNS redirection" "已启用 ADGUARD_REDIRECT_DNS6 DNS 重定向"
    return 0
  fi
  enable_iptables_chain "$ip6tables_w" "ADGUARD_REDIRECT_DNS6"
}

# A stale or absent IPv6 listener would make the redirect a black hole, so the
# redirect is installed only when the core really listens on the target port.
ipv6_listener_ready() {
  local port=${1:-$redir_port} port_hex
  case "$port" in ''|*[!0-9]*) return 1 ;; esac
  [ ${#port} -le 5 ] || return 1
  port_hex=$(printf '%04X' "$port")
  [ -r "$PROC_DIR/net/udp6" ] || return 1
  "$BB" awk -v port="$port_hex" '
    NR > 1 { split($2, address, ":"); if (address[length(address)] == port && $4 == "07") found = 1 }
    END { exit !found }' "$PROC_DIR/net/udp6"
}

# A native default IPv4 route proves the device keeps an IPv4 resolver path,
# so dropping IPv6 port 53 cannot cut the only way to resolve names. Ignore
# 464XLAT/CLAT synthetic defaults (v4-*/clat*) because DNS still runs over IPv6.
ipv4_default_route_present() {
  command -v ip >/dev/null 2>&1 || return 1
  ip -4 route show table all 2>/dev/null | "$BB" awk '
    /^[[:space:]]*default[[:space:]]/ && !(/[[:space:]]dev[[:space:]]+(v4-|clat)/) { found = 1; exit }
    END { exit !found }
  '
}

vpn_proxy_active() {
  [ "${ABP_RESTORING_REDIRECT:-0}" != 1 ] || return 1
  [ "$(cat "$STATE_DIR/vpn-compat" 2>/dev/null)" != off ] || return 1
  case "$(cat "$STATE_DIR/vpn-compat-state" 2>/dev/null)" in
    vpn|netproxy_tun|netproxy_ebpf) return 0 ;;
  esac
  return 1
}

# Optional DoT block: only the resolver itself may still reach port 853.
enable_block_dot_chain() {
  local command=$1 udp_reject=$2
  remove_chain_jumps "$command" filter "$BLOCK_DOT_CHAIN" || return 1
  if $command -t filter -L "$BLOCK_DOT_CHAIN" >/dev/null 2>&1; then
    $command -t filter -F "$BLOCK_DOT_CHAIN" >/dev/null 2>&1 || return 1
  else
    $command -t filter -N "$BLOCK_DOT_CHAIN" >/dev/null 2>&1 || return 1
  fi
  if ! $command -t filter -A "$BLOCK_DOT_CHAIN" -m owner --uid-owner "$adg_user" --gid-owner "$adg_group" -j RETURN ||
     ! add_app_exclusions "$command" filter "$BLOCK_DOT_CHAIN" ||
     ! $command -t filter -A "$BLOCK_DOT_CHAIN" -p tcp --dport 853 -j REJECT --reject-with tcp-reset ||
     ! $command -t filter -A "$BLOCK_DOT_CHAIN" -p udp --dport 853 -j REJECT --reject-with "$udp_reject" ||
     ! $command -t filter -I OUTPUT -j "$BLOCK_DOT_CHAIN"; then
    disable_iptables_chain "$command" "$BLOCK_DOT_CHAIN" filter
    return 1
  fi
  return 0
}

enable_block_dot() {
  if bootstrap_net_reconcile dot-on; then
    return 0
  fi
  enable_block_dot_chain "$iptables_w" icmp-port-unreachable || return 1
  command -v ip6tables >/dev/null 2>&1 || return 0
  check_ipv6_filter_support
  case "$?" in 1) return 0 ;; esac
  if ! enable_block_dot_chain "$ip6tables_w" icmp6-port-unreachable; then
    disable_iptables_chain "$ip6tables_w" "$BLOCK_DOT_CHAIN" filter >/dev/null 2>&1
    disable_iptables_chain "$iptables_w" "$BLOCK_DOT_CHAIN" filter >/dev/null 2>&1
    return 1
  fi
  return 0
}

disable_block_dot() {
  if bootstrap_net_reconcile dot-off; then
    return 0
  fi
  disable_iptables_chain "$iptables_w" "$BLOCK_DOT_CHAIN" filter || return 1
  command -v ip6tables >/dev/null 2>&1 || return 0
  check_ipv6_filter_support
  case "$?" in 1) return 0 ;; esac
  disable_iptables_chain "$ip6tables_w" "$BLOCK_DOT_CHAIN" filter
}

# Shared fast-reject chain builder for optional endpoint fallback rules
# (HTTPDNS / public DoH). Always exempts abp-dns itself and excluded app UIDs
# first, and never touches port 53.
enable_block_ip_chain() {
  local command=$1 chain=$2 udp_reject=$3 ip_list=$4 block_tcp80=$5 ip
  remove_chain_jumps "$command" filter "$chain" || return 1
  if $command -t filter -L "$chain" >/dev/null 2>&1; then
    $command -t filter -F "$chain" >/dev/null 2>&1 || return 1
  else
    $command -t filter -N "$chain" >/dev/null 2>&1 || return 1
  fi
  if ! $command -t filter -A "$chain" -m owner --uid-owner "$adg_user" --gid-owner "$adg_group" -j RETURN ||
     ! add_app_exclusions "$command" filter "$chain"; then
    disable_iptables_chain "$command" "$chain" filter
    return 1
  fi
  for ip in $ip_list; do
    if [ "$block_tcp80" = 1 ]; then
      $command -t filter -A "$chain" -d "$ip" -p tcp --dport 80 -j REJECT --reject-with tcp-reset || {
        disable_iptables_chain "$command" "$chain" filter
        return 1
      }
    fi
    if ! $command -t filter -A "$chain" -d "$ip" -p tcp --dport 443 -j REJECT --reject-with tcp-reset ||
       ! $command -t filter -A "$chain" -d "$ip" -p udp --dport 443 -j REJECT --reject-with "$udp_reject"; then
      disable_iptables_chain "$command" "$chain" filter
      return 1
    fi
  done
  if ! $command -t filter -I OUTPUT -j "$chain"; then
    disable_iptables_chain "$command" "$chain" filter
    return 1
  fi
  return 0
}

enable_block_ip_pair() {
  local chain=$1 ipv4_list=$2 ipv6_list=$3 block_tcp80=$4
  enable_block_ip_chain "$iptables_w" "$chain" icmp-port-unreachable "$ipv4_list" "$block_tcp80" || return 1
  command -v ip6tables >/dev/null 2>&1 || return 0
  check_ipv6_filter_support
  case "$?" in 1) return 0 ;; esac
  if ! enable_block_ip_chain "$ip6tables_w" "$chain" icmp6-port-unreachable "$ipv6_list" "$block_tcp80"; then
    disable_iptables_chain "$ip6tables_w" "$chain" filter >/dev/null 2>&1
    disable_iptables_chain "$iptables_w" "$chain" filter >/dev/null 2>&1
    return 1
  fi
  return 0
}

disable_block_ip_pair() {
  local chain=$1
  disable_iptables_chain "$iptables_w" "$chain" filter || return 1
  command -v ip6tables >/dev/null 2>&1 || return 0
  check_ipv6_filter_support
  case "$?" in 1) return 0 ;; esac
  disable_iptables_chain "$ip6tables_w" "$chain" filter
}

# Optional HTTPDNS fast fallback: reject TCP 80/443 and UDP 443 to known
# domestic HTTPDNS endpoints (never port 53, never the resolver itself) so app
# SDKs immediately fall back to system DNS (abp-dns).
enable_block_httpdns_chain() {
  enable_block_ip_chain "$1" "$BLOCK_HTTPDNS_CHAIN" "$2" "$3" 1
}

enable_block_httpdns() {
  if bootstrap_net_reconcile httpdns-on; then
    return 0
  fi
  enable_block_ip_pair "$BLOCK_HTTPDNS_CHAIN" "$HTTPDNS_IPV4_LIST" "$HTTPDNS_IPV6_LIST" 1
}

disable_block_httpdns() {
  if bootstrap_net_reconcile httpdns-off; then
    return 0
  fi
  disable_block_ip_pair "$BLOCK_HTTPDNS_CHAIN"
}

# Optional public DoH fast fallback: reject TCP/UDP 443 only (never port 80 or
# 53, never abp-dns itself) so apps fall back to local DNS immediately.
enable_block_doh_chain() {
  enable_block_ip_chain "$1" "$BLOCK_DOH_CHAIN" "$2" "$3" 0
}

enable_block_doh() {
  if bootstrap_net_reconcile doh-on; then
    return 0
  fi
  enable_block_ip_pair "$BLOCK_DOH_CHAIN" "$DOH_IPV4_LIST" "$DOH_IPV6_LIST" 0
}

disable_block_doh() {
  if bootstrap_net_reconcile doh-off; then
    return 0
  fi
  disable_block_ip_pair "$BLOCK_DOH_CHAIN"
}

# The hotspot filter was removed before release. Keep only a one-way cleanup so
# an earlier test build can never leave a PREROUTING redirect black-holing DNS.
disable_hotspot_dns() {
  disable_iptables_chain "$iptables_w" "$HOTSPOT_CHAIN" nat PREROUTING
}

disable_ipv6_iptables() {
  local rc=0
  disable_per_app_tproxy6 || rc=1
  # Only an explicitly unsupported table can be skipped, not a query error.
  check_ipv6_nat_support
  case "$?" in 0) ;; 1) return "$rc" ;; *) return 1 ;; esac
  if bootstrap_net_reconcile ipv6-redirect-off; then
    return "$rc"
  fi
  disable_iptables_chain "$ip6tables_w" "ADGUARD_REDIRECT_DNS6" || rc=1
  return "$rc"
}

# If an opt-in IPv6 mode cannot be installed, tear down partial redirection
# too. Callers should never be left with only half of the requested firewall.
rollback_failed_enable() {
  disable_sni_block >/dev/null 2>&1 || true
  disable_sni_nfqueue >/dev/null 2>&1 || true
  disable_block_doh >/dev/null 2>&1 || true
  disable_block_httpdns >/dev/null 2>&1 || true
  disable_block_dot >/dev/null 2>&1 || true
  del_block_ipv6_dns >/dev/null 2>&1
  disable_ipv6_iptables >/dev/null 2>&1
  disable_per_app_tproxy >/dev/null 2>&1
  disable_iptables_chain "$iptables_w" ADGUARD_REDIRECT_DNS >/dev/null 2>&1
  return 1
}

case "$1" in
diagnose-ipv4)
  # Read-only and bounded; surfaces iptables backend, OUTPUT order, and exact hit counts.
  iptables_w="iptables -w 1"
  backend=$(ipv4_backend_diagnostic)
  pos=$(ipv4_output_position_diagnostic)
  printf 'diag_ipv4_iptables_backend=%s\ndiag_ipv4_output_position=%s\n' "$backend" "$pos"
  ipv4_chain_counters_diagnostic "$pos"
  ;;
diagnose-ipv6)
  # Read-only and bounded; a readable table does not prove REDIRECT can be installed.
  ip6tables_w="ip6tables -w 1"
  case "$enable_ipv6_dns:$block_ipv6_dns" in
    false:*) mode=disabled ;;
    true:true) mode=block ;;
    true:false) mode=redirect ;;
    *) mode=unknown ;;
  esac
  printf 'diag_ipv6_mode=%s\n' "$mode"
  ipv6_table_diagnostic nat ADGUARD_REDIRECT_DNS6 redirect
  ipv6_table_diagnostic filter ADGUARD_BLOCK_DNS block
  ipv6_table_diagnostic mangle "$TPROXY_CHAIN6" tproxy PREROUTING
  ;;
status|status-ipv4)
  if [ "$1" = status-ipv4 ]; then
    # UI reads must not wait through a long-running firewall writer.
    iptables_w="iptables -w 1"
    ipv4_redirect_status
  else redirect_status; fi
  case "$?" in
    0) echo present; exit 0 ;;
    1) echo absent; exit 1 ;;
    *) echo unknown; exit 2 ;;
  esac
  ;;
enable)
  # Resolve packages before detaching a working firewall; never guess UIDs.
  if ! load_app_exclusions; then
    log "Cannot resolve application exclusions for DNS redirection" "无法读取应用排除信息，未启用新的 DNS 重定向"
    echo '[!] 无法读取应用排除名单；保留当前 DNS 规则。' >&2
    exit 1
  fi
  if [ "$per_app_tproxy" = on ] && tproxy_capable; then
    log "Enabling per-app TPROXY DNS takeover" "启用分应用 TPROXY DNS 接管"
    if bootstrap_net_reconcile tproxy; then
      cleanup_legacy_tproxy_rules
      log "Applied per-app TPROXY DNS takeover" "已启用分应用 TPROXY DNS 接管"
    else
      enable_per_app_tproxy || { rollback_failed_enable; exit 1; }
    fi
  else
    if [ "$per_app_tproxy" = on ]; then
      log "Per-app TPROXY is unsupported by this kernel; falling back to DNS REDIRECT" \
        "内核不支持分应用 TPROXY，已回退到 DNS REDIRECT"
    fi
    if bootstrap_net_reconcile redirect; then
      cleanup_legacy_tproxy_rules
      log "Applied ADGUARD_REDIRECT_DNS DNS redirection" "已启用 ADGUARD_REDIRECT_DNS DNS 重定向"
    else
      disable_per_app_tproxy >/dev/null 2>&1
      enable_iptables_chain "$iptables_w" "ADGUARD_REDIRECT_DNS" || { rollback_failed_enable; exit 1; }
    fi
  fi

  if [ "$enable_ipv6_dns" = true ]; then
    if [ "$block_ipv6_dns" = true ]; then
      log "IPv6 DNS mode: block (REJECT IPv6 DNS traffic)" "IPv6 DNS 模式: block (拒绝 IPv6 DNS 流量)"
      disable_ipv6_iptables || { rollback_failed_enable; exit 1; }
      add_block_ipv6_dns || { rollback_failed_enable; exit 1; }
    else
      log "IPv6 DNS mode: redirect to AdGuard Home" "IPv6 DNS 模式: 重定向到 AdGuard Home"
      del_block_ipv6_dns || { rollback_failed_enable; exit 1; }
      enable_ipv6_iptables || { rollback_failed_enable; exit 1; }
    fi
  else
    # Remove chains from older settings so disabled IPv6 redirection really passes through.
    del_block_ipv6_dns || { rollback_failed_enable; exit 1; }
    disable_ipv6_iptables || { rollback_failed_enable; exit 1; }
    log "IPv6 DNS left unchanged" "IPv6 DNS 保持系统原样"
  fi

  # Optional extras below never tear down the working takeover: try one batched
  # outer-sync first, and fall back to per-chain helpers on any error so one
  # failing chain never affects the others.
  vpn_active=0
  if [ "$block_dot_853" = on ] || [ "$block_httpdns" = on ] || [ "$block_doh" = on ]; then
    vpn_proxy_active && vpn_active=1
  fi
  want_dot=off; [ "$block_dot_853" = on ] && [ "$vpn_active" = 0 ] && want_dot=on
  want_httpdns=off; [ "$block_httpdns" = on ] && [ "$vpn_active" = 0 ] && want_httpdns=on
  want_doh=off; [ "$block_doh" = on ] && [ "$vpn_active" = 0 ] && want_doh=on
  if ! bootstrap_outer_sync "$want_dot" "$want_httpdns" "$want_doh"; then
    if [ "$want_dot" = on ]; then
      enable_block_dot || {
        log "DoT block unavailable; its rules were removed again" "853 阻断未生效，已尝试撤销相关规则"
      }
    else
      disable_block_dot || log "Cannot remove the DoT block" "无法移除 853 阻断规则"
    fi
    if [ "$want_httpdns" = on ]; then
      enable_block_httpdns || {
        log "HTTPDNS fast fallback unavailable; its rules were removed again" "HTTPDNS 快速降级未生效，已尝试撤销相关规则"
      }
    else
      disable_block_httpdns || log "Cannot remove the HTTPDNS fast fallback rules" "无法移除 HTTPDNS 快速降级规则"
    fi
    if [ "$want_doh" = on ]; then
      enable_block_doh || {
        log "DoH fast fallback unavailable; its rules were removed again" "公共 DoH 快速降级未生效，已尝试撤销相关规则"
      }
    else
      disable_block_doh || log "Cannot remove the DoH fast fallback rules" "无法移除公共 DoH 快速降级规则"
    fi
  fi
  disable_hotspot_dns || log "Cannot remove a legacy hotspot DNS redirect" "无法移除旧版热点 DNS 重定向"
  ;;
disable)
  log "Disabling iptables and ipv6 DNS blocking" "禁用 iptables 和 ipv6 DNS 阻断"
  # Fail-open cleanup: always attempt every owned chain instead of aborting on the first error.
  disable_rc=0
  disable_sni_block >/dev/null 2>&1 || disable_rc=1
  disable_sni_nfqueue >/dev/null 2>&1 || disable_rc=1
  if bootstrap_net_reconcile off; then
    cleanup_legacy_tproxy_rules
  else
    disable_iptables_chain "$iptables_w" "ADGUARD_REDIRECT_DNS" || disable_rc=1
    disable_per_app_tproxy || disable_rc=1
  fi

  del_block_ipv6_dns || disable_rc=1
  disable_ipv6_iptables || disable_rc=1
  if ! bootstrap_outer_sync off off off; then
    disable_block_dot || disable_rc=1
    disable_block_httpdns || disable_rc=1
    disable_block_doh || disable_rc=1
  fi
  disable_hotspot_dns || disable_rc=1
  exit "$disable_rc"
  ;;
sni-capable)
  # Fast, non-mutating capability query for the WebUI/status cache.
  iptables_w="iptables -w 5"
  if sni_nfqueue_capable; then echo supported; exit 0; fi
  echo unsupported
  exit 1
  ;;
enable-sni-nfqueue)
  enable_sni_nfqueue || exit 1
  echo '[+] SNI NFQUEUE observation enabled.'
  ;;
disable-sni-nfqueue)
  disable_sni_nfqueue || exit 1
  echo '[+] SNI NFQUEUE observation disabled.'
  ;;
sni-block-capable)
  iptables_w="iptables -w 5"
  if sni_block_capable; then echo supported; exit 0; fi
  echo unsupported
  exit 1
  ;;
enable-sni-block)
  enable_sni_block || exit 1
  echo '[+] SNI/QUIC enforcement firewall enabled.'
  ;;
disable-sni-block)
  disable_sni_block || exit 1
  echo '[+] SNI/QUIC enforcement firewall disabled.'
  ;;
*)
  echo "Usage: $0 {enable|disable|status|status-ipv4|diagnose-ipv4|diagnose-ipv6|sni-capable|enable-sni-nfqueue|disable-sni-nfqueue|sni-block-capable|enable-sni-block|disable-sni-block}"
  exit 1
  ;;
esac
