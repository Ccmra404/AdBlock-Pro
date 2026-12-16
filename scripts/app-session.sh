#!/system/bin/sh
# One-shot Root handshake for the companion app's loopback control API.
# Validates the caller's Android application UID, asks abp-dns over its Unix
# control socket to issue a memory-only Bearer session, and prints the JSON
# response directly to stdout without writing the token to disk or logs.

AGH_DIR=${AGH_DIR:-/data/adb/adblockpro}
ABP_CONTROL_SOCK=${ABP_CONTROL_SOCK:-$AGH_DIR/run/abp-dns.sock}
ABP_CURL=${ABP_CURL:-$AGH_DIR/bin/curl}

if [ $# -ne 1 ]; then
  echo '[!] Usage: app-session.sh <android-app-uid>' >&2
  exit 1
fi

uid=$1
case "$uid" in
  ''|*[!0-9]*)
    echo '[!] Invalid app UID.' >&2
    exit 1
    ;;
esac

# Reject excessively long numbers before shell arithmetic (32-bit safe).
if [ ${#uid} -gt 9 ]; then
  echo '[!] App UID out of range.' >&2
  exit 1
fi

# Strip leading zeros safely before decimal arithmetic.
uid_num=$(printf '%s' "$uid" | sed 's/^0*//')
[ -n "$uid_num" ] || uid_num=0
app_id=$((uid_num % 100000))
if [ "$app_id" -lt 10000 ] || [ "$app_id" -gt 19999 ]; then
  echo '[!] UID is outside the Android application UID range.' >&2
  exit 1
fi

if [ ! -x "$ABP_CURL" ]; then
  echo '[!] Bundled curl binary is unavailable.' >&2
  exit 1
fi

if [ ! -S "$ABP_CONTROL_SOCK" ]; then
  echo '[!] abp-dns control socket is unavailable.' >&2
  exit 1
fi

exec "$ABP_CURL" \
  --unix-socket "$ABP_CONTROL_SOCK" \
  --noproxy '*' \
  --connect-timeout 2 \
  --max-time 3 \
  -fsS \
  -X POST \
  -H 'Content-Type: application/json' \
  -d "{\"uid\":$uid_num}" \
  http://localhost/api/v1/app/session
