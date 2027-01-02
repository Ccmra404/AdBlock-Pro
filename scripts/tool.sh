#!/system/bin/sh
. /data/adb/adblockpro/settings.conf
. /data/adb/adblockpro/scripts/base.sh

DNS_TRANSITION_LOCK=/data/adb/bindhosts_personal/dns-transition.lock

# An upgrade keeps the user's existing settings.conf, so a key added to that
# file after the user installed is simply missing here and arrives empty.
startup_timeout="${startup_timeout:-120}"
# Per-app DNS interception mode. "redirect" keeps the stable NAT REDIRECT
# chain; "tproxy" opts into transparent interception (the core then holds the
# transparent listener and installs the policy rules itself). Missing keys in an
# upgraded settings.conf fall back to the safe default.
per_app_dns_mode="${per_app_dns_mode:-redirect}"
tproxy_port="${tproxy_port:-5592}"
RUNTIME_STATE=/data/adb/bindhosts_personal
RUNTIME_REQUEST=$RUNTIME_STATE/runtime-request
RUNTIME_REQUEST_LOCK=$RUNTIME_STATE/runtime-request.lock

# Autostart is a boot preference, not the user's current run/pause intent.
# Publish requests before waiting for the lifecycle lock so a queued pause
# can cancel a slow start. A newer request always supersedes an older one.
record_runtime_request() {
  umask 077
  abp_mkdir_p "$RUNTIME_STATE" || return 1
  "$BB" flock "$RUNTIME_REQUEST_LOCK" "$BB" sh -c '
    mode=$1 file=$2 expected=$3 requested=$4
    [ -z "$expected" ] || [ "$(cat "$file" 2>/dev/null)" = "$expected" ] || exit 75
    if [ -n "$requested" ]; then
      case "$requested" in "$mode":*) request=$requested ;; *) exit 1 ;; esac
    else
      request="$mode:$(date +%s):$$"
    fi
    printf "%s\\n" "$request" > "$file.$$.tmp" && mv -f "$file.$$.tmp" "$file" || exit 1
    printf "%s\\n" "$request"
  ' abp-request "$1" "$RUNTIME_REQUEST" "${ABP_DNS_EXPECT_RUNTIME_REQUEST:-}" "${ABP_DNS_REQUEST_TOKEN:-}"
}

active_mod_path() {
  if [ -d "$MOD_PATH" ]; then
    printf '%s\n' "$MOD_PATH"
    return 0
  fi
  if [ -d /data/adb/modules_update/bindhosts_personal ]; then
    printf '%s\n' /data/adb/modules_update/bindhosts_personal
    return 0
  fi
  return 1
}

start_requested() {
  local mod_dir
  mod_dir=$(active_mod_path) || return 1
  [ -n "${runtime_request:-}" ] && [ "$(cat "$RUNTIME_REQUEST" 2>/dev/null)" = "$runtime_request" ] &&
    [ -d "$mod_dir" ] && [ ! -f "$mod_dir/disable" ] && [ ! -f "$mod_dir/remove" ]
}

move_to_system_cgroup() {
  echo $$ > /sys/fs/cgroup/cgroup.procs 2>/dev/null
  [ -f /dev/memcg/system/cgroup.procs ] && echo $$ > /dev/memcg/system/cgroup.procs 2>/dev/null
  [ -f /dev/cpuctl/system/cgroup.procs ] && echo $$ > /dev/cpuctl/system/cgroup.procs 2>/dev/null
  [ -f /dev/cpuset/system-background/cgroup.procs ] && echo $$ > /dev/cpuset/system-background/cgroup.procs 2>/dev/null
  [ -f /dev/blkio/cgroup.procs ] && echo $$ > /dev/blkio/cgroup.procs 2>/dev/null
}

move_to_system_cgroup

START_GATE=$RUNTIME_STATE/config-restore.lock
start_gate_owned() {
  local token=${ABP_CONFIG_RESTORE_TOKEN:-${ABP_DNS_START_GATE_TOKEN:-}}
  [ -n "$token" ] && [ "$(cat "$START_GATE" 2>/dev/null)" = "$token" ] || return 1
  if "$BB" flock -n "$START_GATE" "$BB" true >/dev/null 2>&1; then return 1; fi
  return 0
}
case "${1:-}" in
  __start_gate_locked)
    shift
    printf '%s\n' "$ABP_DNS_START_GATE_TOKEN" > "$START_GATE" || exit 1
    chmod 600 "$START_GATE" || exit 1
    exec "$BB" sh "$0" "$@"
    ;;
  start)
    if ! start_gate_owned; then
      ABP_DNS_START_GATE_TOKEN="start-$$-$(date +%s)"
      export ABP_DNS_START_GATE_TOKEN
      exec "$BB" flock -n "$START_GATE" "$BB" sh "$0" __start_gate_locked "$@"
    fi
    ;;
esac

# Serialize firewall transitions, but let lifecycle requests publish their
# intent before waiting for this lock. A queued stop must be able to cancel a
# slow start while the resolver is still loading its DNS listeners.
if [ "${ABP_DNS_TRANSITION_LOCKED:-0}" != 1 ]; then
  case "$1" in
    start|stop|toggle) ;;
    *)
      export ABP_DNS_TRANSITION_LOCKED=1
      exec "$BB" flock "$DNS_TRANSITION_LOCK" "$BB" sh "$0" "$@"
      ;;
  esac
fi

# Whether the abp-dns core accepts both UDP and TCP DNS queries on $redir_port.
# Parse /proc/net directly so startup checks need neither netstat nor ss.
is_protocol_listening() {
  local files=$1 expected_state=$2 port_hex f
  port_hex=$(printf '%04X' "$redir_port")
  for f in $files; do
    [ -r "$f" ] || continue
    # A TCP TIME_WAIT socket is not a listener. Only accept TCP LISTEN
    # (0A) or UDP UNCONN (07) sockets on the configured local port.
    "$BB" awk -v pat=":$port_hex\$" -v expected="$expected_state" \
      'NR > 1 && $2 ~ pat && $4 == expected { found = 1 } END { exit !found }' "$f" && return 0
  done
  return 1
}

is_dns_listening() {
  is_protocol_listening '/proc/net/udp /proc/net/udp6' 07 &&
    is_protocol_listening '/proc/net/tcp /proc/net/tcp6' 0A
}

# A live PID only proves the process spawned. The DNS listener comes up much
# later, after filter lists are loaded and upstreams are probed -- tens of
# seconds on a slow device or a slow network. Redirecting port 53 during that
# window blackholes every DNS query on the device, so Android's connectivity
# check fails and the network gets flagged as "no internet"; apps that honour
# that flag (browsers, Play Store) then refuse to use it until the network is
# re-validated by hand, e.g. by toggling airplane mode.
wait_for_dns_ready() {
  local waited=0
  while [ "$waited" -lt "$startup_timeout" ]; do
    start_requested || return 1
    is_dns_listening && return 0
    # stop waiting if the process died instead of sitting out the full timeout
    kill -0 "$adg_pid" 2>/dev/null || return 1
    sleep 1
    waited=$((waited + 1))
  done
  return 1
}

# argv[0] is the only trustworthy identity marker in /proc/$p/cmdline: a
# "sh -c '... $BIN_DIR/abp-dns ...'" wrapper carries the path as an argument
# but is not the core itself. Read the first NUL-separated field exactly.
core_argv0() {
  local candidate=$1
  [ -r "/proc/$candidate/cmdline" ] || return 1
  "$BB" tr '\000' '\n' < "/proc/$candidate/cmdline" | "$BB" sed -n '1p'
}

# /proc/$p/exe keeps the original path even after the binary was replaced;
# the kernel then appends " (deleted)". When the link is readable it must
# point at our own binary (current or replaced), otherwise it is not ours.
core_exe_target() {
  "$BB" readlink "/proc/$1/exe" 2>/dev/null || readlink "/proc/$1/exe" 2>/dev/null
}

core_exe_matches() {
  local target
  target=$(core_exe_target "$1") || target=''
  [ -n "$target" ] || return 0
  case "$target" in
    "$2"|"$2 (deleted)") return 0 ;;
    *) return 1 ;;
  esac
}

core_identity_matches() {
  local candidate=$1 expected=$2
  case "$candidate" in ''|*[!0-9]*) return 1 ;; esac
  [ "$(core_argv0 "$candidate")" = "$expected" ] || return 1
  core_exe_matches "$candidate" "$expected"
}

is_our_adguardhome() {
  core_identity_matches "$1" "$BIN_DIR/abp-dns"
}

# A soft reboot restarts only the Android framework (Zygote); the Linux kernel
# and detached daemons survive. A user upgrading from v0.15.0 can therefore
# still have the legacy AdGuardHome binary running with its PID in agh.pid,
# holding ports 5591/3000. Matching only $BIN_DIR/abp-dns leaves that process
# alive and every new core exits on a listening-port collision.
is_legacy_adguardhome() {
  core_identity_matches "$1" "$BIN_DIR/AdGuardHome"
}

is_core_pid() {
  is_our_adguardhome "$1" || is_legacy_adguardhome "$1"
}

core_dev_inode() {
  "$BB" stat -L -c '%d:%i' "$1" 2>/dev/null ||
    stat -L -c '%d:%i' "$1" 2>/dev/null
}

# A soft-rebooted upgrade may leave an older abp-dns alive whose binary was
# replaced on disk. Only a non-deleted exe whose dev:inode matches the current
# on-disk core is the running instance of this version.
# Returns 0 for the current binary, 1 for an explicitly superseded/deleted
# instance, and 2 when identity cannot be verified (unreadable exe or stat).
# Callers must not treat 2 as proof that the core is stale.
is_current_abp_dns() {
  local pid=$1 target on_disk in_memory
  is_our_adguardhome "$pid" || return 1
  target=$(core_exe_target "$pid") || target=''
  [ -n "$target" ] || return 2
  [ "$target" = "$BIN_DIR/abp-dns" ] || return 1
  on_disk=$(core_dev_inode "$BIN_DIR/abp-dns") || on_disk=''
  [ -n "$on_disk" ] || return 2
  in_memory=$(core_dev_inode "/proc/$pid/exe") || in_memory=''
  [ -n "$in_memory" ] || return 2
  [ "$on_disk" = "$in_memory" ] || return 1
  return 0
}

# Field 20 after the final ')' in /proc/$p/stat is starttime (clock ticks at
# process start). Comparing it before SIGKILL prevents killing a reused PID.
core_starttime() {
  local line rest
  [ -r "/proc/$1/stat" ] || return 1
  IFS= read -r line < "/proc/$1/stat" || return 1
  rest=${line##*) }
  # Intentional word splitting: stat fields are space separated.
  # shellcheck disable=SC2086
  set -- $rest
  [ "$#" -ge 20 ] || return 1
  printf '%s\n' "${20}"
}

# SIGTERM is asynchronous. An immediate restart can race the previous process
# for the DNS listening port, so wait for confirmed exit before continuing.
# Returns 0 only once the PID is gone, or if it was never a core process.
terminate_core_pid() {
  local pid=$1 waited=0 starttime='' current=''
  is_core_pid "$pid" || return 1
  starttime=$(core_starttime "$pid") || starttime=''
  kill "$pid" 2>/dev/null || {
    is_core_pid "$pid" || return 0
    log "Could not stop resolver" "无法终止 DNS 核心"
    return 1
  }
  while [ "$waited" -lt 6 ]; do
    ! kill -0 "$pid" 2>/dev/null && return 0
    is_core_pid "$pid" || return 0
    sleep 1
    waited=$((waited + 1))
  done
  ! kill -0 "$pid" 2>/dev/null && return 0
  is_core_pid "$pid" || return 0
  # Forced termination is only safe when the process we signalled can still be
  # identified. Missing or changed starttime means PID reuse or unreadable
  # state; keep the process instead of guessing.
  if [ -z "$starttime" ]; then
    log "Cannot verify resolver start time; skipping forced kill" \
      "无法确认 DNS 核心启动时间，跳过强制终止"
    return 1
  fi
  current=$(core_starttime "$pid") || current=''
  if [ -z "$current" ]; then
    log "Cannot verify resolver start time; skipping forced kill" \
      "无法确认 DNS 核心启动时间，跳过强制终止"
    return 1
  fi
  if [ "$current" != "$starttime" ]; then
    log "PID reused while stopping resolver; skipping forced kill" \
      "终止 DNS 核心期间 PID 已复用，跳过强制终止"
    return 1
  fi
  kill -9 "$pid" 2>/dev/null || {
    is_core_pid "$pid" || return 0
    log "Resolver did not exit" "DNS 核心未退出"
    return 1
  }
  sleep 1
  if is_core_pid "$pid"; then
    log "Resolver is still running; keeping PID for recovery" "DNS 核心仍在运行，保留 PID 以便恢复"
    return 1
  fi
  return 0
}

# A soft reboot can leave a DNS core as an orphan: agh.pid points at a dead PID
# (or is missing) while the old process keeps holding 5591/3000. That applies
# both to legacy AdGuardHome (v0.15.0 -> v0.15.1) and to an older abp-dns left
# by a future upgrade (v0.15.1 -> v0.15.2). A single grep -l pass over /proc
# cmdlines produces candidates cheaply; the precise is_legacy_adguardhome() /
# is_our_adguardhome() checks remain the only kill authority. They verify
# argv[0] exactly (Linux keeps argv even after the binary is removed) plus,
# when readable, /proc/$p/exe pointing at our binary or its " (deleted)"
# replacement. The PID file's confirmed instance and the current shell are
# never signalled, so a healthy running core is untouched and neither a
# matching basename nor an sh -c wrapper can kill an unrelated process.
terminate_orphan_cores() {
  local proc_file p dir known_pid candidates label
  known_pid=$(cat "$PID_FILE" 2>/dev/null) || known_pid=''
  candidates=$("$BB" grep -l -F -e "$BIN_DIR/AdGuardHome" -e "$BIN_DIR/abp-dns" \
    /proc/[0-9]*/cmdline 2>/dev/null) || candidates=''
  for proc_file in $candidates; do
    dir=${proc_file%/*}
    p=${dir##*/}
    [ "$p" = "$known_pid" ] && continue
    [ "$p" = "$$" ] && continue
    if is_legacy_adguardhome "$p"; then label='旧版 AdGuardHome'
    elif is_our_adguardhome "$p"; then label='旧版 abp-dns'
    else continue; fi
    log "Stopping orphan $label core before core transition [PID: $p]" \
      "核心切换前清理游离$label [PID: $p]"
    terminate_core_pid "$p" || return 1
  done
  return 0
}

# setuidgid may briefly keep its own cmdline before exec replaces it with the core.
wait_for_adguardhome() {
  local candidate=$1 waited=0 timeout=10
  while [ "$waited" -lt "$timeout" ]; do
    is_our_adguardhome "$candidate" && return 0
    kill -0 "$candidate" 2>/dev/null || return 1
    sleep 1
    waited=$((waited + 1))
  done
  return 1
}

# The loopback app control API stays disabled until a non-empty signer
# allow-list exists. Missing or empty config preserves legacy behavior.
app_control_enabled() {
  [ -s "$AGH_DIR/app-signers.conf" ]
}

# Emit the extra abp-dns arguments for per-app TPROXY, or nothing at all.
# The kernel probe and -tproxy-listen are always produced together: announcing
# the transparent port without a working dport policy rule would route DNS at
# a socket the kernel never delivers to. Excluded UIDs are forwarded so the
# core skips the same apps the mangle chain bypasses.
tproxy_listen_options() {
  local options excluded uids uid uid_high uid_low
  [ "$per_app_dns_mode" = tproxy ] || return 0
  case "$tproxy_port" in ''|*[!0-9]*) tproxy_port=5592 ;; esac
  [ ${#tproxy_port} -le 5 ] || tproxy_port=5592
  "$BIN_DIR/abp-dns" -probe-netlink-rule >/dev/null 2>&1 || return 0
  options="-tproxy-listen 127.0.0.1:$tproxy_port"
  excluded=${per_app_exclude_uids:-}
  if [ -z "$excluded" ] && [ -x "$SCRIPT_DIR/app-filter.sh" ]; then
    excluded=$("$SCRIPT_DIR/app-filter.sh" uids 2>/dev/null) || excluded=
  fi
  uids=
  for uid in $(printf '%s' "$excluded" | "$BB" tr ',' ' '); do
    case "$uid" in ''|*[!0-9]*) continue ;; esac
    [ ${#uid} -le 10 ] || continue
    # Android mksh uses signed 32-bit arithmetic; compare five digits at a
    # time so the intended unsigned UID bound cannot overflow.
    if [ ${#uid} -eq 10 ]; then
      uid_high=${uid%?????}
      uid_low=${uid#?????}
      { [ "$uid_high" -lt 42949 ] || { [ "$uid_high" -eq 42949 ] && [ "$uid_low" -le 67294 ]; }; } || continue
    fi
    uids=${uids:+$uids,}$uid
  done
  [ -z "$uids" ] || options="$options -tproxy-exclude-uids $uids"
  printf '%s\n' "$options"
}

# Detect when abp-dns exited because another daemon (commonly a second
# AdGuardHome module) already owns the listening DNS or control port.
has_external_adguardhome() {
  local proc_file dir p argv0 candidates
  candidates=$("$BB" grep -l -F 'AdGuardHome' /proc/[0-9]*/cmdline 2>/dev/null) || return 1
  for proc_file in $candidates; do
    dir=${proc_file%/*}
    p=${dir##*/}
    [ "$p" = "$$" ] && continue
    argv0=$(core_argv0 "$p" 2>/dev/null) || continue
    case "${argv0##*/}" in
      AdGuardHome)
        [ "$argv0" = "$BIN_DIR/AdGuardHome" ] && continue
        return 0
        ;;
    esac
  done
  return 1
}

report_start_failure() {
  if [ -r "$AGH_DIR/bin.log" ] && "$BB" grep -qi 'address already in use' "$AGH_DIR/bin.log" 2>/dev/null; then
    if has_external_adguardhome; then
      log "abp-dns failed to bind port $redir_port: another AdGuardHome process is running" \
        "abp-dns 启动失败：端口 $redir_port（或控制端口 3000）被其他 AdGuardHome 进程占用，请先停用其他 AdGuardHome 模块并重启手机"
      echo "[!] abp-dns 启动失败：检测到其他 AdGuardHome 进程占用了端口（$redir_port/3000），请先停用冲突模块并重启手机，或修改 settings.conf 中的 redir_port。" >&2
      update_description "🔴 DNS port conflict (other AdGuardHome)" "🔴 DNS 端口冲突（存在其他 AdGuardHome）"
    else
      log "abp-dns failed to bind port $redir_port: address already in use" \
        "abp-dns 启动失败：监听端口 $redir_port（或控制端口 3000）已被其他进程占用"
      echo "[!] abp-dns 启动失败：监听端口（$redir_port/3000）已被其他进程占用，请检查占用端口的模块或修改 settings.conf 中的 redir_port。" >&2
      update_description "🔴 DNS port already in use" "🔴 DNS 监听端口被占用"
    fi
    return 0
  fi
  return 1
}

ensure_service_watchdog() {
  local mod_dir=$MOD_PATH
  [ -d "$mod_dir" ] || mod_dir=/data/adb/modules_update/bindhosts_personal
  [ -r "$mod_dir/service.sh" ] || return 0
  "$BB" grep -Fq -- '--watchdog' "$mod_dir/service.sh" 2>/dev/null || return 0
  # A detached process has none of the parent's locks or request ownership.
  ABP_DNS_TRANSITION_LOCKED=0 ABP_CONFIG_RESTORE_TOKEN= ABP_DNS_START_GATE_TOKEN= \
    ABP_DNS_REQUEST_TOKEN= ABP_DNS_EXPECT_RUNTIME_REQUEST= \
    "$BB" sh "$SCRIPT_DIR/detach.sh" "$BB" "$BB" sh "$mod_dir/service.sh" --watchdog >/dev/null 2>&1 &
}

start_adguardhome() {
  local current_state=1 current_pid=''
  start_requested || return 75
  # After a soft reboot an upgraded install can still have the legacy
  # AdGuardHome daemon alive in agh.pid, holding ports 5591/3000. Stop it and
  # confirm it exited before launching abp-dns, otherwise the new core exits
  # on a bind collision and the start is reported as failed.
  if [ -r "$PID_FILE" ] && is_legacy_adguardhome "$(cat "$PID_FILE")"; then
    legacy_pid=$(cat "$PID_FILE")
    log "Stopping legacy AdGuardHome before start [PID: $legacy_pid]" \
      "启动前停止旧版 AdGuardHome [PID: $legacy_pid]"
    terminate_core_pid "$legacy_pid" || return 1
    rm -f "$PID_FILE"
  fi
  # The PID file can be stale while a core survives as an orphan (legacy
  # AdGuardHome or an older abp-dns from a previous upgrade).
  terminate_orphan_cores || return 1
  # A live PID is not sufficient: it may be an older abp-dns whose binary was
  # replaced by an upgrade, and the firewall may have been removed by the
  # crash watchdog or a previous listener timeout.
  if [ -r "$PID_FILE" ]; then
    is_current_abp_dns "$(cat "$PID_FILE")"
    current_state=$?
  fi
  if [ "$current_state" = 2 ]; then
    current_pid=$(cat "$PID_FILE")
    log "Cannot verify running resolver identity; keeping it alive [PID: $current_pid]" \
      "无法确认 DNS 核心身份，保留可能健康的进程 [PID: $current_pid]"
    return 1
  fi
  if [ "$current_state" = 0 ]; then
    adg_pid=$(cat "$PID_FILE")
    log "abp-dns is already running; checking DNS takeover" "abp-dns 已运行；检查 DNS 接管"
  else
    # agh.pid still points at a superseded core: stop it before launching the
    # new binary, otherwise it keeps holding 5591/3000 across the upgrade.
    if [ -r "$PID_FILE" ] && is_our_adguardhome "$(cat "$PID_FILE")"; then
      superseded_pid=$(cat "$PID_FILE")
      log "Stopping superseded abp-dns before start [PID: $superseded_pid]" \
        "启动前停止旧版 abp-dns [PID: $superseded_pid]"
      terminate_core_pid "$superseded_pid" || return 1
      rm -f "$PID_FILE"
    fi
    export SSL_CERT_DIR="/system/etc/security/cacerts/"
    export TZ="$timezone"
    [ ! -f "$AGH_DIR/bin.log" ] || mv "$AGH_DIR/bin.log" "$AGH_DIR/bin.log.bak"
    # The IPv6 redirect target is [::1]:$redir_port, so the optional IPv6
    # listener is only requested when IPv6 takeover is enabled. A missing IPv6
    # stack only warns inside the core.
    case "$redir_port" in ''|*[!0-9]*) redir_port=5591 ;; esac
    [ ${#redir_port} -le 5 ] || redir_port=5591
    listen6_opt=''
    [ "$enable_ipv6_dns" != true ] || listen6_opt="-listen6 [::1]:$redir_port"
    tproxy_opt=$(tproxy_listen_options)
    if [ -n "$tproxy_opt" ] && { [ "$enable_ipv6_dns" != true ] || [ "$block_ipv6_dns" = true ]; }; then
      tproxy_opt="$tproxy_opt -tproxy-listen6 off"
    fi
    if [ "$per_app_dns_mode" = tproxy ] && [ -z "$tproxy_opt" ]; then
      log "Per-app TPROXY is unavailable; using DNS REDIRECT" \
        "内核不支持分应用 TPROXY，已回退到 DNS REDIRECT"
    fi
    if [ -x "$BIN_DIR/adblock-bootstrap" ] && [ -f "$AGH_DIR/abp-dns.json" ]; then
      "$BIN_DIR/adblock-bootstrap" app-rules-rebind --config "$AGH_DIR/abp-dns.json" >/dev/null 2>&1 || :
    fi
    set -- "$BIN_DIR/abp-dns" -config "$AGH_DIR/abp-dns.json" -auth-file "$AGH_DIR/admin.auth" \
      -control-unix "$AGH_DIR/run/abp-dns.sock"
    if app_control_enabled; then
      set -- "$@" -app-listen 127.0.0.1:0 -app-signers "$AGH_DIR/app-signers.conf"
    fi
    "$BB" sh "$SCRIPT_DIR/detach.sh" "$BB" "$BB" setuidgid "$adg_user:$adg_group" \
      "$@" $listen6_opt $tproxy_opt >"$AGH_DIR/bin.log" 2>&1 &
    adg_pid=$!
    if ! wait_for_adguardhome "$adg_pid"; then
      if ! report_start_failure; then
        log "abp-dns failed to start" "abp-dns 启动失败"
        update_description "🔴 DNS startup failed" "🔴 DNS 启动失败"
      fi
      "$SCRIPT_DIR/iptables.sh" disable >/dev/null 2>&1
      "$SCRIPT_DIR/debug.sh"
      return 1
    fi
    printf '%s\n' "$adg_pid" > "$PID_FILE" || return 1
  fi

  ensure_service_watchdog
  start_requested || return 75
  takeover=$(cat /data/adb/bindhosts_personal/dns-takeover 2>/dev/null)
  if [ "$enable_iptables" != true ] || [ "$takeover" = off ]; then
    # A preference change must also remove leftovers from older boots.
    rm -f /data/adb/bindhosts_personal/sni-observe 2>/dev/null || true
    "$SCRIPT_DIR/iptables.sh" disable || {
      log "Could not remove stale DNS redirection" "无法移除旧 DNS 重定向"
      return 1
    }
    update_description "🟡 DNS running (takeover OFF)" "🟡 DNS 运行中（接管关闭）"
    return 0
  fi

  # Never redirect device DNS before the resolver is listening on both
  # UDP and TCP. If it is still unavailable, fail open instead.
  if ! wait_for_dns_ready; then
    "$SCRIPT_DIR/iptables.sh" disable >/dev/null 2>&1
    if ! kill -0 "$adg_pid" 2>/dev/null; then
      rm -f "$PID_FILE"
      if ! report_start_failure; then
        log "abp-dns exited before DNS listener became ready" "abp-dns 在 DNS 监听就绪前退出"
        update_description "🔴 DNS startup failed" "🔴 DNS 启动失败"
      fi
    else
      log "DNS listener unavailable; takeover skipped" "DNS 监听尚未就绪，已跳过接管"
      update_description "🟡 DNS running (listener not ready)" "🟡 DNS 运行中（监听未就绪）"
    fi
    return 1
  fi
  start_requested || return 75
  if [ "$(cat /data/adb/bindhosts_personal/vpn-compat 2>/dev/null)" = on ]; then
    vpn_guard=$("$BB" sh "$SCRIPT_DIR/vpn-compat.sh" start-guard) || {
      log "Could not check VPN compatibility state" "无法检查 VPN 兼容状态"
      return 1
    }
    case "$vpn_guard" in
      paused-vpn) log "DNS redirection paused while VPN is active" "VPN 运行中，已暂停 DNS 重定向"; update_description "🟡 DNS running (VPN bypass)" "🟡 DNS 运行中（VPN 旁路）"; return 0 ;;
      paused-netproxy) log "DNS redirection paused while NetProxy is active" "NetProxy 运行中，已暂停 DNS 重定向"; update_description "🟡 DNS running (NetProxy bypass)" "🟡 DNS 运行中（NetProxy 旁路）"; return 0 ;;
      paused-wifi) log "DNS redirection paused while trusted Wi-Fi is active" "可信 Wi-Fi 已连接，已暂停 DNS 重定向"; update_description "🟡 DNS running (trusted Wi-Fi)" "🟡 DNS 运行中（可信 Wi-Fi 暂停）"; return 0 ;;
      paused-unknown) log "DNS redirection paused because proxy state is unknown" "代理状态未知，已暂停 DNS 重定向"; update_description "🟡 DNS running (proxy state unknown)" "🟡 DNS 运行中（代理状态未知）"; return 0 ;;
      resume-wait) log "Waiting for proxy state to settle before restoring DNS redirection" "等待代理状态稳定后恢复 DNS 重定向"; update_description "🟡 DNS running (waiting for proxy)" "🟡 DNS 运行中（等待代理停止）"; return 0 ;;
      ready) ;;
      *) log "VPN compatibility guard failed; DNS redirection skipped" "VPN 兼容检查失败，已跳过 DNS 重定向"; return 1 ;;
    esac
  fi
  "$BB" sh "$SCRIPT_DIR/vpn-compat.sh" start-redirect
  redirect_result=$?
  if [ "$redirect_result" = 3 ]; then
    # An independent pause reason (trusted Wi-Fi) appeared before the firewall
    # was touched. Keep the core running without installing redirects.
    "$SCRIPT_DIR/iptables.sh" disable >/dev/null 2>&1
    log "DNS redirection paused while trusted Wi-Fi is active" "可信 Wi-Fi 已连接，已暂停 DNS 重定向"
    update_description "🟡 DNS running (trusted Wi-Fi)" "🟡 DNS 运行中（可信 Wi-Fi 暂停）"
    return 0
  fi
  if [ "$redirect_result" = 0 ]; then
    if ! start_requested; then
      "$SCRIPT_DIR/iptables.sh" disable >/dev/null 2>&1
      return 75
    fi
    log "abp-dns ready [PID: $adg_pid], DNS redirected" "abp-dns 已就绪 [PID: $adg_pid]，DNS 已接管"
    update_description "🟢 DNS filtering [PID: $adg_pid]" "🟢 DNS 防护运行中 [PID: $adg_pid]"
  else
    "$SCRIPT_DIR/iptables.sh" disable >/dev/null 2>&1
    log "Could not activate DNS redirection" "无法启用 DNS 重定向"
    update_description "🔴 DNS redirection error" "🔴 DNS 重定向错误"
    return 1
  fi
}

stop_adguardhome() {
  # Safety first: keep DNS alive if its redirect cannot be removed.
  if ! "$SCRIPT_DIR/iptables.sh" disable; then
    log "Cannot remove DNS redirect; leaving resolver running" "无法移除 DNS 重定向，保留解析服务运行以防断网"
    return 1
  fi
  # Only safe once redirects are gone: an orphan may still be serving DNS.
  terminate_orphan_cores || return 1
  if [ -r "$PID_FILE" ]; then
    pid=$(cat "$PID_FILE")
    if is_core_pid "$pid"; then
      terminate_core_pid "$pid" || return 1
      log "abp-dns stopped [PID: $pid]" "abp-dns 已停止 [PID: $pid]"
    else
      log "Stale PID file; unrelated process untouched" "PID 文件失效，未终止其他进程"
    fi
    rm -f "$PID_FILE"
  fi
  update_description "🔴 Stopped" "🔴 已停止"
}

toggle_adguardhome() {
  if [ -r "$PID_FILE" ] && is_our_adguardhome "$(cat "$PID_FILE")"; then
    printf 'stop\n'
  else
    printf 'start\n'
  fi
}

case "$1" in
toggle)
  exec "$BB" sh "$0" "$(toggle_adguardhome)"
  ;;
start|stop)
  runtime_action=$1
  request_mode=stop
  [ "$runtime_action" != start ] || request_mode=run
  runtime_request=$(record_runtime_request "$request_mode") || exit $?
  if [ "${ABP_DNS_TRANSITION_LOCKED:-0}" != 1 ]; then
    export ABP_DNS_TRANSITION_LOCKED=1
    exec "$BB" flock "$DNS_TRANSITION_LOCK" "$BB" sh "$0" __transition_locked "$runtime_action" "$runtime_request"
  fi
  ;;
__transition_locked)
  runtime_action=$2
  runtime_request=$3
  exec "$BB" flock "$RUNTIME_STATE/runtime.lock" "$BB" sh "$0" __locked "$runtime_action" "$runtime_request"
  ;;
recover)
  runtime_request=$(cat "$RUNTIME_REQUEST" 2>/dev/null)
  case "$runtime_request" in run:*) ;; *) exit 75 ;; esac
  abp_mkdir_p "$RUNTIME_STATE/webui-jobs" || exit 1
  # Busy maintenance is not a failed recovery attempt. Acquired-lock failures
  # return 2 below, distinct from flock's busy exit 1 and stale request 75.
  exec "$BB" flock -n "$RUNTIME_STATE/webui-jobs/worker.lock" "$BB" flock -n "$RUNTIME_STATE/update.lock" \
    "$BB" flock -n "$RUNTIME_STATE/runtime.lock" "$BB" sh "$0" __locked recover "$runtime_request"
  ;;
protect)
  # Cleanup must not race a manual start that just installed its redirects.
  exec "$BB" flock -n "$RUNTIME_STATE/runtime.lock" "$BB" sh "$0" __locked protect
  ;;
__locked)
  runtime_action=$2
  runtime_request=$3
  if [ "$runtime_action" != protect ]; then
    [ -n "$runtime_request" ] && [ "$(cat "$RUNTIME_REQUEST" 2>/dev/null)" = "$runtime_request" ] || exit 75
  fi
  case "$runtime_action" in
    start) start_adguardhome ;;
    stop) stop_adguardhome ;;
    protect)
      mod_dir=$(active_mod_path 2>/dev/null || printf '%s\n' "$MOD_PATH")
      if [ ! -f "$mod_dir/disable" ] && [ ! -f "$mod_dir/remove" ] &&
        [ -r "$PID_FILE" ] && is_our_adguardhome "$(cat "$PID_FILE")"; then exit 75; fi
      "$SCRIPT_DIR/iptables.sh" disable >/dev/null 2>&1
      redirect_state=$("$SCRIPT_DIR/iptables.sh" status 2>/dev/null)
      case "$redirect_state" in present|absent|unknown) ;; *) redirect_state=unknown ;; esac
      printf '%s\n' "$redirect_state"
      ;;
    recover)
      start_requested || exit 75
      recover_state=1
      if [ -r "$PID_FILE" ]; then
        is_current_abp_dns "$(cat "$PID_FILE")"
        recover_state=$?
      fi
      case "$recover_state" in
        0) exit 75 ;;
        2)
          log "Cannot verify running resolver identity; skipping recovery" \
            "无法确认 DNS 核心身份，跳过自动恢复"
          exit 75
          ;;
      esac
      # Unknown is never permission to reattach DNS. Cleanup is the watchdog's
      # first job; recovery only starts after positively verified absence.
      [ "$("$SCRIPT_DIR/iptables.sh" status 2>/dev/null)" = absent ] || exit 75
      log "Attempting automatic DNS core recovery" "[恢复] 尝试自动恢复 DNS 核心"
      start_adguardhome && exit 0
      exit 2
      ;;
    *) exit 1 ;;
  esac
  ;;
*)
  echo "Usage: $0 {start|stop|toggle|recover}"
  exit 1
  ;;
esac
