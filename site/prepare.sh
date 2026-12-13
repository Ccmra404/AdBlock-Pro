#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT
mkdir -p "$out/en" "$out/support" "$out/assets/screenshots" "$out/assets/support"
cp site/index.html site/404.html site/sitemap.xml site/.nojekyll site/CNAME site/googleaed750363f94e8f2.html "$out/"
cp site/en/index.html "$out/en/"
cp site/support/index.html "$out/support/"
cp site/assets/style.css site/assets/main.js docs/assets/logo.svg docs/assets/social-preview.svg "$out/assets/"
cp docs/assets/support/alipay.jpg docs/assets/support/wechat.png "$out/assets/support/"
for img in overview.png rules-dark.png settings-miuix-light.png app-filter-tproxy.png dns-policy.png feedback.png trusted-wifi.png companion-entry.png; do
  cp "docs/assets/screenshots/$img" "$out/assets/screenshots/"
done
rsvg-convert -w 1280 -h 640 "$out/assets/social-preview.svg" -o "$out/assets/social-preview.png"
python3 site/validate.py "$out"
mkdir -p _pages
# Refuse to overwrite unrelated files from a prior local run.
test -z "$(ls -A _pages)" || { echo '_pages must be empty' >&2; exit 1; }
cp -a "$out/." _pages/
