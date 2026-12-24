import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, mkdirSync, chmodSync, existsSync } from 'node:fs';
import { createHash } from 'node:crypto';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { rootFixture, shellPath } from './shell-fixture.mjs';

const bindhosts = readFileSync(new URL('../bindhosts.sh', import.meta.url), 'utf8');
const helpers = bindhosts.slice(bindhosts.indexOf('source_name() {'), bindhosts.indexOf('\nwrite_personal_filter() {'));
const feed = 'https://filters.example/list.txt';
const goodbye = 'https://ghfast.top/raw.githubusercontent.com/8680/GOODBYEADS/master/data/rules/dns.txt';
const goodbyeAllow = goodbye.replace('/dns.txt', '/allow.txt');
const goodbyeRow = 'source\tgoodbyeads\tGOODBYEADS DNS\t' + goodbye + '\tenabled\tconfigured\tremovable\n';
const nativePath = value => process.platform === 'win32' ? value.replace(/^\/([a-z])\//, (_, drive) => drive.toUpperCase() + ':/') : value;

function fixture(t, { sources, oldApplied = '', marker = true, pendingAdd, failDownload = false, failDownloadUrl = '', failRemove = false, statusUrl = '', statusEnabled = true, statusAllowUrl = '', existingShared = false, registry = '' } = {}) {
  const root = rootFixture(t); root.addBusybox('Magisk');
  const mod = path.join(root.dir, 'module'), agh = path.join(root.dir, 'agh'), state = path.join(root.dir, 'state');
  mkdirSync(path.join(mod, 'scripts'), { recursive: true });
  mkdirSync(path.join(agh, 'bin', 'userfilters'), { recursive: true }); mkdirSync(state, { recursive: true });
  mkdirSync(path.join(agh, 'certs'), { recursive: true });
  writeFileSync(path.join(agh, 'certs', 'cacert.pem'), 'fixture CA bundle\n');
  writeFileSync(path.join(mod, 'scripts', 'compat.sh'), readFileSync(root.compatFile, 'utf8'));
  if (registry) {
    mkdirSync(path.join(agh, 'scripts'), { recursive: true }); mkdirSync(path.join(mod, 'rules'), { recursive: true });
    writeFileSync(path.join(agh, 'scripts', 'compat.sh'), readFileSync(root.compatFile, 'utf8'));
    writeFileSync(path.join(agh, 'scripts', 'source-registry.sh'), readFileSync(new URL('../scripts/source-registry.sh', import.meta.url)));
    writeFileSync(path.join(mod, 'rules', 'source-registry.tsv'), readFileSync(new URL('../rules/source-registry.tsv', import.meta.url)));
    writeFileSync(path.join(state, 'source-registry.tsv'), registry);
  }
  const sourceList = path.join(root.dir, 'source-list.tsv'), calls = path.join(root.dir, 'api-calls.tsv');
  const curlCalls = path.join(root.dir, 'curl-calls.txt'), curlOptions = path.join(root.dir, 'curl-options.txt');
  const sharedFilter = path.join(agh, 'bin', 'userfilters', 'adblock-pro-shared-app-rules.txt');
  writeFileSync(sharedFilter, '||shared.example^\n');
  const sourceText = sources ?? 'mode\tbalanced\nsource\tcustom\tExample Feed\t' + feed + '\tenabled\tconfigured\tremovable\n';
  writeFileSync(sourceList, sourceText);
  const pending = pendingAdd ?? sourceText.split(/\r?\n/).filter(line => line.startsWith('source\t')).map(line => line.split('\t')).filter(row => row[4] === 'enabled' && row[3] !== 'shared').map(row => row[3]).join('\n');
  writeFileSync(path.join(state, 'sources-pending-add.txt'), pending ? pending + '\n' : '');
  writeFileSync(path.join(mod, 'webui-config.sh'), '#!/bin/sh\n[ "$1" = list-sources ] || exit 1\ncat "$SOURCE_LIST"\n');
  if (oldApplied !== null) writeFileSync(path.join(state, 'sources-applied.txt'), oldApplied);
  if (marker) writeFileSync(path.join(state, 'sources-local-v2'), 'local-v2\n');
  const oldCache = path.join(agh, 'bin', 'userfilters', 'adblock-pro-source-old.txt');
  writeFileSync(oldCache, '||preserved.example^\n');

  const curl = path.join(root.dir, 'curl');
  writeFileSync(curl, [
    '#!/bin/sh',
    'output= url=',
    'while [ "$#" -gt 0 ]; do case "$1" in --connect-timeout|--max-time|--speed-limit|--speed-time) printf "%s\\t%s\\n" "$1" "$2" >> "$CURL_OPTIONS"; shift 2;; -o) output=$2; shift 2;; https://*) url=$1; shift;; *) shift;; esac; done',
    'printf "%s\\n" "$url" >> "$CURL_CALLS"',
    'case "$url" in */rules/source-registry.tsv) if [ -n "$REGISTRY_REMOTE" ]; then cp "$REGISTRY_REMOTE" "$output"; exit "$?"; fi ;; esac',
    '[ "$url" != "$DELAY_URL" ] || sleep 2',
    'printf "%s\\n" "$FAIL_URL" | grep -Fxq "$url" && { echo "curl: (${FAIL_CURL_CODE:-28}) simulated download failure" >&2; exit "${FAIL_CURL_CODE:-28}"; }',
    '[ "$url" != "$COMPRESSED_URL" ] || { printf "\\037\\213\\010compressed" > "$output"; exit 0; }',
    'case "$url" in */GOODBYEADS/master/data/rules/allow.txt|*/GOODBYEADS@master/data/rules/allow.txt) printf "%s\\n" "${ALLOW_CONTENT:-@@||allowed.example^}" > "$output" ;; *) printf "||ads.example^\\n" > "$output" ;; esac',
  ].join('\n'));
  chmodSync(curl, 0o755);

  const api = [
    'api() {',
    '  method=$1; endpoint=$2; body=$3',
    '  printf "%s\\t%s\\t%s\\n" "$method" "$endpoint" "$body" >> "$API_CALLS"',
    '  case "$method $endpoint" in',
    '    "GET /filtering/status")',
    '      status_url=$STATUS_URL; status_allow_url=$STATUS_ALLOW_URL',
    '      if [ "$FAIL_REMOVE" != 1 ]; then remove_key=$(printf "POST\\t/filtering/remove_url\\t{\\"url\\":\\"%s\\"" "$status_url"); grep -Fq "$remove_key" "$API_CALLS" && status_url=; allow_remove_key=$(printf "POST\\t/filtering/remove_url\\t{\\"url\\":\\"%s\\"" "$status_allow_url"); grep -Fq "$allow_remove_key" "$API_CALLS" && status_allow_url=; fi',
    '      printf "{\\"filters\\":["; sep=',
    '      if [ -n "$status_url" ]; then printf "{\\"url\\":\\"%s\\",\\"name\\":\\"Fixture filter\\",\\"enabled\\":%s}" "$status_url" "$STATUS_ENABLED"; sep=,; fi',
    '      if [ -n "$STATUS_NEW_URL" ]; then printf "%s{\\"url\\":\\"%s\\",\\"name\\":\\"Fixture new filter\\",\\"enabled\\":%s}" "$sep" "$STATUS_NEW_URL" "$STATUS_NEW_ENABLED"; fi',
    '      printf "],\\"whitelist_filters\\":["',
    '      if [ -n "$status_allow_url" ]; then printf "{\\"url\\":\\"%s\\",\\"name\\":\\"Fixture allow\\",\\"enabled\\":true}" "$status_allow_url"; fi',
    '      printf "]}\\n" ;;',
    '    "POST /filtering/remove_url") [ "$FAIL_REMOVE" != 1 ] ;;',
    '    "POST /filtering/add_url")',
    '      if [ -n "$EXISTING_URL" ]; then case "$body" in *"$EXISTING_URL"*) return 22 ;; esac; fi',
    '      return 0 ;;',
    '    "POST /filtering/set_url") return 0 ;;',
    '    *) return 22 ;;',
    '  esac',
    '}',
  ].join('\n');
  const script = path.join(root.dir, 'sync-sources.sh');
  const body = [
    '#!/bin/sh',
    'MODDIR=' + shellPath(mod),
    'AGH=' + shellPath(agh),
    'STATE=' + shellPath(state),
    'BOOTSTRAP=$ABP_BOOTSTRAP',
    'SHARED_FILTER=' + shellPath(path.join(agh, 'bin', 'userfilters', 'adblock-pro-shared-app-rules.txt')),
    '. ' + shellPath(path.join(mod, 'scripts', 'compat.sh')) + ' || exit 1',
    api,
    helpers,
    'sync_sources',
  ].join('\n');
  writeFileSync(script, body); chmodSync(script, 0o755);
  const bootstrapJs = path.join(root.dir, 'fake-adblock-bootstrap.js');
  const bootstrapShim = path.join(root.dir, 'fake-adblock-bootstrap');
  writeFileSync(bootstrapJs, [
    '#!/usr/bin/env node',
    'const fs = require("fs");',
    'const [command, ...args] = process.argv.slice(2);',
    'function readRaw() { return fs.readFileSync(0, "utf8"); }',
    'function die(message, code = 1) { console.error(message); process.exit(code); }',
    'function status() { let value; try { value = JSON.parse(readRaw()); } catch { die("invalid status"); } if (!Array.isArray(value.filters) || !Array.isArray(value.whitelist_filters)) die("missing arrays"); const rewrites = Array.isArray(value.rewrite_filters) ? value.rewrite_filters : []; for (const item of [...value.filters, ...value.whitelist_filters, ...rewrites]) if (typeof item.url !== "string" || typeof item.name !== "string" || typeof item.enabled !== "boolean") die("invalid entry"); return { ...value, rewrite_filters: rewrites }; }',
    'function entries(which) { const value = status(); return which === "allow" ? value.whitelist_filters : which === "block" ? value.filters : which === "rewrite" ? value.rewrite_filters : die("invalid list"); }',
    'function find(url, which) { const item = entries(which).find(entry => entry.url === url); if (!item) die("not found", 3); return item; }',
    'function withKind(obj, which) { if (which === "rewrite") obj.kind = "rewrite"; return obj; }',
    'if (command === "filtering-check-status") { status(); process.exit(0); }',
    'if (command === "filtering-enabled-count") { const value = status(); process.stdout.write(String([...value.filters, ...value.whitelist_filters, ...value.rewrite_filters].filter(entry => entry.enabled).length)); process.exit(0); }',
    'if (command === "filtering-is-enabled") { const [url, which] = args; process.stdout.write(String(find(url, which).enabled)); process.exit(0); }',
    'if (command === "filtering-set-body") { const [url, which, field, value] = args; const item = find(url, which); const data = { name: item.name, url: item.url, enabled: item.enabled }; if (field === "enabled") data.enabled = value === "true"; if (field === "name") data.name = value; if (field === "url") data.url = value; if (!["refresh", "enabled", "name", "url"].includes(field)) die("bad field"); process.stdout.write(JSON.stringify(withKind({ url: item.url, whitelist: which === "allow", data }, which))); process.exit(0); }',
    'if (command === "filtering-copy-body" || command === "filtering-add-body") { const [source, target, which] = args; const item = find(source, which); process.stdout.write(JSON.stringify(withKind(command === "filtering-copy-body" ? { url: target, whitelist: which === "allow", data: { name: item.name, url: target, enabled: item.enabled } } : { name: item.name, url: target, whitelist: which === "allow" }, which))); process.exit(0); }',
    'if (command === "filtering-new-body") { const [name, url, which] = args; process.stdout.write(JSON.stringify(withKind({ name, url, whitelist: which === "allow" }, which))); process.exit(0); }',
    'if (command === "filtering-remove-body") { const [url, which] = args; process.stdout.write(JSON.stringify(withKind({ url, whitelist: which === "allow" }, which))); process.exit(0); }',
    'die("unknown command");',
  ].join('\n')); chmodSync(bootstrapJs, 0o755);
  writeFileSync(bootstrapShim, '#!/bin/sh\nexec "' + shellPath(process.execPath) + '" "' + shellPath(bootstrapJs) + '" "$@"\n'); chmodSync(bootstrapShim, 0o755);
  const env = { ...root.env('Magisk'), ABP_BOOTSTRAP: shellPath(bootstrapShim), CURL: shellPath(curl), CURL_CALLS: shellPath(curlCalls), CURL_OPTIONS: shellPath(curlOptions), SOURCE_LIST: shellPath(sourceList), API_CALLS: shellPath(calls), FAIL_URL: failDownloadUrl || (failDownload ? feed : ''), FAIL_CURL_CODE: '28', FAIL_REMOVE: failRemove ? '1' : '0', STATUS_URL: existingShared ? shellPath(sharedFilter) : statusUrl, STATUS_ENABLED: statusEnabled ? 'true' : 'false', STATUS_NEW_URL: '', STATUS_NEW_ENABLED: 'true', STATUS_ALLOW_URL: statusAllowUrl, EXISTING_URL: existingShared ? shellPath(sharedFilter) : '' };
  const run = () => spawnSync(process.env.ABP_SUBSCRIPTION_TEST_SHELL || 'bash', [shellPath(script)], { encoding: 'utf8', timeout: 15000, env });
  return { run, state, agh, calls, curlCalls, curlOptions, oldCache, sharedFilter, env, script };
}

test('a due daily update downloads the subscribed remote source and registers its validated local cache', t => {
  const f = fixture(t);
  const automatic = bindhosts.slice(bindhosts.indexOf('auto_update_rules() {'), bindhosts.indexOf('\ndiagnose() {'));
  const script = readFileSync(f.script, 'utf8').replace(/\nsync_sources$/, '\n' + [
    'is_our_process() { return 0; }', 'is_dns_listening() { return 0; }',
    'update_rules() { sync_sources; }', automatic, 'auto_update_rules',
  ].join('\n'));
  writeFileSync(f.script, script);
  const result = f.run();
  assert.equal(result.status, 0, result.stderr + result.stdout);
  assert.equal(readFileSync(f.curlCalls, 'utf8').trim(), feed);
  assert.match(readFileSync(f.calls, 'utf8'), /POST\t\/filtering\/add_url\t.*adblock-pro-source-/);
  writeFileSync(path.join(f.state, 'auto-update'), 'off\n');
  assert.equal(f.run().status, 0);
  assert.equal(readFileSync(f.curlCalls, 'utf8').trim(), feed, 'off never sends a second download');
});

test('legacy remote subscription migrates to a validated local cache', t => {
  const f = fixture(t, { marker: false, oldApplied: feed + '\n', pendingAdd: '', statusUrl: feed });
  const result = f.run();
  assert.equal(result.status, 0, JSON.stringify(result));
  const calls = readFileSync(f.calls, 'utf8');
  assert.match(calls, /POST\t\/filtering\/remove_url\t.*filters\.example\/list\.txt/);
  const add = calls.split('\n').find(line => line.startsWith('POST\t/filtering/add_url\t'));
  assert.ok(add); assert.doesNotMatch(add, /https:\/\/filters\.example/);
  const localPath = JSON.parse(add.split('\t').slice(2).join('\t')).url;
  assert.ok(localPath.includes('adblock-pro-source-'));
  assert.match(readFileSync(nativePath(localPath), 'utf8'), /ads\.example/);
  assert.equal(readFileSync(path.join(f.state, 'sources-applied.txt'), 'utf8'), feed + '\n');
});

test('updated built-in mirror is used without changing custom sources or selected source identities', t => {
  const original = 'https://edgeone.gh-proxy.org/https://raw.githubusercontent.com/lingeringsound/10007_auto/master/reward';
  const mirror = 'https://rules.example.org/reward.txt';
  const registry = readFileSync(new URL('../rules/source-registry.tsv', import.meta.url), 'utf8')
    .replace('revision: 2026122401', 'revision: 2026122402').replace(original, mirror);
  const sources = 'mode\tbalanced\nsource\t10007\t10007\t' + original + '\tenabled\tconfigured\tremovable\n' +
    'source\tcustom\tCustom\t' + feed + '\tenabled\tconfigured\tremovable\n' +
    'source\tawa-full\tDisabled\thttps://cdn.uura.cn/AWAvenue/AWAvenue-Ads-Rule.txt\tdisabled\tcatalog\tremovable\n';
  const f = fixture(t, { sources, registry });
  const result = f.run(); assert.equal(result.status, 0, result.stderr + result.stdout);
  assert.deepEqual(readFileSync(f.curlCalls, 'utf8').trim().split('\n'), [mirror, feed]);
  assert.equal(readFileSync(path.join(f.state, 'sources-applied.txt'), 'utf8'), [original, feed].sort().join('\n') + '\n');
});

test('a rule update refreshes the online registry before downloading enabled built-in sources', t => {
  const original = 'https://edgeone.gh-proxy.org/https://raw.githubusercontent.com/lingeringsound/10007_auto/master/reward';
  const mirror = 'https://rules.example.org/reward.txt';
  const bundled = readFileSync(new URL('../rules/source-registry.tsv', import.meta.url), 'utf8');
  const remote = bundled.replace('revision: 2026122401', 'revision: 2026122402').replace(original, mirror);
  const sources = 'mode\tbalanced\nsource\t10007\t10007\t' + original + '\tenabled\tconfigured\tremovable\n';
  const f = fixture(t, { sources, registry: bundled });
  const remotePath = path.join(f.state, 'registry-remote'); writeFileSync(remotePath, remote); f.env.REGISTRY_REMOTE = shellPath(remotePath);
  const update = bindhosts.slice(bindhosts.indexOf('update_rules() {'), bindhosts.indexOf('\ndiagnose() {'));
  const wrapper = readFileSync(f.script, 'utf8').replace(/\nsync_sources$/, '\n' + [
    'api() { printf "%s\\t%s\\t%s\\n" "$1" "$2" "$3" >> "$API_CALLS"; case "$1 $2" in "GET /status") printf "{}\\n";; "GET /filtering/status") printf "{\\"filters\\":[],\\"whitelist_filters\\":[]}\\n";; "POST /filtering/refresh") printf "{\\"updated\\":0}\\n";; *) return 0;; esac; }',
    'save_snapshot() { return 0; }', 'sync_personal_filter() { return 0; }', 'rules_count() { echo 1; }', 'update_failed() { return 1; }',
    update, 'update_rules',
  ].join('\n'));
  writeFileSync(f.script, wrapper);
  const result=f.run(); assert.equal(result.status,0,result.stderr+result.stdout);
  assert.equal(readFileSync(path.join(f.state, 'source-registry.tsv'),'utf8'), remote);
  assert.deepEqual(readFileSync(f.curlCalls,'utf8').trim().split('\n'), [
    'https://raw.githubusercontent.com/Ccmra404/AdBlock-Pro/main/rules/source-registry.tsv', mirror,
  ]);
});

test('GOODBYEADS downloads both lists into one removable filter and keeps other sources independent', t => {
  const f = fixture(t, { sources: 'mode\tbalanced\n' + goodbyeRow + 'source\tcustom\tOther Feed\t' + feed + '\tenabled\tconfigured\tremovable\n' });
  f.env.ALLOW_CONTENT = '! original header\n@@||allowed.example^\n@@||browser.example^$domain=site.example';
  const result = f.run();
  assert.equal(result.status, 0, result.stderr + result.stdout);
  assert.deepEqual(readFileSync(f.curlCalls, 'utf8').trim().split('\n'), [goodbye, goodbyeAllow, feed]);
  const adds = readFileSync(f.calls, 'utf8').trim().split('\n').filter(x => x.startsWith('POST\t/filtering/add_url\t')).map(x => JSON.parse(x.split('\t')[2]));
  assert.equal(adds.length, 2);
  const paired = adds.find(x => x.name === 'GOODBYEADS DNS').url;
  assert.match(readFileSync(nativePath(paired), 'utf8'), /\|\|ads\.example\^[\s\S]*@@\|\|allowed\.example\^/);
  assert.match(readFileSync(nativePath(paired), 'utf8'), /@@\|\|browser\.example\^\$domain=site\.example/, 'browser scope is never removed or widened');
  assert.equal(readFileSync(path.join(f.state, 'sources-applied.txt'), 'utf8'), [goodbye, feed].sort().join('\n') + '\n');
  writeFileSync(nativePath(f.env.SOURCE_LIST), 'mode\tbalanced\nsource\tcustom\tOther Feed\t' + feed + '\tenabled\tconfigured\tremovable\n');
  assert.equal(f.run().status, 0);
  assert.equal(existsSync(nativePath(paired)), true, 'removing a source from the module directory keeps the AdGuard Home subscription and its cache');
  assert.doesNotMatch(readFileSync(f.calls, 'utf8'), /POST\t\/filtering\/remove_url/, 'catalog edits never remove AdGuard Home subscriptions');
});

test('online GOODBYEADS mirrors keep the block and companion lists paired', t => {
  const dnsMirror = 'https://rules.example.org/GOODBYEADS/master/data/rules/dns.txt';
  const allowMirror = dnsMirror.replace('/dns.txt', '/allow.txt');
  const registry = readFileSync(new URL('../rules/source-registry.tsv', import.meta.url), 'utf8')
    .replace('revision: 2026122401', 'revision: 2026122402')
    .replace('https://gcore.jsdelivr.net/gh/8680/GOODBYEADS@master/data/rules/dns.txt', dnsMirror)
    .replace('https://gcore.jsdelivr.net/gh/8680/GOODBYEADS@master/data/rules/allow.txt', allowMirror);
  const f = fixture(t, { sources: 'mode\tbalanced\n' + goodbyeRow, registry });
  const result = f.run(); assert.equal(result.status, 0, result.stderr + result.stdout);
  assert.deepEqual(readFileSync(f.curlCalls, 'utf8').trim().split('\n'), [dnsMirror, allowMirror]);
  const options = readFileSync(f.curlOptions, 'utf8');
  const timeouts = [...options.matchAll(/--max-time\t(\d+)/g)].map(match => Number(match[1]));
  assert.equal(timeouts.length, 2);
  assert.ok(timeouts.every(timeout => timeout >= 190 && timeout <= 200));
  const add = readFileSync(f.calls, 'utf8').split('\n').find(line => line.startsWith('POST\t/filtering/add_url\t'));
  assert.match(readFileSync(nativePath(JSON.parse(add.split('\t')[2]).url), 'utf8'), /\|\|ads\.example\^[\s\S]*@@\|\|allowed\.example\^/);
});

test('GOODBYEADS uses HTTPS fallback independently for the block and companion list', t => {
  const raw = url => url.replace('https://ghfast.top/', 'https://');
  const f = fixture(t, { sources: 'mode\tbalanced\n' + goodbyeRow, failDownloadUrl: goodbye + '\n' + goodbyeAllow });
  const result = f.run();
  assert.equal(result.status, 0, result.stderr + result.stdout);
  assert.deepEqual(readFileSync(f.curlCalls, 'utf8').trim().split('\n'), [goodbye, raw(goodbye), goodbyeAllow, raw(goodbyeAllow)]);
});

for (const [source, mirror] of [
  ['https://anti-ad.net/easylist.txt', 'https://gcore.jsdelivr.net/gh/privacy-protection-tools/anti-AD@master/anti-ad-easylist.txt'],
  ['https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/light.txt', 'https://gcore.jsdelivr.net/gh/hagezi/dns-blocklists@main/adblock/light.txt'],
  ['https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/pro.mini.txt', 'https://gcore.jsdelivr.net/gh/hagezi/dns-blocklists@main/adblock/pro.mini.txt'],
]) test('optional large list retries mirror with a bounded download budget: ' + source, t => {
  const row = 'source\tcustom\tOptional\t' + source + '\tenabled\tconfigured\tremovable\n';
  const f = fixture(t, { sources: 'mode\tbalanced\n' + row, failDownloadUrl: source });
  const result = f.run();
  assert.equal(result.status, 0, result.stderr + result.stdout);
  assert.deepEqual(readFileSync(f.curlCalls, 'utf8').trim().split('\n'), [source, mirror]);
  const limits = [...readFileSync(f.curlOptions, 'utf8').matchAll(/--max-time\t(\d+)/g)].map(match => Number(match[1]));
  assert.ok(limits.every(limit => limit >= 190 && limit <= 200));
});

test('GOODBYEADS retries CDN mirrors and allows slow large downloads', t => {
  const raw = url => url.replace('https://ghfast.top/', 'https://');
  const gcore = file => 'https://gcore.jsdelivr.net/gh/8680/GOODBYEADS@master/data/rules/' + file;
  const f = fixture(t, { sources: 'mode\tbalanced\n' + goodbyeRow,
    failDownloadUrl: [goodbye, raw(goodbye), goodbyeAllow, raw(goodbyeAllow)].join('\n') });
  const result = f.run();
  assert.equal(result.status, 0, result.stderr + result.stdout);
  assert.deepEqual(readFileSync(f.curlCalls, 'utf8').trim().split('\n'),
    [goodbye, raw(goodbye), gcore('dns.txt'), goodbyeAllow, raw(goodbyeAllow), gcore('allow.txt')]);
  const options = readFileSync(f.curlOptions, 'utf8');
  const limits = [...options.matchAll(/--max-time\t(\d+)/g)].map(match => Number(match[1]));
  assert.equal(limits.length, 6);
  assert.ok(limits.every(limit => limit >= 190 && limit <= 200));
  assert.equal((options.match(/--speed-time\t30/g) || []).length, 6);
});

test('GOODBYEADS mirrors share the same bounded download budget', t => {
  const f = fixture(t, { sources: 'mode\tbalanced\n' + goodbyeRow, failDownloadUrl: goodbye });
  f.env.DELAY_URL = goodbye;
  const result = f.run();
  assert.equal(result.status, 0, result.stderr + result.stdout);
  const limits = [...readFileSync(f.curlOptions, 'utf8').matchAll(/--max-time\t(\d+)/g)].map(match => Number(match[1]));
  assert.ok(limits[0] > 0 && limits[0] <= 200, 'the first candidate stays within the source budget');
  assert.ok(limits[1] < limits[0], 'time spent on the first candidate reduces the mirror budget');
  assert.ok(limits[2] > limits[1] && limits[2] <= 200, 'the companion file gets a fresh source budget');
});

test('compressed source content is rejected and a plaintext mirror is used', t => {
  const original = 'https://cdn.uura.cn/AWAvenue/AWAvenue-Ads-Rule.txt';
  const cxplay = 'https://script.cx.ms/awavenue/AWAvenue-Ads-Rule-Adguard.txt';
  const sources = 'mode\tbalanced\nsource\tcustom\tExample Feed\t' + original + '\tenabled\tconfigured\tremovable\n';
  const f = fixture(t, { sources }); f.env.COMPRESSED_URL = original;
  const result = f.run();
  assert.equal(result.status, 0, result.stderr + result.stdout);
  assert.deepEqual(readFileSync(f.curlCalls, 'utf8').trim().split('\n'), [original, cxplay]);
  assert.match(result.stderr, /压缩内容/);
  const add = readFileSync(f.calls, 'utf8').split('\n').find(line => line.startsWith('POST\t/filtering/add_url\t'));
  assert.match(readFileSync(nativePath(JSON.parse(add.split('\t')[2]).url), 'utf8'), /ads\.example/);
});

test('a failed companion download preserves the complete previous filter and never mutates the running core', t => {
  const f = fixture(t, { sources: 'mode\tbalanced\n' + goodbyeRow });
  assert.equal(f.run().status, 0);
  const beforeCalls = readFileSync(f.calls, 'utf8');
  const paired = JSON.parse(beforeCalls.split('\n').find(x => x.startsWith('POST\t/filtering/add_url\t')).split('\t')[2]).url;
  const beforeFilter = readFileSync(nativePath(paired), 'utf8');
  f.env.STATUS_URL = paired;
  f.env.FAIL_URL = [goodbyeAllow, goodbyeAllow.replace('https://ghfast.top/', 'https://'),
    'https://gcore.jsdelivr.net/gh/8680/GOODBYEADS@master/data/rules/allow.txt',
    'https://cdn.jsdelivr.net/gh/8680/GOODBYEADS@master/data/rules/allow.txt'].join('\n');
  const result = f.run();
  assert.equal(result.status, 2, result.stderr + result.stdout);
  assert.deepEqual(readFileSync(f.calls, 'utf8').split('\n').filter(line => line.startsWith('POST\t')),
    beforeCalls.split('\n').filter(line => line.startsWith('POST\t')),
    'a failed refresh may read AGH state but must not mutate it');
  assert.equal(readFileSync(nativePath(paired), 'utf8'), beforeFilter);
  assert.equal(readFileSync(path.join(f.state, 'sources-applied.txt'), 'utf8'), goodbye + '\n');
});

test('GOODBYEADS rejects a companion file containing block rules or no DNS exceptions', t => {
  for (const body of ['||not-an-allow-list.example^', '@@||browser.example^$domain=site.example']) {
    const f = fixture(t, { sources: 'mode\tbalanced\n' + goodbyeRow });
    f.env.ALLOW_CONTENT = body;
    const result = f.run();
    assert.equal(result.status, 2, result.stderr + result.stdout);
    assert.match(result.stderr, /放行文件格式异常/);
    assert.doesNotMatch(existsSync(f.calls) ? readFileSync(f.calls, 'utf8') : '', /POST\t\/filtering\/(add_url|set_url|remove_url)/);
  }
});

test('a failed subscription download keeps the previous applied source record and never mutates AdGuard Home', t => {
  const oldRecord = 'https://old.example/list.txt\n';
  const f = fixture(t, { oldApplied: oldRecord, failDownload: true });
  const result = f.run();
  assert.equal(result.status, 2, result.stderr + result.stdout);
  assert.equal(readFileSync(path.join(f.state, 'sources-applied.txt'), 'utf8'), oldRecord);
  assert.doesNotMatch(existsSync(f.calls) ? readFileSync(f.calls, 'utf8') : '', /POST\t\/filtering\/(add_url|set_url|remove_url)/);
  assert.equal(readFileSync(f.oldCache, 'utf8'), '||preserved.example^\n');
});

test('TLS certificate failures stay strict and show a useful diagnostic', t => {
  const sources = 'mode\tbalanced\nsource\tcustom\tExample Feed\t' + feed + '\tenabled\tconfigured\tremovable\n';
  const f = fixture(t, { sources, failDownloadUrl: feed });
  f.env.FAIL_CURL_CODE = '60';
  const result = f.run();
  assert.equal(result.status, 2, result.stderr + result.stdout);
  assert.match(result.stderr, /curl: \(60\)/);
  assert.match(result.stderr, /未关闭证书校验/);
});

test('failed source download after failed shared sync skips rollback and keeps DNS running', t => {
  const root = rootFixture(t); root.addBusybox('Magisk');
  const mod = path.join(root.dir, 'module'), state = path.join(root.dir, 'state');
  mkdirSync(path.join(mod, 'scripts'), { recursive: true }); mkdirSync(state, { recursive: true });
  writeFileSync(path.join(mod, 'scripts', 'compat.sh'), readFileSync(root.compatFile, 'utf8'));
  const config = path.join(mod, 'webui-config.sh');
  writeFileSync(config, '#!/bin/sh\nprintf "mode\\tbalanced\\nsource\\tshared\\tShared Rules\\tshared\\tenabled\\tbundled\\tremovable\\n"\n');
  const ruleStore = path.join(mod, 'rule-store.sh');
  writeFileSync(ruleStore, '#!/bin/sh\necho "simulated shared download failure" >&2\nexit 1\n');
  const script = path.join(root.dir, 'update-flow.sh');
  const update = bindhosts.slice(bindhosts.indexOf('update_rules() {'), bindhosts.indexOf('\ndiagnose() {'));
  writeFileSync(script, [
    '#!/bin/sh',
    'BB=' + shellPath(root.paths.Magisk),
    'MODDIR=' + shellPath(mod),
    'STATE=' + shellPath(state),
    'RULE_STORE=' + shellPath(ruleStore),
    'API=http://unused',
    'api() { [ "$1 $2" = "GET /status" ]; }',
    'save_snapshot() { LAST_SNAPSHOT=fixture; return 0; }',
    'sync_sources() { echo "curl: (35) Recv failure: Connection reset by peer" >&2; return 2; }',
    'sync_personal_filter() { echo "must not run" >&2; return 1; }',
    'update_failed() { echo "rollback must not run" >&2; return 1; }',
    update,
    'update_rules',
  ].join('\n'));
  const result = spawnSync(process.env.ABP_SUBSCRIPTION_TEST_SHELL || 'bash', [shellPath(script)], { encoding: 'utf8', timeout: 10000, env: root.env('Magisk') });
  assert.equal(result.status, 1, result.stderr + result.stdout);
  assert.match(result.stderr, /Connection reset by peer/);
  assert.match(result.stderr, /订阅配置未更改，abp-dns 保持运行/);
  assert.doesNotMatch(result.stderr, /rollback must not run/);
  assert.doesNotMatch(result.stderr, /must not run/);
});

test('failed source download after successful shared sync also keeps DNS running', t => {
  const root = rootFixture(t); root.addBusybox('Magisk');
  const mod = path.join(root.dir, 'module'), state = path.join(root.dir, 'state');
  mkdirSync(path.join(mod, 'scripts'), { recursive: true }); mkdirSync(state, { recursive: true });
  writeFileSync(path.join(mod, 'scripts', 'compat.sh'), readFileSync(root.compatFile, 'utf8'));
  const config = path.join(mod, 'webui-config.sh');
  writeFileSync(config, '#!/bin/sh\nprintf "mode\\tbalanced\\nsource\\tshared\\tShared Rules\\tshared\\tenabled\\tbundled\\tremovable\\n"\n');
  const ruleStore = path.join(mod, 'rule-store.sh');
  writeFileSync(ruleStore, '#!/bin/sh\necho "[+] simulated shared sync success"\nexit 0\n');
  const script = path.join(root.dir, 'update-flow.sh');
  const update = bindhosts.slice(bindhosts.indexOf('update_rules() {'), bindhosts.indexOf('\ndiagnose() {'));
  writeFileSync(script, [
    '#!/bin/sh',
    'BB=' + shellPath(root.paths.Magisk),
    'MODDIR=' + shellPath(mod),
    'STATE=' + shellPath(state),
    'RULE_STORE=' + shellPath(ruleStore),
    'API=http://unused',
    'api() { [ "$1 $2" = "GET /status" ]; }',
    'save_snapshot() { LAST_SNAPSHOT=fixture; return 0; }',
    'sync_sources() { echo "curl: (28) Resolving timed out" >&2; return 2; }',
    'sync_personal_filter() { echo "must not run" >&2; return 1; }',
    'update_failed() { echo "rollback must not run" >&2; return 1; }',
    update,
    'update_rules',
  ].join('\n'));
  const result = spawnSync(process.env.ABP_SUBSCRIPTION_TEST_SHELL || 'bash', [shellPath(script)], { encoding: 'utf8', timeout: 10000, env: root.env('Magisk') });
  assert.equal(result.status, 1, result.stderr + result.stdout);
  assert.match(result.stderr, /Resolving timed out/);
  assert.match(result.stderr, /订阅配置未更改，abp-dns 保持运行/);
  assert.doesNotMatch(result.stderr, /rollback must not run/);
  assert.doesNotMatch(result.stderr, /must not run/);
});

test('built-in sources retry their verified HTTPS mirrors when original URLs fail', t => {
  const cases = [
    ['https://cdn.jsdelivr.net/gh/lingeringsound/10007_auto@master/reward', 'https://raw.githubusercontent.com/lingeringsound/10007_auto/master/reward'],
    ['https://gcore.jsdelivr.net/gh/TG-Twilight/AWAvenue-Ads-Rule@main/AWAvenue-Ads-Rule.txt', 'https://script.cx.ms/awavenue/AWAvenue-Ads-Rule-Adguard.txt'],
    ['https://raw.githubusercontent.com/lingeringsound/10007_auto/master/reward', 'https://cdn.jsdelivr.net/gh/lingeringsound/10007_auto@master/reward'],
    ['https://adguardteam.github.io/AdGuardSDNSFilter/Filters/filter.txt', 'https://gcore.jsdelivr.net/gh/AdguardTeam/AdGuardSDNSFilter@gh-pages/Filters/filter.txt'],
  ];
  for (const [original, mirror] of cases) {
    const sources = 'mode\tbalanced\nsource\tcustom\tExample Feed\t' + original + '\tenabled\tconfigured\tremovable\n';
    const f = fixture(t, { sources, failDownloadUrl: original });
    const result = f.run();
    assert.equal(result.status, 0, result.stderr + result.stdout);
    assert.deepEqual(readFileSync(f.curlCalls, 'utf8').trim().split('\n'), [original, mirror]);
    assert.equal(readFileSync(path.join(f.state, 'sources-applied.txt'), 'utf8'), original + '\n');
  }
});

test('10007 source falls through to the GCore CDN when jsDelivr and GitHub Raw fail', t => {
  const original = 'https://cdn.jsdelivr.net/gh/lingeringsound/10007_auto@master/reward';
  const raw = 'https://raw.githubusercontent.com/lingeringsound/10007_auto/master/reward';
  const gcore = 'https://gcore.jsdelivr.net/gh/lingeringsound/10007_auto@master/reward';
  const sources = 'mode\tbalanced\nsource\tcustom\tExample Feed\t' + original + '\tenabled\tconfigured\tremovable\n';
  const f = fixture(t, { sources, failDownloadUrl: original + '\n' + raw });
  const result = f.run();
  assert.equal(result.status, 0, result.stderr + result.stdout);
  assert.deepEqual(readFileSync(f.curlCalls, 'utf8').trim().split('\n'), [original, raw, gcore]);
});

test('official 10007 reward EdgeOne link retries GitHub Pages and CDN mirrors', t => {
  const original = 'https://edgeone.gh-proxy.org/https://raw.githubusercontent.com/lingeringsound/10007_auto/master/reward';
  const githubPages = 'https://lingeringsound.github.io/10007_auto/reward';
  const cdn = 'https://cdn.jsdelivr.net/gh/lingeringsound/10007_auto@master/reward';
  const raw = 'https://raw.githubusercontent.com/lingeringsound/10007_auto/master/reward';
  const gcore = 'https://gcore.jsdelivr.net/gh/lingeringsound/10007_auto@master/reward';
  const sources = 'mode\tbalanced\nsource\tcustom\tExample Feed\t' + original + '\tenabled\tconfigured\tremovable\n';
  const f = fixture(t, { sources, failDownloadUrl: original + '\n' + githubPages + '\n' + cdn + '\n' + raw });
  const result = f.run();
  assert.equal(result.status, 0, result.stderr + result.stdout);
  assert.deepEqual(readFileSync(f.curlCalls, 'utf8').trim().split('\n'), [original, githubPages, cdn, raw, gcore]);
  assert.match(result.stdout,/尝试规则源：edgeone\.gh-proxy\.org/);
  assert.match(result.stdout,/正在尝试 HTTPS 镜像：lingeringsound\.github\.io/);
  assert.deepEqual(readFileSync(f.curlOptions, 'utf8').trim().split('\n'), Array.from({length: 10}, (_, index) => `--${index % 2 === 0 ? 'connect-timeout\t10' : 'max-time\t20'}`));
});

test('official AWAvenue AdGuard full-rule mirror uses Wang Fugui then retries CXPLAY and CDN', t => {
  const original = 'https://cdn.uura.cn/AWAvenue/AWAvenue-Ads-Rule.txt';
  const cxplay = 'https://script.cx.ms/awavenue/AWAvenue-Ads-Rule-Adguard.txt';
  const gcore = 'https://gcore.jsdelivr.net/gh/TG-Twilight/AWAvenue-Ads-Rule@main/AWAvenue-Ads-Rule.txt';
  const sources = 'mode\tbalanced\nsource\tcustom\tExample Feed\t' + original + '\tenabled\tconfigured\tremovable\n';
  const f = fixture(t, { sources, failDownloadUrl: original + '\n' + cxplay });
  const result = f.run();
  assert.equal(result.status, 0, result.stderr + result.stdout);
  assert.deepEqual(readFileSync(f.curlCalls, 'utf8').trim().split('\n'), [original, cxplay, gcore]);
  assert.match(result.stdout,/尝试规则源：cdn\.uura\.cn/);
  assert.match(result.stdout,/正在尝试 HTTPS 镜像：script\.cx\.ms/);
});

test('shared rules stay under the module updater and are excluded from ordinary subscriptions', t => {
  const sources = 'mode\tbalanced\nsource\tcustom\tExample Feed\t' + feed + '\tenabled\tconfigured\tremovable\nsource\tshared\tShared Rules\tshared\tenabled\tbundled\tremovable\n';
  const f = fixture(t, { sources, marker: false, oldApplied: '', existingShared: true });
  const result = f.run();
  assert.equal(result.status, 0, result.stderr + result.stdout);
  const calls = readFileSync(f.calls, 'utf8').trim().split('\n').map(line => line.split('\t'));
  const sharedAdds = calls.filter(([method, endpoint, body]) => method === 'POST' && endpoint === '/filtering/add_url' && JSON.parse(body).url === shellPath(f.sharedFilter));
  assert.equal(sharedAdds.length, 0);
  const sharedUpdate = calls.find(([method, endpoint, body]) => method === 'POST' && endpoint === '/filtering/set_url' && JSON.parse(body).url === shellPath(f.sharedFilter));
  assert.equal(sharedUpdate, undefined, 'shared filtering remains managed by its dedicated module update path');
  assert.equal(readFileSync(path.join(f.state, 'sources-applied.txt'), 'utf8'), feed + '\n');
});

test('removing a source from the module directory preserves its AdGuard Home subscription mapping', t => {
  const f = fixture(t, { sources: 'mode\tbalanced\n', oldApplied: feed + '\n' });
  const localFilter = path.join(f.agh, 'bin', 'userfilters', `adblock-pro-source-${createHash('sha256').update(feed).digest('hex')}.txt`);
  f.env.STATUS_URL = shellPath(localFilter);
  const result = f.run();
  assert.equal(result.status, 0, result.stderr + result.stdout);
  const calls = readFileSync(f.calls, 'utf8');
  assert.doesNotMatch(calls, /POST\t\/filtering\/remove_url/);
  assert.equal(readFileSync(path.join(f.state, 'sources-applied.txt'), 'utf8'), feed + '\n');
});

for (const local of [false, true]) test(`edited source ${local ? 'replaces module local' : 'preserves AdGuard Home direct'} old subscriptions`, t => {
  const old = 'https://old.example/list.txt';
  const replacement = feed;
  const hash = createHash('sha256').update(old).digest('hex');
  const f = fixture(t, {
    sources: 'mode\tbalanced\nsource\tcustom\tExample Feed\t' + replacement + '\tenabled\tconfigured\tremovable\n',
    oldApplied: old + '\n', pendingAdd: replacement + '\n', statusUrl: local ? shellPath(path.join('old-local-filter.txt')) : old,
  });
  f.env.STATUS_NEW_URL = shellPath(path.join(f.agh, 'bin', 'userfilters', `adblock-pro-source-${createHash('sha256').update(replacement).digest('hex')}.txt`));
  // The local source URL is the canonical hash path, matching source_file().
  if (local) {
    const exactLocalPath = path.join(f.agh, 'bin', 'userfilters', `adblock-pro-source-${hash}.txt`);
    writeFileSync(exactLocalPath, '||old.example^\n');
    f.env.STATUS_URL = shellPath(exactLocalPath);
  }
  writeFileSync(path.join(f.state, 'sources-pending-replace.tsv'), `${old}\t${replacement}\n`);
  const result = f.run();
  assert.equal(result.status, 0, result.stderr + result.stdout);
  const calls = readFileSync(f.calls, 'utf8');
  const setLine = calls.split('\n').find(line => line.startsWith('POST\t/filtering/set_url\t'));
  assert.ok(setLine, 'replacement is refreshed before old-source handling');
  const removeLines = calls.split('\n').filter(line => line.startsWith('POST\t/filtering/remove_url\t'));
  if (local) {
    assert.equal(removeLines.length, 1, calls + '\nstatus=' + f.env.STATUS_URL);
    assert.equal(JSON.parse(removeLines[0].split('\t').slice(2).join('\t')).url, f.env.STATUS_URL);
    assert.equal(readFileSync(path.join(f.state, 'sources-applied.txt'), 'utf8'), replacement + '\n');
  } else {
    assert.equal(removeLines.length, 0);
    assert.match(result.stdout, /由 abp-dns 直接管理，保留原订阅/);
    assert.equal(readFileSync(path.join(f.state, 'sources-applied.txt'), 'utf8'), [old, replacement].sort().join('\n') + '\n');
  }
  assert.equal(readFileSync(path.join(f.state, 'sources-pending-replace.tsv'), 'utf8'), '');
});

test('failed old-subscription removal preserves replacement state and retries successfully', t => {
  const old = 'https://old.example/list.txt';
  const replacement = feed;
  const f = fixture(t, { oldApplied: old + '\n', pendingAdd: replacement + '\n', failRemove: true });
  f.env.STATUS_NEW_URL = shellPath(path.join(f.agh, 'bin', 'userfilters', `adblock-pro-source-${createHash('sha256').update(replacement).digest('hex')}.txt`));
  const oldFilter = path.join(f.agh, 'bin', 'userfilters', `adblock-pro-source-${createHash('sha256').update(old).digest('hex')}.txt`);
  writeFileSync(oldFilter, '||old.example^\n');
  f.env.STATUS_URL = shellPath(oldFilter);
  writeFileSync(path.join(f.state, 'sources-pending-replace.tsv'), `${old}\t${replacement}\n`);
  const failed = f.run();
  assert.notEqual(failed.status, 0);
  assert.match(readFileSync(f.calls, 'utf8'), /POST\t\/filtering\/set_url/);
  assert.match(readFileSync(f.calls, 'utf8'), /POST\t\/filtering\/remove_url/);
  assert.equal(readFileSync(path.join(f.state, 'sources-pending-replace.tsv'), 'utf8'), `${old}\t${replacement}\n`);
  assert.equal(readFileSync(path.join(f.state, 'sources-applied.txt'), 'utf8'), old + '\n');
  f.env.FAIL_REMOVE = '0';
  const retried = f.run();
  assert.equal(retried.status, 0, retried.stderr + retried.stdout);
  assert.equal(readFileSync(path.join(f.state, 'sources-pending-replace.tsv'), 'utf8'), '');
  assert.equal(readFileSync(path.join(f.state, 'sources-applied.txt'), 'utf8'), replacement + '\n');
});

test('edited source does not remove an old subscription absent from module state', t => {
  const old = 'https://user-owned.example/list.txt';
  const f = fixture(t, { pendingAdd: feed + '\n', statusUrl: old });
  f.env.STATUS_NEW_URL = shellPath(path.join(f.agh, 'bin', 'userfilters', `adblock-pro-source-${createHash('sha256').update(feed).digest('hex')}.txt`));
  writeFileSync(path.join(f.state, 'sources-pending-replace.tsv'), `${old}\t${feed}\n`);
  const result = f.run();
  assert.equal(result.status, 0, result.stderr + result.stdout);
  assert.doesNotMatch(readFileSync(f.calls, 'utf8'), /POST\t\/filtering\/remove_url/);
  assert.equal(readFileSync(path.join(f.state, 'sources-pending-replace.tsv'), 'utf8'), '');
});

test('a same-URL replacement record is cleared without deleting the existing subscription', t => {
  const f = fixture(t, { oldApplied: feed + '\n', pendingAdd: feed + '\n' });
  const localFilter = path.join(f.agh, 'bin', 'userfilters', `adblock-pro-source-${createHash('sha256').update(feed).digest('hex')}.txt`);
  writeFileSync(localFilter, '||existing.example^\n');
  f.env.STATUS_URL = shellPath(localFilter);
  writeFileSync(path.join(f.state, 'sources-pending-replace.tsv'), `${feed}\t${feed}\n`);
  const result = f.run();
  assert.equal(result.status, 0, result.stderr + result.stdout);
  assert.doesNotMatch(readFileSync(f.calls, 'utf8'), /POST\t\/filtering\/remove_url/);
  assert.equal(readFileSync(path.join(f.state, 'sources-applied.txt'), 'utf8'), feed + '\n');
  assert.equal(readFileSync(path.join(f.state, 'sources-pending-replace.tsv'), 'utf8'), '');
});

test('an inactive replacement keeps the old local subscription and retries later', t => {
  const old = 'https://old.example/list.txt';
  const f = fixture(t, { oldApplied: old + '\n', pendingAdd: feed + '\n' });
  f.env.STATUS_NEW_URL = shellPath(path.join(f.agh, 'bin', 'userfilters', `adblock-pro-source-${createHash('sha256').update(feed).digest('hex')}.txt`));
  const oldFilter = path.join(f.agh, 'bin', 'userfilters', `adblock-pro-source-${createHash('sha256').update(old).digest('hex')}.txt`);
  writeFileSync(oldFilter, '||old.example^\n');
  f.env.STATUS_URL = shellPath(oldFilter);
  f.env.STATUS_NEW_ENABLED = 'false';
  f.env.STATUS_NEW_ENABLED = 'false';
  writeFileSync(path.join(f.state, 'sources-pending-replace.tsv'), `${old}\t${feed}\n`);
  const inactive = f.run();
  assert.equal(inactive.status, 0, inactive.stderr + inactive.stdout);
  assert.doesNotMatch(readFileSync(f.calls, 'utf8'), /POST\t\/filtering\/remove_url/);
  assert.equal(readFileSync(path.join(f.state, 'sources-pending-replace.tsv'), 'utf8'), `${old}\t${feed}\n`);
  f.env.STATUS_NEW_ENABLED = 'true';
  const active = f.run();
  assert.equal(active.status, 0, active.stderr + active.stdout);
  assert.equal(readFileSync(path.join(f.state, 'sources-pending-replace.tsv'), 'utf8'), '');
});

test('explicit removal verifies the exact URL and leaves a similarly prefixed subscription intact', t => {
  const f = fixture(t, { sources: 'mode\tbalanced\n', pendingAdd: '', statusUrl: feed + '-other' });
  const script = readFileSync(f.script, 'utf8').replace(/\nsync_sources$/, `\npost_remove_source '${feed}' block`);
  writeFileSync(f.script, script);
  const result = f.run();
  assert.equal(result.status, 0, result.stderr + result.stdout);
  const calls = readFileSync(f.calls, 'utf8');
  const removeCall = calls.split('\n').find(line => line.startsWith('POST\t/filtering/remove_url\t'));
  assert.ok(removeCall);
  assert.deepEqual(JSON.parse(removeCall.split('\t').slice(2).join('\t')), { url: feed, whitelist: false });
  assert.match(calls, /GET\t\/filtering\/status/);
});

test('sync_sources retries AGH removal for sources-pending-remove.txt and clears tombstone under held update.lock once both layers succeed', t => {
  const f = fixture(t, {
    sources: `mode\tbalanced\nsource\tcustom\tDeleted\t${feed}\tenabled\tconfigured\tremovable\n`,
    pendingAdd: `${feed}\n`,
    failRemove: true,
  });
  const localFilter = path.join(f.agh, 'bin', 'userfilters', `adblock-pro-source-${createHash('sha256').update(feed).digest('hex')}.txt`);
  f.env.STATUS_URL = localFilter.replace(/\\/g, '/');
  writeFileSync(path.join(f.state, 'sources-pending-remove.txt'), `${feed}\n`);
  const first = f.run();
  assert.equal(first.status, 0, first.stderr + first.stdout);
  const firstCalls = readFileSync(f.calls, 'utf8');
  assert.match(firstCalls, /POST\t\/filtering\/remove_url/);
  assert.doesNotMatch(firstCalls, /POST\t\/filtering\/add_url/);
  assert.equal(readFileSync(path.join(f.state, 'sources-pending-remove.txt'), 'utf8'), `${feed}\n`);

  // Second run: AGH removal succeeds, but mock webui-config.sh rejects remove-source -> tombstone must stay.
  f.env.FAIL_REMOVE = '0';
  const second = f.run();
  assert.equal(second.status, 0, second.stderr + second.stdout);
  assert.equal(readFileSync(path.join(f.state, 'sources-pending-remove.txt'), 'utf8'), `${feed}\n`);

  // Third run: mock webui-config.sh enforces ABP_CONFIG_LOCKED=1 (simulating held update.lock) and clears tombstone.
  const configPath = path.join(path.dirname(f.script), 'module', 'webui-config.sh');
  const tombstonePath = path.join(f.state, 'sources-pending-remove.txt');
  writeFileSync(configPath, [
    '#!/bin/sh',
    'if [ "$1" = list-sources ]; then cat "$SOURCE_LIST"; exit 0; fi',
    'if [ "$1" = remove-source ]; then',
    '  [ "${ABP_CONFIG_LOCKED:-0}" = 1 ] || { echo "lock conflict" >&2; exit 1; }',
    `  : > '${tombstonePath.replace(/\\/g, '/')}'`,
    '  exit 0',
    'fi',
    'exit 1',
  ].join('\n'));
  chmodSync(configPath, 0o755);
  const third = f.run();
  assert.equal(third.status, 0, third.stderr + third.stdout);
  assert.equal(readFileSync(tombstonePath, 'utf8'), '');
});

test('sync_sources registers rewrite hosts subscriptions with kind=rewrite', t => {
  const hostsFeed = 'https://hosts.example/github.txt';
  const f = fixture(t, {
    sources: `mode\tbalanced\nsource\tcustom\tGitHub Hosts\t${hostsFeed}\tenabled\tconfigured\tremovable\trewrite\n`,
    pendingAdd: `${hostsFeed}\n`,
  });
  const res = f.run();
  assert.equal(res.status, 0, res.stderr + res.stdout);
  const calls = readFileSync(f.calls, 'utf8');
  assert.match(calls, /POST\t\/filtering\/add_url\t.*"kind":"rewrite"/);
  assert.match(calls, /"whitelist":false/);
});

test('update_rules refreshes all list kinds while sync_shared_rules keeps block-only refresh', t => {
  const f = fixture(t, { sources: 'mode\tbalanced\n', pendingAdd: '' });
  const ruleStore = path.join(f.state, 'fake-rule-store.sh');
  writeFileSync(ruleStore, '#!/bin/sh\nexit 0\n');
  const sharedSection = bindhosts.slice(bindhosts.indexOf('sync_shared_rules() {'), bindhosts.indexOf('\nsync_personal_filter() {'));
  const updateSection = bindhosts.slice(bindhosts.indexOf('update_rules() {'), bindhosts.indexOf('\nauto_update_rules() {'));
  const wrapper = readFileSync(f.script, 'utf8').replace(/\nsync_sources$/, '\n' + [
    'api() { printf "%s\\t%s\\t%s\\t%s\\n" "$1" "$2" "$3" "$4" >> "$API_CALLS"; case "$1 $2" in "GET /status") printf "{}\\n";; "GET /filtering/status") printf "{\\"filters\\":[],\\"whitelist_filters\\":[],\\"rewrite_filters\\":[]}\\n";; "POST /filtering/refresh") printf "{\\"updated\\":0}\\n";; *) return 0;; esac; }',
    'save_snapshot() { return 0; }',
    'ensure_shared_filter() { return 0; }',
    'sync_sources() { return 0; }',
    'sync_personal_filter() { return 0; }',
    'rules_count() { echo 1; }',
    'update_failed() { return 1; }',
    'RULE_STORE=' + shellPath(ruleStore),
    sharedSection,
    updateSection,
    'update_rules',
    'sync_shared_rules',
  ].join('\n'));
  writeFileSync(f.script, wrapper);
  const result = f.run();
  assert.equal(result.status, 0, result.stderr + result.stdout);
  const refreshCalls = readFileSync(f.calls, 'utf8')
    .trim()
    .split('\n')
    .filter(line => line.startsWith('POST\t/filtering/refresh\t'));
  assert.deepEqual(refreshCalls, [
    'POST\t/filtering/refresh\t{"kind":"all"}\t180',
    'POST\t/filtering/refresh\t{"whitelist":false}\t30',
  ]);
});
