SKIPUNZIP=1
SKIPMOUNT=true
umask 022

DATA_DIR=/data/adb/adblockpro
STATE_DIR=/data/adb/bindhosts_personal
MODULE_ID=bindhosts_personal

fail() {
  ui_print "[AdBlock Pro] $1"
  abort "Installation stopped."
}

compat_file="$TMPDIR/adblock-pro-compat.sh"
unzip -p "$ZIPFILE" scripts/compat.sh > "$compat_file" || fail "Missing root compatibility helper."
curl_file="$TMPDIR/adblock-pro-curl"
unzip -p "$ZIPFILE" bin/curl > "$curl_file" || fail "Module package is missing its ARM64 curl binary."
chmod 755 "$curl_file" || fail "Cannot prepare the bundled curl binary."
CURL=$curl_file
export CURL
. "$compat_file" || fail "A complete BusyBox from KernelSU, Magisk or APatch is required."
"$CURL" --version >/dev/null 2>&1 || fail "The bundled ARM64 curl binary cannot run on this device."
abp_find_curl >/dev/null || fail "The bundled curl binary is unavailable."
command -v iptables >/dev/null 2>&1 || fail "IPv4 iptables is required for DNS redirection."
ca_file="$TMPDIR/adblock-pro-cacert.pem"
unzip -p "$ZIPFILE" certs/cacert.pem > "$ca_file" || fail "Module package is missing its CA certificate bundle."
[ -s "$ca_file" ] || fail "Module CA certificate bundle is empty."
ui_print "[AdBlock Pro] Root family: $(abp_root_family); BusyBox: $BB"
ROOT_FAMILY=$(abp_root_family)

ui_print "[AdBlock Pro] Preparing the abp-dns DNS engine..."

abi=$(getprop ro.product.cpu.abi)
case "$abi" in
  arm64-v8a|arm64) ;;
  *) fail "This build is for ARM64; device ABI is $abi." ;;
esac

if [ -d /data/adb/modules/AdGuardHome ] && [ ! -f /data/adb/modules/AdGuardHome/disable ]; then
  fail "Another AdGuardHome module is enabled. Disable it before switching engines."
fi

installed_core="$DATA_DIR/bin/abp-dns"

# Validate an existing abp-dns configuration against the incoming core on a
# private copy before changing any runtime data.
if [ -e "$DATA_DIR/abp-dns.json" ]; then
  [ ! -L "$DATA_DIR" ] || fail "Runtime directory is a link; existing files were preserved."
  [ -n "$TMPDIR" ] && [ -d "$TMPDIR" ] || fail "Temporary directory is unavailable; existing files were preserved."
  preflight_dir="$TMPDIR/adblock-pro-core-check.$$"
  "$BB" mkdir "$preflight_dir" && chmod 700 "$preflight_dir" || fail "Cannot prepare a private DNS configuration check."
  if ! unzip -p "$ZIPFILE" bin/abp-dns > "$preflight_dir/abp-dns" ||
     ! chmod 700 "$preflight_dir/abp-dns" ||
     ! unzip -p "$ZIPFILE" scripts/preflight-dns-config.sh > "$preflight_dir/preflight.sh"; then
    rm -rf "$preflight_dir"
    fail "Cannot prepare the incoming DNS core; existing files were preserved."
  fi
  if ! "$BB" sh "$preflight_dir/preflight.sh" "$preflight_dir/abp-dns" \
    "$DATA_DIR/abp-dns.json" "$preflight_dir"; then
    rm -rf "$preflight_dir"
    fail "DNS configuration check failed; existing files were preserved."
  fi
  rm -rf "$preflight_dir"
fi

# Restore the compatibility entry before creating defaults. Never choose
# between two real state directories or replace an unexpected link.
abp_current_state="$DATA_DIR/state"
if [ -d "$abp_current_state" ] && [ ! -L "$abp_current_state" ]; then
  if [ ! -e "$STATE_DIR" ] && [ ! -L "$STATE_DIR" ]; then
    ln -s "$abp_current_state" "$STATE_DIR" || {
      [ -L "$STATE_DIR" ] && [ "$(readlink "$STATE_DIR" 2>/dev/null)" = "$abp_current_state" ] ||
        fail "Cannot restore the existing state directory link."
    }
  elif [ ! -L "$STATE_DIR" ] || [ "$(readlink "$STATE_DIR" 2>/dev/null)" != "$abp_current_state" ]; then
    fail "Conflicting state directories; both were preserved."
  fi
elif [ -e "$abp_current_state" ] || [ -L "$abp_current_state" ]; then
  if [ ! -L "$abp_current_state" ] || [ "$(readlink "$abp_current_state" 2>/dev/null)" != "$abp_current_state" ] ||
     [ ! -d "$STATE_DIR" ] || [ -L "$STATE_DIR" ]; then
    fail "Unexpected state directory layout; existing data was preserved."
  fi
elif [ -L "$STATE_DIR" ]; then
  if [ "$(readlink "$STATE_DIR" 2>/dev/null)" = "$abp_current_state" ] &&
     [ ! -L "$DATA_DIR" ] && { [ ! -e "$DATA_DIR" ] || [ -d "$DATA_DIR" ]; }; then
    abp_mkdir_p "$abp_current_state" || fail "Cannot restore the state directory; existing data was preserved."
  else
    fail "Existing state directory link is unavailable; existing data was preserved."
  fi
fi

abp_mkdir_error="$TMPDIR/adblock-pro-mkdir-error.$$"
abp_mkdir_failed=0
for abp_dir in "$MODPATH" "$DATA_DIR" "$STATE_DIR"; do
  if ! abp_mkdir_p "$abp_dir" 2>"$abp_mkdir_error"; then
    abp_mkdir_failed=1
    ui_print "[AdBlock Pro] Cannot create directory: $abp_dir"
    while IFS= read -r abp_line || [ -n "$abp_line" ]; do
      ui_print "[AdBlock Pro] mkdir: $abp_line"
    done < "$abp_mkdir_error"
  fi
done
rm -f "$abp_mkdir_error"
[ "$abp_mkdir_failed" -eq 0 ] || fail "Cannot create module data directories."
# OpenSSL cannot use Android's old-hash CA directory as its native trust store.
abp_mkdir_p "$DATA_DIR/certs" || fail "Cannot prepare the CA certificate directory."
cp "$ca_file" "$DATA_DIR/certs/cacert.pem.tmp.$$" || fail "Cannot stage the CA certificate bundle."
chmod 644 "$DATA_DIR/certs/cacert.pem.tmp.$$" || { rm -f "$DATA_DIR/certs/cacert.pem.tmp.$$"; fail "Cannot read the installed CA certificate bundle."; }
mv -f "$DATA_DIR/certs/cacert.pem.tmp.$$" "$DATA_DIR/certs/cacert.pem" || { rm -f "$DATA_DIR/certs/cacert.pem.tmp.$$"; fail "Cannot install the CA certificate bundle."; }

# Keep the current package defaults separately from persistent user settings so
# the WebUI can safely restore a fresh-install state after an overlay upgrade.
defaults_tmp="$DATA_DIR/.defaults.new.$$"
abp_mkdir_p "$defaults_tmp" || fail "Cannot prepare factory-reset defaults."
unzip -oq "$ZIPFILE" "settings.conf" "config-blacklist.txt" "config-whitelist.txt" \
  "bin/data/filters/10007.txt" "bin/data/filters/1791638912.txt" -d "$defaults_tmp" || {
    rm -rf "$defaults_tmp"
    fail "Cannot extract factory-reset defaults."
  }
for file in settings.conf config-blacklist.txt config-whitelist.txt bin/data/filters/10007.txt bin/data/filters/1791638912.txt; do
  [ -s "$defaults_tmp/$file" ] || { rm -rf "$defaults_tmp"; fail "Factory-reset default is missing: $file."; }
done
abp_mkdir_p "$DATA_DIR/defaults/filters" || { rm -rf "$defaults_tmp"; fail "Cannot install factory-reset defaults."; }
mv -f "$defaults_tmp/settings.conf" "$DATA_DIR/defaults/settings.conf" &&
  mv -f "$defaults_tmp/config-blacklist.txt" "$DATA_DIR/defaults/config-blacklist.txt" &&
  mv -f "$defaults_tmp/config-whitelist.txt" "$DATA_DIR/defaults/config-whitelist.txt" &&
  mv -f "$defaults_tmp/bin/data/filters/10007.txt" "$DATA_DIR/defaults/filters/10007.txt" &&
  mv -f "$defaults_tmp/bin/data/filters/1791638912.txt" "$DATA_DIR/defaults/filters/1791638912.txt" || {
    rm -rf "$defaults_tmp"
    fail "Cannot save factory-reset defaults."
  }
rm -rf "$defaults_tmp"
chmod 700 "$DATA_DIR/defaults" "$DATA_DIR/defaults/filters"
chmod 600 "$DATA_DIR/defaults/settings.conf" "$DATA_DIR/defaults/config-blacklist.txt" \
  "$DATA_DIR/defaults/config-whitelist.txt" "$DATA_DIR/defaults/filters/10007.txt" \
  "$DATA_DIR/defaults/filters/1791638912.txt"

initialize_switch() {
  file="$STATE_DIR/$1"
  default=${2:-on}
  origin=preserved
  if [ ! -e "$file" ]; then
    tmp="$file.tmp.$$"
    printf '%s\n' "$default" > "$tmp" && chmod 600 "$tmp" && mv "$tmp" "$file" ||
      fail "Cannot initialize $1."
    origin=initialized
  fi
  value=$(cat "$file" 2>/dev/null)
  case "$value" in on|off) ;; *) fail "Invalid saved $1; preserved for manual recovery." ;; esac
  [ "$1" != dns-takeover ] || ui_print "[AdBlock Pro] DNS takeover: $value ($origin)."
}
initialize_switch autostart
initialize_switch dns-takeover
initialize_switch vpn-compat on

# Older releases wrote "off" for every install, so the saved value alone
# cannot distinguish that default from a deliberate opt-out. Migrate it once;
# after this marker exists, later user changes are preserved by upgrades.
migrate_vpn_compat_default() {
  marker="$STATE_DIR/vpn-compat-default-v2"
  if [ -e "$marker" ]; then
    [ "$(cat "$marker" 2>/dev/null)" = v1 ] || fail "Invalid saved VPN compatibility migration state."
    return 0
  fi
  value=$(cat "$STATE_DIR/vpn-compat" 2>/dev/null)
  case "$value" in
    on) ;;
    off)
      tmp="$STATE_DIR/vpn-compat.tmp.$$"
      printf 'on\n' > "$tmp" && chmod 600 "$tmp" && mv -f "$tmp" "$STATE_DIR/vpn-compat" || {
        rm -f "$tmp"
        fail "Cannot enable the new VPN compatibility default."
      }
      ui_print "[AdBlock Pro] VPN/TUN DNS bypass is enabled by default; you can turn it off in Settings."
      ;;
    *) fail "Invalid saved VPN compatibility state." ;;
  esac
  tmp="$marker.tmp.$$"
  printf 'v1\n' > "$tmp" && chmod 600 "$tmp" && mv -f "$tmp" "$marker" || {
    rm -f "$tmp"
    fail "Cannot save VPN compatibility migration state."
  }
}
migrate_vpn_compat_default

for file in action.sh module.prop post-fs-data.sh service.sh uninstall.sh; do
  unzip -oq "$ZIPFILE" "$file" -d "$MODPATH" || fail "Cannot extract $file."
done
unzip -oq "$ZIPFILE" "webroot/*" -d "$MODPATH" || fail "Cannot extract WebUI files."
unzip -oq "$ZIPFILE" "rules/*" -d "$MODPATH" || fail "Cannot extract the shared rule snapshot."
for file in bindhosts.sh webui-config.sh webui-job.sh; do
  unzip -oq "$ZIPFILE" "$file" -d "$MODPATH" || fail "Cannot extract $file."
done

unzip -oq "$ZIPFILE" "scripts/*" -d "$DATA_DIR" || fail "Cannot extract runtime scripts."
[ ! -f "$DATA_DIR/scripts/app-session.sh" ] || chmod 755 "$DATA_DIR/scripts/app-session.sh"
abp_mkdir_p "$MODPATH/scripts" || fail "Cannot prepare shared root helpers."
cp "$compat_file" "$MODPATH/scripts/compat.sh" || fail "Cannot install the root compatibility helper."
unzip -oq "$ZIPFILE" "scripts/adb-debug.sh" -d "$MODPATH" || fail "Cannot install the ADB diagnostics helper."
chmod 755 "$MODPATH/scripts/adb-debug.sh" || fail "Cannot prepare the ADB diagnostics helper."
if unzip -l "$ZIPFILE" | grep -Eq '^[[:space:]]*[0-9]+[[:space:]].*[[:space:]]scripts/install-companion\.sh$'; then
  unzip -oq "$ZIPFILE" "scripts/install-companion.sh" -d "$MODPATH" || fail "Cannot extract the companion installer."
  [ -s "$MODPATH/scripts/install-companion.sh" ] || fail "The companion installer is empty."
  chmod 755 "$MODPATH/scripts/install-companion.sh" || fail "Cannot prepare the companion installer."
fi
if unzip -l "$ZIPFILE" | grep -Eq '^[[:space:]]*[0-9]+[[:space:]].*[[:space:]]AdBlock-Pro\.apk$'; then
  unzip -oq "$ZIPFILE" "AdBlock-Pro.apk" -d "$MODPATH" || fail "Cannot extract the bundled companion APK."
  [ -s "$MODPATH/AdBlock-Pro.apk" ] || fail "The bundled companion APK is empty."
  chmod 644 "$MODPATH/AdBlock-Pro.apk" || fail "Cannot prepare the bundled companion APK."
fi
if unzip -l "$ZIPFILE" | grep -Eq '^[[:space:]]*[0-9]+[[:space:]].*[[:space:]]companion\.version$'; then
  unzip -oq "$ZIPFILE" "companion.version" -d "$MODPATH" || fail "Cannot extract the companion version marker."
  chmod 644 "$MODPATH/companion.version" || fail "Cannot prepare the companion version marker."
fi
if unzip -l "$ZIPFILE" | grep -Eq '^[[:space:]]*[0-9]+[[:space:]].*[[:space:]]debug-build$'; then
  unzip -oq "$ZIPFILE" "debug-build" -d "$MODPATH" || fail "Cannot enable the Debug build marker."
fi
: > "$MODPATH/skip_mount"
abp_mkdir_p "$DATA_DIR/.install/bin" "$DATA_DIR/bin" || fail "Cannot prepare the abp-dns upgrade directory."
# Stage curl into .install/bin and replace atomically so an in-flight background
# curl (auto-update / WebUI / App poll) never fails module upgrade with ETXTBSY.
cp "$CURL" "$DATA_DIR/.install/bin/curl" || fail "Cannot stage the bundled curl binary."
chmod 755 "$DATA_DIR/.install/bin/curl" || fail "Cannot make the bundled curl binary executable."
mv -f "$DATA_DIR/.install/bin/curl" "$DATA_DIR/bin/curl" || fail "Cannot install the bundled curl binary."
unzip -oq "$ZIPFILE" "bin/adblock-bootstrap" -d "$DATA_DIR/.install" || fail "Missing per-device setup helper."
[ -s "$DATA_DIR/.install/bin/adblock-bootstrap" ] || fail "The per-device setup helper is empty."
chmod 700 "$DATA_DIR/.install/bin/adblock-bootstrap" || fail "Cannot prepare setup helper."
mv -f "$DATA_DIR/.install/bin/adblock-bootstrap" "$DATA_DIR/bin/adblock-bootstrap" || fail "Cannot install setup helper."
unzip -oq "$ZIPFILE" "bin/adblock-apps.dex" -d "$DATA_DIR/.install" || fail "Missing application label helper."
[ -s "$DATA_DIR/.install/bin/adblock-apps.dex" ] || fail "The application label helper is empty."
chmod 600 "$DATA_DIR/.install/bin/adblock-apps.dex" || fail "Cannot protect application label helper."
mv -f "$DATA_DIR/.install/bin/adblock-apps.dex" "$DATA_DIR/bin/adblock-apps.dex" || fail "Cannot install application label helper."
unzip -oq "$ZIPFILE" "bin/abp-dns" -d "$DATA_DIR/.install" || fail "Cannot extract the abp-dns engine."
[ -s "$DATA_DIR/.install/bin/abp-dns" ] || fail "The extracted abp-dns binary is missing."
mv -f "$DATA_DIR/.install/bin/abp-dns" "$installed_core" || fail "Cannot replace the abp-dns binary."
chmod 700 "$installed_core" || fail "Cannot make the abp-dns binary executable."
# Seed or merge the loopback app-control signer allow-list while preserving any
# user-added fingerprints. Dynamic extraction supports both official Release
# builds and custom/debug forks; extraction failures fall back safely.
update_app_signers() {
  signers_file="$DATA_DIR/app-signers.conf"
  signers_tmp="$DATA_DIR/.app-signers.conf.$$"
  official_fp='sha256:06d616e8ad3f54bbc0ae840ceec67e24c7b322e4f87033ba05e656e9ca7fa000'
  bundled_fp=''
  if [ -s "$MODPATH/AdBlock-Pro.apk" ]; then
    raw_fp=$("$installed_core" -apk-fingerprint "$MODPATH/AdBlock-Pro.apk" 2>/dev/null | "$BB" head -n 1 | "$BB" tr -d '\r\n')
    if printf '%s\n' "$raw_fp" | "$BB" grep -Eq '^sha256:[0-9a-f]{64}$'; then
      bundled_fp=$raw_fp
    fi
  fi
  (
    umask 077
    if [ -s "$signers_file" ]; then
      cat "$signers_file" > "$signers_tmp"
    else
      printf '# Authorized companion APK signer SHA-256 fingerprints\n' > "$signers_tmp"
    fi
    if ! "$BB" grep -Fxq "$official_fp" "$signers_tmp" 2>/dev/null; then
      printf '%s\n' "$official_fp" >> "$signers_tmp"
    fi
    if [ -n "$bundled_fp" ] && ! "$BB" grep -Fxq "$bundled_fp" "$signers_tmp" 2>/dev/null; then
      printf '%s\n' "$bundled_fp" >> "$signers_tmp"
    fi
  ) && chmod 600 "$signers_tmp" && mv -f "$signers_tmp" "$signers_file" || rm -f "$signers_tmp"
}
update_app_signers
# The previous engine is no longer used. Removing it frees the largest
# remaining file of the old installation.
rm -f "$DATA_DIR/bin/AdGuardHome" 2>/dev/null || :

# The executable may have changed; force a fresh one-time version lookup.
rm -f "$STATE_DIR/engine-version"
rm -rf "$DATA_DIR/.install"
if [ ! -f "$DATA_DIR/bin/data/filters/10007.txt" ]; then
  unzip -oq "$ZIPFILE" "bin/data/filters/10007.txt" -d "$DATA_DIR" || fail "Cannot initialize the bundled 10007 rule cache."
fi
if [ ! -f "$DATA_DIR/bin/data/filters/1791638912.txt" ]; then
  unzip -oq "$ZIPFILE" "bin/data/filters/1791638912.txt" -d "$DATA_DIR" || fail "Cannot initialize the bundled AWAvenue Ads cache."
fi
if [ ! -f "$DATA_DIR/settings.conf" ]; then
  unzip -oq "$ZIPFILE" "settings.conf" -d "$DATA_DIR" || fail "Cannot extract runtime settings."
fi
unzip -oq "$ZIPFILE" "config-blacklist.txt" "config-whitelist.txt" -d "$MODPATH" || fail "Cannot extract list defaults."

# The abp-dns control API reads a plain "user:password" file. Existing
# credentials are preserved; a first install gets a per-device random secret.
if [ ! -s "$DATA_DIR/admin.auth" ]; then
  admin_password=$("$BB" head -c 24 /dev/urandom | "$BB" od -An -tx1 | "$BB" tr -d ' \n')
  case "$admin_password" in
    ''|*[!0-9a-f]*) fail "Failed to read random data for local API credentials." ;;
  esac
  [ ${#admin_password} -ge 48 ] || fail "Failed to read random data for local API credentials."
  admin_auth_tmp="$DATA_DIR/.admin.auth.$$"
  ( umask 077; printf 'admin:%s\n' "$admin_password" > "$admin_auth_tmp" ) &&
    chmod 600 "$admin_auth_tmp" && mv -f "$admin_auth_tmp" "$DATA_DIR/admin.auth" || {
      rm -f "$admin_auth_tmp"
      fail "Failed to create local API credentials."
    }
fi
chmod 600 "$DATA_DIR/admin.auth" || fail "Cannot protect local DNS credentials."

# Create the first abp-dns.json on this device. Upgrades migrate the previous
# AdGuard Home subscriptions, their rule caches and the native user rules.
if [ ! -s "$DATA_DIR/abp-dns.json" ]; then
  redir_port=$(sed -n 's/^redir_port=//p' "$DATA_DIR/settings.conf" 2>/dev/null | head -n 1)
  case "$redir_port" in ''|*[!0-9]*) redir_port=5591 ;; esac
  legacy_args=''
  [ ! -s "$DATA_DIR/bin/AdGuardHome.yaml" ] || legacy_args="-legacy-yaml $DATA_DIR/bin/AdGuardHome.yaml"
  # shellcheck disable=SC2086
  "$DATA_DIR/bin/abp-dns" -migrate-legacy $legacy_args \
    -legacy-cache "$DATA_DIR/bin/data/filters" -seed-defaults \
    -cache-dir "$DATA_DIR/dns-cache" -cache-out "$DATA_DIR/dns-cache" \
    -config "$DATA_DIR/abp-dns.json" -listen "127.0.0.1:$redir_port" \
    -control-listen 127.0.0.1:3000 ||
    fail "Cannot create or migrate the abp-dns configuration."
fi
[ -s "$DATA_DIR/abp-dns.json" ] || fail "The abp-dns configuration is missing or empty."
if "$BB" grep -Eq '"name"[[:space:]]*:[[:space:]]*"(10007 Reward-Preserving Ads|AWAvenue Ads \(Wang Fugui mirror\))"' "$DATA_DIR/abp-dns.json"; then
  tmp_cfg="$DATA_DIR/.abp-dns.json.rename.$$"
  if "$BB" sed \
    -e 's/"name"\([[:space:]]*:[[:space:]]*\)"10007 Reward-Preserving Ads"/"name"\1"10007 基础广告规则"/g' \
    -e 's/"name"\([[:space:]]*:[[:space:]]*\)"AWAvenue Ads (Wang Fugui mirror)"/"name"\1"秋风 AdGuard 全规则"/g' \
    "$DATA_DIR/abp-dns.json" > "$tmp_cfg" && [ -s "$tmp_cfg" ]; then
    chmod 600 "$tmp_cfg" 2>/dev/null || true
    mv -f "$tmp_cfg" "$DATA_DIR/abp-dns.json" || rm -f "$tmp_cfg"
  else
    rm -f "$tmp_cfg"
  fi
fi
abp_mkdir_p "$DATA_DIR/bin/userfilters" || fail "Cannot prepare the personal rule directory."

if [ ! -f "$STATE_DIR/v3-installed" ]; then
  abp_mkdir_p "$STATE_DIR/legacy-hosts-v2"
  for file in sources.txt custom-sources.txt disabled-sources.txt blocking-mode auto-update; do
    [ ! -f "$STATE_DIR/$file" ] || cp -p "$STATE_DIR/$file" "$STATE_DIR/legacy-hosts-v2/$file"
  done
  : > "$STATE_DIR/sources.txt"
  : > "$STATE_DIR/custom-sources.txt"
  : > "$STATE_DIR/disabled-sources.txt"
  printf 'balanced\n' > "$STATE_DIR/blocking-mode"
  printf 'on\n' > "$STATE_DIR/auto-update"
  if [ ! -f "$STATE_DIR/blacklist.txt" ]; then
    cp "$MODPATH/config-blacklist.txt" "$STATE_DIR/blacklist.txt" || fail "Cannot initialize app-specific block rules."
  fi
  if [ ! -f "$STATE_DIR/whitelist.txt" ]; then
    cp "$MODPATH/config-whitelist.txt" "$STATE_DIR/whitelist.txt" || fail "Cannot initialize whitelist."
  fi
  printf '%s\n' \
    'https://edgeone.gh-proxy.org/https://raw.githubusercontent.com/lingeringsound/10007_auto/master/reward' \
    'https://cdn.uura.cn/AWAvenue/AWAvenue-Ads-Rule.txt' \
    > "$STATE_DIR/sources-applied.txt"
  : > "$STATE_DIR/sources-pending-add.txt"
  : > "$STATE_DIR/last-update"
  : > "$STATE_DIR/v3-installed"
fi

user_filter='/data/adb/adblockpro/bin/userfilters/adblock-pro-user-rules.txt'
if "$BB" grep -Fq "$user_filter" "$DATA_DIR/abp-dns.json"; then
  printf '%s\n' "$user_filter" > "$STATE_DIR/user-filter-applied"
fi
"$BB" sh "$MODPATH/bindhosts.sh" --render-user-rules || fail "Cannot build the personal rule filter."
ABP_MODULE_DIR="$MODPATH" "$BB" sh "$DATA_DIR/scripts/rule-store.sh" init || fail "Cannot prepare the shared app rules."

"$BB" sh "$MODPATH/webui-config.sh" init-sources || fail "Cannot initialize editable rule source preferences."

rm -f "$MODPATH/config-blacklist.txt" "$MODPATH/config-whitelist.txt"
chmod 700 "$DATA_DIR/bin" || fail "Cannot protect local DNS working directory."
chmod 700 "$DATA_DIR" "$DATA_DIR/scripts" "$DATA_DIR/bin/userfilters" 2>/dev/null
chmod 600 "$DATA_DIR/admin.auth" "$DATA_DIR/abp-dns.json" "$DATA_DIR/settings.conf" "$STATE_DIR"/*.txt "$STATE_DIR"/blocking-mode "$STATE_DIR"/auto-update "$STATE_DIR"/autostart "$STATE_DIR"/dns-takeover "$STATE_DIR"/vpn-compat 2>/dev/null
chmod 700 "$STATE_DIR/profiles" 2>/dev/null
chmod 600 "$STATE_DIR"/profiles/*.txt "$STATE_DIR"/profiles-initialized 2>/dev/null
chmod 755 "$DATA_DIR/bin/abp-dns" "$DATA_DIR/bin/curl" "$DATA_DIR/scripts"/*.sh "$MODPATH"/*.sh
chown root:net_raw "$DATA_DIR/bin/abp-dns"
printf '%s\n' "$ROOT_FAMILY" > "$STATE_DIR/root-family.tmp" &&
  chmod 600 "$STATE_DIR/root-family.tmp" && mv "$STATE_DIR/root-family.tmp" "$STATE_DIR/root-family" ||
  fail "Cannot save the installed root family."

ui_print "[AdBlock Pro] ARM64 DNS engine installed. Soft reboot (KernelSU / temp-root) or reboot once to activate it; upgrades can also restart the DNS core directly."
