#!/system/bin/sh
# Explicit diagnosis only: no external network requests, settings writes or raw system dumps.
. "${0%/*}/compat.sh" || exit 1
AGH_DIR=${ABP_AGH_DIR:-/data/adb/adblockpro}

read_setting() {
  "$BB" timeout 2 settings get global "$1" 2>/dev/null
}

private_dns=unknown
if value=$(read_setting private_dns_mode); then
  if [ "$value" = null ]; then
    value=$(read_setting private_dns_default_mode) || value=unknown
    [ "$value" != null ] || value=system_default
  fi
  case "$value" in off|opportunistic|hostname|system_default) private_dns=$value ;; esac
fi
printf 'diag_private_dns=%s\n' "$private_dns"

proxy=not_configured; proxy_unknown=0
for key in http_proxy global_http_proxy_host global_proxy_pac_url; do
  if ! value=$(read_setting "$key"); then proxy_unknown=1; continue; fi
  [ "$value" != null ] || continue
  case "$value" in ''|*'
'*) proxy_unknown=1; continue ;; esac
  [ "$key:$value" != 'http_proxy::0' ] || continue
  case "$key" in
    http_proxy) pattern='^([A-Za-z0-9._%-]+|\[[A-Fa-f0-9:%]+\]):[0-9]+$' ;;
    global_http_proxy_host) pattern='^[A-Za-z0-9._:%-]+$|^\[[A-Fa-f0-9:%]+\]$' ;;
    global_proxy_pac_url) pattern='^https?://[^[:space:]]+$' ;;
  esac
  if printf '%s\n' "$value" | "$BB" grep -Eq "$pattern"; then proxy=configured
  else proxy_unknown=1; fi
done
[ "$proxy" = configured ] || [ "$proxy_unknown" = 0 ] || proxy=unknown
printf 'diag_global_http_proxy=%s\n' "$proxy"

vpn=$(
  ("$BB" timeout 3 dumpsys connectivity --short 2>/dev/null && printf '\n__ABP_DUMPSYS_OK__\n') | "$BB" awk '
    $0 == "__ABP_DUMPSYS_OK__" { ok=1; next }
    /^[[:space:]]*Current Networks:[[:space:]]*$/ {
      if (started) bad=1
      started=1; inside=1; next
    }
    inside && /^[^[:space:]]/ { inside=0; closed=1 }
    inside && /^[[:space:]]*NetworkAgentInfo[[:space:]]*[{\[]/ {
      entries++
      if ($0 !~ /Transports:/) { bad=1; next }
      transports=$0
      sub(/^.*Transports:[[:space:]]*/, "", transports)
      sub(/[[:space:]]+Capabilities:.*/, "", transports)
      if (transports !~ /[A-Z_]/) { bad=1; next }
      n=split(transports, transport, /[^A-Z_]+/)
      for (i=1; i<=n; i++) if (transport[i]=="VPN") found=1
      next
    }
    inside && /^[[:space:]]*NetworkAgentInfo/ { bad=1 }
    inside && !entries && /[^[:space:]]/ { bad=1 }
    END {
      if (!ok || !started || !closed || bad) print "unknown"
      else print found ? "detected" : "not_detected"
    }'
) || vpn=unknown
unset value
printf 'diag_vpn=%s\n' "$vpn"

netproxy=$("$BB" sh "$AGH_DIR/scripts/vpn-compat.sh" netproxy-status 2>/dev/null) || netproxy=unknown
case "$netproxy" in
  tun) text='TUN 运行中' ;;
  ebpf) text='eBPF 运行中（保守旁路）' ;;
  ebpf_direct) text='eBPF（Direct）运行中' ;;
  stopped) text='已停止' ;;
  not_installed) text='未安装' ;;
  *) netproxy=unknown; text='暂时无法确认' ;;
esac
printf 'diag_netproxy=%s\n[网络] NetProxy：%s。\n' "$netproxy" "$text"

proxy_conflict=$("$BB" timeout 4 "$BB" sh "$AGH_DIR/scripts/vpn-compat.sh" proxy-conflict 2>/dev/null) || proxy_conflict=unknown
case "$proxy_conflict" in
  tproxy) conflict_text='检测到第三方 TPROXY 规则' ;;
  nat_dns) conflict_text='检测到第三方 53 端口 NAT 劫持规则' ;;
  none) conflict_text='未检测到第三方 TPROXY/53 劫持规则' ;;
  *) proxy_conflict=unknown; conflict_text='暂时无法确认' ;;
esac
printf 'diag_third_party_proxy=%s\n[网络] 第三方透明代理：%s。\n' "$proxy_conflict" "$conflict_text"
case "$proxy_conflict" in
  tproxy|nat_dns)
    printf '[提醒] 检测到其他代理规则（%s）；若同时开启 IPv6 DNS 接管或关闭 VPN 自动避让，可能产生回环或断网。\n' "$conflict_text"
    ;;
esac

tproxy_mode=unknown
if [ -r "$AGH_DIR/settings.conf" ]; then
  tproxy_mode=$("$BB" awk -F= '$1 == "per_app_dns_mode" { value = $2; gsub(/["[:space:]]/, "", value); print value }' "$AGH_DIR/settings.conf" 2>/dev/null | "$BB" tail -n 1)
  case "$tproxy_mode" in redirect|tproxy) ;; *) tproxy_mode=unknown ;; esac
fi
tproxy_rules=unknown
if [ "$tproxy_mode" = tproxy ]; then
  if ip_out=$("$BB" timeout 2 ip rule show 2>/dev/null) || ip_out=$("$BB" timeout 2 "$BB" ip rule show 2>/dev/null); then
    tproxy_rules=$(printf '%s\n' "$ip_out" | "$BB" awk '/lookup 236/ { n++ } END { print n+0 }')
    case "$tproxy_rules" in ''|*[!0-9]*) tproxy_rules=unknown ;; esac
    if [ "$tproxy_rules" != unknown ] && ip6_out=$("$BB" timeout 2 ip -6 rule show 2>/dev/null); then
      tproxy_rules6=$(printf '%s\n' "$ip6_out" | "$BB" awk '/lookup 236/ { n++ } END { print n+0 }')
      case "$tproxy_rules6" in ''|*[!0-9]*) tproxy_rules6=0 ;; esac
      tproxy_rules=$((tproxy_rules + tproxy_rules6))
    fi
  fi
fi
ipv4=$("$BB" timeout 4 "$BB" sh "$AGH_DIR/scripts/iptables.sh" diagnose-ipv4 2>/dev/null) || ipv4=''
printf '%s\n' "$ipv4" | "$BB" awk -F= -v tproxy_mode="$tproxy_mode" -v tproxy_rules="$tproxy_rules" '
  { count[$1]++; if (NF==2) data[$1]=$2 }
  function value(key, pattern) { return count[key]==1 && data[key] ~ pattern ? data[key] : "unknown" }
  function pos_label(state) {
    if (state=="first") return "首条"
    if (state=="not_first") return "非首条"
    if (state=="absent") return "未挂载"
    return "无法确认"
  }
  function count_label(state) {
    if (state=="absent") return "未挂载"
    if (state ~ /^[0-9]+$/) return state
    return "无法确认"
  }
  END {
    backend=value("diag_ipv4_iptables_backend", "^(legacy|nf_tables|unknown)$")
    pos=value("diag_ipv4_output_position", "^(first|not_first|absent|unknown)$")
    owner=value("diag_ipv4_owner_bypass_pkts", "^([0-9]+|absent|unknown)$")
    redir=value("diag_ipv4_redirect_pkts", "^([0-9]+|absent|unknown)$")
    print "diag_ipv4_iptables_backend=" backend
    print "diag_ipv4_output_position=" pos
    print "diag_ipv4_owner_bypass_pkts=" owner
    print "diag_ipv4_redirect_pkts=" redir
    if (pos=="absent" && tproxy_mode=="tproxy" && tproxy_rules ~ /^[1-9][0-9]*$/) {
      print "diag_ipv4_tproxy_rules=" tproxy_rules
      print "[IPv4] 分应用 TPROXY 接管：已挂载（table 236，" tproxy_rules " 条策略规则）；iptables 后端：" (backend=="unknown" ? "无法确认" : backend) "。"
    } else {
      if (tproxy_mode=="tproxy") print "diag_ipv4_tproxy_rules=" (tproxy_rules ~ /^[0-9]+$/ ? tproxy_rules : "unknown")
      print "[IPv4] iptables 后端：" (backend=="unknown" ? "无法确认" : backend) "；nat OUTPUT 位置：" pos_label(pos) "；owner 放行计数：" count_label(owner) "；53 端口重定向计数：" count_label(redir) "。"
    }
    if (pos=="not_first")
      print "[提醒] nat OUTPUT 中存在位于本模块之前的规则，系统 DNS 可能在进入本模块前已被放行或接管。"
    if ((pos=="first" || pos=="not_first") && redir=="0")
      print "[提醒] IPv4 重定向规则已挂载但命中计数为 0，系统查询可能正走 IPv6 DNS、私人 DNS（DoT/DoH）、代理旁路或后端不匹配。"
  }'

ipv6=$("$BB" timeout 6 "$BB" sh "$AGH_DIR/scripts/iptables.sh" diagnose-ipv6 2>/dev/null) || ipv6=''
printf '%s\n' "$ipv6" | "$BB" awk -F= '
  { count[$1]++; if (NF==2) data[$1]=$2 }
  function value(key, pattern) { return count[key]==1 && data[key] ~ pattern ? data[key] : "unknown" }
  function label(state) {
    if (state=="readable") return "可读取"
    if (state=="unsupported") return "明确不可用"
    if (state=="present") return "已发现"
    if (state=="absent") return "未发现"
    return "查询失败或无法确认"
  }
  END {
    mode=value("diag_ipv6_mode", "^(disabled|redirect|block|unknown)$")
    nat=value("diag_ipv6_nat_table", "^(readable|unsupported|unknown)$")
    filter=value("diag_ipv6_filter_table", "^(readable|unsupported|unknown)$")
    redirect=value("diag_ipv6_redirect", "^(present|absent|unsupported|unknown)$")
    block=value("diag_ipv6_block", "^(present|absent|unsupported|unknown)$")
    tproxy=value("diag_ipv6_tproxy", "^(present|absent|unsupported|unknown)$")
    print "diag_ipv6_mode=" mode
    print "diag_ipv6_nat_table=" nat
    print "diag_ipv6_redirect=" redirect
    print "diag_ipv6_filter_table=" filter
    print "diag_ipv6_block=" block
    mode_text=mode=="disabled" ? "未启用" : mode=="redirect" ? "重定向" : mode=="block" ? "拒绝 DNS" : "无法确认"
    print "[IPv6] 配置：" mode_text "；NAT 表：" label(nat) "；重定向跳转：" label(redirect) "。"
    print "[IPv6] filter 表：" label(filter) "；DNS 拒绝跳转：" label(block) "。"
    if (tproxy=="present")
      print "[IPv6] 分应用 TPROXY 接管跳转：" label(tproxy) "。"
    if (mode=="disabled" && (redirect=="present" || block=="present" || tproxy=="present"))
      print "[提醒] IPv6 接管未启用，但仍发现本模块 IPv6 跳转，需检查残留规则。"
    if (mode=="redirect" && redirect=="unsupported" && tproxy=="present")
      print "[IPv6] IPv6 NAT 不可用，已由分应用 TPROXY 接管。"
    else if (mode=="redirect" && redirect=="unsupported")
      print "[提醒] 已配置 IPv6 重定向，但 IPv6 NAT 表明确不可用。"
    else if (mode=="redirect" && redirect=="absent" && tproxy!="present")
      print "[提醒] 已配置 IPv6 重定向，但未发现本模块跳转。"
  }'

case "$private_dns" in
  off) text='关闭' ;;
  opportunistic) text='自动（不代表当前已使用加密 DNS）' ;;
  hostname) text='指定提供商（不代表连接已验证）' ;;
  system_default) text='系统默认' ;;
  *) text='查询失败或无法确认' ;;
esac
printf '[网络] 私人 DNS 配置：%s。\n' "$text"
case "$proxy" in configured) text='已配置' ;; not_configured) text='未配置' ;; *) text='查询失败或无法确认' ;; esac
printf '[网络] 全局 HTTP 代理配置：%s。\n' "$text"
case "$vpn" in detected) text='发现 VPN 网络' ;; not_detected) text='未发现 VPN 网络' ;; *) text='查询失败或格式无法识别' ;; esac
printf '[网络] 系统当前网络列表：%s。\n' "$text"
printf '[说明] 以上为配置与当前网络记录，不能确认目标应用的实际 DNS 路径；不包含 Wi-Fi 单独代理或应用内 DoH/代理。\n'
