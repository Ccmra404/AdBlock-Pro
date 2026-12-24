#!/system/bin/sh
DIR=/data/adb/bindhosts_personal
AGH=${ABP_AGH_DIR:-/data/adb/adblockpro}
MODDIR=${0%/*}
BOOTSTRAP=${ABP_BOOTSTRAP:-$AGH/bin/adblock-bootstrap}
. "$MODDIR/scripts/compat.sh" || exit 1
REWARD=https://edgeone.gh-proxy.org/https://raw.githubusercontent.com/lingeringsound/10007_auto/master/reward
AWAVENUE=https://cdn.uura.cn/AWAvenue/AWAvenue-Ads-Rule.txt
GOODBYEADS=https://gcore.jsdelivr.net/gh/8680/GOODBYEADS@master/data/rules/dns.txt
LEGACY_REWARD=https://raw.githubusercontent.com/lingeringsound/10007_auto/master/reward
LEGACY_REWARD_CDN=https://cdn.jsdelivr.net/gh/lingeringsound/10007_auto@master/reward
LEGACY_REWARD_GCORE=https://gcore.jsdelivr.net/gh/lingeringsound/10007_auto@master/reward
LEGACY_AWAVENUE=https://raw.githubusercontent.com/TG-Twilight/AWAvenue-Ads-Rule/main/AWAvenue-Ads-Rule.txt
LEGACY_AWAVENUE_GCORE=https://gcore.jsdelivr.net/gh/TG-Twilight/AWAvenue-Ads-Rule@main/AWAvenue-Ads-Rule.txt
LEGACY_AWA_ADS=https://raw.githubusercontent.com/TG-Twilight/AWAvenue-Ads-Rule/main/Filters/AWAvenue-Ads-Rule-Adguard-Only.Ads.txt
LEGACY_AWA_ADS_GCORE=https://gcore.jsdelivr.net/gh/TG-Twilight/AWAvenue-Ads-Rule@main/Filters/AWAvenue-Ads-Rule-Adguard-Only.Ads.txt
ANTIAD=https://anti-ad.net/easylist.txt
ADRULES=https://adguardteam.github.io/HostlistsRegistry/assets/filter_29.txt
ADGUARD=https://adguardteam.github.io/AdGuardSDNSFilter/Filters/filter.txt
HAGEZI_LIGHT=https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/light.txt
HAGEZI_PRO_MINI=https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/pro.mini.txt
PROFILE_DIR=$DIR/profiles
SOURCES_V2=$DIR/sources-v2.txt
REWRITE_SOURCES=$DIR/rewrite-sources.txt
SOURCE_NAMES=$DIR/source-names.tsv
REMOVED_SOURCES=$DIR/removed-sources.txt
PENDING_SOURCE_ADDS=$DIR/sources-pending-add.txt
PENDING_SOURCE_REPLACES=$DIR/sources-pending-replace.tsv
PENDING_SOURCE_REMOVES=$DIR/sources-pending-remove.txt
SOURCE_MIGRATION=$DIR/source-url-migration-v1
SHARED_SOURCE=shared
umask 077

case "$1" in list-whitelist|list-blacklist|list-sources|shared-rules|export-file|app-filter-list|application-labels|check-update|rule-catalog) ;; *)
  if [ "${ABP_CONFIG_LOCKED:-0}" != 1 ]; then
    export ABP_CONFIG_LOCKED=1
    exec "$BB" flock -n "$DIR/update.lock" "$BB" sh "$0" "$@"
  fi
  ;;
esac

valid_domain() {
  [ ${#1} -le 253 ] && printf '%s\n' "$1" | "$BB" grep -Eiq '^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+$'
}
valid_custom_url() {
  [ ${#1} -ge 12 ] && [ ${#1} -le 2048 ] || return 1
  case "$1" in https://*) ;; *) return 1 ;; esac
  case "$1" in *[[:space:]]*|*'|'*|*'"'*|*"'"*|*'`'*|*'$('* ) return 1 ;; esac
  authority=${1#https://}; authority=${authority%%/*}
  case "$authority" in ''|*@*) return 1 ;; esac
}
is_builtin() {
  case "$1" in "$REWARD"|"$AWAVENUE"|"$GOODBYEADS"|https://ghfast.top/raw.githubusercontent.com/8680/GOODBYEADS/master/data/rules/dns.txt|"$ANTIAD"|"$ADGUARD"|"$HAGEZI_LIGHT"|"$HAGEZI_PRO_MINI") return 0 ;; *) return 1 ;; esac
}
valid_source_ref() {
  [ "$1" = "$SHARED_SOURCE" ] || valid_custom_url "$1"
}
valid_source_name() {
  name_length=$(printf '%s' "$1" | wc -c | tr -d '[:space:]')
  [ "$name_length" -ge 1 ] && [ "$name_length" -le 192 ] || return 1
  line_count=$(printf '%s' "$1" | wc -l | tr -d '[:space:]'); [ "$line_count" -eq 0 ] || return 1
  clean_length=$(printf '%s' "$1" | "$BB" tr -d '[:cntrl:]' | wc -c | tr -d '[:space:]'); [ "$clean_length" -eq "$name_length" ] || return 1
  return 0
}
source_id() {
  case "$1" in "$REWARD") printf '10007' ;; "$AWAVENUE") printf 'awa-full' ;; "$ANTIAD") printf 'antiad' ;; "$ADRULES") printf 'adrules' ;; "$ADGUARD") printf 'adguard' ;; "$SHARED_SOURCE") printf 'shared' ;; *) printf 'custom' ;; esac
}
source_label() {
  if [ -f "$SOURCE_NAMES" ]; then
    custom_name=$("$BB" awk -F '\t' -v url="$1" '$1==url { print substr($0,index($0,"\t")+1); exit }' "$SOURCE_NAMES")
    [ -z "$custom_name" ] || { printf '%s' "$custom_name"; return; }
  fi
  case "$1" in
    "$REWARD") printf '10007 基础广告规则' ;;
    "$AWAVENUE") printf '秋风 AdGuard 全规则' ;;
    "$GOODBYEADS"|https://ghfast.top/raw.githubusercontent.com/8680/GOODBYEADS/master/data/rules/dns.txt) printf 'GOODBYEADS DNS（含配套放行）' ;;
    "$ANTIAD") printf 'anti-AD DNS（中文广告及隐私）' ;;
    "$ADRULES") printf 'AdRules DNS（约 20 万条 · 高内存）' ;;
    "$ADGUARD") printf 'AdGuard DNS' ;;
    "$HAGEZI_LIGHT") printf 'HaGeZi Light（轻量）' ;;
    "$HAGEZI_PRO_MINI") printf 'HaGeZi Pro Mini（较严格）' ;;
    "$SHARED_SOURCE") printf '共享抓包规则' ;;
    *) printf '自定义规则源' ;;
  esac
}
read_mode() {
  mode=$(cat "$DIR/blocking-mode" 2>/dev/null)
  case "$mode" in light|balanced|strict) ;; *) mode=balanced ;; esac
}
append_line() {
  file=$1; line=$2
  "$BB" touch "$file" || return 1
  "$BB" grep -Fxq "$line" "$file" && return 0
  printf '%s\n' "$line" >> "$file"
}
remove_line() {
  file=$1; line=$2
  [ -f "$file" ] || return 0
  tmp="$file.tmp.$$"
  "$BB" grep -Fvx "$line" "$file" > "$tmp"
  rc=$?
  [ "$rc" -le 1 ] || { rm -f "$tmp"; return 1; }
  chmod 600 "$tmp" && mv "$tmp" "$file"
}

# Merge AdAway / bindhosts / hosts text from stdin into the personal lists.
# Explicit @@||domain^ lines always go to the allow list and ||domain^ lines to
# the block list; hosts entries and bare domains use the selected target.
import_personal_rules() {
  target=$1
  work="$DIR/.import-personal.$$"
  abp_mkdir_p "$work" || return 1
  trap 'rm -rf "$work"' EXIT INT TERM HUP
  if ! "$BB" awk -v target="$target" '
    function trim(s) { sub(/^[ \t\r]+/, "", s); sub(/[ \t\r]+$/, "", s); return s }
    function blockip(ip) { return ip ~ /^(0\.0\.0\.0|127\.0\.0\.1|::1|::|255\.255\.255\.255)$/ }
    BEGIN { dest=target }
    {
      line=trim($0)
      if (line == "" || line ~ /^[#!]/) next
      sub(/[ \t]+#.*$/, "", line)
      line=trim(line)
      if (line == "") next
      if (line == "[拦截名单]") { dest="block"; next }
      if (line == "[放行名单]") { dest="allow"; next }
      dollar=index(line, "$")
      if (dollar > 0) {
        mods=tolower(substr(line, dollar + 1))
        line=trim(substr(line, 1, dollar - 1))
        if (line == "" || mods !~ /^important(,important)*$/) { print "skip"; next }
      }
      if (line ~ /^@@\|\|[^ \t$^]+\^$/) { print "allow", substr(line, 5, length(line) - 5); next }
      if (line ~ /^\|\|[^ \t$^]+\^$/) { print "block", substr(line, 3, length(line) - 3); next }
      n=split(line, parts, /[ \t]+/)
      if (n >= 2 && blockip(parts[1])) {
        for (i=2; i<=n; i++) if (parts[i] != "" && substr(parts[i], 1, 1) != "#") print dest, parts[i]
      } else if (n == 1) {
        if (substr(line, 1, 1) == "|" || index(line, "://") > 0 || index(line, "/") > 0 || index(line, "\\") > 0 || index(line, "*") > 0) print "skip"
        else {
          token=line
          if (substr(token, length(token), 1) == "^" && length(token) > 1) token=substr(token, 1, length(token) - 1)
          print dest, token
        }
      } else print "skip"
    }
  ' > "$work/candidates"; then
    rm -rf "$work"; trap - EXIT INT TERM HUP
    return 1
  fi
  added=0; skipped=0
  while read -r kind domain; do
    case "$kind" in
      skip) skipped=$((skipped + 1)); continue ;;
      block|allow) ;;
      *) continue ;;
    esac
    domain=$(printf '%s' "$domain" | tr '[:upper:]' '[:lower:]')
    domain=${domain%.}
    case "$domain" in localhost|localhost.localdomain|local|broadcasthost|ip6-localhost|ip6-loopback|ip6-localnet|ip6-mcastprefix|ip6-allnodes|ip6-allrouters|0.0.0.0|::|::1) skipped=$((skipped + 1)); continue ;; esac
    case "$domain" in
      ''|*[!0-9.]*) ;;
      *) skipped=$((skipped + 1)); continue ;;
    esac
    if ! valid_domain "$domain"; then skipped=$((skipped + 1)); continue; fi
    case "$kind" in
      block) file="$DIR/blacklist.txt"; opposite="$DIR/whitelist.txt" ;;
      allow) file="$DIR/whitelist.txt"; opposite="$DIR/blacklist.txt" ;;
    esac
    if [ -f "$opposite" ] && "$BB" grep -Fxq "$domain" "$opposite"; then skipped=$((skipped + 1)); continue; fi
    if [ -f "$file" ] && "$BB" grep -Fxq "$domain" "$file"; then skipped=$((skipped + 1)); continue; fi
    "$BB" touch "$file" || { rm -rf "$work"; trap - EXIT INT TERM HUP; return 1; }
    if printf '%s\n' "$domain" >> "$file"; then added=$((added + 1)); else skipped=$((skipped + 1)); fi
  done < "$work/candidates"
  rm -rf "$work"; trap - EXIT INT TERM HUP
  case "$target" in allow) label='放行白名单' ;; *) label='拦截黑名单' ;; esac
  printf 'imported=%s skipped=%s\n' "$added" "$skipped"
  printf '[+] 已导入 %s 条到%s，跳过 %s 条。\n' "$added" "$label" "$skipped"
  return 0
}
save_personal_domain() {
  local target=$1 domain=$2 work="$DIR/.personal-edit.$$" kind file restored=1
  mkdir "$work" || return 1
  for kind in blacklist whitelist; do
    file="$DIR/$kind.txt"
    if [ -e "$file" ]; then
      cp -p "$file" "$work/$kind.before" || { rm -rf "$work"; return 1; }
    else : > "$work/$kind.before"; : > "$work/$kind.absent"; fi
    "$BB" awk -v domain="$domain" -v selected="$target" -v kind="$kind" '
      { d=tolower($0); gsub(/^[[:space:]]+|[[:space:]]+$/, "", d)
        if(d==domain) { if(kind==selected && !seen++) print domain; next }
        print
      }
      END { if(kind==selected && !seen) print domain }
    ' "$work/$kind.before" > "$work/$kind.next" || { rm -rf "$work"; return 1; }
  done
  if ! chmod 600 "$work/blacklist.next" "$work/whitelist.next" ||
     ! mv "$work/blacklist.next" "$DIR/blacklist.txt" || ! mv "$work/whitelist.next" "$DIR/whitelist.txt"; then
    for kind in blacklist whitelist; do
      if [ -f "$work/$kind.absent" ]; then rm -f "$DIR/$kind.txt" || restored=0;
      else cp -p "$work/$kind.before" "$DIR/$kind.txt" || restored=0; fi
    done
    if [ "$restored" = 1 ]; then rm -rf "$work";
    else echo "[!] 名单自动恢复未完成；原名单备份保留在 $work，请勿删除。" >&2; fi
    return 1
  fi
  rm -rf "$work"
}
mode_sources() {
  case "$1" in
    light|balanced|strict)
      printf '%s\n' "$REWARD" "$AWAVENUE"
      [ ! -f "$PROFILE_DIR/$1.txt" ] || cat "$PROFILE_DIR/$1.txt"
      ;;
  esac
}
migrate_source_url_file() {
  file=$1
  [ -f "$file" ] || return 0
  if ! "$BB" grep -Fqx "$LEGACY_REWARD" "$file" && ! "$BB" grep -Fqx "$LEGACY_REWARD_CDN" "$file" &&
    ! "$BB" grep -Fqx "$LEGACY_REWARD_GCORE" "$file" && ! "$BB" grep -Fqx "$LEGACY_AWAVENUE" "$file" &&
    ! "$BB" grep -Fqx "$LEGACY_AWAVENUE_GCORE" "$file" && ! "$BB" grep -Fqx "$LEGACY_AWA_ADS" "$file" &&
    ! "$BB" grep -Fqx "$LEGACY_AWA_ADS_GCORE" "$file"; then return 0; fi
  tmp="$file.migrate.$$"
  raw="$tmp.raw"
  "$BB" awk -v old_reward="$LEGACY_REWARD" -v old_reward_cdn="$LEGACY_REWARD_CDN" -v old_reward_gcore="$LEGACY_REWARD_GCORE" -v reward="$REWARD" \
    -v old_awa="$LEGACY_AWAVENUE" -v old_awa_gcore="$LEGACY_AWAVENUE_GCORE" -v old_ads="$LEGACY_AWA_ADS" -v old_ads_gcore="$LEGACY_AWA_ADS_GCORE" -v awa="$AWAVENUE" '
    $0 == old_reward || $0 == old_reward_cdn || $0 == old_reward_gcore { print reward; next }
    $0 == old_awa || $0 == old_awa_gcore || $0 == old_ads || $0 == old_ads_gcore { print awa; next }
    $0 != "" { print }
  ' "$file" > "$raw" || { rm -f "$raw" "$tmp"; return 1; }
  "$BB" sort -u "$raw" -o "$tmp" || { rm -f "$raw" "$tmp"; return 1; }
  rm -f "$raw"
  chmod 600 "$tmp" && mv "$tmp" "$file"
}
migrate_source_names() {
  [ -f "$SOURCE_NAMES" ] || return 0
  if ! "$BB" awk -F '\t' -v old_reward="$LEGACY_REWARD" -v old_reward_cdn="$LEGACY_REWARD_CDN" -v old_reward_gcore="$LEGACY_REWARD_GCORE" \
    -v old_awa="$LEGACY_AWAVENUE" -v old_awa_gcore="$LEGACY_AWAVENUE_GCORE" -v old_ads="$LEGACY_AWA_ADS" -v old_ads_gcore="$LEGACY_AWA_ADS_GCORE" \
    '$1 == old_reward || $1 == old_reward_cdn || $1 == old_reward_gcore || $1 == old_awa || $1 == old_awa_gcore || $1 == old_ads || $1 == old_ads_gcore { found=1 } END { exit !found }' "$SOURCE_NAMES"; then return 0; fi
  tmp="$SOURCE_NAMES.migrate.$$"
  "$BB" awk -F '\t' -v old_reward="$LEGACY_REWARD" -v old_reward_cdn="$LEGACY_REWARD_CDN" -v old_reward_gcore="$LEGACY_REWARD_GCORE" -v reward="$REWARD" \
    -v old_awa="$LEGACY_AWAVENUE" -v old_awa_gcore="$LEGACY_AWAVENUE_GCORE" -v old_ads="$LEGACY_AWA_ADS" -v old_ads_gcore="$LEGACY_AWA_ADS_GCORE" -v awa="$AWAVENUE" '
    BEGIN { OFS="\t" }
    {
      original=$1; url=original; name=substr($0, index($0, "\t") + 1)
      if (url == old_reward || url == old_reward_cdn || url == old_reward_gcore) url=reward
      else if (url == old_awa || url == old_awa_gcore || url == old_ads || url == old_ads_gcore) url=awa
      if (!(url in names) || (original == url && !preferred[url])) { names[url]=name; preferred[url]=(original == url) }
    }
    END { for (url in names) print url, names[url] }
  ' "$SOURCE_NAMES" > "$tmp" || { rm -f "$tmp"; return 1; }
  chmod 600 "$tmp" && mv "$tmp" "$SOURCE_NAMES"
}
migrate_source_state() {
  [ ! -f "$SOURCE_MIGRATION" ] || return 0
  for file in "$SOURCES_V2" "$DIR/custom-sources.txt" "$DIR/sources.txt" "$DIR/disabled-sources.txt" "$REMOVED_SOURCES" \
    "$PROFILE_DIR/light.txt" "$PROFILE_DIR/balanced.txt" "$PROFILE_DIR/strict.txt"; do
    migrate_source_url_file "$file" || return 1
  done
  migrate_source_names
}
init_sources() {
  migrate_source_state || return 1
  [ -f "$PENDING_SOURCE_ADDS" ] || : > "$PENDING_SOURCE_ADDS"
  [ -f "$PENDING_SOURCE_REPLACES" ] || : > "$PENDING_SOURCE_REPLACES"
  [ -f "$PENDING_SOURCE_REMOVES" ] || : > "$PENDING_SOURCE_REMOVES"
  if [ -f "$SOURCES_V2" ]; then
    [ -f "$SOURCE_MIGRATION" ] || : > "$SOURCE_MIGRATION"
    return $?
  fi
  init_profiles || return 1
  migrate_source_state || return 1
  read_mode
  tmp="$SOURCES_V2.tmp.$$"
  mode_sources "$mode" > "$tmp" || { rm -f "$tmp"; return 1; }
  printf '%s\n' "$SHARED_SOURCE" >> "$tmp" || { rm -f "$tmp"; return 1; }
  "$BB" sort -u "$tmp" -o "$tmp" || { rm -f "$tmp"; return 1; }
  chmod 600 "$tmp" && mv "$tmp" "$SOURCES_V2" || return 1
  : > "$SOURCE_MIGRATION"
}
source_is_selected() {
  [ -f "$SOURCES_V2" ] && "$BB" grep -Fxq "$1" "$SOURCES_V2"
}
save_source_names() {
  names_tmp="$SOURCE_NAMES.tmp.$$"
  { [ ! -f "$SOURCE_NAMES" ] || "$BB" awk -F '\t' -v url="$1" '$1 != url { print }' "$SOURCE_NAMES"; printf '%s\t%s\n' "$1" "$2"; } > "$names_tmp" || { rm -f "$names_tmp"; return 1; }
  chmod 600 "$names_tmp" && mv "$names_tmp" "$SOURCE_NAMES"
}

init_profiles() {
  [ -f "$DIR/profiles-initialized" ] && return 0
  abp_mkdir_p "$PROFILE_DIR" || return 1
  [ -f "$PROFILE_DIR/light.txt" ] || : > "$PROFILE_DIR/light.txt"
  [ -f "$PROFILE_DIR/balanced.txt" ] || printf '%s\n' "$AWAVENUE" > "$PROFILE_DIR/balanced.txt"
  [ -f "$PROFILE_DIR/strict.txt" ] || : > "$PROFILE_DIR/strict.txt"
  for legacy in "$DIR/sources.txt" "$DIR/custom-sources.txt"; do
    [ ! -f "$legacy" ] || while IFS= read -r url; do
      valid_custom_url "$url" || continue
      for profile in light balanced strict; do append_line "$PROFILE_DIR/$profile.txt" "$url" || return 1; done
    done < "$legacy"
  done
  if [ -f "$DIR/disabled-sources.txt" ]; then
    while IFS= read -r url; do
      [ -n "$url" ] || continue
      for profile in light balanced strict; do remove_line "$PROFILE_DIR/$profile.txt" "$url" || return 1; done
    done < "$DIR/disabled-sources.txt"
  fi
  printf 'initialized\n' > "$DIR/profiles-initialized.tmp" && chmod 600 "$DIR/profiles-initialized.tmp" && mv "$DIR/profiles-initialized.tmp" "$DIR/profiles-initialized"
}

valid_profile() { case "$1" in light|balanced|strict) return 0 ;; *) return 1 ;; esac; }
profile_file() { printf '%s/%s.txt' "$PROFILE_DIR" "$1"; }
remove_from_profiles() {
  for profile in light balanced strict; do remove_line "$(profile_file "$profile")" "$1" || return 1; done
}

case "$1" in
  application-labels)
    helper=/data/adb/adblockpro/bin/adblock-apps.dex
    [ -s "$helper" ] || { echo '[!] Application label helper is unavailable.' >&2; exit 1; }
    CLASSPATH="$helper" "$BB" timeout 10 /system/bin/app_process /system/bin AppCatalogue
    ;;
  app-filter-list)
    "$BB" sh /data/adb/adblockpro/scripts/app-filter.sh list
    ;;
  app-filter-set)
    "$BB" sh /data/adb/adblockpro/scripts/app-filter.sh set "$2" "$3"
    ;;
  init-sources)
    init_sources || { echo '[!] Could not initialize editable rule sources.' >&2; exit 1; }
    echo '[+] Editable rule sources initialized; existing preferences and personal lists are preserved.'
    ;;
  init-profiles)
    init_profiles || { echo '[!] Could not initialize rule profiles.' >&2; exit 1; }
    echo '[+] Rule profiles initialized; base and personal rules remain shared.'
    ;;
  list-whitelist|list-blacklist)
    cat "$DIR/${1#list-}.txt" 2>/dev/null
    ;;
  shared-rules)
    "$BB" sh /data/adb/adblockpro/scripts/rule-store.sh show
    ;;
  import-lists)
    "$BB" sh /data/adb/adblockpro/scripts/rule-store.sh import "$2"
    ;;
  export-rules)
    "$BB" sh /data/adb/adblockpro/scripts/rule-store.sh export "$2" "$3"
    ;;
  export-file)
    "$BB" sh /data/adb/adblockpro/scripts/rule-store.sh write "$2" "$3" "$4"
    ;;
  import-personal)
    case "$2" in block|allow) ;; *) echo '[!] 导入目标必须是 block 或 allow。' >&2; exit 1 ;; esac
    import_personal_rules "$2" || { echo '[!] 个人名单导入失败，原名单未更改。' >&2; exit 1; }
    ;;
  add-whitelist|add-blacklist)
    domain=$(printf '%s' "$2" | tr '[:upper:]' '[:lower:]')
    valid_domain "$domain" || { echo '[!] Invalid domain.' >&2; exit 1; }
    save_personal_domain "${1#add-}" "$domain" || { echo '[!] 名单保存失败，已尝试恢复原名单。' >&2; exit 1; }
    echo "[+] 已将 $domain 设为 ${1#add-}；已移除相反名单中的同名条目，其他域名保留。"
    ;;
  remove-whitelist|remove-blacklist)
    domain=$(printf '%s' "$2" | tr '[:upper:]' '[:lower:]')
    valid_domain "$domain" || { echo '[!] Invalid domain.' >&2; exit 1; }
    remove_line "$DIR/${1#remove-}.txt" "$domain"
    ;;
  auto-update)
    case "$2" in on|off) ;; *) echo '[!] Expected on or off.' >&2; exit 1 ;; esac
    /system/bin/sh "$MODDIR/bindhosts.sh" --set-auto-update "$2" || exit 1
    printf '%s\n' "$2" > "$DIR/auto-update.tmp" && mv "$DIR/auto-update.tmp" "$DIR/auto-update" || exit 1
    echo "[+] Automatic filter updates $2."
    ;;
  autostart)
    case "$2" in on|off) ;; *) echo '[!] Expected on or off.' >&2; exit 1 ;; esac
    printf '%s\n' "$2" > "$DIR/autostart.tmp" && chmod 600 "$DIR/autostart.tmp" && mv "$DIR/autostart.tmp" "$DIR/autostart" || exit 1
    echo "[+] Automatic startup $2."
    ;;
  vpn-compat)
    case "$2" in on|off) ;; *) echo '[!] Expected on or off.' >&2; exit 1 ;; esac
    "$BB" sh /data/adb/adblockpro/scripts/vpn-compat.sh set-mode "$2"
    ;;
  notice)
    case "$2" in on|off) ;; *) echo '[!] Expected on or off.' >&2; exit 1 ;; esac
    /system/bin/sh "$MODDIR/bindhosts.sh" --set-notice "$2" || exit 1
    echo "[+] Maintenance notices and polls $2."
    ;;
  per-app-tproxy)
    # One settings transaction: bindhosts.sh rewrites per_app_tproxy and
    # per_app_dns_mode together, then restarts the DNS takeover cleanly.
    case "$2" in on|off) ;; *) echo '[!] Expected on or off.' >&2; exit 1 ;; esac
    "$BB" sh "$MODDIR/bindhosts.sh" --set-per-app-tproxy "$2" || exit 1
    ;;
  httpdns)
    case "$2" in on|off) ;; *) echo '[!] Expected on or off.' >&2; exit 1 ;; esac
    "$BB" sh "$MODDIR/bindhosts.sh" --set-httpdns "$2" || exit 1
    ;;
  ipv6-dns)
    case "$2" in off|redirect|block) ;; *) echo '[!] Expected off, redirect, or block.' >&2; exit 1 ;; esac
    "$BB" sh "$MODDIR/bindhosts.sh" --set-ipv6-dns "$2" || exit 1
    ;;
  set-mode)
    case "$2" in light|balanced|strict) ;; *) echo '[!] Invalid blocking profile.' >&2; exit 1 ;; esac
    printf '%s\n' "$2" > "$DIR/blocking-mode.tmp" && mv "$DIR/blocking-mode.tmp" "$DIR/blocking-mode" || exit 1
    echo "[+] Blocking profile set to $2; run an update to apply it."
    ;;
  set-source)
    valid_source_ref "$2" || { echo '[!] Invalid rule source.' >&2; exit 1; }
    case "$3" in on|off) ;; *) echo '[!] Source state must be on or off.' >&2; exit 1 ;; esac
    init_sources || exit 1
    if [ "$3" = off ]; then
      remove_line "$SOURCES_V2" "$2" || exit 1
      remove_line "$PENDING_SOURCE_ADDS" "$2" || exit 1
    else
      if [ "$2" != "$SHARED_SOURCE" ] && ! is_builtin "$2"; then append_line "$DIR/custom-sources.txt" "$2" || exit 1; fi
      append_line "$SOURCES_V2" "$2" || exit 1
      remove_line "$REMOVED_SOURCES" "$2" || exit 1
      remove_line "$PENDING_SOURCE_REMOVES" "$2" || exit 1
      if [ -f "$DIR/sources-applied.txt" ] && "$BB" grep -Fxq "$2" "$DIR/sources-applied.txt" 2>/dev/null; then
        remove_line "$PENDING_SOURCE_ADDS" "$2" || exit 1
      else
        append_line "$PENDING_SOURCE_ADDS" "$2" || exit 1
      fi
    fi
    echo "[+] $(source_label "$2") source state saved; run a rule update to apply it."
    ;;
  add-source)
    valid_custom_url "$2" || { echo '[!] Enter a valid HTTPS source URL.' >&2; exit 1; }
    init_sources || exit 1
    name=$3
    case "$name" in light|balanced|strict|'') name=$(source_label "$2") ;; esac
    valid_source_name "$name" || { echo '[!] Source name must be 1–64 characters without control characters.' >&2; exit 1; }
    kind=${4:-block}
    case "$kind" in block|rewrite) ;; *) echo '[!] Source kind must be block or rewrite.' >&2; exit 1 ;; esac
    if ! is_builtin "$2" && ! "$BB" grep -Fxq "$2" "$DIR/custom-sources.txt" 2>/dev/null; then
      count=0
      if [ -f "$DIR/custom-sources.txt" ]; then
        count=$(wc -l < "$DIR/custom-sources.txt") || exit 1
      fi
      [ "$count" -lt 10 ] || { echo '[!] At most 10 custom sources are supported.' >&2; exit 1; }
      append_line "$DIR/custom-sources.txt" "$2" || exit 1
    fi
    save_source_names "$2" "$name" || exit 1
    if [ "$kind" = rewrite ]; then
      append_line "$REWRITE_SOURCES" "$2" || exit 1
    else
      remove_line "$REWRITE_SOURCES" "$2" || exit 1
    fi
    append_line "$SOURCES_V2" "$2" || exit 1
    remove_line "$REMOVED_SOURCES" "$2" || exit 1
    remove_line "$PENDING_SOURCE_REMOVES" "$2" || exit 1
    append_line "$PENDING_SOURCE_ADDS" "$2" || exit 1
    echo "[+] $(source_label "$2") imported; run a rule update to apply it."
    ;;
  remove-source)
    valid_source_ref "$2" || { echo '[!] Invalid rule source.' >&2; exit 1; }
    init_sources || exit 1
    remove_line "$SOURCES_V2" "$2" || exit 1
    remove_line "$REWRITE_SOURCES" "$2" || exit 1
    remove_line "$PENDING_SOURCE_ADDS" "$2" || exit 1
    if [ "$2" != "$SHARED_SOURCE" ] && ! is_builtin "$2"; then
      remove_line "$DIR/custom-sources.txt" "$2" || exit 1
      if [ -f "$SOURCE_NAMES" ]; then "$BB" awk -F '\t' -v url="$2" '$1 != url { print }' "$SOURCE_NAMES" > "$SOURCE_NAMES.tmp.$$" && chmod 600 "$SOURCE_NAMES.tmp.$$" && mv "$SOURCE_NAMES.tmp.$$" "$SOURCE_NAMES" || exit 1; fi
    fi
    append_line "$REMOVED_SOURCES" "$2" || exit 1
    if [ -f "$PENDING_SOURCE_REPLACES" ]; then
      pending_targets_tmp="$PENDING_SOURCE_REPLACES.targets.$$"
      "$BB" awk -F '\t' -v url="$2" '$1 == url && $2 != "" { print $2 }' "$PENDING_SOURCE_REPLACES" > "$pending_targets_tmp" || { rm -f "$pending_targets_tmp"; exit 1; }
      while IFS= read -r target_url; do
        [ -n "$target_url" ] || continue
        if [ ! -f "$DIR/sources-applied.txt" ] || ! "$BB" grep -Fxq "$target_url" "$DIR/sources-applied.txt" 2>/dev/null; then
          remove_line "$SOURCES_V2" "$target_url" || { rm -f "$pending_targets_tmp"; exit 1; }
          remove_line "$REWRITE_SOURCES" "$target_url" || { rm -f "$pending_targets_tmp"; exit 1; }
          remove_line "$PENDING_SOURCE_ADDS" "$target_url" || { rm -f "$pending_targets_tmp"; exit 1; }
          remove_line "$PENDING_SOURCE_REMOVES" "$target_url" || { rm -f "$pending_targets_tmp"; exit 1; }
          if [ "$target_url" != "$SHARED_SOURCE" ] && ! is_builtin "$target_url"; then
            remove_line "$DIR/custom-sources.txt" "$target_url" || { rm -f "$pending_targets_tmp"; exit 1; }
            if [ -f "$SOURCE_NAMES" ]; then "$BB" awk -F '\t' -v url="$target_url" '$1 != url { print }' "$SOURCE_NAMES" > "$SOURCE_NAMES.tmp.$$" && chmod 600 "$SOURCE_NAMES.tmp.$$" && mv "$SOURCE_NAMES.tmp.$$" "$SOURCE_NAMES" || { rm -f "$pending_targets_tmp"; exit 1; }; fi
          fi
        fi
      done < "$pending_targets_tmp"
      rm -f "$pending_targets_tmp"
      "$BB" awk -F '\t' -v url="$2" '$1 != url && $2 != url' "$PENDING_SOURCE_REPLACES" > "$PENDING_SOURCE_REPLACES.tmp.$$" && chmod 600 "$PENDING_SOURCE_REPLACES.tmp.$$" && mv "$PENDING_SOURCE_REPLACES.tmp.$$" "$PENDING_SOURCE_REPLACES" || exit 1
    fi
    remove_line "$PENDING_SOURCE_REMOVES" "$2" || exit 1
    echo '[+] Source removed; current DNS rules will change after the next update.'
    ;;
  rename-source)
    valid_source_ref "$2" && valid_source_name "$3" || { echo '[!] Invalid source name.' >&2; exit 1; }
    init_sources || exit 1
    save_source_names "$2" "$3" || exit 1
    echo "[+] Source renamed to $(source_label "$2"); run a rule update to apply it."
    ;;
  edit-source)
    valid_custom_url "$2" && valid_custom_url "$3" && [ "$2" != "$3" ] || { echo '[!] Enter two different valid HTTPS source URLs.' >&2; exit 1; }
    init_sources || exit 1
    if ! is_builtin "$2" && ! source_is_selected "$2" && ! "$BB" grep -Fxq "$2" "$DIR/custom-sources.txt" 2>/dev/null; then
      echo '[!] The current source does not exist.' >&2; exit 1
    fi
    if source_is_selected "$3" || { is_builtin "$3" && ! "$BB" grep -Fxq "$3" "$REMOVED_SOURCES" 2>/dev/null; } || "$BB" grep -Fxq "$3" "$DIR/custom-sources.txt" 2>/dev/null; then
      echo '[!] The new URL already exists in the source catalog.' >&2; exit 1
    fi
    was_selected=0; source_is_selected "$2" && was_selected=1
    custom_tmp="$DIR/custom-sources.txt.tmp.$$"
    sources_tmp="$SOURCES_V2.tmp.$$"
    names_tmp="$SOURCE_NAMES.tmp.$$"
    old_name=''
    [ ! -f "$SOURCE_NAMES" ] || old_name=$("$BB" awk -F '\t' -v url="$2" '$1==url { print substr($0,index($0,"\t")+1); exit }' "$SOURCE_NAMES")
    if [ -z "$old_name" ] && is_builtin "$2"; then old_name=$(source_label "$2"); fi
    if [ -f "$DIR/custom-sources.txt" ]; then
      "$BB" grep -Fvx "$2" "$DIR/custom-sources.txt" > "$custom_tmp"; grep_rc=$?
      [ "$grep_rc" -le 1 ] || { rm -f "$custom_tmp"; exit 1; }
    fi
    [ -f "$custom_tmp" ] || : > "$custom_tmp"
    if ! is_builtin "$3" && ! "$BB" grep -Fxq "$3" "$custom_tmp"; then
      count=$(wc -l < "$custom_tmp" 2>/dev/null); [ -n "$count" ] || count=0
      [ "$count" -lt 10 ] || { rm -f "$custom_tmp"; echo '[!] At most 10 custom sources are supported.' >&2; exit 1; }
      printf '%s\n' "$3" >> "$custom_tmp" || { rm -f "$custom_tmp"; exit 1; }
    fi
    "$BB" grep -Fvx "$2" "$SOURCES_V2" > "$sources_tmp"; grep_rc=$?
    [ "$grep_rc" -le 1 ] || { rm -f "$custom_tmp" "$sources_tmp"; exit 1; }
    if [ "$was_selected" = 1 ]; then printf '%s\n' "$3" >> "$sources_tmp" || { rm -f "$custom_tmp" "$sources_tmp"; exit 1; }; fi
    if [ -f "$SOURCE_NAMES" ]; then
      "$BB" awk -F '\t' -v url="$2" '$1 != url { print }' "$SOURCE_NAMES" > "$names_tmp" || { rm -f "$custom_tmp" "$sources_tmp" "$names_tmp"; exit 1; }
    else : > "$names_tmp"; fi
    replace_tmp="$PENDING_SOURCE_REPLACES.tmp.$$"
    if [ -f "$PENDING_SOURCE_REPLACES" ]; then
      "$BB" awk -F '\t' -v old="$2" -v new="$3" 'BEGIN { OFS="\t" } $2 == old { if ($1 != new) print $1, new; chained=1; next } $1 == old { next } { print } END { if (!chained) print old, new }' "$PENDING_SOURCE_REPLACES" > "$replace_tmp" || { rm -f "$custom_tmp" "$sources_tmp" "$names_tmp" "$replace_tmp"; exit 1; }
    else printf '%s\t%s\n' "$2" "$3" > "$replace_tmp" || exit 1; fi
    if [ -n "$old_name" ]; then
      "$BB" awk -F '\t' -v url="$3" '$1 != url { print }' "$names_tmp" > "$names_tmp.next" && mv "$names_tmp.next" "$names_tmp" || { rm -f "$custom_tmp" "$sources_tmp" "$names_tmp" "$names_tmp.next"; exit 1; }
      printf '%s\t%s\n' "$3" "$old_name" >> "$names_tmp" || { rm -f "$custom_tmp" "$sources_tmp" "$names_tmp"; exit 1; }
    fi
    chmod 600 "$custom_tmp" "$sources_tmp" "$names_tmp" "$replace_tmp" && mv "$custom_tmp" "$DIR/custom-sources.txt" && mv "$sources_tmp" "$SOURCES_V2" && mv "$names_tmp" "$SOURCE_NAMES" && mv "$replace_tmp" "$PENDING_SOURCE_REPLACES" || { rm -f "$custom_tmp" "$sources_tmp" "$names_tmp" "$replace_tmp"; echo '[!] Could not save the updated source.' >&2; exit 1; }
    if is_builtin "$2"; then append_line "$REMOVED_SOURCES" "$2" || exit 1; fi
    remove_line "$REMOVED_SOURCES" "$3" || exit 1
    remove_line "$PENDING_SOURCE_REMOVES" "$3" || exit 1
    if [ "$was_selected" = 1 ]; then
      remove_line "$PENDING_SOURCE_ADDS" "$2" || exit 1
      if [ ! -f "$DIR/sources-applied.txt" ] || ! "$BB" grep -Fxq "$3" "$DIR/sources-applied.txt" 2>/dev/null; then
        append_line "$PENDING_SOURCE_ADDS" "$3" || exit 1
      fi
    fi
    if [ -f "$REWRITE_SOURCES" ] && "$BB" grep -Fxq "$2" "$REWRITE_SOURCES" 2>/dev/null; then
      remove_line "$REWRITE_SOURCES" "$2" || exit 1
      append_line "$REWRITE_SOURCES" "$3" || exit 1
    fi
    echo "[+] Source URL updated to $(source_label "$3"); run a rule update to apply it."
    ;;
  source-name)
    valid_source_ref "$2" || exit 1
    source_label "$2"
    ;;
  list-sources)
    init_sources || exit 1
    printf 'mode\tbalanced\n'
    "$BB" awk \
      -v reward="$REWARD" -v awavenue="$AWAVENUE" -v goodbye="$GOODBYEADS" \
      -v antiad="$ANTIAD" -v adrules="$ADRULES" -v adguard="$ADGUARD" \
      -v hagezi_light="$HAGEZI_LIGHT" -v hagezi_pro_mini="$HAGEZI_PRO_MINI" -v shared="$SHARED_SOURCE" \
      -v f_selected="$SOURCES_V2" -v f_custom="$DIR/custom-sources.txt" -v f_rewrite="$REWRITE_SOURCES" \
      -v f_removed="$REMOVED_SOURCES" -v f_names="$SOURCE_NAMES" \
      -v f_padd="$PENDING_SOURCE_ADDS" -v f_prep="$PENDING_SOURCE_REPLACES" -v f_prem="$PENDING_SOURCE_REMOVES" '
      function load_set(file, arr,   line) {
        while ((getline line < file) > 0) {
          sub(/\r$/, "", line)
          if (line != "") arr[line] = 1
        }
        close(file)
      }
      function load_names(file, arr,   line, idx, key, val) {
        while ((getline line < file) > 0) {
          sub(/\r$/, "", line)
          idx = index(line, "\t")
          if (idx > 1) {
            key = substr(line, 1, idx - 1)
            if (!(key in arr)) arr[key] = substr(line, idx + 1)
          }
        }
        close(file)
      }
      BEGIN {
        defaults[reward] = "10007\t10007 基础广告规则"
        defaults[awavenue] = "awa-full\t秋风 AdGuard 全规则"
        defaults[goodbye] = "goodbyeads\tGOODBYEADS DNS（含配套放行）"
        defaults[antiad] = "antiad\tanti-AD DNS（中文广告及隐私）"
        defaults[adrules] = "adrules\tAdRules DNS（约 20 万条 · 高内存）"
        defaults[adguard] = "adguard\tAdGuard DNS"
        defaults[hagezi_light] = "hagezi-light\tHaGeZi Light（轻量）"
        defaults[hagezi_pro_mini] = "hagezi-pro-mini\tHaGeZi Pro Mini（较严格）"
        defaults[shared] = "shared\t共享抓包规则"

        catalog[reward] = 1; catalog[awavenue] = 1; catalog[shared] = 1; catalog[goodbye] = 1
        catalog[antiad] = 1; catalog[adguard] = 1; catalog[hagezi_light] = 1; catalog[hagezi_pro_mini] = 1
        load_set(f_custom, catalog)
        load_set(f_selected, selected)
        load_set(f_rewrite, rewrites)
        for (u in selected) catalog[u] = 1
        load_set(f_removed, removed)
        load_names(f_names, names)

        n = 0
        for (u in catalog) {
          if ((u in removed) && !(u in selected)) continue
          n++; urls[n] = u
        }
        for (i = 2; i <= n; i++) {
          key = urls[i]; j = i - 1
          while (j >= 1 && urls[j] > key) { urls[j + 1] = urls[j]; j-- }
          urls[j + 1] = key
        }
        for (i = 1; i <= n; i++) {
          u = urls[i]
          enabled = (u in selected) ? "enabled" : "disabled"
          configured = (u in selected) ? "configured" : "catalog"
          kind = (u in rewrites) ? "rewrite" : "block"
          if (u in defaults) {
            split(defaults[u], d, "\t")
            id = d[1]; label = d[2]
          } else {
            id = "custom"; label = "自定义规则源"
          }
          if ((u in names) && names[u] != "") label = names[u]
          printf "source\t%s\t%s\t%s\t%s\t%s\tremovable\t%s\n", id, label, u, enabled, configured, kind
        }
        while ((getline line < f_padd) > 0) {
          sub(/\r$/, "", line)
          if (line ~ /[^[:space:]]/) printf "pending_add\t%s\n", line
        }
        close(f_padd)
        while ((getline line < f_prep) > 0) {
          sub(/\r$/, "", line)
          m = split(line, p, "\t")
          if (m >= 2 && p[1] != "" && p[2] != "") printf "pending_replace\t%s\t%s\n", p[1], p[2]
        }
        close(f_prep)
        while ((getline line < f_prem) > 0) {
          sub(/\r$/, "", line)
          if (line ~ /[^[:space:]]/) printf "pending_remove\t%s\n", line
        }
        close(f_prem)
      }
    ' || exit 1
    ;;
  check-update)
    CURL=$(abp_find_curl) || exit 1
    current_version=$("$BB" sed -n 's/^version=//p' "$MODDIR/module.prop" 2>/dev/null | "$BB" head -n 1 | "$BB" tr -d '\r')
    current_code=$("$BB" sed -n 's/^versionCode=//p' "$MODDIR/module.prop" 2>/dev/null | "$BB" head -n 1 | "$BB" tr -d '\r')
    update_url=$("$BB" sed -n 's/^updateJson=//p' "$MODDIR/module.prop" 2>/dev/null | "$BB" head -n 1 | "$BB" tr -d '\r')
    case "$update_url" in https://github.com/Ccmra404/AdBlock-Pro/*) ;; *)
      update_url='https://github.com/Ccmra404/AdBlock-Pro/releases/latest/download/update.json' ;; esac
    case "$current_code" in ''|*[!0-9]*) current_code=0 ;; esac
    [ -n "$current_version" ] || current_version=unknown
    state_dir=$DIR
    [ "$DIR" = /data/adb/bindhosts_personal ] && [ -d /data/adb/adblockpro/state ] && state_dir=/data/adb/adblockpro/state
    [ -d "$state_dir" ] || abp_mkdir_one "$state_dir" || {
      echo '[!] 模块私有目录不可用。' >&2; exit 1
    }
    tmp=''
    if "$BB" mktemp --help >/dev/null 2>&1; then
      tmp=$("$BB" mktemp "$state_dir/.abp-update.XXXXXX" 2>/dev/null) || tmp=''
    fi
    if [ -z "$tmp" ] && command -v mktemp >/dev/null 2>&1; then
      tmp=$(mktemp "$state_dir/.abp-update.XXXXXX" 2>/dev/null) || tmp=''
    fi
    [ -n "$tmp" ] || {
      echo '[!] 无法在模块私有目录创建临时文件。' >&2; exit 1
    }
    trap 'rm -f "$tmp"' EXIT INT TERM HUP
    cacert=''
    [ -s /data/adb/adblockpro/certs/cacert.pem ] && cacert=/data/adb/adblockpro/certs/cacert.pem
    if [ -n "$cacert" ]; then
      "$CURL" --cacert "$cacert" --silent --show-error --fail --location --proto '=https' --proto-redir '=https' --connect-timeout 8 --max-time 12 --max-filesize 65536 "$update_url" -o "$tmp" 2>/dev/null
    else
      "$CURL" --silent --show-error --fail --location --proto '=https' --proto-redir '=https' --connect-timeout 8 --max-time 12 --max-filesize 65536 "$update_url" -o "$tmp" 2>/dev/null
    fi
    if [ "$?" -ne 0 ] || [ ! -s "$tmp" ]; then
      echo '[!] 无法从 GitHub 官方地址获取最新版本信息，请检查网络后重试。' >&2
      exit 1
    fi
    printf '%s\t%s\n' "$current_version" "$current_code"
    cat "$tmp"
    rm -f "$tmp"
    trap - EXIT INT TERM HUP
    ;;
  rule-catalog)
    catalog_bundle=$MODDIR/rules/catalog.json
    catalog_cache=$DIR/rule-catalog.json
    cacert=$AGH/certs/cacert.pem
    [ -x "$BOOTSTRAP" ] || { echo '[!] 推荐目录校验组件不可用。' >&2; exit 1; }
    catalog_rev() {
      [ -s "$1" ] && [ "$(wc -c < "$1")" -le 65536 ] || return 1
      "$BOOTSTRAP" catalog-validate < "$1" 2>/dev/null
    }
    rev_gt() { "$BB" awk -v a="$1" -v b="$2" 'BEGIN { exit !(a+0 > b+0) }'; }
    rev_ge() { "$BB" awk -v a="$1" -v b="$2" 'BEGIN { exit !(a+0 >= b+0) }'; }
    if [ "$2" = refresh ]; then
      [ -s "$cacert" ] || { echo '[!] 模块 CA 证书包缺失，无法安全刷新推荐目录。' >&2; exit 1; }
      CURL=$(abp_find_curl) || { echo '[!] 下载工具不可用，继续使用本地推荐目录。' >&2; exit 1; }
      abp_mkdir_one "$DIR" || { echo '[!] 模块私有目录不可用。' >&2; exit 1; }
      tmp=''
      if "$BB" mktemp --help >/dev/null 2>&1; then
        tmp=$("$BB" mktemp "$DIR/.abp-catalog.XXXXXX" 2>/dev/null) || tmp=''
      fi
      if [ -z "$tmp" ] && command -v mktemp >/dev/null 2>&1; then
        tmp=$(mktemp "$DIR/.abp-catalog.XXXXXX" 2>/dev/null) || tmp=''
      fi
      [ -n "$tmp" ] || { echo '[!] 无法创建临时目录文件。' >&2; exit 1; }
      trap 'rm -f "$tmp"' EXIT INT TERM HUP
      catalog_urls='https://raw.githubusercontent.com/Ccmra404/AdBlock-Pro/main/rules/catalog.json https://ghfast.top/raw.githubusercontent.com/Ccmra404/AdBlock-Pro/main/rules/catalog.json https://edgeone.gh-proxy.org/https://raw.githubusercontent.com/Ccmra404/AdBlock-Pro/main/rules/catalog.json https://gcore.jsdelivr.net/gh/Ccmra404/AdBlock-Pro@main/rules/catalog.json https://cdn.jsdelivr.net/gh/Ccmra404/AdBlock-Pro@main/rules/catalog.json'
      fetched=0
      next_rev=''
      for catalog_url in $catalog_urls; do
        if "$CURL" --cacert "$cacert" --silent --show-error --fail --location --proto '=https' --proto-redir '=https' --connect-timeout 4 --max-time 8 --max-filesize 65536 "$catalog_url" -o "$tmp" 2>/dev/null; then
          next_rev=$(catalog_rev "$tmp") || next_rev=''
          if [ -n "$next_rev" ]; then
            fetched=1
            break
          fi
        fi
        rm -f "$tmp"
      done
      if [ "$fetched" = 1 ]; then
        commit_rc=0
        (
          "$BB" flock 9 || exit 1
          cur_file=''
          cur_rev=0
          if b_rev=$(catalog_rev "$catalog_bundle"); then
            cur_file=$catalog_bundle
            cur_rev=$b_rev
          fi
          if c_rev=$(catalog_rev "$catalog_cache") && rev_ge "$c_rev" "$cur_rev"; then
            cur_file=$catalog_cache
            cur_rev=$c_rev
          fi
          if rev_gt "$next_rev" "$cur_rev"; then
            chmod 600 "$tmp" && mv -f "$tmp" "$catalog_cache" || exit 1
          elif [ "$next_rev" = "$cur_rev" ] && [ -n "$cur_file" ] && "$BB" cmp -s "$tmp" "$cur_file"; then
            :
          else
            exit 2
          fi
        ) 9>"$DIR/catalog.lock"
        commit_rc=$?
        rm -f "$tmp"
        trap - EXIT INT TERM HUP
        if [ "$commit_rc" -ne 0 ]; then
          [ "$commit_rc" -eq 2 ] && echo '[!] 远端推荐目录版本较旧或同版本内容冲突，已保留本地有效目录。' >&2 || echo '[!] 写入推荐目录缓存失败。' >&2
          exit 1
        fi
      else
        rm -f "$tmp"
        trap - EXIT INT TERM HUP
        echo '[!] 在线推荐目录刷新失败，继续使用本地有效目录。' >&2
        exit 1
      fi
    fi
    bundle_rev=$(catalog_rev "$catalog_bundle") || bundle_rev=''
    cache_rev=$(catalog_rev "$catalog_cache") || cache_rev=''
    if [ -n "$cache_rev" ] && { [ -z "$bundle_rev" ] || rev_ge "$cache_rev" "$bundle_rev"; }; then
      cat "$catalog_cache"
    elif [ -n "$bundle_rev" ]; then
      cat "$catalog_bundle"
    else
      echo '[!] 推荐规则目录不可用。' >&2
      exit 1
    fi
    ;;
  *) echo '[!] Unsupported configuration action.' >&2; exit 1 ;;
esac
