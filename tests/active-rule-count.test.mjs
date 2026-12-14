import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import vm from 'node:vm';
import { rootFixture, shellPath } from './shell-fixture.mjs';

// A stale sum of per-list "rules_count" fields produced the false
// "348,894 rules / 0 blocked" report. The core now publishes the authoritative
// active_rules_count, the shell prefers it, the diagnostic summary reads the
// names abp-dns actually persists and the WebUI explains an unloadable list
// instead of showing it as empty.

const bindhostsSource = readFileSync(new URL('../bindhosts.sh', import.meta.url), 'utf8');
const rulesCountFunction = bindhostsSource.slice(
  bindhostsSource.indexOf('rules_count() {'),
  bindhostsSource.indexOf('\nhistory_text() {'),
);
const diagSource = readFileSync(new URL('../scripts/diag-export.sh', import.meta.url), 'utf8');

function rulesCount(t, json) {
  const root = rootFixture(t);
  root.addBusybox('Magisk');
  const script = path.join(root.dir, 'count.sh');
  writeFileSync(script, ['BB=$ABP_BB', rulesCountFunction, 'rules_count "$1"', ''].join('\n'));
  const result = spawnSync('bash', [shellPath(script), json], {
    encoding: 'utf8',
    timeout: 15000,
    env: { ...root.env('Magisk'), ABP_BB: shellPath(root.paths.Magisk) },
  });
  assert.equal(result.status, 0, result.stderr);
  assert.equal(result.stderr, '', 'rules_count must not warn: it feeds a numeric field');
  return result.stdout.trim();
}

test('rules_count prefers the authoritative active_rules_count, including zero', t => {
  const stale = '{"id":1,"name":"a","url":"https://lists.example/a.txt","enabled":true,"rules_count":345000},'
    + '{"id":2,"name":"b","url":"https://lists.example/b.txt","enabled":false,"rules_count":3900}';
  assert.equal(rulesCount(t, `{"enabled":true,"interval":1,"filters":[${stale}],"whitelist_filters":[],"user_rules":[],"active_rules_count":7}`), '7');
  // Zero is a valid answer: a paused engine must not fall back to the stale sum.
  assert.equal(rulesCount(t, `{"enabled":false,"interval":1,"filters":[${stale}],"whitelist_filters":[],"user_rules":[],"active_rules_count":0}`), '0');
  assert.equal(rulesCount(t, '{"enabled":true,"filters":[],"whitelist_filters":[],"user_rules":[],"active_rules_count":0}'), '0');
});

test('the legacy fallback sums only enabled filters and never whitelist_filters', t => {
  const legacy = '{"enabled":true,"interval":1,"filters":['
    + '{"id":1,"name":"a","url":"https://lists.example/a.txt","enabled":true,"rules_count":100},'
    + '{"id":2,"name":"b","url":"https://lists.example/b.txt","enabled":false,"rules_count":9999}'
    + '],"whitelist_filters":[{"id":3,"name":"allow","url":"https://lists.example/c.txt","enabled":true,"rules_count":500}],"user_rules":[]}';
  assert.equal(rulesCount(t, legacy), '100');
  // Field order, escaped text and null arrays must not change the answer.
  assert.equal(rulesCount(t, '{"whitelist_filters":[{"enabled":true,"rules_count":800}],"filters":[{"enabled":true,"rules_count":6}]}'), '6');
  assert.equal(rulesCount(t, '{"filters":[{"name":"fake \\"enabled\\":true ] }","enabled":true,"rules_count":5}],"active_rules_count":2}'), '2');
  assert.equal(rulesCount(t, '{"filters":[],"whitelist_filters":[]}'), '0');
  assert.equal(rulesCount(t, '{"filters":null,"whitelist_filters":null}'), '0');
  assert.equal(rulesCount(t, ''), '0');
});

function diagFixture(t, statsJson) {
  const f = rootFixture(t);
  f.addBusybox('Magisk');
  const dir = f.dir;
  const scripts = path.join(dir, 'scripts');
  const tmp = path.join(dir, 'tmp');
  const out = path.join(dir, 'out');
  const proc = path.join(dir, 'proc');
  const state = path.join(dir, 'state');
  for (const folder of [scripts, tmp, out, proc, state, path.join(dir, 'bin', 'data')]) {
    mkdirSync(folder, { recursive: true });
  }
  writeFileSync(path.join(scripts, 'diag-export.sh'), diagSource);
  writeFileSync(path.join(dir, 'settings.conf'), 'enable_iptables=true\n');
  writeFileSync(path.join(dir, 'module.prop'), 'id=bindhosts_personal\nversion=v0.15.1\nversionCode=66\n');
  writeFileSync(path.join(dir, 'stats.json'), statsJson);
  writeFileSync(path.join(dir, 'bin.log'), 'engine started listen=127.0.0.1:5591\n');
  writeFileSync(path.join(dir, 'service.log'), 'service started\n');
  writeFileSync(path.join(dir, 'debug.log'), 'debug started\n');
  const env = {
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
  };
  return () => spawnSync('bash', [shellPath(path.join(scripts, 'diag-export.sh')), '--summary'],
    { encoding: 'utf8', timeout: 120000, env });
}

function summaryField(text, field) {
  const match = new RegExp(`^${field}=(.*)$`, 'm').exec(text);
  return match ? match[1].trim() : undefined;
}

test('diagnostic summary reads the statistics abp-dns actually persists', t => {
  const run = diagFixture(t, '{"week":"2026-W50","total":2276,"blocked":348,"allowed":1928}\n');
  const r = run();
  assert.equal(r.status, 0, r.stderr);
  assert.equal(summaryField(r.stdout, 'stats_week'), '2026-W50');
  assert.equal(summaryField(r.stdout, 'stats_queries'), '2276');
  assert.equal(summaryField(r.stdout, 'stats_blocked'), '348');
  assert.equal(summaryField(r.stdout, 'stats_allowed'), '1928');
});

test('diagnostic summary still falls back to the legacy AdGuard Home counters', t => {
  const run = diagFixture(t, '{"week":"2026-W50","num_dns_queries":2276,"num_blocked_filtering":348}\n');
  const r = run();
  assert.equal(r.status, 0, r.stderr);
  assert.equal(summaryField(r.stdout, 'stats_queries'), '2276');
  assert.equal(summaryField(r.stdout, 'stats_blocked'), '348');
  assert.equal(summaryField(r.stdout, 'stats_allowed'), '0');
});

const appSource = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8')
  .replace(/^import[^\n]*\n/, '').replace(/\ninit\(\);/);

function appHarness() {
  const context = vm.createContext({
    TextEncoder,
    btoa: value => Buffer.from(value, 'binary').toString('base64'),
    document: { documentElement: {}, body: {}, addEventListener() {}, querySelector() { return null; }, querySelectorAll() { return []; } },
    localStorage: { getItem: () => null, setItem() {}, removeItem() {} },
    window: {},
    exec: () => new Promise(() => {}),
    setTimeout, clearTimeout, setInterval() { return 1; }, requestAnimationFrame() {}, cancelAnimationFrame() {},
  });
  vm.runInContext(appSource, context);
  return { context, ...vm.runInContext('({state, buildUnifiedSubscriptions, externalSubscriptionsMarkup})', context) };
}

function subscriptionFilter(overrides) {
  return { name: 'Feed', url: 'https://lists.example/feed.txt', enabled: true, rules_count: 0, ...overrides };
}

test('an unloadable subscription reports why instead of looking empty', () => {
  const h = appHarness();
  h.state.status = {
    dns_filter_json: {
      filters: [
        subscriptionFilter({ name: '缓存缺失订阅', status: 'cache_missing' }),
        subscriptionFilter({ name: '解析失败订阅', status: 'parse_error' }),
        subscriptionFilter({ name: '正常订阅', rules_count: 12, status: 'ok' }),
      ],
      whitelist_filters: [],
    },
  };
  const markup = h.externalSubscriptionsMarkup();
  assert.match(markup, /缓存缺失，待更新/);
  assert.match(markup, /规则解析失败，请更新/);
  assert.match(markup, /12 条规则/);
  assert.doesNotMatch(markup, /0 条规则/, 'a failed load must not read as an empty list');
});

test('a disabled or unrecognized subscription keeps the plain metadata line', () => {
  const h = appHarness();
  h.state.status = {
    dns_filter_json: {
      filters: [
        subscriptionFilter({ name: '已停用订阅', enabled: false, status: 'cache_missing' }),
        subscriptionFilter({ name: '旧核心订阅' }),
      ],
      whitelist_filters: [],
    },
  };
  const markup = h.externalSubscriptionsMarkup();
  assert.doesNotMatch(markup, /缓存缺失，待更新/);
  assert.match(markup, /0 条规则/);
});
