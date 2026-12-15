#!/system/bin/sh
MODDIR=${0%/*}
. "$MODDIR/scripts/compat.sh" || exit 1

watchdog_only=0
[ "${1:-}" != --watchdog ] || watchdog_only=1

# Keep the old helper through staging so the previous WebUI still works.
if [ "$watchdog_only" = 0 ] && [ "$MODDIR" -ef /data/adb/modules/bindhosts_personal ]; then
  rm -f /data/adb/adblockpro/bin/adblock-ai
fi

history_log() {
  abp_append_history /data/adb/adblockpro/history.log line "$1" >/dev/null 2>&1 || true
}

STATE_DIR=/data/adb/bindhosts_personal
AUTOSTART=$STATE_DIR/autostart
# Keep debug lifecycle evidence bounded and free of configuration or domains.
lifecycle_debug() {
  [ -f "$MODDIR/debug-build" ] || return 0
  [ "$watchdog_only" = 0 ] || return 0
  mkdir -p "$STATE_DIR/debug" 2>/dev/null || return 0
  boot_id=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)
  case "$boot_id" in ''|*[!a-fA-F0-9-]*) boot_id=unknown ;; esac
  debug_version=$(sed -n 's/^version=//p' "$MODDIR/module.prop" 2>/dev/null)
  case "$debug_version" in ''|*[!A-Za-z0-9._+-]*) debug_version=unknown ;; esac
  printf 'boot_id=%s\nversion=%s\nmigration=%s\n' "$boot_id" "$debug_version" "$1" > "$STATE_DIR/debug/lifecycle-service.tmp" &&
    chmod 600 "$STATE_DIR/debug/lifecycle-service.tmp" &&
    mv -f "$STATE_DIR/debug/lifecycle-service.tmp" "$STATE_DIR/debug/lifecycle-service"
}
# Temporary root may skip post-fs-data.sh; run idempotent state migration here.
if [ "$watchdog_only" = 0 ]; then
  lifecycle_debug started
  migration_result=missing
  if [ -x /data/adb/adblockpro/bin/adblock-bootstrap ]; then
    if /data/adb/adblockpro/bin/adblock-bootstrap migrate-state >/dev/null 2>&1; then
      migration_result=ok
    else
      migration_result=failed
      history_log "$(date '+%Y-%m-%d %H:%M:%S') [警告] 状态迁移失败，请查看环境诊断。"
    fi
  fi
  lifecycle_debug "$migration_result"
fi
# If a reboot interrupted a temporary query-log observation, restore its
# original setting before honoring the autostart preference.
"$BB" sh "$MODDIR/bindhosts.sh" --recover-observation >/dev/null 2>&1 || true
[ -f "$AUTOSTART" ] || printf 'on\n' > "$AUTOSTART"
# The module's DNS listener should start after Android has finished booting.
# Network readiness is only a bounded hint: no DNS or internet requests here.
# Existing installations keep their old settings.conf, so defaults live here.
BOOT_SETTINGS=/data/adb/adblockpro/settings.conf
boot_start_delay=8
boot_network_wait=20
[ ! -r "$BOOT_SETTINGS" ] || . "$BOOT_SETTINGS"

# Clamp untrusted/malformed settings to prevent accidental endless boot waits.
case "$boot_start_delay" in ''|*[!0-9]*) boot_start_delay=8 ;; esac
case "$boot_network_wait" in ''|*[!0-9]*) boot_network_wait=20 ;; esac
# Keep numeric test operands within Android mksh's signed 32-bit range.
[ ${#boot_start_delay} -le 2 ] || boot_start_delay=60
[ ${#boot_network_wait} -le 2 ] || boot_network_wait=90
[ "$boot_start_delay" -le 60 ] || boot_start_delay=60
[ "$boot_network_wait" -le 90 ] || boot_network_wait=90

# Android often stores per-network routes in non-main routing tables. Check
# all tables without resolving hostnames or requiring external internet access.
boot_route_ready() {
  ip_cmd=$(command -v ip 2>/dev/null)
  [ -n "$ip_cmd" ] || return 2
  routes=$("$ip_cmd" -4 route show table all 2>/dev/null)
  printf '%s\n' "$routes" | grep -Eq '^[[:space:]]*default[[:space:]]' && return 0
  routes=$("$ip_cmd" -6 route show table all 2>/dev/null)
  printf '%s\n' "$routes" | grep -Eq '^[[:space:]]*default[[:space:]]'
}

wait_for_boot_network() {
  local waited=0
  [ "$boot_network_wait" -gt 0 ] || return 0
  command -v ip >/dev/null 2>&1 || return 0
  while [ "$waited" -lt "$boot_network_wait" ]; do
    boot_route_ready && return 0
    sleep 2
    waited=$((waited + 2))
  done
  history_log "$(printf '%s [提示] 等待网络路由 %s 秒后仍未就绪，将离线启动 DNS 核心。' \
    "$(date '+%Y-%m-%d %H:%M:%S')" "$boot_network_wait")"
  return 0
}

# Start the module enable/disable watcher even when boot autostart is off.
# A manually resumed DNS service still needs lifecycle hooks and crash safety.
# Last boot's runtime request must not override autostart=off.
if [ "$watchdog_only" = 0 ]; then
  rm -f "$STATE_DIR/runtime-request"
fi

abp_mkdir_p "$STATE_DIR" >/dev/null 2>&1 || true
watchdog_acquired=0
exec 9>"$STATE_DIR/watchdog.lock" 2>/dev/null || true
if "$BB" flock -n 9 2>/dev/null; then
  watchdog_acquired=1
  # Identity marker for the abp-dns watchdog: read-only status checks compare
  # it with the current boot_id so a stale legacy AdGuardHome lock is detected.
  watchdog_boot_id=$(cat "${ABP_BOOT_ID_FILE:-/proc/sys/kernel/random/boot_id}" 2>/dev/null | "$BB" tr -d '[:space:]')
  if [ -n "$watchdog_boot_id" ] &&
     abp_mkdir_p /data/adb/adblockpro/run >/dev/null 2>&1 &&
     printf 'engine=abp-dns\nboot_id=%s\n' "$watchdog_boot_id" > /data/adb/adblockpro/run/watchdog.meta.tmp.$$ 2>/dev/null &&
     chmod 600 /data/adb/adblockpro/run/watchdog.meta.tmp.$$ 2>/dev/null &&
     mv -f /data/adb/adblockpro/run/watchdog.meta.tmp.$$ /data/adb/adblockpro/run/watchdog.meta 2>/dev/null; then
    :
  else
    rm -f /data/adb/adblockpro/run/watchdog.meta.tmp.$$ 2>/dev/null || true
  fi
  "$BB" inotifyd /data/adb/adblockpro/scripts/inotify.sh "$MODDIR:d,n" 9>&- &
elif [ "$watchdog_only" = 1 ]; then
  exit 0
fi

if [ "$watchdog_only" = 0 ] && [ "$(cat "$AUTOSTART" 2>/dev/null)" = on ]; then
  # Some ROMs do not expose init.svc.bootanim, so never wait forever.
  # Prefer Android's boot-completed flag, with a bounded fallback.
  boot_waited=0
  while [ "$(getprop sys.boot_completed)" != 1 ] &&
        [ "$(getprop init.svc.bootanim)" != stopped ]; do
    [ "$boot_waited" -lt 180 ] || {
      history_log "$(printf '%s [警告] 开机完成信号未返回，继续尝试启动 DNS 服务。' "$(date '+%Y-%m-%d %H:%M:%S')")"
      break
    }
    sleep 5
    boot_waited=$((boot_waited + 5))
  done
  # A short post-boot grace period helps Android bring networking up.
  [ "$boot_start_delay" -eq 0 ] || sleep "$boot_start_delay"
  # No indefinite wait: offline boots must still have a working DNS service.
  wait_for_boot_network
  # The preference or module enabled state may have changed while waiting.
  if [ "$(cat "$AUTOSTART" 2>/dev/null)" = on ] &&
     [ ! -f "$MODDIR/disable" ]; then
    /data/adb/adblockpro/scripts/tool.sh start
  fi
fi

if [ "$watchdog_acquired" != 1 ]; then
  if [ "$watchdog_only" = 0 ] && [ -r /data/adb/adblockpro/bin/agh.pid ]; then
    "$BB" sh "$MODDIR/bindhosts.sh" --ensure-shared >/dev/null 2>&1 ||
      history_log "$(printf '%s [提醒] 共享抓包规则待应用；现有 DNS 核心继续运行。' "$(date '+%Y-%m-%d %H:%M:%S')")"
  fi
  exit 0
fi

# Fail open if the resolver crashes after DNS redirection was installed.
# Remove only our redirects first, then make bounded attempts to recover an
# explicitly requested core. Never change autostart or takeover preferences.
(
  AGH=/data/adb/adblockpro
  cleanup_warning=0
  auto_update_ticks=0
  recovery_request=''
  recovery_attempts=0
  recovery_ticks=0
  recovery_stable=0
  recovery_warning=0
  while [ -d "$MODDIR" ]; do
    sleep 5
    [ -d "$MODDIR" ] || break
    request=$(cat /data/adb/bindhosts_personal/runtime-request 2>/dev/null)
    if [ "$request" != "$recovery_request" ]; then
      recovery_request=$request
      recovery_attempts=0
      recovery_ticks=0
      recovery_stable=0
      recovery_warning=0
    fi
    pid=$(cat "$AGH/bin/agh.pid" 2>/dev/null)
    alive=0
    case "$pid" in ''|*[!0-9]*) ;; *)
      if [ -r "/proc/$pid/cmdline" ] && "$BB" tr '\000' ' ' < "/proc/$pid/cmdline" | "$BB" grep -Fq "$AGH/bin/abp-dns"; then alive=1; fi
      ;;
    esac
    # Leave a healthy enabled core alone, without polling firewall snapshots.
    if [ "$alive" = 1 ] && [ ! -f "$MODDIR/disable" ] && [ ! -f "$MODDIR/remove" ]; then
      cleanup_warning=0
      if [ "$(cat /data/adb/bindhosts_personal/vpn-compat-state 2>/dev/null)" = error ] ||
         [ "$(cat /data/adb/bindhosts_personal/vpn-compat 2>/dev/null)" = on ] ||
         [ "$(cat /data/adb/bindhosts_personal/dns-takeover 2>/dev/null)" = off ] ||
         [ -f "$AGH/run/wifi-pause" ] ||
         { [ -r "$AGH/settings.conf" ] && "$BB" grep -Eq '^trusted_wifi_ssids="?[^"[:space:]]' "$AGH/settings.conf"; }; then
        "$BB" sh "$AGH/scripts/vpn-compat.sh" watch >/dev/null 2>&1 || true
      fi
      # A short-lived successful launch must not reset a crash-loop budget.
      recovery_stable=$((recovery_stable + 1))
      if [ "$recovery_stable" -eq 60 ]; then
        recovery_attempts=0
        recovery_ticks=0
        recovery_warning=0
      fi
      auto_update_ticks=$((auto_update_ticks + 1))
      if [ "$auto_update_ticks" -ge 12 ]; then
        auto_update_ticks=0
        # Downloads must not block crash cleanup on a slow network.
        "$BB" sh "$MODDIR/bindhosts.sh" --auto-update >/dev/null 2>&1 &
      fi
      continue
    fi
    recovery_stable=0
    auto_update_ticks=0
    # Saved takeover=off cannot prove that a previous redirect was removed.
    # Require the explicit snapshot result: a failed helper can also exit 1.
    redirect_state=$("$AGH/scripts/iptables.sh" status 2>/dev/null)
    if [ "$redirect_state" != absent ]; then
      # The core may have restarted since the snapshot. Recheck under the
      # same lock as start/stop before touching a healthy core's firewall.
      redirect_state=$("$BB" sh "$AGH/scripts/tool.sh" protect 2>/dev/null)
      case "$?" in 75) continue ;; 0) ;; *) redirect_state=unknown ;; esac
      cleanup_reason='abp-dns 进程异常退出'
      [ ! -f "$MODDIR/disable" ] || cleanup_reason='模块已禁用'
      [ ! -f "$MODDIR/remove" ] || cleanup_reason='模块待卸载'
      if [ "$redirect_state" = absent ]; then
        history_log "$(printf '%s [恢复] %s，已解除本模块 DNS 重定向。' "$(date '+%Y-%m-%d %H:%M:%S')" "$cleanup_reason")"
        cleanup_warning=0
      elif [ "$cleanup_warning" = 0 ]; then
        history_log "$(printf '%s [警告] %s，DNS 重定向仍有残留或状态未知，将继续重试。' "$(date '+%Y-%m-%d %H:%M:%S')" "$cleanup_reason")"
        cleanup_warning=1
      fi
    fi
    [ "$redirect_state" != absent ] || cleanup_warning=0
    if [ "$redirect_state" != absent ] || [ "$alive" = 1 ] ||
      [ -f "$MODDIR/disable" ] || [ -f "$MODDIR/remove" ]; then
      recovery_ticks=0
      continue
    fi
    case "$request" in run:*) ;; *) recovery_ticks=0; continue ;; esac
    if [ "$recovery_attempts" -ge 3 ]; then
      if [ "$recovery_warning" = 0 ]; then
        history_log "$(printf '%s [警告] DNS 核心连续异常，已停止自动恢复；请检查运行日志后手动恢复。' \
          "$(date '+%Y-%m-%d %H:%M:%S')")"
        recovery_warning=1
      fi
      continue
    fi
    # Three delays: at least 30, 60, 120 seconds. Busy maintenance does not
    # consume an attempt; tool.sh rechecks intent inside all three locks.
    recovery_ticks=$((recovery_ticks + 1))
    recovery_delay=$((6 << recovery_attempts))
    [ "$recovery_ticks" -ge "$recovery_delay" ] || continue
    "$BB" sh "$AGH/scripts/tool.sh" recover >/dev/null 2>&1
    recovery_result=$?
    case "$recovery_result" in
      0|2)
        recovery_ticks=0
        recovery_attempts=$((recovery_attempts + 1))
        recovery_message='DNS 核心已完成自动恢复'
        [ "$recovery_result" = 0 ] || recovery_message='DNS 核心自动恢复未完成'
        history_log "$(printf '%s [恢复] %s（本轮 %s/3）。' "$(date '+%Y-%m-%d %H:%M:%S')" \
          "$recovery_message" "$recovery_attempts")"
        ;;
    esac
  done
) >/dev/null 2>&1 &

# Register the bundled shared filter on upgrades too, after crash protection
# is running. No GitHub request or private-list migration occurs at boot.
if [ "$watchdog_only" = 0 ] && [ -r /data/adb/adblockpro/bin/agh.pid ]; then
  "$BB" sh "$MODDIR/bindhosts.sh" --ensure-shared >/dev/null 2>&1 ||
    history_log "$(printf '%s [提醒] 共享抓包规则待应用；现有 DNS 核心继续运行。' "$(date '+%Y-%m-%d %H:%M:%S')")"
fi
exec 9>&- 2>/dev/null || true
