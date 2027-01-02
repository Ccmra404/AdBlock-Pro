#!/system/bin/sh

# Keep rc.3's conservative shutdown: failure must leave the resolver available.
AGH_DIR=/data/adb/adblockpro
LEGACY_STATE=/data/adb/bindhosts_personal
NEW_STATE=$AGH_DIR/state
if [ -d "$LEGACY_STATE" ]; then
  LAYOUT_LOCK=$LEGACY_STATE/.state-layout.lock
  FALLBACK_LOCK=0
elif [ -d "$NEW_STATE" ] && [ ! -L "$NEW_STATE" ]; then
  LAYOUT_LOCK=$NEW_STATE/.state-layout.lock
  FALLBACK_LOCK=0
else
  LAYOUT_LOCK=$AGH_DIR/.state-layout.lock
  FALLBACK_LOCK=1
fi
# Take the same exclusive lock as state-layout migration and keep it through cleanup.
. "$AGH_DIR/scripts/compat.sh" || exit 1
if [ "$1" != __layout_locked ]; then
  exec "$BB" flock "$LAYOUT_LOCK" "$BB" sh "$0" __layout_locked
fi
if ! "$AGH_DIR/scripts/tool.sh" stop; then
  echo '[AdBlock Pro] DNS shutdown failed; runtime files retained for recovery.' >&2
  exit 1
fi
# A successful helper exit is not enough if an owned jump survived cleanup.
# Only a successfully read OUTPUT snapshot can prove that no owned jump remains.
verify_no_jump() {
  local command=$1 table=$2 chain=$3 builtin=${4:-OUTPUT} snapshot rule policy=0 present=0
  if ! snapshot=$("$command" -w 5 -t "$table" -S "$builtin" 2>&1); then
    # Optional IPv6 or mangle tables can be genuinely unsupported; generic
    # errors (even exit 1) and missing binaries do not prove absence.
    if [ "$command" = ip6tables ] || [ "$table" = mangle ]; then
      case "$snapshot" in
        *"-A $builtin "*) ;;
        *"can't initialize "*" table "*": Table does not exist"* | \
        *"can't initialize "*" table "*": Address family not supported by protocol"* | \
        *"can't initialize "*" table "*": Protocol not supported"*) return 0 ;;
      esac
    fi
    echo "[AdBlock Pro] Cannot verify DNS firewall state: $chain; keeping runtime." >&2
    return 1
  fi
  while IFS= read -r rule; do
    case "$rule" in
      "-P $builtin ACCEPT"|"-P $builtin DROP") [ "$policy" = 0 ] || return 1; policy=1 ;;
      "-A $builtin "*)
        case "$rule" in
          *" -j $chain"|*" --jump $chain"|*" -g $chain"|*" --goto $chain") present=1 ;;
        esac ;;
      '') ;;
      *) echo "[AdBlock Pro] Invalid firewall snapshot; keeping runtime." >&2; return 1 ;;
    esac
  done <<EOF
$snapshot
EOF
  if [ "$policy" != 1 ]; then
    echo '[AdBlock Pro] Incomplete firewall snapshot; keeping runtime.' >&2
    return 1
  fi
  [ "$present" = 0 ] && return 0
  echo "[AdBlock Pro] DNS redirect still active: $chain; keeping runtime." >&2
  return 1
}
command -v iptables >/dev/null 2>&1 || {
  echo '[AdBlock Pro] Cannot verify IPv4 firewall state; keeping runtime.' >&2
  exit 1
}
verify_no_jump iptables nat ADGUARD_REDIRECT_DNS || exit 1
verify_no_jump iptables mangle ADGUARD_TPROXY_DNS PREROUTING || exit 1
verify_no_jump iptables mangle ADGUARD_SNI_BLK || exit 1
verify_no_jump iptables filter ADGUARD_SNI_REJ || exit 1
verify_no_jump iptables mangle ADGUARD_SNI_OBS || exit 1
# Explicitly unsupported IPv6 tables do not prevent safe IPv4-only uninstall.
verify_no_jump ip6tables nat ADGUARD_REDIRECT_DNS6 || exit 1
verify_no_jump ip6tables mangle ADGUARD_TPROXY_DNS6 PREROUTING || exit 1
verify_no_jump ip6tables filter ADGUARD_BLOCK_DNS || exit 1
verify_no_jump ip6tables mangle ADGUARD_SNI_BLK || exit 1
verify_no_jump ip6tables filter ADGUARD_SNI_REJ || exit 1
verify_no_jump ip6tables mangle ADGUARD_SNI_OBS || exit 1
if [ -L "$AGH_DIR" ]; then
  echo '[AdBlock Pro] Runtime directory is a symlink; keeping files.' >&2
  exit 1
fi
if [ -L "$LEGACY_STATE" ]; then
  resolved=$(readlink -f "$LEGACY_STATE" 2>/dev/null)
  if [ "$resolved" != "$NEW_STATE" ] && [ "$(readlink "$LEGACY_STATE" 2>/dev/null)" != "$NEW_STATE" ]; then
    echo '[AdBlock Pro] Unexpected state link; keeping files.' >&2
    exit 1
  fi
  rm -f "$LEGACY_STATE" || exit 1
elif [ -e "$LEGACY_STATE" ]; then
  [ -d "$LEGACY_STATE" ] || exit 1
  rm -rf "$LEGACY_STATE" || exit 1
fi
for entry in "$AGH_DIR"/* "$AGH_DIR"/.[!.]* "$AGH_DIR"/..?*; do
  [ -e "$entry" ] || [ -L "$entry" ] || continue
  case "${entry##*/}" in .state-layout.lock) continue ;; esac
  rm -rf "$entry" || {
    echo '[AdBlock Pro] Runtime cleanup failed; preserving remaining files.' >&2
    exit 1
  }
done
if [ -e "$AGH_DIR/.state-layout.lock" ]; then
  rm -f "$LAYOUT_LOCK" || {
    echo '[AdBlock Pro] Cannot remove temporary state-layout lock; preserving runtime directory.' >&2
    exit 1
  }
fi
rmdir "$AGH_DIR" 2>/dev/null || :
