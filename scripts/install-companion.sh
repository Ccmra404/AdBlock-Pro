#!/system/bin/sh
# Install the bundled companion APK from the module root without -g.
umask 022
trap '' HUP PIPE

TMP_APK=''
trap 'rm -f "${TMP_APK:-}"' EXIT

move_to_system_cgroup() {
  echo $$ > /sys/fs/cgroup/cgroup.procs 2>/dev/null || true
  [ -f /dev/memcg/system/cgroup.procs ] && echo $$ > /dev/memcg/system/cgroup.procs 2>/dev/null || true
  [ -f /dev/cpuctl/system/cgroup.procs ] && echo $$ > /dev/cpuctl/system/cgroup.procs 2>/dev/null || true
  [ -f /dev/cpuset/system-background/cgroup.procs ] && echo $$ > /dev/cpuset/system-background/cgroup.procs 2>/dev/null || true
  [ -f /dev/blkio/cgroup.procs ] && echo $$ > /dev/blkio/cgroup.procs 2>/dev/null || true
}

MOD_DIR=${0%/*}/..
APK=''
for cand in "$MOD_DIR/AdBlock-Pro.apk" "$MOD_DIR/bin/companion.apk"; do
  if [ -s "$cand" ]; then
    APK=$cand
    break
  fi
done

if [ -z "$APK" ]; then
  printf '{"ok":false,"error":"missing","message":"模块内未包含伴侣 App 安装包"}\n'
  exit 0
fi

# When invoked from inside the running companion App itself, pm install -r kills
# the caller mid-replace; detach into the system cgroup so install & cleanup finish.
if [ "${1:-}" = "--detach" ]; then
  if command -v nohup >/dev/null 2>&1; then
    nohup /system/bin/sh "$0" --worker </dev/null >/dev/null 2>&1 &
  else
    /system/bin/sh "$0" --worker </dev/null >/dev/null 2>&1 &
  fi
  printf '{"ok":true,"detached":true,"message":"正在后台更新伴侣 App，更新期间应用会自动关闭，几秒后重新打开即可"}\n'
  exit 0
fi

move_to_system_cgroup

OUT=''
RC=1
SIZE=$(wc -c < "$APK" 2>/dev/null | tr -d ' \r\n')
case "$SIZE" in
  ''|*[!0-9]*) SIZE='' ;;
esac

# 1. Prefer streaming install to bypass SELinux restrictions on /data/adb.
if [ -n "$SIZE" ] && [ "$SIZE" -gt 0 ] 2>/dev/null; then
  OUT=$(pm install -r -S "$SIZE" < "$APK" 2>&1)
  RC=$?
fi

# 2. Fallback to /data/local/tmp copy if streaming install failed.
if [ "$RC" -ne 0 ] || ! printf '%s' "$OUT" | grep -qi 'Success'; then
  case "$OUT" in
    *INSTALL_FAILED_UPDATE_INCOMPATIBLE*|*INSTALL_FAILED_USER_RESTRICTED*|*SecurityException*)
      ;;
    *)
      TMP_APK=/data/local/tmp/abp_companion_$$.apk
      if cp "$APK" "$TMP_APK" 2>/dev/null && chmod 644 "$TMP_APK" 2>/dev/null; then
        OUT=$(pm install -r "$TMP_APK" 2>&1)
        RC=$?
      fi
      rm -f "$TMP_APK"
      TMP_APK=''
      ;;
  esac
fi

if [ "$RC" -eq 0 ] && printf '%s' "$OUT" | grep -qi 'Success'; then
  printf '{"ok":true,"message":"伴侣 App 安装成功"}\n'
  exit 0
fi

case "$OUT" in
  *INSTALL_FAILED_UPDATE_INCOMPATIBLE*)
    printf '{"ok":false,"error":"signature_mismatch","message":"检测到签名不一致的旧版 App，请先卸载后再点一键安装"}\n'
    ;;
  *INSTALL_FAILED_USER_RESTRICTED*|*SecurityException*)
    DL_APK=/sdcard/Download/AdBlock-Pro-Companion.apk
    if cp "$APK" "$DL_APK" 2>/dev/null; then
      printf '{"ok":false,"error":"restricted","path":"%s","message":"系统拦截了静默安装，已导出安装包到下载目录，点击即可手动安装"}\n' "$DL_APK"
    else
      printf '{"ok":false,"error":"restricted","message":"系统拦截了静默安装，且无法写入下载目录"}\n'
    fi
    ;;
  *)
    printf '{"ok":false,"error":"install_failed","message":"安装失败，请尝试手动安装或导出安装包"}\n'
    ;;
esac
