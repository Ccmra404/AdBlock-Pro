import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

const source = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8')
  .replace(/^import[^\n]*\n/, '')
  .replace(/\ninit\(\);/, '\n');

function harness() {
  const pending = [], handlers = {}, storage = new Map(), nodes = new Map();
  nodes.set('#modal', { showModal() {} });
  nodes.set('#toast', { textContent: '', hidden: false });
  const context = vm.createContext({
    TextEncoder, URL, btoa: s => Buffer.from(s).toString('base64'),
    document: { documentElement: {}, body: {}, addEventListener(n, fn) { handlers[n] = fn; }, querySelector(s) { return nodes.get(s) || null; }, querySelectorAll() { return []; } },
    localStorage: { getItem: k => storage.get(k) ?? null, setItem: (k, v) => storage.set(k, v), removeItem: k => storage.delete(k) },
    window: {},
    exec: command => new Promise(resolve => pending.push({ command, resolve })),
    setTimeout, clearTimeout, setInterval() {}, requestAnimationFrame() {},
  });
  vm.runInContext(source, context);
  const api = vm.runInContext('({state,matchSdkSignature,sdkBadgeMarkup,classifyObservedDomain,observationRows,observationSelectionTools,observationPanel,reverseCandidateDomains,aiPanelMarkup,aiResultSelectable,openAI,openAIReverse,requestAIAnalysis,monitorAI,validateAIResult,selectedAIResults,importAIResults})', context);
  return { context, pending, handlers, storage, nodes, ...api };
}

test('local SDK pre-labels are conservative and render tags plus reasons without selecting anything', () => {
  const h = harness();
  const cases = [
    ['api-access.pangolin-sdk-toutiao.com', '字节穿山甲/巨量'],
    ['log.pglstatp-toutiao.com', '字节穿山甲/巨量'],
    ['zijieapi.com', '字节跳动统计接口'],
    ['ipv4.gdt.qq.com', '腾讯广点通'],
    ['ulogs.umeng.com', '友盟统计'],
    ['e.kuaishou.com', '快手联盟'],
    ['cpro.baidu.com', '百度联盟/移动广告'],
    ['hm.baidu.com', '百度统计'],
  ];
  for (const [domain, name] of cases) {
    const hint = h.matchSdkSignature(domain);
    assert.ok(hint, domain);
    assert.equal(hint.name, name);
    assert.match(h.sdkBadgeMarkup(hint), /疑似广告\/统计 SDK/);
  }
  for (const domain of ['example.com', 'notgdt.qq.com.example', 'myumeng.com', 'sub.example.com']) {
    assert.equal(h.matchSdkSignature(domain), null, domain);
  }

  h.state.observation = { active: false, appLabel: '测试应用' };
  h.state.observationDomains = [
    { domain: 'api-access.pangolin-sdk-toutiao.com', count: 2, reason: 'NotFilteredNotFound' },
    { domain: 'login.example.com', count: 1, reason: 'FilteredBlackList', filterId: 9 },
  ];
  h.state.selectedObservationDomains = [];
  h.state.lists = { whitelist: [], blacklist: [] };
  const tools = h.observationSelectionTools();
  assert.equal(tools.includes('data-action="ai-open" disabled'), true);
  const rows = h.observationRows();
  assert.match(rows, /疑似广告\/统计 SDK（字节穿山甲\/巨量）/);
  assert.match(rows, /本地预标注：广告/);
  assert.equal(h.classifyObservedDomain(h.state.observationDomains[0]).label, '未识别，需核对');
  const checked = rows.match(/<input[^>]*data-observation-domain="api-access\.pangolin-sdk-toutiao\.com"[^>]*>/);
  assert.ok(checked);
  assert.doesNotMatch(checked[0], /\bchecked\b/);
  assert.deepEqual(Array.from(h.state.selectedObservationDomains), []);
  assert.deepEqual(Array.from(h.state.lists.whitelist), []);
  assert.deepEqual(Array.from(h.state.lists.blacklist), []);

  h.state.aiOpen = true;
  h.state.aiResults = [{ domain: 'ulogs.umeng.com', verdict: 'ad', reason: '统计上报' }];
  h.state.aiSelected = [];
  const panel = h.aiPanelMarkup();
  assert.match(panel, /疑似广告\/统计 SDK（友盟统计）/);
  assert.match(panel, /本地预标注：统计/);
  assert.doesNotMatch(panel, /data-ai-domain="ulogs\.umeng\.com"[^>]*checked/);
  assert.deepEqual(Array.from(h.state.aiSelected), []);
});

test('reverse candidates honor blocked items and client_uid app attribution without auto-selecting', async () => {
  const h = harness();
  h.state.observation = { active: false, appLabel: '异常应用', appPackage: 'com.example.target' };
  vm.runInContext('uidPackageIndex = new Map([[10123, "com.example.target"], [10124, "com.example.other"]])', h.context);
  h.state.observationDomains = [
    { domain: 'ads.target.example', count: 2, reason: 'FilteredBlackList', uids: [10123] },
    { domain: 'track.other.example', count: 1, reason: 'FilteredBlackList', filterId: 5, uids: [10124] },
    { domain: 'api.target.example', count: 1, reason: 'NotFilteredNotFound', uids: [10123] },
    { domain: 'search.example', count: 1, reason: 'FilteredSafeSearch', uids: [10123] },
    { domain: 'legacy.example', count: 1, reason: 'FilteredBlackList' },
  ];
  h.state.selectedObservationDomains = [];
  assert.deepEqual(Array.from(h.reverseCandidateDomains()), ['ads.target.example']);
  const tools = h.observationSelectionTools();
  assert.match(tools, /data-action="observe-select-reverse"[^>]*>选择误杀候选（1）/);
  assert.match(tools, /data-action="ai-reverse-open"[^>]*disabled/);
  assert.deepEqual(Array.from(h.state.selectedObservationDomains), [], 'rendering must not auto-select candidates');

  const button = { dataset: { action: 'observe-select-reverse' } };
  await h.handlers.click({ target: { closest: s => s.includes('[data-action]') ? button : null } });
  assert.deepEqual(Array.from(h.state.selectedObservationDomains), ['ads.target.example']);
  assert.match(h.observationSelectionTools(), /data-action="ai-reverse-open"[^>]*>AI 误杀排查（1）/);
  assert.equal(h.pending.length, 0);

  h.state.observationDomains = [
    { domain: 'a.example', reason: 'FilteredBlackList' },
    { domain: 'b.example', reason: 'FilteredSafeSearch' },
    { domain: 'c.example', reason: 'NotFilteredNotFound' },
  ];
  assert.deepEqual(Array.from(h.reverseCandidateDomains()), ['a.example']);
});

test('reverse AI flow keeps consent and privacy, defaults unchecked, and adds to whitelist only after confirmation', async () => {
  const h = harness();
  const reverseInput = ['cdn.example', 'normal.example', 'pglstatp-toutiao.com', 'unknown.example'];
  const reverseResults = [
    { domain: 'cdn.example', verdict: 'false_positive', reason: '可能是正常 CDN' },
    { domain: 'normal.example', verdict: 'likely_normal', reason: '可能为正常服务' },
    { domain: 'pglstatp-toutiao.com', verdict: 'keep_blocked', reason: '广告 SDK 特征明显' },
    { domain: 'unknown.example', verdict: 'unknown', reason: '证据不足' },
  ];
  Object.assign(h.state, {
    page: 'lists',
    aiConfig: { configured: true, endpoint: 'https://api.deepseek.com/chat/completions', model: 'deepseek-flash' },
    observation: { active: false, appLabel: 'Private App', appPackage: 'com.private.app' },
    observationDomains: reverseInput.map(domain => ({ domain, count: 1, reason: 'FilteredBlackList', uids: [10123] })),
    selectedObservationDomains: [...reverseInput, 'invalid;domain'],
    lists: { whitelist: [], blacklist: [] },
  });

  assert.throws(() => h.validateAIResult({ domains: ['cdn.example'], results: [{ domain: 'cdn.example', verdict: 'false_positive', reason: 'x' }] }, 'analyze'));
  assert.throws(() => h.validateAIResult({ domains: ['cdn.example'], results: [{ domain: 'cdn.example', verdict: 'ad', reason: 'x' }] }, 'false_positive'));

  const opening = h.openAIReverse();
  assert.equal(h.pending.length, 1);
  assert.match(h.pending[0].command, /ai-status/);
  h.pending.shift().resolve({ errno: 0, stdout: JSON.stringify(h.state.aiConfig) });
  await opening;
  assert.equal(h.pending.length, 0);
  const modal = h.nodes.get('#modal').innerHTML;
  assert.match(modal, /发送域名给 AI 误杀排查/);
  assert.match(modal, /api\.deepseek\.com/);
  assert.match(modal, /不会发送应用名、IP、设备标识或完整日志/);
  assert.doesNotMatch(modal, /Private App|com\.private\.app/);

  h.state.selectedObservationDomains = [];
  const submitted = h.nodes.get('#modal').callback();
  const start = h.pending.shift();
  assert.match(start.command, /ai-start/);
  const payload = JSON.parse(Buffer.from(start.command.match(/'([A-Za-z0-9+/=]+)'$/)[1], 'base64').toString());
  assert.deepEqual(payload, { domains: reverseInput, endpoint: h.state.aiConfig.endpoint, model: h.state.aiConfig.model, mode: 'false_positive' });
  assert.doesNotMatch(JSON.stringify(payload), /Private App|com\.private\.app|com\.example|10123|10\.0\.0\.1/);
  start.resolve({ errno: 0, stdout: '{"status":"queued"}' });
  await submitted;

  const poll = h.pending.shift();
  assert.match(poll.command, /ai-poll/);
  poll.resolve({ errno: 0, stdout: JSON.stringify({ status: 'success', mode: 'false_positive', domains: reverseInput, results: reverseResults }) });
  await new Promise(setImmediate);
  assert.equal(h.state.aiMode, 'false_positive');
  assert.equal(h.state.aiResults.length, 4);
  assert.equal(h.state.aiSelected.length, 0);
  assert.equal(h.state.aiBusy, false);
  assert.deepEqual(Array.from(h.state.lists.whitelist), []);
  assert.deepEqual(Array.from(h.state.lists.blacklist), []);
  assert.equal(h.storage.size, 0);

  let panel = h.aiPanelMarkup();
  assert.match(panel, /AI 误杀排查结果/);
  assert.match(panel, /疑似误杀/);
  assert.match(panel, /可能正常/);
  assert.match(panel, /仍应拦截/);
  assert.match(panel, /无法判断/);
  assert.match(panel, /疑似广告\/统计 SDK（字节穿山甲\/巨量）/);
  assert.match(panel, /加入个人白名单（0）/);
  assert.doesNotMatch(panel, /提交共享候选/);
  assert.match(panel, /data-ai-domain="pglstatp-toutiao\.com"[^>]*disabled/);
  assert.doesNotMatch(panel, /data-ai-domain="cdn\.example"[^>]*checked/);

  h.state.aiSelected = [...reverseInput];
  assert.deepEqual(Array.from(h.selectedAIResults()), ['cdn.example', 'normal.example', 'unknown.example']);
  await h.handlers.click({ target: { closest: s => s.includes('[data-action]') ? { dataset: { action: 'ai-select-all' } } : null } });
  assert.deepEqual(Array.from(h.state.aiSelected), ['cdn.example', 'normal.example', 'unknown.example']);
  assert.match(h.aiPanelMarkup(), /加入个人白名单（3）/);
  assert.equal(h.pending.length, 0);

  h.state.aiSelected = ['cdn.example'];
  h.state.aiError = '';
  const importing = h.importAIResults();
  assert.equal(h.pending.length, 2);
  const listReads = h.pending.splice(0);
  const whitelistRead = listReads.find(item => item.command.includes('list-whitelist'));
  const blacklistRead = listReads.find(item => item.command.includes('list-blacklist'));
  assert.ok(whitelistRead && blacklistRead);
  whitelistRead.resolve({ errno: 0, stdout: '' });
  blacklistRead.resolve({ errno: 0, stdout: '' });
  await importing;
  assert.match(h.nodes.get('#modal').innerHTML, /加入个人白名单/);
  assert.match(h.nodes.get('#modal').innerHTML, /合并导入 1 个域名到放行名单/);
  assert.deepEqual(Array.from(h.state.lists.whitelist), [], 'whitelist must stay unchanged before confirmation');

  vm.runInContext('render = () => {}; monitorJob = async () => 0;', h.context);
  const confirmed = h.nodes.get('#modal').callback();
  const save = h.pending.shift();
  assert.match(save.command, /config import-lists/);
  const wire = Buffer.from(save.command.match(/config import-lists '([^']+)'/)[1], 'base64').toString();
  assert.equal(wire, 'W\tcdn.example\n');
  assert.deepEqual(Array.from(h.state.lists.whitelist), [], 'saving starts only after user confirmation callback');
  save.resolve({ errno: 0, stdout: 'saved' });
  await new Promise(resolve => setTimeout(resolve, 0));
  const reloads = h.pending.splice(0);
  assert.equal(reloads.length, 2);
  const reloadWhitelist = reloads.find(item => item.command.includes('list-whitelist'));
  const reloadBlacklist = reloads.find(item => item.command.includes('list-blacklist'));
  assert.ok(reloadWhitelist && reloadBlacklist);
  reloadWhitelist.resolve({ errno: 0, stdout: 'cdn.example\n' });
  reloadBlacklist.resolve({ errno: 0, stdout: '' });
  await new Promise(resolve => setTimeout(resolve, 0));
  const applyStart = h.pending.shift();
  assert.match(applyStart.command, /start \d+ --apply-personal$/);
  applyStart.resolve({ errno: 0, stdout: 'started' });
  await confirmed;
  assert.deepEqual(Array.from(h.state.lists.whitelist), ['cdn.example']);
  assert.deepEqual(Array.from(h.state.lists.blacklist), []);
  assert.deepEqual(Array.from(h.state.aiSelected), []);
  assert.equal(h.state.aiBusy, false);
  assert.equal(h.pending.length, 0);
});

test('SDK signature suffix sets stay in 100% parity across WebUI, Kotlin App, and Go core', () => {
  const goSrc = readFileSync(new URL('../core/abp-dns/internal/querylog/sdkcounts.go', import.meta.url), 'utf8');
  const ktSrc = readFileSync(new URL('../app/src/main/kotlin/com/ccmra/adblockpro/data/AppDataParsers.kt', import.meta.url), 'utf8');
  const jsBlock = source.match(/const SDK_SIGNATURES = \[[\s\S]*?\n\];/)?.[0] || '';
  const goBlock = goSrc.match(/var sdkCategorySignatures = \[\]struct \{[\s\S]*?\n\}\{[\s\S]*?\n\}/)?.[0] || '';
  const ktBlock = ktSrc.match(/private val SDK_SIGNATURES:[\s\S]*?\n    \)/)?.[0] || '';
  assert.ok(jsBlock && goBlock && ktBlock, 'expected SDK signature tables in JS, Go, and Kotlin');

  const extractDomains = (block, re) => {
    const out = new Set();
    for (const m of block.matchAll(re)) {
      const inner = m[1];
      for (const s of inner.matchAll(/['"]([a-z0-9.-]+\.[a-z]{2,})['"]/g)) {
        out.add(s[1]);
      }
    }
    return Array.from(out).sort();
  };

  const jsDomains = extractDomains(jsBlock, /suffixes:\s*\[([^\]]+)\]/g);
  const goDomains = extractDomains(goBlock, /\[\]string\{([^}]+)\}/g);
  const ktDomains = extractDomains(ktBlock, /listOf\(([^)]+)\)/g);

  assert.ok(jsDomains.length >= 50, `expected expanded SDK suffix set, got ${jsDomains.length}`);
  assert.deepEqual(goDomains, jsDomains, 'Go sdkCategorySignatures drifted from WebUI SDK_SIGNATURES');
  assert.deepEqual(ktDomains, jsDomains, 'Kotlin AppDataParsers.SDK_SIGNATURES drifted from WebUI SDK_SIGNATURES');
});
