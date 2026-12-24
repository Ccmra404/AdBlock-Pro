import test from 'node:test';
import assert from 'node:assert/strict';
import {
  readFileSync, writeFileSync, mkdirSync, chmodSync, existsSync, readdirSync, statSync,
} from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { rootFixture, shellPath, nativePath } from './shell-fixture.mjs';

const noticeSource = readFileSync(new URL('../scripts/notice.sh', import.meta.url), 'utf8');
const diagSource = readFileSync(new URL('../scripts/diag-export.sh', import.meta.url), 'utf8');
const iso = seconds => new Date(seconds * 1000).toISOString().replace(/\.\d{3}Z$/, 'Z');

// ---------------------------------------------------------------- notice ----

function jsonOut(text) {
  const line = String(text).trim().split('\n').filter(Boolean).pop() || '';
  return JSON.parse(line);
}

function noticeFixture(t) {
  const f = rootFixture(t);
  f.addBusybox('Magisk');
  const dir = f.dir;
  const runtime = path.join(dir, 'runtime');
  const bin = path.join(dir, 'mock-bin');
  mkdirSync(path.join(runtime, 'scripts'), { recursive: true });
  mkdirSync(bin);
  const entry = path.join(dir, 'scripts/notice.sh');
  writeFileSync(entry, noticeSource);
  const settings = path.join(runtime, 'settings.conf');
  writeFileSync(settings, 'enable_iptables=true\n');
  const moduleProp = path.join(dir, 'module.prop');
  writeFileSync(moduleProp, 'id=bindhosts_personal\nversion=v0.15.0\nversionCode=65\n');
  const trace = path.join(dir, 'curl-args.txt');
  const payload = path.join(dir, 'remote.json');
  const curl = path.join(bin, 'curl');
  writeFileSync(curl, `#!/bin/sh
printf '%s\\n' "$*" >> "$CURL_TRACE"
[ "\${CURL_EXIT:-0}" = 0 ] || exit "\${CURL_EXIT}"
out=''
while [ $# -gt 0 ]; do
  case "$1" in --output) shift; out=$1 ;; esac
  shift
done
[ -n "$out" ] || exit 2
cp "$CURL_PAYLOAD" "$out"
`);
  chmodSync(curl, 0o755);
  return {
    dir,
    runtime,
    settings: text => writeFileSync(settings, text),
    payload: text => writeFileSync(payload, text),
    dismissed: text => {
      mkdirSync(path.join(runtime, 'notice'), { recursive: true });
      writeFileSync(path.join(runtime, 'notice', 'dismissed'), text);
    },
    calls() {
      return existsSync(trace)
        ? readFileSync(trace, 'utf8').split('\n').filter(Boolean)
        : [];
    },
    run(args = ['list'], extra = {}) {
      const r = spawnSync('bash', [shellPath(entry), ...args], {
        encoding: 'utf8',
        timeout: 30000,
        env: {
          ...f.env('Magisk'),
          PATH: bin + path.delimiter + process.env.PATH,
          ABP_AGH_DIR: shellPath(runtime),
          ABP_SETTINGS_FILE: shellPath(settings),
          ABP_MODULE_PROP: shellPath(moduleProp),
          ABP_NOTICE_URL: 'https://notice.invalid/notice.json',
          ABP_NOTICE_NOW: '1800000000',
          CURL: shellPath(curl),
          CURL_TRACE: shellPath(trace),
          CURL_PAYLOAD: shellPath(payload),
          ...extra,
        },
      });
      return { ...r, ids: r.status === 0 ? jsonOut(r.stdout).notices.map(n => n.id) : [] };
    },
  };
}

function payload(notices, schema = 1) {
  return JSON.stringify({ schema_version: schema, notices });
}

const NOW = 1800000000;

test('docs/notice.json and the example document follow schema_version 1', () => {
  const empty = JSON.parse(readFileSync(new URL('../docs/notice.json', import.meta.url), 'utf8'));
  const example = JSON.parse(readFileSync(new URL('../docs/notice.example.json', import.meta.url), 'utf8'));
  const validate = (doc, file) => {
    assert.equal(doc.schema_version, 1, file + ': schema_version');
    assert.ok(Array.isArray(doc.notices), file + ': notices array');
    const ids = new Set();
    for (const item of doc.notices) {
      assert.match(item.id, /^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/, file + ': id');
      assert.ok(!ids.has(item.id), file + ': duplicate id ' + item.id);
      ids.add(item.id);
      assert.match(item.type, /^(maintenance|poll)$/, file + ': type');
      assert.equal(typeof item.title, 'string', file + ': title');
      assert.ok(item.title.length > 0 && item.title.length <= 120, file + ': title length');
      if ('body' in item) assert.ok(item.body.length <= 1000, file + ': body length');
      if ('url' in item) assert.match(item.url, /^https?:\/\/\S+$/, file + ': url');
      if ('priority' in item) assert.match(item.priority, /^(high|normal)$/, file + ': priority');
      for (const key of ['min_version_code', 'max_version_code']) {
        if (key in item) assert.ok(Number.isInteger(item[key]), file + ': ' + key);
      }
      if ('expires_at' in item) assert.match(item.expires_at, /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$/, file + ': expires_at');
    }
  };
  validate(empty, 'notice.json');
  validate(example, 'notice.example.json');
  assert.ok(empty.notices.length <= 3, 'published notice.json stays within the three-item UI queue cap');
});

test('notice.sh keeps notices valid for this version and drops the rest', t => {
  const f = noticeFixture(t);
  f.payload(payload([
    { id: 'keep-plain', type: 'maintenance', title: '普通通知' },
    { id: 'keep-bounds', type: 'poll', title: '范围通知', min_version_code: 60, max_version_code: 70, priority: 'high' },
    { id: 'keep-future', type: 'maintenance', title: '未过期通知', expires_at: iso(NOW + 86400), url: 'https://example.invalid/a' },
    { id: 'skip-old', type: 'maintenance', title: '版本过新', min_version_code: 66 },
    { id: 'skip-new', type: 'maintenance', title: '版本过旧', max_version_code: 64 },
    { id: 'skip-expired', type: 'maintenance', title: '已过期', expires_at: iso(NOW - 60) },
    { id: 'skip-type', type: 'advertisement', title: '非法类型' },
    { id: 'skip-url', type: 'poll', title: '非法链接', url: 'javascript:alert(1)' },
    { id: 'skip id', type: 'poll', title: '非法 id' },
  ]));
  const result = f.run();
  assert.equal(result.status, 0, result.stderr);
  assert.deepEqual(result.ids.sort(), ['keep-bounds', 'keep-future', 'keep-plain']);
  const doc = jsonOut(result.stdout);
  assert.equal(doc.notices.find(item => item.id === 'keep-bounds').priority, 'high');
  assert.equal(doc.notices.find(item => item.id === 'keep-plain').priority, 'normal', 'an absent priority defaults to normal');
  assert.equal(f.calls().length, 1);
  assert.match(f.calls()[0], /-A AdBlock-Pro-notice\/1/);
  assert.doesNotMatch(f.calls()[0], /-H |cookie|--user|serial|android_id|device/i);
});

test('notice.sh caps the unread queue at three and normalises unknown priorities', t => {
  const f = noticeFixture(t);
  f.payload(payload([
    { id: 'q0', type: 'maintenance', title: '公告 0' },
    { id: 'q1', type: 'poll', title: '公告 1', priority: 'high' },
    { id: 'q2', type: 'poll', title: '公告 2', priority: 'urgent' },
    { id: 'q3', type: 'maintenance', title: '公告 3' },
    { id: 'q4', type: 'maintenance', title: '公告 4' },
  ]));
  const result = f.run();
  assert.equal(result.status, 0, result.stderr);
  const doc = jsonOut(result.stdout);
  assert.deepEqual(doc.notices.map(item => item.id), ['q0', 'q1', 'q2']);
  assert.deepEqual(doc.notices.map(item => item.priority), ['normal', 'high', 'normal']);
});

test('notice.sh respects dismissed ids and the notice_enabled switch', t => {
  const f = noticeFixture(t);
  f.payload(payload([
    { id: 'keep-plain', type: 'maintenance', title: '普通通知' },
    { id: 'hide-me', type: 'poll', title: '已关闭通知' },
  ]));
  f.dismissed('hide-me\n');
  assert.deepEqual(f.run().ids, ['keep-plain']);

  f.settings('enable_iptables=true\nnotice_enabled=off\n');
  const before = f.calls().length;
  const off = f.run(['refresh']);
  assert.equal(off.status, 0, off.stderr);
  assert.deepEqual(off.ids, []);
  assert.equal(f.calls().length, before, 'disabled channel must not touch the network');
});

test('notice.sh dismiss records the id and hides it immediately', t => {
  const f = noticeFixture(t);
  f.payload(payload([{ id: 'dismissable', type: 'poll', title: '可关闭' }]));
  const r = f.run(['dismiss', 'dismissable']);
  assert.equal(r.status, 0, r.stderr);
  assert.deepEqual(r.ids, []);
  assert.equal(readFileSync(path.join(f.runtime, 'notice', 'dismissed'), 'utf8').trim(), 'dismissable');
});

test('notice.sh caches for the TTL and refreshes afterwards', t => {
  const f = noticeFixture(t);
  f.payload(payload([{ id: 'keep-plain', type: 'maintenance', title: '普通通知' }]));
  assert.deepEqual(f.run().ids, ['keep-plain']);
  assert.deepEqual(f.run().ids, ['keep-plain']);
  assert.equal(f.calls().length, 1, 'fresh cache must not refetch');
  assert.deepEqual(f.run(['list'], { ABP_NOTICE_NOW: String(NOW + 21601) }).ids, ['keep-plain']);
  assert.equal(f.calls().length, 2, 'expired cache must refetch');
});

test('notice.sh fails silently offline and keeps the last good cache', t => {
  const f = noticeFixture(t);
  const offline = f.run(['list'], { CURL_EXIT: '28' });
  assert.equal(offline.status, 0, offline.stderr);
  assert.deepEqual(offline.ids, []);
  assert.doesNotMatch(offline.stderr, /AdBlock Pro/);

  f.payload(payload([{ id: 'keep-plain', type: 'maintenance', title: '普通通知' }]));
  assert.deepEqual(f.run().ids, ['keep-plain']);
  const stale = f.run(['refresh'], { CURL_EXIT: '28', ABP_NOTICE_NOW: String(NOW + 90000) });
  assert.equal(stale.status, 0, stale.stderr);
  assert.deepEqual(stale.ids, ['keep-plain'], 'a failed refresh keeps the cached document');
});

test('notice.sh discards corrupt or unsupported documents', t => {
  const f = noticeFixture(t);
  f.payload('{"schema_version":1,"notices":[{');
  assert.deepEqual(f.run().ids, []);

  f.payload(payload([{ id: 'keep-plain', type: 'maintenance', title: '普通通知' }], 2));
  assert.deepEqual(f.run(['refresh']).ids, [], 'schema_version 2 is not accepted');

  f.payload(payload([{ id: 'keep-plain', type: 'maintenance', title: '普通通知' }]));
  const ok = f.run(['refresh']);
  assert.equal(ok.status, 0, ok.stderr);
  assert.deepEqual(ok.ids, ['keep-plain']);
});

test('notice.sh preserves newlines in body and falls back to jsDelivr mirrors when raw GitHub fails', t => {
  const f = noticeFixture(t);
  f.payload(payload([
    { id: 'multi-line', type: 'poll', title: '投票', body: '第一行\n第二行\t含制表符', priority: 'high' },
  ]));
  const r = f.run(['refresh']);
  assert.equal(r.status, 0, r.stderr);
  const doc = jsonOut(r.stdout);
  assert.equal(doc.notices[0].body, '第一行\n第二行 含制表符');

  // Override mock curl to fail raw.githubusercontent.com and succeed on cdn.jsdelivr.net
  const mirrorCurl = path.join(f.dir, 'mock-bin', 'curl-mirror');
  writeFileSync(mirrorCurl, `#!/bin/sh
printf '%s\\n' "$*" >> "$CURL_TRACE"
out=''
url=''
while [ $# -gt 0 ]; do
  case "$1" in
    --output) shift; out=$1 ;;
    https://*) url=$1 ;;
  esac
  shift
done
case "$url" in
  https://raw.githubusercontent.com/*) exit 28 ;;
esac
[ -n "$out" ] || exit 2
cp "$CURL_PAYLOAD" "$out"
`);
  chmodSync(mirrorCurl, 0o755);
  const mr = f.run(['refresh'], { ABP_NOTICE_URL: '', CURL: shellPath(mirrorCurl) });
  assert.equal(mr.status, 0, mr.stderr);
  assert.deepEqual(mr.ids, ['multi-line']);
  const mirrorCalls = f.calls().slice(-2);
  assert.match(mirrorCalls[0], /raw\.githubusercontent\.com\/Ccmra404\/AdBlock-Pro\/main\/docs\/notice\.json/);
  assert.match(mirrorCalls[1], /cdn\.jsdelivr\.net\/gh\/Ccmra404\/AdBlock-Pro@main\/docs\/notice\.json/);
});

test('notice.sh history retains dismissed notices with read flags while hiding expired ones', t => {
  const f = noticeFixture(t);
  f.payload(payload([
    { id: 'unread-1', type: 'poll', title: '未读投票', priority: 'high' },
    { id: 'read-1', type: 'maintenance', title: '已读维护' },
    { id: 'expired-1', type: 'maintenance', title: '已过期', expires_at: iso(NOW - 10) },
  ]));
  f.dismissed('read-1\n');
  assert.deepEqual(f.run(['list']).ids, ['unread-1']);
  const hist = f.run(['history']);
  assert.equal(hist.status, 0, hist.stderr);
  const items = jsonOut(hist.stdout).notices;
  assert.deepEqual(items.map(i => [i.id, i.read]), [['unread-1', false], ['read-1', true]]);
});

// ------------------------------------------------------------ diagnostics ----

function diagFixture(t) {
  const f = rootFixture(t);
  f.addBusybox('Magisk');
  const dir = f.dir;
  const agh = path.join(dir, 'agh');
  const state = path.join(dir, 'state');
  const out = path.join(dir, 'out');
  const tmp = path.join(dir, 'tmp');
  const proc = path.join(dir, 'proc');
  const bin = path.join(dir, 'mock-bin');
  mkdirSync(path.join(agh, 'bin', 'data'), { recursive: true });
  mkdirSync(path.join(agh, 'scripts'), { recursive: true });
  mkdirSync(state, { recursive: true });
  mkdirSync(tmp, { recursive: true });
  mkdirSync(proc, { recursive: true });
  mkdirSync(bin, { recursive: true });
  mkdirSync(out);
  const entry = path.join(dir, 'scripts/diag-export.sh');
  writeFileSync(entry, diagSource);

  const secrets = {
    adminAuth: 'ADMINAUTH-SECRET-9f8e7d',
    aiKey: 'sk-fake-AIKEY-49f2-zz',
    querylog: 'QUERYLOG-LEAK.example.com',
    blacklist: 'BLACKLIST-LEAK.example.org',
    whitelist: 'WHITELIST-LEAK.example.net',
    ssid: 'HomeNet-Secret-42',
    comment: 'fake-comment-secret',
    token: 'fake-log-token-123',
  };

  const settings = path.join(agh, 'settings.conf');
  writeFileSync(settings, [
    '# fake settings for the export test',
    'enable_iptables=true',
    'block_ipv6_dns=false',
    'enable_ipv6_dns=false',
    'block_dot_853=off',
    'redir_port=5591',
    'startup_timeout=120',
    'boot_start_delay=8',
    'boot_network_wait=20',
    'adg_user=root',
    'adg_group=net_raw',
    'ignore_dest_list=""',
    'ignore_src_list=""',
    'timezone="Asia/Shanghai"',
    'ai_api_key=' + secrets.aiKey,
    'trusted_wifi_ssids="' + secrets.ssid + ',OtherNetwork"',
    '# password: ' + secrets.comment,
    'unknown_future_key=' + secrets.token,
    '',
  ].join('\n'));

  writeFileSync(path.join(agh, 'admin.auth'), 'admin:' + secrets.adminAuth + '\n');
  writeFileSync(path.join(agh, 'abp-dns.json'), '{"auth":"' + secrets.adminAuth + '"}\n');
  writeFileSync(path.join(agh, 'bin/data/querylog.json'), '{"entries":[{"qname":"' + secrets.querylog + '"}]}\n');
  writeFileSync(path.join(state, 'blacklist.txt'), secrets.blacklist + '\n');
  writeFileSync(path.join(state, 'whitelist.txt'), secrets.whitelist + '\n');
  writeFileSync(path.join(state, 'dns-takeover'), 'on\n');

  const logLines = ['banner TOP-LINE that must be truncated away'];
  for (let i = 1; i <= 400; i++) logLines.push(`2026-12-12 10:00:00 service entry ${i}`);
  logLines.push(
    `2026-12-12 10:00:01 connected to Wi-Fi SSID: "${secrets.ssid}"`,
    `2026-12-12 10:00:02 wifi_ssid=${secrets.ssid}`,
    '2026-12-12 10:00:03 Authorization: Basic QWRtaW46QWRtaW5BVVRILVNFQ1JFVA==',
    `2026-12-12 10:00:04 ai_api_key=${secrets.aiKey}`,
    `2026-12-12 10:00:05 token: ${secrets.token}`,
    '2026-12-12 10:00:06 fetch https://example.invalid/very/long/path/aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa.txt ok',
    'LAST-LOG-LINE',
  );
  writeFileSync(path.join(agh, 'bin.log'), logLines.join('\n') + '\n');
  writeFileSync(path.join(agh, 'service.log'), 'service log without secrets\n');

  writeFileSync(path.join(agh, 'scripts/iptables.sh'), [
    '#!/bin/sh',
    'case "$1" in',
    '  diagnose-ipv4) printf "diag_ipv4_iptables_backend=nf_tables\\ndiag_ipv4_output_position=first\\n" ;;',
    '  diagnose-ipv6) printf "diag_ipv6_mode=disabled\\ndiag_ipv6_redirect=absent\\n" ;;',
    'esac',
    '',
  ].join('\n'));
  writeFileSync(path.join(agh, 'scripts/network-diagnostics.sh'),
    '#!/bin/sh\nprintf "diag_private_dns=off\\ndiag_vpn=not_detected\\n"\n');

  const moduleProp = path.join(dir, 'module.prop');
  writeFileSync(moduleProp, 'id=bindhosts_personal\nversion=v0.15.0\nversionCode=77\n');

  const getprop = path.join(bin, 'getprop');
  writeFileSync(getprop, '#!/bin/sh\ncase "$1" in\n  ro.product.model) echo Pixel-Test ;;\n  *) echo "" ;;\nesac\n');
  chmodSync(getprop, 0o755);

  let archives = () => readdirSync(out).filter(name => /^adblock-pro-diag-/.test(name));

  return {
    dir, agh, state, out, tmp, entry, secrets, logLines,
    archives,
    run(args = [], extra = {}) {
      return spawnSync('bash', [shellPath(entry), ...args], {
        encoding: 'utf8',
        timeout: 120000,
        env: {
          ...f.env('Magisk'),
          PATH: bin + path.delimiter + process.env.PATH,
          ABP_AGH_DIR: shellPath(agh),
          ABP_STATE_DIR: shellPath(state),
          ABP_SETTINGS_FILE: shellPath(settings),
          ABP_MODULE_PROP: shellPath(moduleProp),
          ABP_DIAG_OUT_DIR: shellPath(out),
          ABP_DIAG_TMP_DIR: shellPath(tmp),
          ABP_PROC_ROOT: shellPath(proc),
          ABP_DIAG_NOW: '20261212-101112',
          ...extra,
        },
      });
    },
  };
}

function extract(archive, dest) {
  mkdirSync(dest, { recursive: true });
  const r = archive.endsWith('.zip')
    ? spawnSync('unzip', ['-qq', '-o', shellPath(archive), '-d', shellPath(dest)], { encoding: 'utf8' })
    : spawnSync('tar', ['-xzf', shellPath(archive), '-C', shellPath(dest)], { encoding: 'utf8' });
  assert.equal(r.status, 0, r.stderr || 'cannot extract ' + archive);
}

function collectFiles(dir, base = dir, found = []) {
  for (const name of readdirSync(dir)) {
    const full = path.join(dir, name);
    if (statSync(full).isDirectory()) collectFiles(full, base, found);
    else found.push({ name: path.relative(base, full).replaceAll('\\', '/'), text: readFileSync(full, 'utf8') });
  }
  return found;
}

function assertNoSecrets(bundle, secrets) {
  const text = bundle.map(f => f.text).join('\n');
  const names = bundle.map(f => f.name).join('\n');
  for (const [label, secret] of Object.entries(secrets)) {
    assert.ok(!text.includes(secret), `bundle leaked ${label}`);
    assert.ok(!names.includes(secret), `bundle file name leaked ${label}`);
  }
  for (const name of bundle.map(f => f.name)) {
    assert.doesNotMatch(name, /(^|\/)(admin\.auth|AdGuardHome\.yaml|abp-dns\.json|querylog[^/]*|blacklist\.txt|whitelist\.txt)$/,
      'bundled forbidden file ' + name);
  }
}

for (const archiver of ['auto', 'tar']) {
  test(`diag-export.sh exports a sanitized ${archiver} bundle`, t => {
    const f = diagFixture(t);
    const r = f.run([], { ABP_DIAG_ARCHIVER: archiver });
    assert.equal(r.status, 0, r.stderr);
    const archive = r.stdout.trim().split('\n').pop();
    assert.ok(existsSync(nativePath(archive)), 'archive exists: ' + archive);
    assert.match(path.basename(archive), /^adblock-pro-diag-20261212-101112(-\d+)?\.(zip|tar\.gz)$/);
    if (archiver === 'tar') assert.match(archive, /\.tar\.gz$/);

    const dest = path.join(f.dir, 'extracted-' + archiver);
    extract(archive, dest);
    const bundle = collectFiles(dest);
    assertNoSecrets(bundle, f.secrets);

    const byName = Object.fromEntries(bundle.map(file => [path.basename(file.name), file.text]));
    assert.match(byName['system.txt'], /device_model=Pixel-Test/);
    assert.match(byName['system.txt'], /root_family=Magisk/);
    assert.match(byName['system.txt'], /module_version_code=77/);
    assert.match(byName['settings.conf'], /^enable_iptables=true$/m);
    assert.match(byName['settings.conf'], /^redir_port=5591$/m);
    assert.match(byName['settings.conf'], /# \d+ key\(s\) omitted/);
    assert.doesNotMatch(byName['settings.conf'], /ai_api_key|trusted_wifi|unknown_future_key/);

    const status = JSON.parse(byName['abp-dns-status.json']);
    assert.equal(status.engine, 'abp-dns');
    assert.equal(status.running, false);
    assert.equal(status.pid, null);
    assert.equal(status.auth_file_present, true);
    assert.equal(status.config_present, true, 'existence only; contents never read');
    assert.equal(status.takeover, 'on');

    assert.match(byName['iptables-summary.txt'], /diag_ipv4_iptables_backend=nf_tables/);
    assert.match(byName['iptables-summary.txt'], /diag_ipv6_mode=disabled/);
    assert.match(byName['network.txt'], /diag_private_dns=off/);
    assert.match(byName['network.txt'], /diag_vpn=not_detected/);

    assert.match(byName['logs.txt'], /^LAST-LOG-LINE$/m, 'tail keeps the newest lines');
    assert.doesNotMatch(byName['logs.txt'], /TOP-LINE/, 'tail is bounded to the requested lines');
    assert.match(byName['logs.txt'], /\[redacted\]/);
    assert.match(byName['logs.txt'], /https:\/\/example\.invalid\/very\/long\/path\/aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\.txt/,
      'ordinary URLs survive redaction');
    assert.doesNotMatch(byName['logs.txt'], /Authorization:\s*Basic/i);
  });
}

test('diag-export.sh reports sysfs tun_flags interfaces for VPN compatibility triage', t => {
  const f = diagFixture(t);
  const net = path.join(f.dir, 'sys-net');
  const interfaces = [
    ['v4-rmnet_data4', '0x1003', '0x1001'],
    ['Meta', '0x1091', '0x1001'],
    ['wlan0', '0x1003', undefined],
    ['broken0', undefined, 'not-hex'],
  ];
  for (const [name, flags, tunFlags] of interfaces) {
    mkdirSync(path.join(net, name), { recursive: true });
    if (flags !== undefined) writeFileSync(path.join(net, name, 'flags'), flags + '\n');
    if (tunFlags !== undefined) writeFileSync(path.join(net, name, 'tun_flags'), tunFlags + '\n');
  }
  const r = f.run(['--summary'], { ABP_SYS_CLASS_NET: shellPath(net) });
  assert.equal(r.status, 0, r.stderr);
  assert.ok(r.stdout.includes('tun_sysfs name=v4-rmnet_data4 flags=0x1003 tun_flags=0x1001'));
  assert.ok(r.stdout.includes('tun_sysfs name=Meta flags=0x1091 tun_flags=0x1001'));
  assert.ok(r.stdout.includes('tun_sysfs name=broken0 flags=unknown tun_flags=unknown'));
  assert.ok(!r.stdout.includes('tun_sysfs name=wlan0'), 'interfaces without tun_flags stay out of tun_sysfs');
  assert.ok(!r.stdout.includes('192.168.'), 'diagnostics must not expose addresses');
});

test('diag-export.sh aborts when the staged bundle still contains a secret', t => {
  const f = diagFixture(t);
  const leak = path.join(f.dir, 'leak.txt');
  writeFileSync(leak, 'Authorization: Basic QWRtaW46QWRtaW5BVVRILVNFQ1JFVA==\n');
  const r = f.run([], { ABP_DIAG_EXTRA_TEXT: shellPath(leak) });
  assert.equal(r.status, 3, 'pre-flight scan must refuse to package');
  assert.match(r.stderr, /诊断包已中止/);
  assert.deepEqual(f.archives(), [], 'no archive is left behind');
  assert.doesNotMatch(r.stderr, /QWRtaW46/, 'the offending value is never echoed');
});

test('diag-export.sh honours --output-dir and refuses a broken target', t => {
  const f = diagFixture(t);
  const target = path.join(f.dir, 'nested/downloads');
  const r = f.run(['--output-dir', target], { ABP_DIAG_ARCHIVER: 'tar' });
  assert.equal(r.status, 0, r.stderr);
  const archive = r.stdout.trim().split('\n').pop();
  assert.equal(path.dirname(archive), target);
  assert.ok(existsSync(archive));

  const bad = f.run([], { ABP_DIAG_ARCHIVER: 'tar', ABP_DIAG_OUT_DIR: path.join(f.entry, 'nope') });
  assert.notEqual(bad.status, 0, 'cannot create an output directory under a file');
});
