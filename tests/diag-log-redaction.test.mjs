import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, mkdirSync, existsSync, utimesSync } from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { rootFixture, shellPath, nativePath } from './shell-fixture.mjs';

// The diagnostic bundle must keep the log structure but never leak what the
// user browsed or the subscription token embedded in a filter URL.
const diagSource = readFileSync(new URL('../scripts/diag-export.sh', import.meta.url), 'utf8');

const SAMPLES = {
  qname: 'private-browsing-site.example',
  otherDomain: 'another-private-host.example',
  token: 'SUB-TOKEN-9f8e7d',
  password: 'hunter2pass',
  host: 'sub.secret-provider.example',
};

function fixture(t) {
  const f = rootFixture(t);
  f.addBusybox('Magisk');
  const dir = f.dir;
  const scripts = path.join(dir, 'scripts');
  const tmp = path.join(dir, 'tmp');
  const out = path.join(dir, 'out');
  const proc = path.join(dir, 'proc');
  const state = path.join(dir, 'state');
  for (const p of [scripts, tmp, out, proc, state, path.join(dir, 'bin', 'data')]) mkdirSync(p, { recursive: true });
  writeFileSync(path.join(scripts, 'diag-export.sh'), diagSource);
  writeFileSync(path.join(dir, 'settings.conf'), 'enable_iptables=true\ntrusted_wifi_ssids="HomeNet"\n');
  writeFileSync(path.join(dir, 'module.prop'), 'id=bindhosts_personal\nversion=v0.15.0\nversionCode=65\n');
  writeFileSync(path.join(dir, 'bin.log'), [
    '2026-12-12 10:00:05 blocked qname=' + SAMPLES.qname + ' type=A rule="||ads.example^" list=10007 cname=',
    '2026-12-12 10:00:06 fetcher: download https://' + SAMPLES.host + '/api/v1/client/subscribe?token=' + SAMPLES.token + ': unexpected status 502',
    '2026-12-12 10:00:07 fetcher: download https://user:' + SAMPLES.password + '@cdn.example/file.txt failed',
    '2026-12-12 10:00:08 resolved domain=' + SAMPLES.otherDomain + ' status=ok',
    '2026-12-12 10:00:09 engine started listen=127.0.0.1:5591',
    '2026-12-12 10:00:10 fetch https://lists.example/filters/ads.txt ok',
    '2026-12-12 10:00:11 subscription_url=https://node.example/api/v1/client/tokenabc failed',
    '2026-12-12 10:00:12 rule_source_url=https://src.example/rules/ads.txt timeout',
    '2026-12-12 10:00:13 mirrored registry https://lists.example/registry/ads.txt ok',
    '',
  ].join('\n'));
  writeFileSync(path.join(dir, 'service.log'), 'service started\n');

  const env = extra => ({
    ...f.env('Magisk'),
    ABP_AGH_DIR: shellPath(dir),
    ABP_DIAG_TMP_DIR: shellPath(tmp),
    ABP_DIAG_OUT_DIR: shellPath(out),
    ABP_DIAG_ARCHIVER: 'tar',
    ABP_DIAG_NOW: '20261212-101112',
    ABP_PROC_ROOT: shellPath(proc),
    ABP_SETTINGS_FILE: shellPath(path.join(dir, 'settings.conf')),
    ABP_STATE_DIR: shellPath(state),
    ABP_MODULE_PROP: shellPath(path.join(dir, 'module.prop')),
    ...extra,
  });
  return {
    dir, out,
    run(args = [], extra = {}) {
      return spawnSync('bash', [shellPath(path.join(scripts, 'diag-export.sh')), ...args],
        { encoding: 'utf8', timeout: 120000, env: env(extra) });
    },
    archiveOf(stdout) {
      const line = String(stdout || '').trim().split(/\r?\n/).filter(Boolean).pop() || '';
      return { path: line, native: nativePath(line) };
    },
  };
}

const member = archive => spawnSync('tar', ['-xOzf', archive], { encoding: 'utf8' });

test('log tails keep their structure while domains and subscription tokens are removed', t => {
  const f = fixture(t);
  const r = f.run();
  assert.equal(r.status, 0, r.stderr);
  const archive = f.archiveOf(r.stdout);
  assert.ok(existsSync(archive.native), 'archive exists: ' + archive.path);

  const dump = member(archive.path);
  assert.equal(dump.status, 0, dump.stderr);
  const text = dump.stdout;

  assert.ok(text.includes('qname=[redacted] type=A'), 'the label and the matched rule stay readable');
  assert.ok(text.includes('https://[redacted-host]/[redacted-path]'), 'a sensitive URL keeps only its scheme');
  assert.ok(!text.includes(SAMPLES.host), 'the per-user subscription host is gone');
  assert.ok(!text.includes('cdn.example'), 'a URL with embedded credentials is fully stripped');
  assert.ok(text.includes('domain=[redacted] status=ok'), 'the domain label keeps its shape');
  assert.ok(text.includes('engine started listen=127.0.0.1:5591'), 'unrelated diagnostics are untouched');
  assert.ok(text.includes('fetch https://lists.example/filters/ads.txt ok'),
    'a public list URL keeps its path: support still sees which resource failed');
  assert.ok(text.includes('subscription_url=https://[redacted-host]/[redacted-path]'),
    'an explicit subscription field loses host and path even without a query string');
  assert.ok(text.includes('rule_source_url=https://[redacted-host]/[redacted-path]'),
    'an explicit rule-source field is redacted');
  assert.ok(text.includes('mirrored registry https://lists.example/registry/ads.txt ok'),
    'a broad word such as registry must not trigger redaction (D7)');
  assert.ok(!text.includes('tokenabc'), 'the subscription path token never survives');

  const leaked = {
    qname: SAMPLES.qname, otherDomain: SAMPLES.otherDomain, token: SAMPLES.token,
    password: SAMPLES.password, host: SAMPLES.host,
  };
  for (const [label, secret] of Object.entries(leaked)) {
    assert.ok(!text.includes(secret), 'the bundle leaks ' + label);
  }
  assert.ok(!text.includes('?token='), 'no subscription query string survives');
});

test('the pre-flight scan aborts the export when a qname slips past redaction', t => {
  const f = fixture(t);
  const extra = path.join(f.dir, 'unredacted.txt');
  writeFileSync(extra, 'blocked qname=leaked-host.example type=A\n');
  const r = f.run([], { ABP_DIAG_EXTRA_TEXT: shellPath(extra) });
  assert.equal(r.status, 3, r.stderr);
  assert.match(r.stderr, /qname-value/);
});

test('the pre-flight scan aborts the export when a domain label slips past redaction', t => {
  const f = fixture(t);
  const extra = path.join(f.dir, 'unredacted-domain.txt');
  writeFileSync(extra, 'resolved domain=leaked-host.example status=ok\n');
  const r = f.run([], { ABP_DIAG_EXTRA_TEXT: shellPath(extra) });
  assert.equal(r.status, 3, r.stderr);
  assert.match(r.stderr, /domain-value/);
});

test('the pre-flight scan aborts the export when a domain label slips past redaction', t => {
  const f = fixture(t);
  const extra = path.join(f.dir, 'unredacted-domain.txt');
  writeFileSync(extra, 'resolved domain=leaked-host.example status=ok\n');
  const r = f.run([], { ABP_DIAG_EXTRA_TEXT: shellPath(extra) });
  assert.equal(r.status, 3, r.stderr);
  assert.match(r.stderr, /domain-value/);
});

test('the pre-flight scan aborts the export when a subscription field keeps its host', t => {
  const f = fixture(t);
  const extra = path.join(f.dir, 'unredacted-sub.txt');
  writeFileSync(extra, 'subscription_url=https://node.example/api/v1/client/abc timeout\n');
  const r = f.run([], { ABP_DIAG_EXTRA_TEXT: shellPath(extra) });
  assert.equal(r.status, 3, r.stderr);
  assert.match(r.stderr, /subscription-url/);
});

test('the pre-flight scan aborts the export when a URL query slips past redaction', t => {
  const f = fixture(t);
  const extra = path.join(f.dir, 'unredacted-url.txt');
  writeFileSync(extra, 'fetcher: download https://node.example/sub?id=12345\n');
  const r = f.run([], { ABP_DIAG_EXTRA_TEXT: shellPath(extra) });
  assert.equal(r.status, 3, r.stderr);
  assert.match(r.stderr, /url-query/);
});

// --------------------------------------------- --summary triage block ----

// Builds the exact "temporary root soft reboot" scene plus logs that contain
// every sensitive sample, so the summary can be asserted for both triage value
// and zero leakage in one shot.
function trixture(t) {
  const f = fixture(t);
  const d = f.dir;
  const lines = (prefix, from, to) => {
    const out = [];
    for (let i = from; i <= to; i++) out.push(`${prefix}-${i}`);
    return out;
  };

  writeFileSync(path.join(d, 'bin.log'), [
    ...lines('BIN-OLD', 1, 10),
    ...lines('BIN-LINE', 11, 40),
    'blocked qname=' + SAMPLES.qname + ' type=A',
    'resolved domain=' + SAMPLES.otherDomain + ' status=ok',
    'fetcher: download https://' + SAMPLES.host + '/api/v1/client/subscribe?token=' + SAMPLES.token + ' failed',
    'subscription_url=https://node.example/api/v1/client/tokenabc failed',
    'LONG-' + 'x'.repeat(400) + 'END-OF-LONG',
    'LAST-BIN-LINE',
  ].join('\n') + '\n');
  writeFileSync(path.join(d, 'service.log'), [
    ...lines('SERVICE-OLD', 1, 5), ...lines('SERVICE-LINE', 6, 29), 'LAST-SERVICE-LINE',
  ].join('\n') + '\n');
  writeFileSync(path.join(d, 'debug.log'), [
    ...lines('DEBUG-OLD', 1, 5), ...lines('DEBUG-LINE', 6, 29), 'LAST-DEBUG-LINE',
  ].join('\n') + '\n');

  const jobs = path.join(d, 'state', 'webui-jobs');
  mkdirSync(jobs, { recursive: true });
  writeFileSync(path.join(jobs, '2000.log'), 'old job log\n');
  writeFileSync(path.join(jobs, '2001.log'), [
    ...lines('JOB-OLD', 1, 5), ...lines('JOB-LINE', 6, 19),
    '任务已提交，正在等待下载或校验结果…',
    'subscription_url=https://node.example/api/v1/client/tokenabc failed',
    'JOB_DONE=0',
  ].join('\n') + '\n');
  utimesSync(path.join(jobs, '2000.log'), new Date(1000000000000), new Date(1000000000000));
  utimesSync(path.join(jobs, '2001.log'), new Date(1700000000000), new Date(1700000000000));

  // agh.pid points at a live legacy AdGuardHome process, the exact cause of
  // FB-20261213-0001; only module-related processes are ever staged.
  mkdirSync(path.join(d, 'proc', '38870'), { recursive: true });
  writeFileSync(path.join(d, 'proc', '38870', 'cmdline'),
    '/data/adb/adblockpro/bin/AdGuardHome\0-c\0AdGuardHome.yaml\0');
  mkdirSync(path.join(d, 'proc', '40001'), { recursive: true });
  writeFileSync(path.join(d, 'proc', '40001', 'cmdline'), 'com.example.unrelated.app\0');
  writeFileSync(path.join(d, 'proc', 'uptime'), '12345.67 99999.0\n');
  writeFileSync(path.join(d, 'proc', '38870', 'status'),
    'Name:\tAdGuardHome\nUid:\t0\t0\t0\t0\nVmRSS:\t    2048 kB\n');
  mkdirSync(path.join(d, 'proc', 'sys', 'kernel', 'random'), { recursive: true });
  writeFileSync(path.join(d, 'proc', 'sys', 'kernel', 'random', 'boot_id'),
    'aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee\n');
  mkdirSync(path.join(d, 'proc', 'net'), { recursive: true });
  writeFileSync(path.join(d, 'proc', 'net', 'tcp'),
    '  sl  local_address rem_address   st\n   0: 0100007F:0BB8 00000000:0000 0A 0:0 00:00:00:00 0\n');
  writeFileSync(path.join(d, 'bin', 'agh.pid'), '38870\n');
  writeFileSync(path.join(d, 'bin', 'abp-dns'), '#!/bin/sh\n');
  writeFileSync(path.join(d, 'stats.json'), '{"week":"2026-W50","num_dns_queries":2276}\n');
  writeFileSync(path.join(d, 'abp-dns.json'),
    '{"upstream_dns":["https://private-upstream.example/dns-query","tls://dot.example","quic://quic.example"]}\n');
  writeFileSync(path.join(d, 'settings.conf'),
    'enable_iptables=true\nper_app_dns_mode=tproxy\nblock_dot_853=on\n' +
    'per_app_exclude_uids="10001,10002,10003"\ntrusted_wifi_ssids="HomeNet"\n');
  writeFileSync(path.join(d, 'state', 'sources-v2.txt'),
    'https://a.example/x\nhttps://b.example/y\nhttps://c.example/z\n');
  writeFileSync(path.join(d, 'state', 'sources-applied.txt'),
    'https://a.example/x\nhttps://b.example/y\n');
  writeFileSync(path.join(d, 'state', 'blacklist.txt'), 'BLACKLIST-SECRET.example\n');
  writeFileSync(path.join(d, 'state', 'whitelist.txt'), 'WHITELIST-SECRET.example\nALLOW-SECOND.example\n');
  return f;
}

test('--summary carries the v2 whitelist block, redacted, within the 24 KB budget', t => {
  const f = trixture(t);
  const r = f.run(['--summary']);
  assert.equal(r.status, 0, r.stderr);
  const text = r.stdout;
  assert.ok(Buffer.byteLength(text, 'utf8') <= 24576, 'summary stays within 24 KB');

  for (const section of ['## 系统与模块', '## 运行配置', '## DNS 引擎状态',
    '## 防火墙与路由', '## 网络诊断', '## v2 结构化状态', '### 进程与权限现场',
    '### 控制面与网络状态', '### 时区、策略与统计',
    '## 日志尾部（脱敏', '## 最近一次 WebUI 任务（脱敏）']) {
    assert.ok(text.includes(section), 'missing section ' + section);
  }
  for (const field of [
    'diagnostic_version=2', 'generated_at_utc=', 'generated_at_local=',
    'redaction_status=pass', 'truncated=no', 'total_size_bytes=',
    'rom_build_id=', 'uptime_seconds=12345.67',
    'boot_id=aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee', 'modules_update_pending=no',
    'companion_app_installed=', 'companion_app_version=',
    'agh_pid=38870', 'agh_pid_basename=AdGuardHome', 'agh_pid_expected=no',
    'core_process pid=38870 uid=0 rss_kb=2048 basename=AdGuardHome',
    'selinux_mode=', 'abp_dns_ls_lZ=', 'agh_dir_writable=', 'agh_dir_available_kb=',
    'uds_control_socket=absent', 'http_control_listener=yes', 'private_dns_mode=',
    'module_nat_chain_rules=', 'module_mangle_chain_rules=', 'module_ip_rules=',
    'vpn_interface_count=', 'per_app_excluded_count=3',
    'system_timezone=', 'stats_week=2026-W50', 'stats_queries=2276',
    'upstream_protocols doh=1 dot=1 quic=1', 'tproxy_mode=tproxy',
    'dns_policy_block_dot_853=on', 'subscriptions_enabled=2', 'subscriptions_total=3',
    'blacklist_entries=1', 'whitelist_entries=2', 'job_exit_code=0',
    '===== service.log (last 25 lines) =====', '===== bin.log (last 30 lines) =====',
    '===== debug.log (last 25 lines) =====', '===== 2001.log (last 15 lines) =====',
  ]) assert.ok(text.includes(field), 'missing triage field ' + field);
  const reported = /total_size_bytes=(\d+)/.exec(text);
  assert.ok(reported, 'total_size_bytes meta field is present');
  assert.equal(Number(reported[1]), Buffer.byteLength(text, 'utf8'), 'total_size_bytes is exact');
  assert.ok(text.includes('任务已提交，正在等待下载或校验结果…'), 'stuck job step is visible');

  // Redaction is complete: labels survive, values do not. The whitelist emits
  // basenames and counts only, never full cmdlines or config contents.
  assert.ok(text.includes('qname=[redacted]'), 'qname label keeps its shape');
  assert.ok(text.includes('domain=[redacted]'), 'domain label keeps its shape');
  assert.ok(text.includes('https://[redacted-host]/[redacted-path]'), 'sensitive URL keeps only its scheme');
  for (const [label, secret] of Object.entries(SAMPLES)) {
    assert.ok(!text.includes(secret), 'summary leaks ' + label);
  }
  for (const forbidden of ['HomeNet', 'node.example', 'tokenabc', '?token=',
    'a.example', 'b.example', 'c.example', '2000.log',
    'private-upstream.example', 'dot.example', 'quic.example',
    'BLACKLIST-SECRET', 'WHITELIST-SECRET', 'ALLOW-SECOND',
    'AdGuardHome.yaml', 'com.example.unrelated.app', '10001', 'END-OF-LONG']) {
    assert.ok(!text.includes(forbidden), 'summary leaks ' + forbidden);
  }
  assert.ok(!/qname=[^\[\s]/.test(text), 'no raw qname value survives');
  assert.ok(!/domain=[^\[\s]/.test(text), 'no raw domain value survives');
  for (const line of text.split('\n')) {
    assert.ok(line.length <= 240, 'single line exceeds 240 chars');
  }
});

test('--summary caps every log tail at its documented line count', t => {
  const f = trixture(t);
  const r = f.run(['--summary']);
  assert.equal(r.status, 0, r.stderr);
  const text = r.stdout;
  assert.ok(!text.includes('BIN-OLD-'), 'bin.log keeps only its last 30 lines');
  assert.ok(!text.includes('SERVICE-OLD-'), 'service.log keeps only its last 25 lines');
  assert.ok(!text.includes('DEBUG-OLD-'), 'debug.log keeps only its last 25 lines');
  assert.ok(!text.includes('JOB-OLD-'), 'the newest job log keeps only its last 15 lines');
  assert.ok(!text.includes('END-OF-LONG'), 'a long log line is capped at 240 chars');
  for (const kept of ['LAST-BIN-LINE', 'LAST-SERVICE-LINE', 'LAST-DEBUG-LINE', 'JOB-LINE-19']) {
    assert.ok(text.includes(kept), 'newest lines are kept: ' + kept);
  }
  assert.ok(Buffer.byteLength(text, 'utf8') <= 24576);
});

test('--summary aborts when the pre-flight scan finds unredacted content', t => {
  const f = trixture(t);
  const extra = path.join(f.dir, 'unredacted-summary.txt');
  writeFileSync(extra, 'blocked qname=leaked-host.example type=A\n');
  const r = f.run(['--summary'], { ABP_DIAG_EXTRA_TEXT: shellPath(extra) });
  assert.equal(r.status, 3, r.stderr);
  assert.match(r.stderr, /qname-value/);
  assert.equal(r.stdout.trim(), '', 'nothing is emitted when the scan fails');
});

test('--summary honours a tight byte budget without breaking the fact sections', t => {
  const f = trixture(t);
  const r = f.run(['--summary'], { ABP_DIAG_SUMMARY_MAX: '4000' });
  assert.equal(r.status, 0, r.stderr);
  assert.ok(Buffer.byteLength(r.stdout, 'utf8') <= 4000);
  assert.ok(r.stdout.includes('## 系统与模块'));
  assert.ok(r.stdout.includes('## 网络诊断'));
  assert.ok(r.stdout.includes('## v2 结构化状态'), 'structured state is never truncated');
  assert.match(r.stdout, /truncated=yes/, 'only log lines are shrunk');
  assert.ok(r.stdout.includes('# AdBlock Pro 脱敏诊断摘要'));
});

test('--summary reads job_exit_code from sibling .done file and deduplicates noisy bin.log blocked rules', t => {
  const f = trixture(t);
  const jobs = path.join(f.dir, 'state', 'webui-jobs');
  writeFileSync(path.join(jobs, '2002.log'), '正在执行更新…\n更新失败\n');
  writeFileSync(path.join(jobs, '2002.done'), '7\n');
  utimesSync(path.join(jobs, '2002.log'), new Date(1800000000000), new Date(1800000000000));

  const binLines = [
    '2026/12/15 14:17:01 blocked qname=api.installer.xiaomi.com type=A rule="||api.installer.xiaomi.com^" list=1791638915 cname=',
    '2026/12/15 14:17:02 blocked qname=api.installer.xiaomi.com type=A rule="||api.installer.xiaomi.com^" list=1791638915 cname=',
  ];
  for (let i = 0; i < 40; i++) {
    binLines.push('2026/12/15 14:17:18 blocked qname=sdk.e.qq.com type=A rule="||sdk.e.qq.com^" list=1791638914 cname=');
  }
  writeFileSync(path.join(f.dir, 'bin.log'), binLines.join('\n') + '\n');

  const r = f.run(['--summary']);
  assert.equal(r.status, 0, r.stderr);
  const text = r.stdout;
  assert.ok(text.includes('job_exit_code=7'), 'reads real exit code from <id>.done');
  assert.ok(text.includes('===== bin.log blocked rules (top 15 of last 500 lines) ====='));
  assert.ok(text.includes('count=40 list=1791638914 rule="||sdk.e.qq.com^"'));
  assert.ok(text.includes('count=2 list=1791638915 rule="||api.installer.xiaomi.com^"'), 'earlier rule survives tail spam via top summary');
  assert.ok(text.indexOf('count=40 ') < text.indexOf('count=2 '), 'top blocked rules are sorted by descending count');
  assert.ok(!/qname=[^\[\s]/.test(text), 'qname values remain redacted');
});
