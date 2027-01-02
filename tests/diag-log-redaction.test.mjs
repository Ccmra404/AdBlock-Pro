import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, mkdirSync, existsSync, utimesSync, rmSync } from 'node:fs';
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
    'tproxy_table_236_route=', 'tproxy_table_236_route6=',
    'vpn_interface_count=', 'per_app_excluded_count=3',
    'system_timezone=', 'stats_week=2026-W50', 'stats_queries=2276',
    'upstream_protocols doh=1 dot=1 quic=1', 'tproxy_mode=tproxy',
    'dns_policy_block_dot_853=on', 'dns_policy_block_httpdns=', 'dns_policy_block_doh_canary=',
    'dns_policy_ipv6_mode=', 'subscriptions_enabled=2', 'subscriptions_total=3',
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

test('--summary reads job_exit_code from sibling .done file with fallback on invalid .done', t => {
  const f = trixture(t);
  const jobs = path.join(f.dir, 'state', 'webui-jobs');
  writeFileSync(path.join(jobs, '2002.log'), '正在执行更新…\n更新失败\n');
  writeFileSync(path.join(jobs, '2002.done'), '7\n');
  utimesSync(path.join(jobs, '2002.log'), new Date(1800000000000), new Date(1800000000000));

  let r = f.run(['--summary']);
  assert.equal(r.status, 0, r.stderr);
  assert.ok(r.stdout.includes('job_exit_code=7'), 'reads real exit code from valid <id>.done');

  // Corrupt/non-numeric .done falls back to inline JOB_DONE= in .log.
  writeFileSync(path.join(jobs, '2003.log'), '正在执行…\nJOB_DONE=3\n');
  writeFileSync(path.join(jobs, '2003.done'), 'corrupt\n');
  utimesSync(path.join(jobs, '2003.log'), new Date(1900000000000), new Date(1900000000000));

  r = f.run(['--summary']);
  assert.equal(r.status, 0, r.stderr);
  assert.ok(r.stdout.includes('job_exit_code=3'), 'falls back to JOB_DONE= when .done is invalid');

  // Empty .done with no JOB_DONE= reports unknown.
  writeFileSync(path.join(jobs, '2004.log'), '正在执行…\n');
  writeFileSync(path.join(jobs, '2004.done'), '\n');
  utimesSync(path.join(jobs, '2004.log'), new Date(2000000000000), new Date(2000000000000));

  r = f.run(['--summary']);
  assert.equal(r.status, 0, r.stderr);
  assert.ok(r.stdout.includes('job_exit_code=unknown'), 'reports unknown when both .done and .log are invalid');
});

test('--summary top blocked rules keeps public rules while redacting personal, whitelist and unknown sources', t => {
  const f = trixture(t);
  writeFileSync(path.join(f.dir, 'abp-dns.json'), JSON.stringify({
    version: 1,
    filters: [
      { id: 1791638913, name: '个人黑白名单', url: '/data/adb/adblockpro/bin/userfilters/adblock-pro-user-rules.txt', enabled: true },
      { id: 1791638914, name: '共享规则', url: '/data/adb/adblockpro/bin/userfilters/adblock-pro-shared-app-rules.txt', enabled: true },
      { id: 1791638915, name: '秋风规则', url: '/data/adb/adblockpro/bin/userfilters/adblock-pro-source-96faf3fbe1194e064ab49d57576acf091c96022b59a1920df697539eb20eb6e9.txt', enabled: true },
      { id: 1791638999, name: '自定义源', url: 'https://private.example.org/my-list.txt', enabled: true },
    ],
    whitelist_filters: [
      { id: 1791638920, name: '白名单订阅', url: '/data/adb/adblockpro/bin/userfilters/adblock-pro-source-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa.txt', enabled: true },
    ],
  }, null, 2));

  const binLines = [
    '2026/12/15 14:17:01 blocked qname=api.installer.xiaomi.com type=A rule="||api.installer.xiaomi.com^" list=1791638915 cname=cdn.example',
    '2026/12/15 14:17:02 blocked qname=api.installer.xiaomi.com type=A rule="||api.installer.xiaomi.com^" list=1791638915 cname=',
    '2026/12/15 14:17:08 blocked qname=long.example type=A rule="||' + 'a'.repeat(300) + '.example^" list=1791638914 cname=',
  ];
  for (let i = 0; i < 40; i++) {
    binLines.push('2026/12/15 14:17:18 blocked qname=sdk.e.qq.com type=A rule="||sdk.e.qq.com^" list=1791638914 cname=');
  }
  // Add >15 distinct public rules to verify top-15 cap.
  for (let i = 1; i <= 18; i++) {
    binLines.push(`2026/12/15 14:17:10 blocked qname=ad${i}.example type=A rule="||ad${i}.example^$dnstype=A" list=1791638915 cname=`);
  }
  // Place personal, whitelist, custom and missing-list entries inside the last
  // 30 lines too, proving neither bin.log tail nor Top 15 ever leaks them.
  binLines.push(
    '2026/12/15 14:17:19 blocked qname=secret-block.example type=A rule="||PERSONAL-BLOCK-SECRET.example^" list=1791638913 cname=',
    '2026/12/15 14:17:19 blocked qname=secret-block.example type=A rule="||PERSONAL-BLOCK-SECRET.example^" list=1791638913 cname=',
    '2026/12/15 14:17:20 blocked qname=inline-secret.example type=A rule="||INLINE-PERSONAL-SECRET.example^" list=personal cname=',
    '2026/12/15 14:17:21 blocked qname=wl-secret.example type=A rule="@@||PERSONAL-WHITELIST-SECRET.example^" list=1791638920 cname=',
    '2026/12/15 14:17:22 blocked qname=unverified.example type=A rule="||PRIVATE-CUSTOM-RULE.example^" list=1791638999 cname=',
    '2026/12/15 14:17:23 blocked qname=missing-list.example type=A rule="||MISSING-LIST-RULE.example^"',
  );
  writeFileSync(path.join(f.dir, 'bin.log'), binLines.join('\n') + '\n');

  const r = f.run(['--summary']);
  assert.equal(r.status, 0, r.stderr);
  const text = r.stdout;
  assert.ok(text.includes('===== bin.log blocked rules (top 15 of last 500 lines) ====='));
  assert.ok(text.includes('count=40 list=1791638914 source=public rule="||sdk.e.qq.com^"'));
  assert.ok(text.includes('count=2 list=1791638915 source=public rule="||api.installer.xiaomi.com^"'));
  assert.ok(text.includes('count=2 list=1791638913 source=personal rule="[redacted]"'));
  assert.ok(text.indexOf('count=40 ') < text.indexOf('count=2 '), 'sorted descending by count');

  // Personal blacklist, inline personal rules, whitelist, custom and missing-list
  // rules MUST NEVER leak anywhere in --summary.
  for (const secret of [
    'PERSONAL-BLOCK-SECRET.example',
    'INLINE-PERSONAL-SECRET.example',
    'PERSONAL-WHITELIST-SECRET.example',
    'PRIVATE-CUSTOM-RULE.example',
    'MISSING-LIST-RULE.example',
    'private.example.org',
  ]) {
    assert.ok(!text.includes(secret), 'summary must not leak ' + secret);
  }
  const topSection = text.split('===== bin.log blocked rules (top 15 of last 500 lines) =====')[1].split('\n=====')[0];
  const topLines = topSection.trim().split('\n').filter(l => l.startsWith('count='));
  assert.ok(topLines.length <= 15, 'top summary capped at 15 rows, got ' + topLines.length);
  for (const line of text.split('\n')) {
    assert.ok(line.length <= 240, 'line exceeds 240 chars');
  }
  assert.ok(!/qname=[^\[\s]/.test(text), 'qname values remain redacted');
});

test('--summary top blocked rules fails closed when abp-dns.json is missing', t => {
  const f = trixture(t);
  rmSync(path.join(f.dir, 'abp-dns.json'), { force: true });
  writeFileSync(path.join(f.dir, 'bin.log'), [
    '2026/12/15 14:17:01 blocked qname=secret.example type=A rule="||UNVERIFIED-RULE.example^" list=1791638915 cname=',
    '2026/12/15 14:17:02 blocked qname=secret.example type=A rule="||UNVERIFIED-RULE.example^" list=1791638915 cname=',
  ].join('\n') + '\n');
  const r = f.run(['--summary']);
  assert.equal(r.status, 0, r.stderr);
  assert.ok(!r.stdout.includes('UNVERIFIED-RULE.example'), 'neither tail nor top leaks unverified rules when abp-dns.json is absent');
  const topSection = r.stdout.split('===== bin.log blocked rules (top 15 of last 500 lines) =====')[1].split('\n=====')[0];
  assert.ok(topSection.includes('count=2 list=1791638915 source=unknown rule="[redacted]"'));
});

test('--summary handles empty bin.log and bounds top blocked summary to the last 500 lines', t => {
  const f = trixture(t);
  writeFileSync(path.join(f.dir, 'abp-dns.json'), JSON.stringify({
    version: 1,
    filters: [
      { id: 1791638915, name: '秋风规则', url: '/data/adb/adblockpro/bin/userfilters/adblock-pro-source-96faf3fbe1194e064ab49d57576acf091c96022b59a1920df697539eb20eb6e9.txt', enabled: true },
    ],
  }));

  writeFileSync(path.join(f.dir, 'bin.log'), '');
  let r = f.run(['--summary']);
  assert.equal(r.status, 0, r.stderr);
  assert.ok(!r.stdout.includes('bin.log blocked rules'), 'empty bin.log omits top blocked section');

  const lines = [
    '2026/12/15 14:00:00 blocked qname=old.example type=A rule="||OUTSIDE-500-WINDOW.example^" list=1791638915 cname=',
  ];
  for (let i = 0; i < 505; i++) {
    lines.push('2026/12/15 14:17:18 blocked qname=recent.example type=A rule="||INSIDE-500-WINDOW.example^" list=1791638915 cname=');
  }
  writeFileSync(path.join(f.dir, 'bin.log'), lines.join('\n') + '\n');
  r = f.run(['--summary']);
  assert.equal(r.status, 0, r.stderr);
  assert.ok(!r.stdout.includes('OUTSIDE-500-WINDOW.example'), 'lines older than last 500 are excluded');
  assert.ok(r.stdout.includes('count=500 list=1791638915 source=public rule="||INSIDE-500-WINDOW.example^"'));
});

test('--summary fails closed on duplicate list IDs across personal and public entries', t => {
  const f = trixture(t);
  writeFileSync(path.join(f.dir, 'abp-dns.json'), JSON.stringify({
    version: 1,
    filters: [
      { id: 1791638950, name: '个人规则', url: '/data/adb/adblockpro/bin/userfilters/adblock-pro-user-rules.txt', enabled: true },
      { id: 1791638950, name: '同 ID 公共源', url: '/data/adb/adblockpro/bin/userfilters/adblock-pro-source-96faf3fbe1194e064ab49d57576acf091c96022b59a1920df697539eb20eb6e9.txt', enabled: true },
      { id: 1791638951, name: '公共源', url: '/data/adb/adblockpro/bin/userfilters/adblock-pro-shared-app-rules.txt', enabled: true },
    ],
    whitelist_filters: [
      { id: 1791638951, name: '撞 ID 白名单', url: '/data/adb/adblockpro/bin/userfilters/adblock-pro-source-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa.txt', enabled: true },
    ],
  }, null, 2));
  writeFileSync(path.join(f.dir, 'bin.log'), [
    '2026/12/15 14:17:01 blocked qname=a.example type=A rule="||DUP-PERSONAL-SECRET.example^" list=1791638950 cname=',
    '2026/12/15 14:17:02 blocked qname=b.example type=A rule="||DUP-WHITELIST-SECRET.example^" list=1791638951 cname=',
  ].join('\n') + '\n');

  const r = f.run(['--summary']);
  assert.equal(r.status, 0, r.stderr);
  assert.ok(!r.stdout.includes('DUP-PERSONAL-SECRET.example'), 'duplicate ID must never emit raw rule');
  assert.ok(!r.stdout.includes('DUP-WHITELIST-SECRET.example'), 'filters/whitelist duplicate ID must never emit raw rule');
  const topSection = r.stdout.split('===== bin.log blocked rules (top 15 of last 500 lines) =====')[1].split('\n=====')[0];
  assert.ok(topSection.includes('count=1 list=1791638950 source=unknown rule="[redacted]"'));
  assert.ok(topSection.includes('count=1 list=1791638951 source=unknown rule="[redacted]"'));
});

test('--summary fails closed when abp-dns.json has JSON syntax errors and accepts valid JSON escapes', t => {
  const pubUrl = '/data/adb/adblockpro/bin/userfilters/adblock-pro-source-96faf3fbe1194e064ab49d57576acf091c96022b59a1920df697539eb20eb6e9.txt';
  const validPrefix = `{"version":1,"filters":[{"id":1791638915,"name":"ok","url":"${pubUrl}","enabled":true}]`;
  const invalidCases = [
    ['truncated EOF', validPrefix],
    ['trailing garbage', validPrefix + '} GARBAGE'],
    ['unterminated string', validPrefix + ',"user_rules":["unterminated'],
    ['missing comma between object members', `{"version":1 "filters":[{"id":1791638915,"url":"${pubUrl}"}]}`],
    ['missing comma between array elements', `{"version":1,"filters":[{"id":1791638915,"url":"${pubUrl}"} {"id":1791638916,"url":"${pubUrl}"}]}`],
    ['missing colon in object member', `{"version":1,"filters":[{"id" 1791638915,"url":"${pubUrl}"}]}`],
    ['trailing comma in object', `{"version":1,"filters":[{"id":1791638915,"url":"${pubUrl}",}]}`],
    ['trailing comma in array', `{"version":1,"filters":[{"id":1791638915,"url":"${pubUrl}"},]}`],
    ['illegal escape \\x', `{"version":1,"note":"bad\\x41","filters":[{"id":1791638915,"url":"${pubUrl}"}]}`],
    ['illegal unicode escape \\u12GG', `{"version":1,"note":"bad\\u12GG","filters":[{"id":1791638915,"url":"${pubUrl}"}]}`],
  ];
  for (const [label, broken] of invalidCases) {
    const f = trixture(t);
    writeFileSync(path.join(f.dir, 'abp-dns.json'), broken);
    writeFileSync(path.join(f.dir, 'bin.log'),
      '2026/12/15 14:17:01 blocked qname=x.example type=A rule="||CORRUPT-CFG-RULE.example^" list=1791638915 cname=\n');
    const r = f.run(['--summary']);
    assert.equal(r.status, 0, `${label}: ${r.stderr}`);
    assert.ok(!r.stdout.includes('CORRUPT-CFG-RULE.example'), `${label}: corrupt JSON must not trust earlier public entries`);
    const topSection = r.stdout.split('===== bin.log blocked rules (top 15 of last 500 lines) =====')[1].split('\n=====')[0];
    assert.ok(topSection.includes('count=1 list=1791638915 source=unknown rule="[redacted]"'), `${label}: expected unknown/redacted`);
  }

  // Valid JSON with standard escapes (\/, \", \u4e2d) still classifies public subscriptions properly.
  const okFixture = trixture(t);
  writeFileSync(path.join(okFixture.dir, 'abp-dns.json'),
    `{"version":1,"filters":[{"id":1791638915,"name":"\\u79cb\\u98ce \\"ok\\"","url":"${pubUrl.replace(/\//g, '\\/')}","enabled":true}],"whitelist_filters":[]}`);
  writeFileSync(path.join(okFixture.dir, 'bin.log'),
    '2026/12/15 14:17:01 blocked qname=ad.example type=A rule="||VALID-PUB-RULE.example^" list=1791638915 cname=\n');
  const okRes = okFixture.run(['--summary']);
  assert.equal(okRes.status, 0, okRes.stderr);
  assert.ok(okRes.stdout.includes('count=1 list=1791638915 source=public rule="||VALID-PUB-RULE.example^"'));
});

test('--summary redacts rules containing escaped quotes and backslashes', t => {
  const f = trixture(t);
  writeFileSync(path.join(f.dir, 'abp-dns.json'), JSON.stringify({
    version: 1,
    filters: [
      { id: 1791638915, name: '公共源', url: 'https://anti-ad.net/easylist.txt', enabled: true },
    ],
  }));
  writeFileSync(path.join(f.dir, 'bin.log'), [
    '2026/12/15 14:17:01 blocked qname=x.example type=A rule="0.0.0.0 a.com x\\"SECRET-ESC-QUOTE" list=personal cname=',
    '2026/12/15 14:17:02 blocked qname=x.example type=A rule="||a.example\\\\SECRET-ESC-BS.example^" list=personal cname=',
  ].join('\n') + '\n');

  const r = f.run(['--summary']);
  assert.equal(r.status, 0, r.stderr);
  assert.ok(!r.stdout.includes('SECRET-ESC-QUOTE'), 'escaped quote must not truncate rule redaction');
  assert.ok(!r.stdout.includes('SECRET-ESC-BS'), 'escaped backslash must not break rule parsing');
  const topSection = r.stdout.split('===== bin.log blocked rules (top 15 of last 500 lines) =====')[1].split('\n=====')[0];
  assert.ok(topSection.includes('count=2 list=personal source=personal rule="[redacted]"'));
});

test('--summary ignores forged list= tokens inside the rule body', t => {
  const f = trixture(t);
  writeFileSync(path.join(f.dir, 'abp-dns.json'), JSON.stringify({
    version: 1,
    filters: [
      { id: 1791638915, name: '公共源', url: 'https://anti-ad.net/easylist.txt', enabled: true },
    ],
  }));
  writeFileSync(path.join(f.dir, 'bin.log'),
    '2026/12/15 14:17:01 blocked qname=x.example type=A rule="||FORGED-LIST-SECRET.example^ list=1791638915" list=personal cname=\n');

  const r = f.run(['--summary']);
  assert.equal(r.status, 0, r.stderr);
  assert.ok(!r.stdout.includes('FORGED-LIST-SECRET.example'), 'forged list= inside rule must not leak');
  const topSection = r.stdout.split('===== bin.log blocked rules (top 15 of last 500 lines) =====')[1].split('\n=====')[0];
  assert.ok(topSection.includes('count=1 list=personal source=personal rule="[redacted]"'));
});

test('--summary classifies real direct public HTTPS URLs and local rendered hashes while redacting custom local hashes and whitelist public URLs', t => {
  const f = trixture(t);
  // Real SHA-256 hashes matching bindhosts.sh source_file():
  //   AWAvenue: https://cdn.uura.cn/AWAvenue/AWAvenue-Ads-Rule.txt -> 96faf3...
  //   10007:    https://edgeone.gh-proxy.org/https://raw.githubusercontent.com/lingeringsound/10007_auto/master/reward -> 8df126...
  //   Custom:   https://private.example.org/secret-list.txt -> 7f34b9... (not in built-in allowlist!)
  const customLocalHash = '/data/adb/adblockpro/bin/userfilters/adblock-pro-source-7f34b9c8e2a10000111122223333444455556666777788889999aaaabbbbcccc.txt';
  writeFileSync(path.join(f.dir, 'abp-dns.json'), JSON.stringify({
    version: 1,
    filters: [
      { id: 1791638914, name: '共享规则', url: '/data/adb/adblockpro/bin/userfilters/adblock-pro-shared-app-rules.txt', enabled: true },
      { id: 1791638915, name: '秋风本地渲染', url: '/data/adb/adblockpro/bin/userfilters/adblock-pro-source-96faf3fbe1194e064ab49d57576acf091c96022b59a1920df697539eb20eb6e9.txt', enabled: true },
      { id: 1791638916, name: '10007 本地渲染', url: '/data/adb/adblockpro/bin/userfilters/adblock-pro-source-8df12655d8c4128d52ed939cbded69e38369ae1cc202a42bfc81c7eef601d363.txt', enabled: true },
      { id: 1791638917, name: 'anti-AD 直连 HTTPS', url: 'https://anti-ad.net/easylist.txt', enabled: true },
      { id: 1791638918, name: 'HaGeZi 直连 HTTPS', url: 'https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/light.txt', enabled: true },
      { id: 1791638921, name: '自定义源本地渲染', url: customLocalHash, enabled: true },
      { id: 1791638922, name: '自定义源直连 HTTPS', url: 'https://private.example.org/secret-list.txt', enabled: true },
      { id: 1791638923, name: '未审核本地假哈希', url: '/data/adb/adblockpro/bin/userfilters/adblock-pro-source-deadbeef.txt', enabled: true },
      { id: 1791638913, name: '个人黑白名单', url: '/data/adb/adblockpro/bin/userfilters/adblock-pro-user-rules.txt', enabled: true },
    ],
    whitelist_filters: [
      { id: 1791638930, name: '公共 URL 放行订阅', url: 'https://anti-ad.net/easylist.txt', enabled: true },
    ],
  }, null, 2));

  writeFileSync(path.join(f.dir, 'bin.log'), [
    '2026/12/15 14:17:01 blocked qname=a.example type=A rule="||LOCAL-AWA-PUB.example^" list=1791638915 cname=',
    '2026/12/15 14:17:02 blocked qname=b.example type=A rule="||LOCAL-10007-PUB.example^" list=1791638916 cname=',
    '2026/12/15 14:17:03 blocked qname=c.example type=A rule="||DIRECT-ANTIAD-PUB.example^" list=1791638917 cname=',
    '2026/12/15 14:17:04 blocked qname=d.example type=A rule="||DIRECT-HAGEZI-PUB.example^" list=1791638918 cname=',
    '2026/12/15 14:17:05 blocked qname=e.example type=A rule="||CUSTOM-LOCAL-HASH-SECRET.example^" list=1791638921 cname=',
    '2026/12/15 14:17:06 blocked qname=f.example type=A rule="||CUSTOM-DIRECT-URL-SECRET.example^" list=1791638922 cname=',
    '2026/12/15 14:17:07 blocked qname=g.example type=A rule="||FAKE-HASH-SECRET.example^" list=1791638923 cname=',
    '2026/12/15 14:17:08 blocked qname=h.example type=A rule="||PERSONAL-FILE-SECRET.example^" list=1791638913 cname=',
    '2026/12/15 14:17:09 blocked qname=i.example type=A rule="||WHITELIST-PUBURL-SECRET.example^" list=1791638930 cname=',
  ].join('\n') + '\n');

  const r = f.run(['--summary']);
  assert.equal(r.status, 0, r.stderr);
  const topSection = r.stdout.split('===== bin.log blocked rules (top 15 of last 500 lines) =====')[1].split('\n=====')[0];

  // Verified public subscriptions in both direct HTTPS and local SHA-256 formats pass through.
  assert.ok(topSection.includes('count=1 list=1791638915 source=public rule="||LOCAL-AWA-PUB.example^"'));
  assert.ok(topSection.includes('count=1 list=1791638916 source=public rule="||LOCAL-10007-PUB.example^"'));
  assert.ok(topSection.includes('count=1 list=1791638917 source=public rule="||DIRECT-ANTIAD-PUB.example^"'));
  assert.ok(topSection.includes('count=1 list=1791638918 source=public rule="||DIRECT-HAGEZI-PUB.example^"'));

  // Custom URLs (both direct and locally hashed), personal rules, and whitelist_filters must all be redacted.
  assert.ok(topSection.includes('count=1 list=1791638921 source=unknown rule="[redacted]"'));
  assert.ok(topSection.includes('count=1 list=1791638922 source=unknown rule="[redacted]"'));
  assert.ok(topSection.includes('count=1 list=1791638923 source=unknown rule="[redacted]"'));
  assert.ok(topSection.includes('count=1 list=1791638913 source=personal rule="[redacted]"'));
  assert.ok(topSection.includes('count=1 list=1791638930 source=whitelist rule="[redacted]"'));
  for (const secret of [
    'CUSTOM-LOCAL-HASH-SECRET.example',
    'CUSTOM-DIRECT-URL-SECRET.example',
    'FAKE-HASH-SECRET.example',
    'PERSONAL-FILE-SECRET.example',
    'WHITELIST-PUBURL-SECRET.example',
  ]) {
    assert.ok(!r.stdout.includes(secret), 'summary must never leak ' + secret);
  }
});

test('--summary does not classify remote or non-standard URLs as public subscriptions', t => {
  const spoofUrls = [
    'https://private.example.org/userfilters/adblock-pro-source-96faf3fbe1194e064ab49d57576acf091c96022b59a1920df697539eb20eb6e9.txt',
    'https://anti-ad.net/easylist.txt?token=secret123',
    'https://evil.example/https://anti-ad.net/easylist.txt',
    '/tmp/userfilters/adblock-pro-source-96faf3fbe1194e064ab49d57576acf091c96022b59a1920df697539eb20eb6e9.txt',
    '/data/adb/adblockpro/bin/userfilters/../userfilters/adblock-pro-source-96faf3fbe1194e064ab49d57576acf091c96022b59a1920df697539eb20eb6e9.txt',
  ];
  for (const spoof of spoofUrls) {
    const f = trixture(t);
    writeFileSync(path.join(f.dir, 'abp-dns.json'), JSON.stringify({
      version: 1,
      filters: [{ id: 1791638931, name: '冒充源', url: spoof, enabled: true }],
    }));
    writeFileSync(path.join(f.dir, 'bin.log'),
      '2026/12/15 14:17:01 blocked qname=x.example type=A rule="||SPOOF-PUBLIC-SECRET.example^" list=1791638931 cname=\n');
    const r = f.run(['--summary']);
    assert.equal(r.status, 0, r.stderr);
    assert.ok(!r.stdout.includes('SPOOF-PUBLIC-SECRET.example'), 'must redact for ' + spoof);
    assert.ok(!r.stdout.includes('private.example.org'), 'must not leak ' + spoof);
    const topSection = r.stdout.split('===== bin.log blocked rules (top 15 of last 500 lines) =====')[1].split('\n=====')[0];
    assert.ok(topSection.includes('count=1 list=1791638931 source=unknown rule="[redacted]"'), 'expected unknown for ' + spoof);
  }
});

test('--summary fails closed on JSON key case/unicode variants and wrong field types', t => {
  const pubUrl = 'https://cdn.uura.cn/AWAvenue/AWAvenue-Ads-Rule.txt';
  const cases = [
    ['unicode-escaped filters key', `{"version":1,"\\u0066ilters":[{"id":1791638915,"url":"${pubUrl}"}]}`],
    ['capitalized Filters key', `{"version":1,"Filters":[{"id":1791638915,"url":"${pubUrl}"}]}`],
    ['capitalized URL key', `{"version":1,"filters":[{"id":1791638915,"URL":"${pubUrl}"}]}`],
    ['capitalized ID key', `{"version":1,"filters":[{"ID":1791638915,"url":"${pubUrl}"}]}`],
    ['unicode escape in non-target key', `{"version":1,"filters":[{"id":1791638915,"url":"${pubUrl}","\\u0065nabled":true}]}`],
    ['filters as object', `{"version":1,"filters":{},"x":[{"id":1791638915,"url":"${pubUrl}"}]}`],
    ['whitelist_filters as object', `{"version":1,"whitelist_filters":{},"filters":[{"id":1791638915,"url":"${pubUrl}"}]}`],
    ['id as string', `{"version":1,"filters":[{"id":"1791638915","url":"${pubUrl}"}]}`],
    ['url as number', `{"version":1,"filters":[{"id":1791638915,"url":123}]}`],
  ];
  for (const [label, cfg] of cases) {
    const f = trixture(t);
    writeFileSync(path.join(f.dir, 'abp-dns.json'), cfg);
    writeFileSync(path.join(f.dir, 'bin.log'),
      '2026/12/15 14:17:01 blocked qname=x.example type=A rule="||JSON-STRICT-SECRET.example^" list=1791638915 cname=\n');
    const r = f.run(['--summary']);
    assert.equal(r.status, 0, `${label}: ${r.stderr}`);
    assert.ok(!r.stdout.includes('JSON-STRICT-SECRET.example'), `${label}: must never leak raw rule`);
    const topSection = r.stdout.split('===== bin.log blocked rules (top 15 of last 500 lines) =====')[1].split('\n=====')[0];
    assert.ok(topSection.includes('count=1 list=1791638915 source=unknown rule="[redacted]"'), `${label}: expected unknown/redacted`);
  }
});

test('--summary rejects multi-line or out-of-range .done values instead of merging digits', t => {
  const f = trixture(t);
  const jobs = path.join(f.dir, 'state', 'webui-jobs');

  writeFileSync(path.join(jobs, '2010.log'), '正在执行…\nJOB_DONE=5\n');
  writeFileSync(path.join(jobs, '2010.done'), '1\n2\n');
  utimesSync(path.join(jobs, '2010.log'), new Date(2100000000000), new Date(2100000000000));
  let r = f.run(['--summary']);
  assert.equal(r.status, 0, r.stderr);
  assert.ok(r.stdout.includes('job_exit_code=5'), 'multi-line .done must fall back to JOB_DONE=');
  assert.ok(!r.stdout.includes('job_exit_code=12'), 'multi-line .done must never be concatenated');

  writeFileSync(path.join(jobs, '2011.log'), '正在执行…\n');
  writeFileSync(path.join(jobs, '2011.done'), '999999\n');
  utimesSync(path.join(jobs, '2011.log'), new Date(2200000000000), new Date(2200000000000));
  r = f.run(['--summary']);
  assert.equal(r.status, 0, r.stderr);
  assert.ok(r.stdout.includes('job_exit_code=unknown'), 'oversized .done must report unknown');

  writeFileSync(path.join(jobs, '2012.log'), '正在执行…\nJOB_DONE=4\n');
  writeFileSync(path.join(jobs, '2012.done'), '999\n');
  utimesSync(path.join(jobs, '2012.log'), new Date(2300000000000), new Date(2300000000000));
  r = f.run(['--summary']);
  assert.equal(r.status, 0, r.stderr);
  assert.ok(r.stdout.includes('job_exit_code=4'), 'out-of-range .done must fall back to JOB_DONE=');

  writeFileSync(path.join(jobs, '2013.log'), '正在执行…\nJOB_DONE=1 2\n');
  utimesSync(path.join(jobs, '2013.log'), new Date(2400000000000), new Date(2400000000000));
  r = f.run(['--summary']);
  assert.equal(r.status, 0, r.stderr);
  assert.ok(r.stdout.includes('job_exit_code=unknown'), 'malformed JOB_DONE= fallback must report unknown');

  writeFileSync(path.join(jobs, '2014.log'), '正在执行…\nJOB_DONE=2 3\n');
  writeFileSync(path.join(jobs, '2014.done'), '1 2\n');
  utimesSync(path.join(jobs, '2014.log'), new Date(2500000000000), new Date(2500000000000));
  r = f.run(['--summary']);
  assert.equal(r.status, 0, r.stderr);
  assert.ok(r.stdout.includes('job_exit_code=unknown'), 'invalid .done and malformed JOB_DONE= must report unknown');
});

test('--summary fails closed on duplicate id/url keys in one object and excessive JSON nesting depth', t => {
  const pubUrl = '/data/adb/adblockpro/bin/userfilters/adblock-pro-source-96faf3fbe1194e064ab49d57576acf091c96022b59a1920df697539eb20eb6e9.txt';
  const personalUrl = '/data/adb/adblockpro/bin/userfilters/adblock-pro-user-rules.txt';
  const cases = [
    ['duplicate url overwriting personal with public', `{"version":1,"filters":[{"id":1791638915,"url":"${personalUrl}","url":"${pubUrl}"}]}`],
    ['duplicate id in same object', `{"version":1,"filters":[{"id":1791638913,"id":1791638915,"url":"${pubUrl}"}]}`],
    ['duplicate top-level filters key', `{"version":1,"filters":[{"id":1791638915,"url":"${personalUrl}"}],"filters":[{"id":1791638915,"url":"${pubUrl}"}]}`],
    ['excessive array nesting (>32)', `{"version":1,"filters":[{"id":1791638915,"url":"${pubUrl}"}],"deep":${'['.repeat(40)}1${']'.repeat(40)}}`],
    ['excessive object nesting (>32)', `{"version":1,"filters":[{"id":1791638915,"url":"${pubUrl}"}],"deep":${'{"a":'.repeat(40)}1${'}'.repeat(40)}}`],
  ];
  for (const [label, cfg] of cases) {
    const f = trixture(t);
    writeFileSync(path.join(f.dir, 'abp-dns.json'), cfg);
    writeFileSync(path.join(f.dir, 'bin.log'),
      '2026/12/15 14:17:01 blocked qname=x.example type=A rule="||DUP-KEY-SECRET.example^" list=1791638915 cname=\n');
    const r = f.run(['--summary']);
    assert.equal(r.status, 0, `${label}: ${r.stderr}`);
    assert.ok(!r.stdout.includes('DUP-KEY-SECRET.example'), `${label}: must never leak raw rule`);
    const topSection = r.stdout.split('===== bin.log blocked rules (top 15 of last 500 lines) =====')[1].split('\n=====')[0];
    assert.ok(topSection.includes('count=1 list=1791638915 source=unknown rule="[redacted]"'), `${label}: expected unknown/redacted`);
  }
});

test('--summary and exported bundle emit clean stderr and scrub trusted_wifi_ssids via build_scrub_list', t => {
  const f = trixture(t);
  writeFileSync(path.join(f.dir, 'settings.conf'),
    'trusted_wifi_ssids="SecretHomeWiFi5G,CorpPrivateWLAN"\n');
  writeFileSync(path.join(f.dir, 'service.log'),
    '2026-12-15 14:17:01 [信息] connected to SecretHomeWiFi5G and switched from CorpPrivateWLAN\n');
  writeFileSync(path.join(f.dir, 'bin.log'),
    '2026/12/15 14:17:01 info network SecretHomeWiFi5G ready\n');

  const summaryRes = f.run(['--summary']);
  assert.equal(summaryRes.status, 0, summaryRes.stderr);
  assert.equal(summaryRes.stderr.trim(), '', 'diag-export.sh --summary must emit empty stderr (no missing function errors)');
  assert.ok(!summaryRes.stdout.includes('SecretHomeWiFi5G'), '--summary must scrub trusted_wifi_ssids entry 1');
  assert.ok(!summaryRes.stdout.includes('CorpPrivateWLAN'), '--summary must scrub trusted_wifi_ssids entry 2');
  assert.ok(summaryRes.stdout.includes('[redacted]'), '--summary replaces scrubbed SSIDs with [redacted]');

  const bundleRes = f.run([], { ABP_DIAG_ARCHIVER: 'tar' });
  assert.equal(bundleRes.status, 0, bundleRes.stderr);
  assert.equal(bundleRes.stderr.trim(), '', 'diag-export.sh export must emit empty stderr');
  const archive = f.archiveOf(bundleRes.stdout);
  assert.ok(existsSync(archive.native), 'archive exists: ' + archive.path);
  const dump = member(archive.path);
  assert.equal(dump.status, 0, dump.stderr);
  assert.ok(!dump.stdout.includes('SecretHomeWiFi5G'), 'exported bundle must scrub trusted_wifi_ssids entry 1');
  assert.ok(!dump.stdout.includes('CorpPrivateWLAN'), 'exported bundle must scrub trusted_wifi_ssids entry 2');
  assert.ok(dump.stdout.includes('connected to [redacted] and switched from [redacted]'),
    'exported bundle replaces scrubbed SSIDs via build_scrub_list');
});

test('diag-export.sh redacts column-1 secrets and quoted multi-word values', t => {
  const f = trixture(t);
  writeFileSync(path.join(f.dir, 'service.log'),
    'password="top secret words"\ntoken=col1secret999\nssid="My Home WiFi"\n');
  const res = f.run(['--summary']);
  assert.equal(res.status, 0, res.stderr);
  assert.ok(!res.stdout.includes('top secret words'), 'quoted multi-word password must be redacted');
  assert.ok(!res.stdout.includes('col1secret999'), 'col-1 token must be redacted');
  assert.ok(!res.stdout.includes('My Home WiFi'), 'col-1 quoted SSID must be redacted');
});

test('diag-export.sh --summary counts app-exclusions.txt, filters netd ip rules, and tails safe history/bin.log.bak', t => {
  const f = trixture(t);
  writeFileSync(path.join(f.dir, 'state', 'app-exclusions.txt'), '# comment\n0:com.game.one\n0:com.game.two\n0:com.game.three\n0:com.game.four\n');
  writeFileSync(path.join(f.dir, 'state', 'vpn-compat'), 'on\n');
  writeFileSync(path.join(f.dir, 'state', 'vpn-compat-state'), 'vpn\n');
  writeFileSync(path.join(f.dir, 'bin.log.bak'), '2026-12-12 09:55:00 prev restart blocked qname=' + SAMPLES.qname + ' rule="custom.secret" list=999999\n');
  writeFileSync(path.join(f.dir, 'history.log'), [
    '2026-12-12 09:50:00 [警告] custom sub https://secret.example/sub.txt?token=xyz failed',
    '2026-12-12 09:51:00 [恢复] DNS 核心已完成自动恢复（本轮 1/3）。',
    '',
  ].join('\n'));
  const res = f.run(['--summary']);
  assert.equal(res.status, 0, res.stderr);
  assert.match(res.stdout, /per_app_excluded_count=4\b/);
  assert.match(res.stdout, /vpn_compat_setting=on\b/);
  assert.match(res.stdout, /vpn_compat_state=vpn\b/);
  assert.match(res.stdout, /wifi_pause_active=no\b/);
  assert.ok(res.stdout.includes('===== bin.log.bak (last 15 lines) ====='));
  assert.ok(!res.stdout.includes(SAMPLES.qname));
  assert.ok(!res.stdout.includes('custom.secret'));
  assert.ok(res.stdout.includes('DNS 核心已完成自动恢复'));
  assert.ok(!res.stdout.includes('secret.example'));
});
