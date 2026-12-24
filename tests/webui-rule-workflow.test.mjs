import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';
const source=readFileSync(new URL('../webroot/app.js',import.meta.url),'utf8').replace(/^import[^\n]*\n/,'').replace(/\ninit\(\);/,'\n');
function harness() {
  const pending=[], handlers={}, storage=new Map();
  const context=vm.createContext({ TextEncoder, btoa: s=>Buffer.from(s,'binary').toString('base64'),
    document:{ documentElement:{},body:{},addEventListener(n,fn){handlers[n]=fn;},querySelector(){return null;},querySelectorAll(){return [];} },
    localStorage:{getItem:k=>storage.get(k)??null,setItem:(k,v)=>storage.set(k,v),removeItem:k=>storage.delete(k)},window:{},
    exec:command=>new Promise(resolve=>pending.push({command,resolve})),setTimeout,clearTimeout,setInterval(){return 1;},requestAnimationFrame(){},cancelAnimationFrame(){} });
  vm.runInContext(source,context);
  return {context,pending,handlers,...vm.runInContext('({state,parsePersonalImport,preparePersonalImport,importPersonalFile,importPastedRules,loadList,loadSharedRules,loadApplications,resolveApplication,applicationResults,observationPanel,observationRows,observationSelectionTools,selectedObservationDomains,observationExportText,exportObservedDomains,saveExportFile,observationAIPrompt,communityIssueUrl,parseObservationSnapshot,loadObservationResult,startJob,personalRulesPage,sharedRulesPage,logsPage,rulesPage,sourceRows,buildUnifiedSubscriptions,parseCatalogJson,externalSubscriptionsMarkup,updateExternalSubscriptionsView,sharedResultsMarkup,startObservation,savePersonalDomain,loadRuleCatalog,openRuleCatalog})',context)};
}

test('unified subscription model separates user subscriptions from unadded catalog entries and explains paired rules', () => {
  const h = harness();
  const local = '/data/adb/adblockpro/bin/userfilters/adblock-pro-source-good.txt';
  h.state.sources = [
    {id:'goodbyeads', label:'GOODBYEADS DNS（含配套放行）', url:'https://filters.example/dns.txt', enabled:'enabled'},
    {id:'10007', label:'10007 基础广告规则', url:'https://unadded.example/reward', enabled:'disabled'},
  ];
  h.state.pendingSourceAdds = ['https://pending.example/rules.txt'];
  h.state.status = {
    module_source_map: `https://filters.example/dns.txt\t${local}|https://direct.example/list.txt\t/data/adb/adblockpro/bin/userfilters/adblock-pro-source-unused.txt`,
    dns_filter_json: {
      filters: [
        { name: 'GOODBYEADS DNS', url: local, enabled: true, rules_count: 100 },
        { name: 'Direct AGH', url: 'https://direct.example/list.txt', enabled: true, rules_count: 50 },
      ],
      whitelist_filters: [],
    },
  };
  const unified = h.buildUnifiedSubscriptions();
  const direct = unified.items.find(x => x.url === 'https://direct.example/list.txt');
  assert.equal(direct?.origin, 'external');
  assert.equal(direct?.sourceUrl, '');
  const markup = h.externalSubscriptionsMarkup();
  assert.match(markup, /含配套放行（拦截与放行成对更新）/);
  assert.match(markup, /pending\.example\/rules\.txt/);
  assert.match(markup, /待更新应用/);
  assert.match(markup, /data-action="pending-cancel"/);
  assert.doesNotMatch(markup, /10007 基础广告规则/);
  const css = readFileSync(new URL('../webroot/style.css', import.meta.url), 'utf8');
  assert.match(css, /\.tag\.accent\{color:var\(--on-primary-container\);background:var\(--primary-container\)\}/);
});

test('a manual allow action refreshes both lists before applying the moved rule', async () => {
  const h = harness();
  h.state.lists.blacklist = ['ads.example']; h.state.lists.whitelist = [];
  vm.runInContext('render = () => {}; startJob = async action => { state.testApply = action; };', h.context);
  const saved = h.savePersonalDomain('add-whitelist', 'ads.example', 'whitelist');
  assert.match(h.pending[0].command, /config add-whitelist/);
  h.pending.shift().resolve({errno:0, stdout:'saved'});
  await new Promise(setImmediate);
  const reads = h.pending.splice(0);
  assert.equal(reads.length, 2);
  assert.ok(reads.some(x => x.command.includes('list-blacklist')));
  assert.ok(reads.some(x => x.command.includes('list-whitelist')));
  for (const read of reads) read.resolve({errno:0, stdout:read.command.includes('list-whitelist') ? 'ads.example\n' : ''});
  await saved;
  assert.deepEqual(Array.from(h.state.lists.blacklist), []);
  assert.deepEqual(Array.from(h.state.lists.whitelist), ['ads.example']);
  assert.equal(h.state.testApply, '--apply-personal');
});

test('TXT export sections, DNS rules and JSON import preserve blacklist and whitelist semantics',()=>{
  const h=harness();
  const txt=h.parsePersonalImport('# export\r\n[拦截名单]\r\nADS.Example\r\nads.example\n[放行名单]\nlogin.example\n@@||allow.example^\n||extra.example^');
  assert.deepEqual(JSON.parse(JSON.stringify(txt)),{blacklist:['ads.example','extra.example'],whitelist:['login.example','allow.example']});
  const json=h.parsePersonalImport(JSON.stringify({format:'adblock-pro-personal-rules',version:1,blacklist:['Ads.Example.'],whitelist:[]}));
  assert.deepEqual(Array.from(json.blacklist),['ads.example']);
});

test('import preview detects both directions of a domain overlap without changing the incoming batch', () => {
  const h = harness();
  h.state.lists.blacklist = ['ads.example', 'deep.track.example'];
  h.state.lists.whitelist = ['pay.example'];
  const incoming = h.parsePersonalImport(JSON.stringify({
    blacklist: ['ADS.Example.', 'sub.ads.example', 'track.example', 'notads.example', 'fresh.example', 'child.fresh.example'],
    whitelist: ['pay.example', 'sub.pay.example', 'new.example'],
  }));
  const preview = JSON.parse(JSON.stringify(h.preparePersonalImport(incoming)));
  assert.deepEqual(preview, {
    lists: { blacklist: ['notads.example', 'fresh.example', 'child.fresh.example'], whitelist: ['new.example'] },
    skipped: 5,
  });
});

test('import preview agrees with the original overlap rules for varied domains', () => {
  const h = harness();
  let seed = 12345;
  const random = n => { seed = (seed * 1664525 + 1013904223) >>> 0; return seed % n; };
  const domain = () => Array.from({ length: 2 + random(3) }, () => ['a', 'aa', 'b', 'shop', 'ads'][random(5)]).join('.');
  const touches = (candidate, list) => list.some(item => candidate === item || candidate.endsWith('.' + item) || item.endsWith('.' + candidate));
  for (let round = 0; round < 40; round++) {
    const old = { blacklist: Array.from({length: 40}, domain), whitelist: Array.from({length: 40}, domain) };
    const incoming = { blacklist: Array.from({length: 25}, domain), whitelist: Array.from({length: 25}, domain) };
    h.state.lists = old;
    const expected = { lists: { blacklist: [], whitelist: [] }, skipped: 0 };
    for (const kind of ['blacklist', 'whitelist']) for (const item of incoming[kind]) {
      if (touches(item, old.blacklist) || touches(item, old.whitelist)) expected.skipped++;
      else expected.lists[kind].push(item);
    }
    assert.deepEqual(JSON.parse(JSON.stringify(h.preparePersonalImport(incoming))), expected);
  }
});

test('import preview preserves overlap matching for malformed and unusually long saved lines', () => {
  const h = harness();
  const old = {
    blacklist: ['a..ads.example', '.odd.example', 'broken.example.', 'single', 'x.'.repeat(10000) + 'deep.example'],
    whitelist: ['pay.example'],
  };
  const incoming = { blacklist: ['ads.example', 'odd.example', 'broken.example', 'deep.example', 'normal.example'], whitelist: ['sub.pay.example'] };
  h.state.lists = old;
  const touches = (candidate, list) => list.some(item => candidate === item || candidate.endsWith('.' + item) || item.endsWith('.' + candidate));
  const expected = { lists: { blacklist: [], whitelist: [] }, skipped: 0 };
  for (const kind of ['blacklist', 'whitelist']) for (const item of incoming[kind]) {
    if (touches(item, old.blacklist) || touches(item, old.whitelist)) expected.skipped++;
    else expected.lists[kind].push(item);
  }
  assert.deepEqual(JSON.parse(JSON.stringify(h.preparePersonalImport(incoming))), expected);
});

test('invalid and excessive imports are rejected before executing any native command',()=>{
  const h=harness();
  for(const text of ['<script>alert(1)</script>','valid.example\nbad;command.example','[拦截名单]\n', '{"blacklist":[12]}', '{"version":0,"blacklist":["ads.example"]}', '[拦截名单]\nshared.example\n[放行名单]\nshared.example', 'x'.repeat(65537)]) assert.throws(()=>h.parsePersonalImport(text));
  assert.equal(h.pending.length,0);
});

test('local file import accepts hosts, AdAway and bindhosts lines, skips invalid hosts and unsupported rules, and honors the target', () => {
  const h = harness();
  const text = [
    '\uFEFF! adblock comment',
    '# hosts comment',
    '0.0.0.0 ads.example.com telemetry.example.com # inline',
    '127.0.0.1\ttracker.example',
    '::1 ipv6.example',
    '192.168.1.10 router.example',
    'localhost',
    '0.0.0.0 localhost.localdomain bad_domain 127.0.0.1',
    '||blocked.example^$important',
    '@@||allowed.example^$important',
    '||denyallow.example^$denyallow=ok.example',
    '||dnstype.example^$dnstype=A',
    '||unsupported.example^$domain=foo.example',
    '||wild*.example^',
    'example.com##.ad-banner',
    '/^ads?[0-9]+\\.example$/',
    '|https://url.example/ad',
    'plain.example',
    'ADS.EXAMPLE.COM',
  ].join('\r\n');
  const parsed = h.parsePersonalImport(text);
  assert.deepEqual(JSON.parse(JSON.stringify(parsed)), {
    blacklist: ['ads.example.com','telemetry.example.com','tracker.example','ipv6.example','blocked.example','plain.example'],
    whitelist: ['allowed.example'],
  });
  const allowTarget = h.parsePersonalImport('0.0.0.0 target.example\nplain.example\n||forced-block.example^\n@@||forced-allow.example^', 'allow');
  assert.deepEqual(JSON.parse(JSON.stringify(allowTarget)), {
    blacklist: ['forced-block.example'],
    whitelist: ['target.example','plain.example','forced-allow.example'],
  });
  const sections = h.parsePersonalImport('[拦截名单]\nsection-block.example\n[放行名单]\nsection-allow.example', 'allow');
  assert.deepEqual(JSON.parse(JSON.stringify(sections)), { blacklist: ['section-block.example'], whitelist: ['section-allow.example'] });
});

test('local file import still rejects unsafe text, dangerous paths and malformed formats', () => {
  const h = harness();
  for (const text of [
    'valid.example\nbad;command.example',
    'valid.example\n$(touch /tmp/x)',
    'valid.example\n`id`',
    'valid.example\n../../etc/passwd',
    'valid.example\n0.0.0.0 /etc/passwd',
    'valid.example\n/etc/shadow',
    'valid.example\nC:\\Windows\\System32',
    'valid.example\n<img src=x>',
    'valid.example\nbad && command',
    'valid.example\n"quoted"',
    '[拦截名单]\n',
    '{"blacklist":["0.0.0.0 ads.example.com"]}',
  ]) assert.throws(() => h.parsePersonalImport(text));
  assert.equal(h.pending.length, 0);
});

test('local file import skips non-domain subscription rules fail-closed while keeping dangerous input rejected', () => {
  const h = harness();
  const parsed = h.parsePersonalImport([
    '||foo.example.com^$dnsrewrite=NOERROR;A;1.2.3.4',
    '@@||allowed.example^$dnsrewrite=NOERROR;A;1.2.3.4',
    'www.example.com##.ad-banner',
    '/ads/banner.js',
    '/ads/pixel.gif?track=1',
    '@@||allowed-important.example^$important',
    '||kept.example^$important',
    'plain.example',
  ].join('\n'));
  assert.deepEqual(JSON.parse(JSON.stringify(parsed)), {
    blacklist: ['kept.example', 'plain.example'],
    whitelist: ['allowed-important.example'],
  });
  for (const text of [
    'valid.example\nfoo$bar;rm',
    'valid.example\n/ads/banner.js;rm',
    'valid.example\n/ads/../secret.txt',
    'valid.example\n/etc/ld.so.preload',
    'valid.example\nvalid.example;echo$dnsrewrite=NOERROR;A;1.2.3.4',
  ]) assert.throws(() => h.parsePersonalImport(text));
  assert.equal(h.pending.length, 0);
});

test('personal file import sends hosts rules to the selected target and applies after confirmation', async () => {
  const h = harness(), modal = { showModal() {} }, toast = {};
  h.context.document.querySelector = s => s === '#modal' ? modal : s === '#toast' ? toast : s === '#personal-import-target' ? { value: 'allow' } : null;
  h.context.setTimeout = () => 1;
  vm.runInContext('listCacheTime.whitelist = listCacheTime.blacklist = Date.now(); render = () => {};', h.context);
  await h.importPersonalFile({ size: 128, text: async () => '0.0.0.0 allowed.example # ok\n@@||ignored-allow.example^\n||blocked.example^\nlocalhost\n' });
  assert.equal(h.pending.length, 0);
  assert.match(modal.innerHTML, /新增拦截 1 个、放行 2 个/);
  const importing = modal.callback();
  assert.match(h.pending[0].command, /import-lists/);
  const encoded = h.pending[0].command.match(/import-lists '([^']+)'/)[1];
  assert.equal(Buffer.from(encoded, 'base64').toString(), 'B\tblocked.example\nW\tallowed.example\nW\tignored-allow.example\n');
  h.pending.shift().resolve({ errno: 0, stdout: 'saved' }); await new Promise(setImmediate);
  h.pending.shift().resolve({ errno: 0, stdout: 'blocked.example\n' }); await new Promise(setImmediate);
  h.pending.shift().resolve({ errno: 0, stdout: 'allowed.example\nignored-allow.example\n' }); await new Promise(setImmediate);
  assert.match(h.pending[0].command, /start \d+ --apply-personal$/);
  h.pending.shift().resolve({ errno: 0, stdout: 'started' });
  await importing;
  assert.match(toast.textContent, /已导入 3 个个人规则/);
});

test('comment-only personal lists count as zero, with duplicates normalized',async()=>{
  const h=harness(); const read=h.loadList('blacklist');
  h.pending.shift().resolve({errno:0,stdout:'# historical seed\n\n ADS.Example \nads.example\n'});await read;
  assert.deepEqual(Array.from(h.state.lists.blacklist),['ads.example']);
});

test('shared reads share one command and a failed refresh retains the last valid snapshot',async()=>{
  const h=harness(), a=h.loadSharedRules(),b=h.loadSharedRules();assert.equal(h.pending.length,1);
  h.pending.shift().resolve({errno:0,stdout:'revision=2026101401\nupdated_at=123\ndomain\tads.example\ndomain\t<script>\n'});await Promise.all([a,b]);
  assert.deepEqual(Array.from(h.state.sharedRules),['ads.example']);
  const fail=h.loadSharedRules(true);h.pending.shift().resolve({errno:1,stderr:'offline'});await fail;
  assert.deepEqual(Array.from(h.state.sharedRules),['ads.example']);assert.equal(h.state.sharedError,'offline');
});

test('name/package matching requires an unambiguous application and escapes hostile labels',()=>{
  const h=harness();h.state.apps=[{packageName:'com.coolapk.market',label:'酷安'},{packageName:'app.other.market',label:'酷安测试 <img>'}];
  h.state.appQuery='酷';h.resolveApplication();assert.equal(h.state.selectedApp,null);
  h.state.appQuery='酷安';h.resolveApplication();assert.equal(h.state.selectedApp.packageName,'com.coolapk.market');
  assert.doesNotMatch(h.applicationResults(),/<img>/);assert.match(h.applicationResults(),/&lt;img&gt;/);
  h.state.appQuery='APP.OTHER.MARKET';h.resolveApplication();assert.equal(h.state.selectedApp.packageName,'app.other.market');
  assert.match(h.observationPanel(),/<option value="10" selected>/);assert.doesNotMatch(h.observationPanel(),/<option value="60"/);
});

test('manual application refresh finds an app installed after the catalogue was cached',async()=>{
 const h=harness();let calls=0;
 h.context.listApplications=async()=>{calls++;return calls===1?[{packageName:'com.coolapk.market',label:'酷安'}]:[{packageName:'com.coolapk.market',label:'酷安'},{packageName:'com.tencent.qqmusic',label:'QQ音乐'}];};
 await h.loadApplications();await h.loadApplications();assert.equal(calls,1);
 h.state.appQuery='QQ音乐';h.resolveApplication();assert.equal(h.state.selectedApp,null);
 assert.match(h.observationPanel(),/data-action="apps-refresh"/);
 const button={dataset:{action:'apps-refresh'}};
 await h.handlers.click({target:{closest:s=>s.includes('[data-action]')?button:null}});await new Promise(setImmediate);
 assert.equal(calls,2);assert.equal(h.state.selectedApp.packageName,'com.tencent.qqmusic');
});

test('concurrent application refreshes share one host request and failed reads retain the valid catalogue',async()=>{
 const h=harness();let calls=0,resolveRead;
 h.context.listApplications=()=>{calls++;return new Promise(resolve=>{resolveRead=resolve;});};
 const a=h.loadApplications(true),b=h.loadApplications(true);assert.equal(calls,1);
 resolveRead([{packageName:'com.tencent.qqmusic',label:'QQ音乐'}]);await Promise.all([a,b]);
 h.context.listApplications=async()=>{throw new Error('host unavailable');};await h.loadApplications(true);
 assert.equal(h.state.apps[0].packageName,'com.tencent.qqmusic');assert.equal(h.state.appsError,'host unavailable');assert.equal(h.state.appsLoading,false);
});

test('returning to the visible observation page refreshes cached apps without polling other pages or active jobs',async()=>{
 const h=harness();let calls=0;
 vm.runInContext('refreshStatus=async()=>{}',h.context);
 h.state.page='lists';h.state.appsLoaded=true;h.state.appQuery='QQ音乐';
 h.context.listApplications=async()=>{calls++;return [{packageName:'com.tencent.qqmusic',label:'QQ音乐'}];};
 h.context.document.hidden=false;h.handlers.visibilitychange();await new Promise(setImmediate);
 assert.equal(calls,1);assert.equal(h.state.selectedApp.packageName,'com.tencent.qqmusic');
 for(const scenario of [{hidden:true,page:'lists',busy:false},{hidden:false,page:'home',busy:false},{hidden:false,page:'lists',busy:true}]) {
   Object.assign(h.state,{page:scenario.page,busy:scenario.busy});h.context.document.hidden=scenario.hidden;
   h.handlers.visibilitychange();await new Promise(setImmediate);
 }
 assert.equal(calls,1);assert.equal(h.pending.length,0);
});

test('shared domain lists paginate and search updates only the result container',()=>{
  const h=harness();h.state.sharedRules=Array.from({length:29},(_,i)=>`ads${i}.example`);h.state.sharedLoaded=true;
  assert.equal((h.sharedResultsMarkup().match(/class="rowitem"/g)||[]).length,10);
  h.state.sharedSearch='ads28'; assert.equal((h.sharedResultsMarkup().match(/class="rowitem"/g)||[]).length,1);
  assert.match(source, /matches\('#shared-search'\)[^\n]*renderSharedResults\(\)/);
  assert.doesNotMatch(source,/matches\('#shared-search'\)[^\n]*render\(true\)/);
});

test('shared rules page offers candidate submission instead of exporting the shared list',()=>{
 const h=harness();h.state.sharedRules=['published.example'];
 const page=h.sharedRulesPage();
 assert.match(page,/data-action="shared-submit-candidate"/);
 assert.match(page,/data-action="shared-source-add">启用共享规则/);
 assert.doesNotMatch(page,/data-action="shared-export"|导出规则/);
 assert.match(page,/手动提交/);assert.match(page,/维护者审核通过后才会进入共享规则/);
});

test('restoring the shared source saves it and immediately refreshes the source list',async()=>{
 const h=harness(),toast={textContent:'',hidden:true};
 h.context.document.querySelector=s=>s==='#toast'?toast:null;h.context.setTimeout=()=>1;
 const button={dataset:{action:'shared-source-add'}};
 const click=h.handlers.click({target:{closest:s=>s.includes('[data-action]')?button:null}});
 assert.match(h.pending[0].command,/config set-source 'shared' 'on' 'balanced'/);
 h.pending.shift().resolve({errno:0,stdout:'[+] 共享抓包规则 source state saved'});
 await new Promise(setImmediate);
 assert.match(h.pending[0].command,/config list-sources/);
 h.pending.shift().resolve({errno:0,stdout:'mode\tbalanced\nsource\tshared\t共享抓包规则\tshared\tenabled\tconfigured\tremovable\n'});
 await click;
 assert.equal(h.state.sources[0].url,'shared');
 assert.match(toast.textContent,/共享规则来源已启用/);
});

test('observation failure shows its real cause rather than the generic worker-lock message',async()=>{
 const h=harness();
 vm.runInContext('refreshStatus=async()=>{}; loadLogs=async()=>{}; syncStatusView=()=>{}; render=()=>{};',h.context);
 h.context.document.querySelector=selector=>selector==='#toast'?{}:null;
 h.context.setTimeout=cb=>{cb();return 1;};
 const result=vm.runInContext("monitorJob('987','--observe')",h.context);
 await new Promise(setImmediate);
 h.pending.shift().resolve({errno:0,stdout:'[!] 查询日志正在写入磁盘。\n[!] Task failed or another DNS operation is already running (exit 1).\nJOB_DONE=1'});
 assert.equal(await result,1);assert.equal(h.state.observationError,'[!] 查询日志正在写入磁盘。');
});


test('domain observation leads personal lists and stays out of the operation log page',()=>{
 const h=harness(), lists=h.personalRulesPage();
 assert(lists.indexOf('id="domain-observation"')<lists.indexOf('class="personal-summary"'));
 assert(lists.indexOf('class="personal-summary"')<lists.indexOf('class="segmented"'));
 assert(lists.indexOf('class="segmented"')<lists.indexOf('data-action="shared-open"'));
 assert(lists.indexOf('data-list-results="blacklist"')<lists.indexOf('data-action="shared-open"'));
 assert.equal((lists.match(/id="observe-app"/g)||[]).length,1);
 h.state.observationOpen=false;
 assert.match(h.personalRulesPage(),/data-action="observe-open"/);
 h.state.observationOpen=true;
 h.state.logs=['1000\tsuccess\t--observe\t10\tObservation completed'];
 const logs=h.logsPage();assert.match(logs,/域名观察/);assert.match(logs,/域名观察完成/);assert.doesNotMatch(logs,/Observation completed/);
 assert.doesNotMatch(logs,/id="observe-app"|id="observe-duration"|data-action="observe-start"/);
});

test('rule page has no tiers, hides unadded catalog entries, and provides add/update/more actions',()=>{
 const h=harness();h.state.sources=[
  {id:'10007',label:'10007',url:'https://rules.example/base.txt',enabled:'enabled',removable:'removable'},
  {id:'shared',label:'共享抓包规则',url:'shared',enabled:'disabled',removable:'removable'},
  {id:'custom',label:'我的订阅',url:'https://rules.example/custom.txt',enabled:'disabled',removable:'removable'}
 ];
 const page=h.rulesPage();
 assert.doesNotMatch(page,/轻量|均衡|严格|档位/);
 assert.doesNotMatch(page,/模块规则源目录/);
 assert.match(page,/data-action="sub-add-menu-toggle"/);
 assert.match(page,/data-action="update"/);
 assert.match(page,/data-action="rules-tool-open" data-tool="history"/);
 assert.match(page,/data-action="rules-tool-open" data-tool="domain-check"/);
});

test('rule page shows module and native AdGuard Home subscriptions in one unified list with manage menu',()=>{
 const h=harness();
 h.state.sources=[{id:'custom',label:'Module source',url:'https://module.example/list.txt',enabled:'enabled'}];
 const local='/data/adb/adblockpro/bin/userfilters/adblock-pro-source-abc.txt';
 h.state.status={module_source_map:`https://module.example/list.txt\t${local}|https://legacy-module.example/list.txt\t/data/adb/adblockpro/bin/userfilters/adblock-pro-source-old.txt`,dns_filter_json:{filters:[
  {name:'Manual subscription <test>',url:'https://manual.example/list.txt?token=fixture',enabled:true,rules_count:42},
  {name:'Legacy module subscription',url:'/data/adb/adblockpro/bin/userfilters/adblock-pro-source-old.txt',enabled:false,rules_count:10},
  {name:'Module source',url:local,enabled:true,rules_count:20},
  {name:'Personal rules',url:'/data/adb/adblockpro/bin/userfilters/adblock-pro-user-rules.txt',enabled:true,rules_count:4},
 ],whitelist_filters:[{name:'Manual allow list',url:'https://allow.example/list.txt',enabled:true,rules_count:3}]}};
 h.state.subscriptionManageKey = `agh:block:${local}`;
 h.state.subscriptionDetailKey = `agh:block:${local}`;
 const external=h.externalSubscriptionsMarkup();
 assert.match(external,/我的订阅/);
 assert.match(external,/Manual subscription &lt;test&gt;/);
 assert.match(external,/42 条规则/);
 assert.match(external,/放行订阅/);
 assert.match(external,/<code class="sub-full-url">https:\/\/module\.example\/list\.txt<\/code>/);
 assert.doesNotMatch(external,/已停用|已启用/,'enabled state lives only in the M3 toggle');
 assert.doesNotMatch(external,/adblock-pro-user-rules|adblock-pro-shared-app-rules/);
 assert.doesNotMatch(external,/<small>[^<]*adblock-pro-source-/,'module cache paths are not shown as the subscription address');
 assert.match(external,/data-sub-toggle=/);
 assert.match(external,/data-action="sub-manage-toggle"/);
 assert.match(external,/data-action="subscription-rename-open"/);
 assert.match(external,/data-action="sub-copy-url"/);
 assert.match(external,/data-action="subscription-remove"/);
 assert.match(h.rulesPage(),/id="external-subscriptions"/);
});

test('native subscription panel distinguishes unavailable status from empty or Go-null lists',()=>{
 const h=harness();
 assert.match(h.externalSubscriptionsMarkup(),/尚未读取 AdBlockPro DNS 订阅/);
 h.state.status={dns_health:'api_failed',dns_filter_json:{}};
 assert.match(h.externalSubscriptionsMarkup(),/暂时无法读取/);
 h.state.status={dns_filter_json:{filters:[]}};
 assert.match(h.externalSubscriptionsMarkup(),/暂时无法读取/);
 h.state.status={dns_filter_json:{filters:{},whitelist_filters:[]}};
 assert.match(h.externalSubscriptionsMarkup(),/暂时无法读取/);
 h.state.status={dns_filter_json:{filters:'bad',whitelist_filters:null}};
 assert.match(h.externalSubscriptionsMarkup(),/暂时无法读取/);
 h.state.status={dns_filter_json:{filters:null,whitelist_filters:null}};
 assert.match(h.externalSubscriptionsMarkup(),/暂无已添加的规则订阅/);
 h.state.status={dns_filter_json:{filters:[],whitelist_filters:null}};
 assert.match(h.externalSubscriptionsMarkup(),/暂无已添加的规则订阅/);
 h.state.status={dns_filter_json:{filters:[{name:'10007 基础广告规则',url:'https://filters.example/10007.txt',enabled:true,rules_count:12929}],whitelist_filters:null}};
 const liveNullAllow=h.externalSubscriptionsMarkup();
 assert.match(liveNullAllow,/10007 基础广告规则/);
 assert.doesNotMatch(liveNullAllow,/暂时无法读取/);
 h.state.status={dns_filter_json:{filters:[],whitelist_filters:[]}};
 assert.match(h.externalSubscriptionsMarkup(),/暂无已添加的规则订阅/);
});

test('pending_remove retry always verifies via backend subscription-cleanup across unreadable, absent, present, and failure states', async () => {
 const h = harness(), toast = { textContent: '', hidden: true };
 const url = 'https://deleted.example/rules.txt';
 h.context.document.querySelector = s => s === '#toast' ? toast : null;
 h.context.setTimeout = () => 1;

 // 1. AGH status unreadable + pending_remove present: retry must call subscription-cleanup, never remove-source.
 h.state.sources = [{ id: 'custom', label: '已删订阅', url, enabled: 'enabled' }];
 h.state.pendingSourceAdds = [url];
 h.state.pendingSourceRemoves = [url];
 h.state.status = { dns_filter_json: {} };
 const unreadableMarkup = h.externalSubscriptionsMarkup();
 assert.match(unreadableMarkup, /待清理删除/);
 assert.match(unreadableMarkup, /data-action="pending-remove-retry"/);
 assert.doesNotMatch(unreadableMarkup, /待更新应用/);

 const retryUnreadable = { dataset: { action: 'pending-remove-retry', subKey: `pending-remove:${url}` } };
 const p1 = h.handlers.click({ target: { closest: s => s.includes('[data-action]') ? retryUnreadable : null } });
 assert.match(h.pending[0].command, /config subscription-cleanup 'https:\/\/deleted\.example\/rules\.txt'/);
 h.pending.shift().resolve({ errno: 1, stderr: 'DNS 核心 API is unavailable.' });
 await new Promise(setImmediate);
 for (const cmd of h.pending.splice(0)) cmd.resolve({ errno: 0, stdout: cmd.command.includes('list-sources') ? `mode\tbalanced\npending_remove\t${url}\n` : 'state=active\ndns_filter_json={}\n' });
 await p1;
 assert.deepEqual(Array.from(h.state.pendingSourceRemoves), [url]);
 assert.match(toast.textContent, /DNS 核心 API is unavailable/);

 // 2. AGH already absent: retry still calls subscription-cleanup and clears tombstone on success.
 h.state.status = { dns_filter_json: { filters: [], whitelist_filters: [] } };
 const retryAbsent = { dataset: { action: 'pending-remove-retry', subKey: `pending-remove:${url}` } };
 const p2 = h.handlers.click({ target: { closest: s => s.includes('[data-action]') ? retryAbsent : null } });
 assert.match(h.pending[0].command, /config subscription-cleanup 'https:\/\/deleted\.example\/rules\.txt'/);
 h.pending.shift().resolve({ errno: 0, stdout: 'cleaned' });
 await new Promise(setImmediate);
 for (const cmd of h.pending.splice(0)) cmd.resolve({ errno: 0, stdout: cmd.command.includes('list-sources') ? 'mode\tbalanced\n' : 'state=active\ndns_filter_json={"filters":[],"whitelist_filters":[]}\n' });
 await p2;
 assert.deepEqual(Array.from(h.state.pendingSourceRemoves), []);
 assert.match(toast.textContent, /已清理残留订阅记录/);

 // 3. AGH filter still present: retry calls subscription-cleanup too.
 const local = '/data/adb/adblockpro/bin/userfilters/adblock-pro-source-del.txt';
 h.state.sources = [{ id: 'custom', label: '残留订阅', url, enabled: 'enabled' }];
 h.state.pendingSourceRemoves = [url];
 h.state.status = {
   module_source_map: `${url}\t${local}`,
   dns_filter_json: { filters: [{ name: '残留订阅', url: local, enabled: true, rules_count: 5 }], whitelist_filters: [] },
 };
 assert.match(h.externalSubscriptionsMarkup(), /待清理删除/);
 const retryPresent = { dataset: { action: 'pending-remove-retry', subKey: `agh:block:${local}` } };
 const p3 = h.handlers.click({ target: { closest: s => s.includes('[data-action]') ? retryPresent : null } });
 assert.match(h.pending[0].command, /config subscription-cleanup 'https:\/\/deleted\.example\/rules\.txt'/);
 h.pending.shift().resolve({ errno: 0, stdout: 'cleaned' });
 await new Promise(setImmediate);
 for (const cmd of h.pending.splice(0)) cmd.resolve({ errno: 0, stdout: cmd.command.includes('list-sources') ? 'mode\tbalanced\n' : 'state=active\ndns_filter_json={"filters":[],"whitelist_filters":[]}\n' });
 await p3;
});

test('removing a module subscription uses a single atomic backend call while external removal omits sourceUrl',async()=>{
 const h=harness(),modal={showModal(){}},toast={textContent:'',hidden:true};
 const local='/data/adb/adblockpro/bin/userfilters/adblock-pro-source-mod.txt';
 h.state.sources=[{id:'custom',label:'模块订阅',url:'https://mod.example/rules.txt',enabled:'enabled'}];
 h.state.status={
   module_source_map:`https://mod.example/rules.txt\t${local}`,
   dns_filter_json:{
     filters:[
       {name:'模块订阅',url:local,enabled:true,rules_count:10},
       {name:'外部订阅',url:'https://ext.example/rules.txt',enabled:true,rules_count:5}
     ],
     whitelist_filters:[]
   }
 };
 h.context.document.querySelector=s=>s==='#modal'?modal:s==='#toast'?toast:null;h.context.setTimeout=()=>1;
 const modBtn={dataset:{action:'subscription-remove',subKey:`agh:block:${local}`}};
 await h.handlers.click({target:{closest:s=>s.includes('[data-action]')?modBtn:null}});
 assert.match(modal.innerHTML,/自动更新不会再恢复/);
 const removeMod=modal.callback();
 assert.match(h.pending[0].command,/config subscription-remove '\/data\/adb\/adblockpro\/bin\/userfilters\/adblock-pro-source-mod\.txt' 'block' 'https:\/\/mod\.example\/rules\.txt'/);
 h.pending.shift().resolve({errno:0,stdout:'removed'});
 const afterModStatus = 'state=active\ndns_filter_json=' + JSON.stringify({
   filters:[{name:'外部订阅',url:'https://ext.example/rules.txt',enabled:true,rules_count:5}],
   whitelist_filters:[]
 }) + '\n';
 const drainPending = async (statusStdout) => {
   for (let i = 0; i < 6; i++) {
     await new Promise(setImmediate);
     for (const cmd of h.pending.splice(0)) {
       cmd.resolve({errno:0,stdout:cmd.command.includes('list-sources')?'mode\tbalanced\n':statusStdout});
     }
   }
 };
 await drainPending(afterModStatus);
 await removeMod;

 const extBtn={dataset:{action:'subscription-remove',subKey:'agh:block:https://ext.example/rules.txt'}};
 await h.handlers.click({target:{closest:s=>s.includes('[data-action]')?extBtn:null}});
 const removeExt=modal.callback();
 assert.match(h.pending[0].command,/config subscription-remove 'https:\/\/ext\.example\/rules\.txt' 'block' \d+$/);
 h.pending.shift().resolve({errno:0,stdout:'removed'});
 await drainPending('state=active\ndns_filter_json={"filters":[],"whitelist_filters":[]}\n');
 await removeExt;
});

test('failed subscription toggle restores switch state and shared rules page preserves disable/remove controls', async () => {
 const h = harness(), toast = { textContent: '', hidden: true };
 h.state.sources = [{ id: 'shared', label: '共享抓包规则', url: 'shared', enabled: 'enabled' }];
 assert.match(h.sharedRulesPage(), /data-action="shared-source-disable"/);
 assert.match(h.sharedRulesPage(), /data-action="shared-source-remove"/);
 h.state.sources = [{ id: 'shared', label: '共享抓包规则', url: 'shared', enabled: 'disabled' }];
 assert.match(h.sharedRulesPage(), /data-action="shared-source-add"/);

 const url = 'https://ext.example/rules.txt';
 h.state.status = { dns_filter_json: { filters: [{ name: 'Ext', url, enabled: true }], whitelist_filters: [] } };
 h.context.document.querySelector = s => s === '#toast' ? toast : null;
 h.context.setTimeout = () => 1;
 const input = {
   checked: false,
   disabled: false,
   dataset: { subToggle: `agh:block:${url}` },
   matches: sel => sel === '[data-sub-toggle]',
   closest: () => null,
 };
 const togglePromise = h.handlers.change({ target: input });
 assert.match(h.pending[0].command, /config subscription-set 'https:\/\/ext\.example\/rules\.txt' 'block' 'enabled' 'false'/);
 h.pending.shift().resolve({ errno: 1, stderr: 'API failed' });
 await new Promise(setImmediate);
 h.pending.shift().resolve({ errno: 1, stderr: 'status failed' });
 await togglePromise;
 assert.equal(input.checked, true);
 assert.match(toast.textContent, /API failed/);

 // Module-managed subscription toggle must pass original sourceUrl so set-source stays in sync for future updates.
 const local = '/data/adb/adblockpro/bin/userfilters/adblock-pro-source-1234.txt';
 const sourceUrl = 'https://module.example/awa.txt';
 h.state.status = {
   module_source_map: `${sourceUrl}\t${local}`,
   dns_filter_json: { filters: [{ name: '秋风规则', url: local, enabled: false }], whitelist_filters: [] },
 };
 const modInput = {
   checked: true,
   disabled: false,
   dataset: { subToggle: `agh:block:${local}` },
   matches: sel => sel === '[data-sub-toggle]',
   closest: () => null,
 };
 const modToggle = h.handlers.change({ target: modInput });
 assert.match(h.pending[0].command, /config subscription-set '\/data\/adb\/adblockpro\/bin\/userfilters\/adblock-pro-source-1234\.txt' 'block' 'enabled' 'true' 'https:\/\/module\.example\/awa\.txt'/);
 h.pending.shift().resolve({ errno: 0, stdout: '[+] ok' });
 await new Promise(setImmediate);
 h.pending.shift().resolve({ errno: 0, stdout: `state=active\nmodule_source_map=${sourceUrl}\t${local}\ndns_filter_json={"filters":[{"name":"秋风规则","url":"${local}","enabled":true}],"whitelist_filters":[]}\n` });
 await new Promise(setImmediate);
 assert.match(h.pending[0].command, /list-sources/);
 h.pending.shift().resolve({ errno: 0, stdout: `mode\tbalanced\nsource\tawa-full\t秋风规则\t${sourceUrl}\tenabled\tcatalog\tremovable\n` });
 await modToggle;
 assert.equal(toast.textContent, '订阅已启用');
});

test('operation log page can copy recent detailed task output',async()=>{
 const h=harness(),toast={};let copied='';
 h.context.document.querySelector=s=>s==='#toast'?toast:null;
 h.context.navigator={clipboard:{writeText:async text=>{copied=text;}}};h.context.setTimeout=()=>1;
 assert.match(h.logsPage(),/aria-label="复制日志"[^>]*data-action="logs-copy"/);
 const button={dataset:{action:'logs-copy'}};
 const click=h.handlers.click({target:{closest:s=>s.includes('[data-action]')?button:null}});
 assert.equal(h.pending.length,1);assert.match(h.pending[0].command,/recent-full$/);
 h.pending[0].resolve({errno:0,stdout:'===== 最新任务 =====\nsubscription timed out'});
 await click;
 assert.match(copied,/subscription timed out/);assert.match(toast.textContent,/已复制/);
});

test('results start collapsed, preserve the user toggle across renders, and offer safe allow actions',async()=>{
 const h=harness();h.state.observation={id:'123',active:false,appLabel:'酷安'};
 h.state.observationDomains=[{domain:'ads.example',count:2,reason:'FilteredBlackList',filterId:123}];
 assert.match(h.personalRulesPage(),/id="domain-observation"/,'observation card opens by default');
 assert.match(h.observationPanel(),/<details id="observe-results" class="observe-results" >/);
 assert.doesNotMatch(h.observationPanel(),/<details[^>]*\sopen(?:\s|>)/);
 assert.match(h.observationPanel(),/data-action="observe-allow"/);assert.doesNotMatch(h.observationRows(),/data-action="observe-add"/);
 await h.handlers.toggle({target:{matches:s=>s==='#observe-results',open:true}});
 assert.match(h.personalRulesPage(),/<details id="observe-results" class="observe-results" open>/);
 assert.equal(h.pending.length,0,'opening results does not run another native command');
 h.state.lists.whitelist=['ads.example'];assert.doesNotMatch(h.observationRows(),/data-action="observe-allow"/);
});

test('observation identifies safety policies and does not call safe-search rewriting a subscription block',()=>{
 const h=harness();
 h.state.observationDomains=[
  {domain:'safe.example',count:1,reason:'FilteredSafeBrowsing'},
  {domain:'parental.example',count:1,reason:'FilteredParental'},
  {domain:'search.example',count:1,reason:'FilteredSafeSearch'},
 ];
 const rows=h.observationRows();
 assert.match(rows,/安全浏览拦截/);
 assert.match(rows,/家长控制拦截/);
 assert.match(rows,/安全搜索已改写/);
 assert.doesNotMatch(rows,/订阅已拦截/);
});

test('observed domains can be selected in batches and exports contain only chosen domains',()=>{
 const h=harness();
 h.state.observation={id:'123',active:false,appLabel:'Banking App',appPackage:'com.private.bank'};
 h.state.observationDomains=[{domain:'ads.example',count:2},{domain:'api.example',count:1}];
 h.state.selectedObservationDomains=['ads.example','invalid;example','ads.example'];
 assert.deepEqual(Array.from(h.selectedObservationDomains()),['ads.example']);
 const panel=h.observationPanel();
 assert.match(panel,/data-action="observe-select-visible"/);
 assert.match(panel,/data-action="observe-copy-ai"/);
 assert.match(panel,/data-action="observe-export"/);
 assert.match(panel,/data-action="observe-import-personal"/);
 assert.doesNotMatch(panel,/observe-share-copy|复制社区贡献内容/);
 assert.deepEqual(h.observationExportText(),'ads.example\n');
 const prompt=h.observationAIPrompt();
 assert.match(prompt,/ads\.example/);assert.doesNotMatch(prompt,/api\.example|Banking App|com\.private\.bank/);
 assert.match(h.observationSelectionTools(),/1 个已选/);
});

test('observation pages mark only valid selected domains among large results', () => {
 const h=harness();
 h.state.observationDomains=Array.from({length:2000},(_,i)=>({domain:`domain${i}.example`,count:1}));
 h.state.selectedObservationDomains=['domain0.example','domain9.example','domain1999.example','not-observed.example','domain0.example'];
 const first=h.observationRows();
 assert.equal((first.match(/ checked>/g)||[]).length,2);
 assert.match(first,/data-observation-domain="domain0\.example"[^>]* checked>/);
 assert.match(first,/data-observation-domain="domain9\.example"[^>]* checked>/);
 h.state.observationPage=199;
 const last=h.observationRows();
 assert.equal((last.match(/ checked>/g)||[]).length,1);
 assert.match(last,/data-observation-domain="domain1999\.example"[^>]* checked>/);
});

test('shared submission link includes only selected observed domains and requires manual review',async()=>{
 const h=harness(),toast={};
 h.state.rulesView='shared';h.state.observation={appLabel:'Private Banking App',appPackage:'com.private.bank'};
 h.state.observationDomains=[{domain:'ads.example'},{domain:'api.example'}];h.state.selectedObservationDomains=['ads.example'];
 const url=new URL(h.communityIssueUrl());
 assert.equal(url.origin,'https://github.com');assert.equal(url.pathname,'/Ccmra404/AdBlock-Pro/issues/new');
 assert.equal(url.searchParams.get('template'),'shared-rule-candidate.md');
 const body=url.searchParams.get('body');
 assert.match(body,/ads\.example/);assert.doesNotMatch(body,/api\.example|Private Banking App|com\.private\.bank/);
 assert.match(body,/维护者会检查/);assert.match(body,/原始 DNS 查询日志/);
 h.context.document.querySelector=s=>s==='#toast'?toast:null;
 h.context.navigator={clipboard:{writeText:async text=>{h.copied=text;}}};h.context.setTimeout=()=>1;
 const button={dataset:{action:'shared-submit-candidate'}};
 await h.handlers.click({target:{closest:s=>s.includes('[data-action]')?button:null}});
 assert.equal(h.copied,url.href);assert.match(toast.textContent,/手动提交/);
});

test('shared candidate submission without a selection returns to observation and explains what to do',async()=>{
 const h=harness(),toast={};h.state.rulesView='shared';h.context.document.querySelector=s=>s==='#toast'?toast:null;
 vm.runInContext('render=()=>{}',h.context);h.context.setTimeout=()=>1;
 const button={dataset:{action:'shared-submit-candidate'}};
 await h.handlers.click({target:{closest:s=>s.includes('[data-action]')?button:null}});
 assert.equal(h.state.rulesView,'local');assert.equal(h.state.observationResultsOpen,true);assert.match(toast.textContent,/先在域名观察结果中选择候选域名/);
});

test('TXT export downloads only selected valid domains',async()=>{
 const h=harness(),downloads=[];h.state.observationDomains=[{domain:'ads.example'},{domain:'service.example'}];h.state.selectedObservationDomains=['ads.example','invalid;domain'];
 h.context.Blob=class {constructor(parts,options){this.parts=parts;this.options=options;}};
 h.context.URL={createObjectURL:blob=>{h.downloadBlob=blob;return 'blob:test';},revokeObjectURL(){}};
 h.context.document.createElement=()=>({click(){downloads.push({href:this.href,download:this.download});}});
 h.context.setTimeout=()=>1;await h.exportObservedDomains();
 assert.deepEqual(downloads,[{href:'blob:test',download:'AdBlock-Pro-observed-domains.txt'}]);
 assert.equal(h.downloadBlob.parts[0],'ads.example\n');assert.equal(h.downloadBlob.options.type,'text/plain;charset=utf-8');
});

test('device exports write UTF-8 text through the fixed module download path',async()=>{
 const h=harness();h.context.window.ksu={};
 const content='广告.example\n';
 const saving=h.saveExportFile('observed-domains',content,'AdBlock-Pro-observed-domains.txt','text/plain;charset=utf-8');
 const request=h.pending.shift();
 assert.match(request.command,/config export-file observed-domains \d+ '[A-Za-z0-9+/=]+'$/);
 const encoded=request.command.match(/'([A-Za-z0-9+/=]+)'$/)[1];
 assert.equal(Buffer.from(encoded,'base64').toString('utf8'),content);
 request.resolve({errno:0,stdout:'exported_path=/sdcard/Download/AdBlock Pro/AdBlock-Pro-observed-domains-123.txt'});
 assert.equal(await saving,'/sdcard/Download/AdBlock Pro/AdBlock-Pro-observed-domains-123.txt');
});

test('a new observation clears old selection and loaded results cannot revive it',async()=>{
 const h=harness();h.state.selectedObservationDomains=['ads.example'];h.context.setTimeout=()=>1;vm.runInContext('render=()=>{}',h.context);
 const starting=h.startJob('--observe','10',{appLabel:'Test App',appPackage:'com.test.app'});
 h.pending.shift().resolve({errno:0,stdout:'started'});await starting;
 assert.deepEqual(Array.from(h.state.selectedObservationDomains),[]);
 h.state.selectedObservationDomains=['ads.example'];h.state.observation={id:'123',startedAt:1000,active:true};
 const loading=h.loadObservationResult('123');
 h.pending.shift().resolve({errno:0,stdout:JSON.stringify([{time:'1970-01-01T00:00:02Z',question:{name:'ads.example'}}])});await new Promise(setImmediate);
 h.pending.shift().resolve({errno:0,stdout:'cleaned'});await loading;
 assert.deepEqual(Array.from(h.state.selectedObservationDomains),[]);
 assert.deepEqual(Array.from(h.state.observationDomains,domain=>domain.domain),['ads.example']);
});

test('observation shows previously seen domains again when queried in this window and merges pages',()=>{
 const h=harness();
 const page1=JSON.stringify({data:[{time:'1970-01-01T00:00:02Z',question:{name:'ads.example'}},{time:'1970-01-01T00:00:00Z',question:{name:'outside.example'}}]});
 const page2=JSON.stringify({data:[{time:'1970-01-01T00:00:03Z',question:{name:'ads.example'}},{time:'1970-01-01T00:00:03Z',question:{name:'old.example'}}]});
 const parsed=h.parseObservationSnapshot(`${page1}\n__ABP_PAGE__\n${page2}\n__ABP_META__truncated=0\n`,1000);
 assert.deepEqual(Array.from(parsed.domains,entry=>[entry.domain,entry.count]),[['ads.example',2],['old.example',1]]);
 assert.equal(parsed.truncated,false);
 h.state.observation={active:false,appLabel:'测试'};h.state.observationDomains=parsed.domains;
 assert.match(h.observationPanel(),/本次观察域名|个域名/);assert.doesNotMatch(h.observationPanel(),/个新域名/);
});

test('observation warns when the private DNS snapshot reached its page cap',()=>{
 const h=harness();h.state.observation={active:false,appLabel:'测试'};h.state.observationTruncated=true;
 h.state.observationDomains=[{domain:'ads.example',count:1}];
 assert.match(h.observationPanel(),/最多读取 2,000 条 DNS 记录，结果可能不完整/);
});

test('community candidate template requires privacy review and maintainer validation',()=>{
 const template=readFileSync(new URL('../.github/ISSUE_TEMPLATE/shared-rule-candidate.md',import.meta.url),'utf8');
 assert.match(template,/name: 共享规则候选/);assert.match(template,/原始 DNS 查询日志/);
 assert.match(template,/未经审核的候选不会进入共享规则/);
});

test('selected observed domains are imported only after explicit confirmation and do not override whitelist entries',async()=>{
 const h=harness(),modal={showModal(){}},toast={};
 h.state.observationDomains=[{domain:'ads.example',count:2},{domain:'allowed.example',count:1}];
 h.state.selectedObservationDomains=['ads.example','allowed.example'];
 h.state.lists.whitelist=['allowed.example'];
 vm.runInContext('listCacheTime.whitelist = listCacheTime.blacklist = Date.now();', h.context);
 h.context.document.querySelector=s=>s==='#modal'?modal:s==='#toast'?toast:null;
 h.context.setTimeout=()=>1;
 vm.runInContext('render=()=>{}',h.context);
 const button={dataset:{action:'observe-import-personal'}};
 await h.handlers.click({target:{closest:s=>s.includes('[data-action]')?button:null}});
 assert.equal(h.pending.length,0);assert.match(modal.innerHTML,/加入个人拦截名单/);
 const confirmed=modal.callback();
 assert.match(h.pending[0].command,/import-lists/);
 const encoded=h.pending[0].command.match(/import-lists '([^']+)'/)[1];
 assert.equal(Buffer.from(encoded,'base64').toString(),'B\tads.example\n');
 h.pending.shift().resolve({errno:0,stdout:'saved'});await new Promise(setImmediate);
 assert.match(h.pending[0].command,/config list-blacklist/);
 h.pending.shift().resolve({errno:0,stdout:'ads.example\n'});await new Promise(setImmediate);
 h.pending.shift().resolve({errno:0,stdout:'allowed.example\n'});await new Promise(setImmediate);
 assert.match(h.pending[0].command,/start \d+ --apply-personal$/);h.pending.shift().resolve({errno:0,stdout:'started'});await confirmed;
 assert.deepEqual(Array.from(h.state.selectedObservationDomains),[]);
 assert.match(toast.textContent,/已加入个人拦截名单/);
});

test('observed-domain import skips existing parent and child rules without changing the selected batch', async () => {
 const h=harness(),modal={showModal(){}};
 const selected=['ads.allowed.example','blocked.example','tracker.example','new.example','child.new.example'];
 h.state.observationDomains=selected.map(domain=>({domain,count:1}));
 h.state.selectedObservationDomains=selected;
 h.state.lists.whitelist=['allowed.example'];
 vm.runInContext('listCacheTime.whitelist = listCacheTime.blacklist = Date.now();', h.context);
 h.state.lists.blacklist=['blocked.example','deep.tracker.example'];
 vm.runInContext('listCacheTime.whitelist = listCacheTime.blacklist = Date.now();', h.context);
 h.context.document.querySelector=s=>s==='#modal'?modal:null;
 const button={dataset:{action:'observe-import-personal'}};
 await h.handlers.click({target:{closest:s=>s.includes('[data-action]')?button:null}});
 assert.equal(h.pending.length,0);
 assert.match(modal.innerHTML,/新增 2 个拦截域名，跳过现有黑白名单重复或重叠项 3 个/);
 assert.deepEqual(Array.from(h.state.selectedObservationDomains),selected);
});

test('AI or manual TXT import previews additions and skips existing or overlapping entries until confirmed',async()=>{
 const h=harness(),modal={showModal(){}},toast={};h.state.lists.blacklist=['ads.example'];h.state.lists.whitelist=['login.example'];
 vm.runInContext('listCacheTime.whitelist = listCacheTime.blacklist = Date.now();', h.context);
 h.context.document.querySelector=s=>s==='#modal'?modal:s==='#toast'?toast:null;h.context.setTimeout=()=>1;vm.runInContext('render=()=>{}',h.context);
 await h.importPersonalFile({size:100,text:async()=> '[拦截名单]\nads.example\nnew.example\n[放行名单]\nlogin.example\napi.login.example\nallow.example'});
 assert.equal(h.pending.length,0);assert.match(modal.innerHTML,/新增拦截 1 个、放行 1 个；跳过现有名单重复或冲突项 3 个/);
 const importing=modal.callback();assert.match(h.pending[0].command,/import-lists/);
 const encoded=h.pending[0].command.match(/import-lists '([^']+)'/)[1];assert.equal(Buffer.from(encoded,'base64').toString(),'B\tnew.example\nW\tallow.example\n');
 h.pending.shift().resolve({errno:0,stdout:'saved'});await new Promise(setImmediate);
 h.pending.shift().resolve({errno:0,stdout:'ads.example\nnew.example\n'});await new Promise(setImmediate);
 h.pending.shift().resolve({errno:0,stdout:'login.example\nallow.example\n'});await new Promise(setImmediate);
 assert.match(h.pending[0].command,/start \d+ --apply-personal$/);h.pending.shift().resolve({errno:0,stdout:'started'});await importing;
 assert.match(toast.textContent,/已导入 2 个个人规则/);
});

test('personal file and observation imports wait for unloaded lists and block on list read failure', async () => {
  const h = harness(), modal = { showModal() {} }, toast = {};
  h.context.document.querySelector = s => s === '#modal' ? modal : s === '#toast' ? toast : null;
  h.context.setTimeout = () => 1;
  vm.runInContext('render = () => {};', h.context);

  // 1) Delayed list read: whitelist already contains example.com, so ads.example.com must be skipped.
  const importing = h.importPersonalFile({ size: 64, text: async () => '[拦截名单]\nads.example.com\n' });
  await new Promise(setImmediate);
  const reads = h.pending.splice(0);
  assert.equal(reads.length, 2);
  for (const r of reads) r.resolve({ errno: 0, stdout: r.command.includes('list-whitelist') ? 'example.com\n' : '' });
  await assert.rejects(importing, /没有新域名可导入/);

  // 2) Failed list read on observe-import-personal: must report error and must not open confirm modal.
  h.state.observationDomains = [{ domain: 'ads.example.com', count: 1 }];
  h.state.selectedObservationDomains = ['ads.example.com'];
  vm.runInContext('listCacheTime.whitelist = listCacheTime.blacklist = 0;', h.context);
  modal.innerHTML = '';
  const button = { dataset: { action: 'observe-import-personal' } };
  const clicking = h.handlers.click({ target: { closest: s => s.includes('[data-action]') ? button : null } });
  await new Promise(setImmediate);
  const failReads = h.pending.splice(0);
  assert.equal(failReads.length, 2);
  failReads[0].resolve({ errno: 1, stderr: 'read failed' });
  failReads[1].resolve({ errno: 0, stdout: '' });
  await clicking;
  assert.equal(modal.innerHTML, '');
  assert.match(toast.textContent, /请先刷新本机名单/);
});

test('allowing an observed domain confirms first, then saves the whitelist and refreshes its count',async()=>{
 const h=harness(),modal={showModal(){}},toast={};
 h.context.document.querySelector=s=>s==='#modal'?modal:s==='#toast'?toast:null;
 h.context.setTimeout=()=>1;
 vm.runInContext('render=()=>{}',h.context);
 const button={dataset:{action:'observe-allow',domain:'ads.example'}};
 await h.handlers.click({target:{closest:s=>s.includes('[data-action]')?button:null}});
 assert.equal(h.pending.length,0);assert.match(modal.innerHTML,/加入个人白名单/);
 const confirmed=modal.callback();assert.match(h.pending[0].command,/config add-whitelist 'ads.example'/);
 h.pending.shift().resolve({errno:0,stdout:'saved'});await new Promise(setImmediate);
 assert.equal(h.pending.length,2);
 for(const read of h.pending.splice(0)) read.resolve({errno:0,stdout:read.command.includes('list-whitelist')?'ads.example\n':''});
 await new Promise(setImmediate);
 assert.match(h.pending[0].command,/start \d+ --apply-personal$/);h.pending.shift().resolve({errno:0,stdout:'started'});await confirmed;
 assert.deepEqual(Array.from(h.state.lists.whitelist),['ads.example']);assert.equal(h.state.job.action,'--apply-personal');assert.match(h.state.personalApplyMessage,/正在应用/);
});

test('updated rules overview distinguishes missing data from a real zero count', () => {
 const h=harness();
 h.state.status={};
 assert.match(h.rulesPage(), /data-rule-count>—</);
 h.state.status={blocked:'0'};
 assert.match(h.rulesPage(), /data-rule-count>0</);
 assert.match(h.rulesPage(), /id="external-subscriptions"/);
});

test('parseCatalogJson validates bundled rules/catalog.json and rejects invalid payloads', () => {
 const h = harness();
 const raw = readFileSync(new URL('../rules/catalog.json', import.meta.url), 'utf8');
 const catalog = h.parseCatalogJson(raw);
 assert.equal(catalog.schemaVersion, 1);
 assert.ok(catalog.items.length >= 7);
 assert.throws(() => h.parseCatalogJson('{"schemaVersion":2,"revision":1,"items":[]}'));
 assert.throws(() => h.parseCatalogJson(JSON.stringify({
   schemaVersion: 1,
   revision: 1,
   items: [{ id: 'bad', name: 'Bad', category: 'test', description: 'desc', url: 'http://insecure.example/a.txt', listType: 'block', format: 'adblock-dns', source: 'x' }]
 })));
});

test('operation logs use recorded dates and handle unknown dates without fabricating a time', () => {
 const h=harness(), today=new Date(2026,11,6,12), yesterday=new Date(2026,11,5,12);
 h.state.logs=[
  String(+today)+'\tsuccess\t--update\t\tRules updated',
  String(+today-2000)+'\tsuccess\t--diagnose\t\tDiagnostic complete',
  String(+yesterday)+'\tfailure\t--restart\t\tCore stopped',
  '99999999999999999999\trunning\t--observe\t\tWaiting',
  '0\tsuccess\t--update\t\tUnknown time'
 ];
 const page=h.logsPage();
 assert.equal((page.match(/class="log-day"/g)||[]).length,3);
 assert.match(page,/日期未知/);
 assert.match(page,/时间未知/);
 assert.doesNotMatch(page,/Invalid Date/);
 assert.match(page,/datetime="/);
 assert.match(page,/class="log-day-rows m3-group"/);
 assert.match(page,/class="search-field"/);
 assert.doesNotMatch(page,/Rules updated|Diagnostic complete|Core stopped/,'raw English log summaries are hidden in the list');
 assert.doesNotMatch(page,/log-tag">成功</,'success rows rely on the green check instead of a text badge');
 h.state.logFilter='failure';
 const filtered=h.logsPage();
 assert.match(filtered,/DNS 核心已停止/);
 assert.doesNotMatch(filtered,/规则更新完成/);
});

test('personal rules page offers a paste importer compatible with AdAway and bindhosts',()=>{
  const h=harness();
  const page=h.personalRulesPage();
  assert.match(page,/class="m3-row group-disclosure paste-import"/);
  assert.match(page,/<summary class="action-row">.*<strong>导入规则<\/strong><small>兼容 AdAway \/ bindhosts<\/small>/);
  assert.match(page,/id="personal-import-target"/);
  assert.match(page,/<option value="block">拦截黑名单<\/option>/);
  assert.match(page,/<option value="allow">放行白名单<\/option>/);
  assert.match(page,/id="personal-import-text"/);
  assert.match(page,/data-action="personal-import-paste"/);
});

test('paste importer sends raw text to import-personal and reports added and skipped counts',async()=>{
  const h=harness(),toast={textContent:'',hidden:true};
  h.state.page='lists';
  const fields={'#personal-import-target':{value:'block'},'#personal-import-text':{value:'0.0.0.0 ads.example\n||tracker.example^'},'#toast':toast};
  h.context.document.querySelector=s=>fields[s]||null;
  vm.runInContext('render = () => {}; applyPersonalRules = async () => { state.applied = true; };',h.context);
  const importing=h.importPastedRules();
  const call=h.pending.shift();
  assert.match(call.command,/config import-personal 'block' '([A-Za-z0-9+/=]+)' \d+$/);
  const encoded=call.command.match(/'([A-Za-z0-9+/=]+)' \d+$/)[1];
  assert.equal(Buffer.from(encoded,'base64').toString('utf8'),'0.0.0.0 ads.example\n||tracker.example^');
  call.resolve({errno:0,stdout:'imported=2 skipped=1\n[+] 已导入 2 条'});
  await new Promise(setImmediate);
  const reads=h.pending.splice(0);
  assert.equal(reads.length,2);
  for(const read of reads) read.resolve({errno:0,stdout:read.command.includes('list-blacklist')?'ads.example\ntracker.example\n':''});
  await importing;
  assert.match(h.state.personalImportMessage,/已导入 2 个域名到拦截黑名单/);
  assert.match(h.state.personalImportMessage,/跳过 1 个/);
  assert.equal(h.state.personalImportError,false);assert.equal(h.state.applied,true);
  assert.match(toast.textContent,/已导入 2 个域名/);
});

test('paste importer rejects an empty paste without calling the backend',async()=>{
  const h=harness();
  h.context.document.querySelector=s=>s==='#personal-import-target'?{value:'allow'}:s==='#personal-import-text'?{value:'  \n# only comments\n'}:null;
  await assert.rejects(h.importPastedRules(),/请粘贴要导入的规则文本/);
  assert.equal(h.pending.length,0);
});

test('personal rules use flat grouped lists, icon delete buttons, and circular add button',()=>{
 const h=harness();
 h.state.lists={blacklist:['ads.example.com'],whitelist:['ok.example.com']};
 const html=h.personalRulesPage();
 assert.match(html,/class="list-section"/);
 assert.match(html,/class="btn btn-primary btn-icon-round"[^>]*aria-label="添加到拦截名单"/);
 assert.match(html,/class="btn btn-icon-danger"[^>]*data-action="list-delete"[^>]*aria-label="删除 ads\.example\.com"/);
 assert.match(html,/class="search-field"/);
});

test('external subscriptions keep open menu and rename draft when periodic status refresh has unchanged data',()=>{
 const h=harness();
 h.state.status={module_source_map:'',dns_filter_json:{filters:[{name:'SubA',url:'https://sub.example/a.txt',enabled:true,rules_count:12}],whitelist_filters:[]}};
 const sig=h.externalSubscriptionsMarkup().match(/data-sub-sig="([^"]+)"/)?.[1];
 assert.ok(sig);
 let replaced=0;
 const panel={
  dataset:{subSig:sig},
  querySelector(){return null;},
  querySelectorAll(){return [];},
  get outerHTML(){return '<section id="external-subscriptions" data-sub-sig="'+sig+'"></section>';},
  set outerHTML(_){replaced+=1;},
 };
 const prevDoc=h.context.document.querySelector;
 h.context.document.querySelector=sel=>sel==='#external-subscriptions'?panel:prevDoc.call(h.context.document,sel);
 h.updateExternalSubscriptionsView();
 assert.equal(replaced,0,'unchanged signature must not replace subscription DOM');
 h.state.status={module_source_map:'',dns_filter_json:{filters:[{name:'SubA',url:'https://sub.example/a.txt',enabled:false,rules_count:12}],whitelist_filters:[]}};
 h.updateExternalSubscriptionsView();
 assert.equal(replaced,1,'changed subscription data must update DOM');
});

test('rule catalog refresh tries domestic mirrors and reports the refreshed revision', async () => {
 const script = readFileSync(new URL('../webui-config.sh', import.meta.url), 'utf8');
 assert.doesNotMatch(script, /https:\/\/ghfast\.top\/raw\.githubusercontent\.com\/Ccmra404\/AdBlock-Pro\/main\/rules\/catalog\.json/);
 assert.match(script, /https:\/\/edgeone\.gh-proxy\.org\/https:\/\/raw\.githubusercontent\.com\/Ccmra404\/AdBlock-Pro\/main\/rules\/catalog\.json/);
 assert.match(script, /https:\/\/gcore\.jsdelivr\.net\/gh\/Ccmra404\/AdBlock-Pro@main\/rules\/catalog\.json/);
 assert.match(script, /--connect-timeout 4 --max-time 8/);
 const h = harness();
 const toastNode = { textContent: '', hidden: true };
 h.context.document.querySelector = sel => (sel === '#toast' ? toastNode : null);
 h.state.page = 'logs';
 h.state.catalog = { schemaVersion: 1, revision: 3, items: [] };
 const item = { id: 'demo', name: 'Demo', category: 'ads', description: 'demo', url: 'https://rules.example/demo.txt', listType: 'block', format: 'adblock-dns', source: 'demo' };
 const pendingRefresh = h.loadRuleCatalog(true);
 assert.equal(h.pending.length, 1);
 assert.match(h.pending[0].command, /rule-catalog refresh$/);
 h.pending[0].resolve({ errno: 0, stdout: JSON.stringify({ schemaVersion: 1, revision: 5, items: [item] }) });
 await pendingRefresh;
 assert.equal(h.state.catalog.revision, 5);
 assert.equal(toastNode.hidden, false);
 assert.match(toastNode.textContent, /推荐目录已更新至修订 5/);
 const pendingSame = h.loadRuleCatalog(true);
 h.pending[1].resolve({ errno: 0, stdout: JSON.stringify({ schemaVersion: 1, revision: 5, items: [item] }) });
 await pendingSame;
 assert.equal(h.state.catalog.revision, 5);
 assert.match(toastNode.textContent, /推荐目录已是最新（修订 5）/);
});

test('opening the rule catalog shows the local copy first and silently refreshes it in the background', async () => {
 const item = { id: 'demo', name: 'Demo', category: 'ads', description: 'demo', url: 'https://rules.example/demo.txt', listType: 'block', format: 'adblock-dns', source: 'demo' };
 const h = harness();
 const toastNode = { textContent: '', hidden: true };
 h.context.document.querySelector = sel => (sel === '#toast' ? toastNode : null);
 h.state.page = 'logs';
 h.state.subscriptionAddMode = 'catalog';
 const opening = h.openRuleCatalog();
 assert.equal(h.pending.length, 1, 'opening must read the local catalog first');
 assert.match(h.pending[0].command, /rule-catalog$/);
 h.pending.shift().resolve({ errno: 0, stdout: JSON.stringify({ schemaVersion: 1, revision: 3, items: [item] }) });
 await opening;
 assert.equal(h.state.catalog.revision, 3);
 assert.equal(h.state.catalogLoading, false, 'the silent refresh must not flash the loading state');
 assert.equal(h.pending.length, 1, 'a silent background refresh must follow the local read');
 assert.match(h.pending[0].command, /rule-catalog refresh$/);
 h.pending.shift().resolve({ errno: 0, stdout: JSON.stringify({ schemaVersion: 1, revision: 5, items: [item] }) });
 await new Promise(setImmediate);
 assert.equal(h.state.catalog.revision, 5);
 assert.equal(h.state.catalogError, '');
 assert.equal(toastNode.hidden, false);
 assert.match(toastNode.textContent, /推荐目录已更新至修订 5/);
 await h.openRuleCatalog();
 assert.equal(h.pending.length, 0, 'one automatic refresh per catalog is enough');
});

test('a failed silent catalog refresh keeps the local catalog and reports no error', async () => {
 const item = { id: 'demo', name: 'Demo', category: 'ads', description: 'demo', url: 'https://rules.example/demo.txt', listType: 'block', format: 'adblock-dns', source: 'demo' };
 const h = harness();
 const toastNode = { textContent: 'unchanged', hidden: true };
 h.context.document.querySelector = sel => (sel === '#toast' ? toastNode : null);
 h.state.page = 'logs';
 h.state.subscriptionAddMode = 'catalog';
 const opening = h.openRuleCatalog();
 h.pending.shift().resolve({ errno: 0, stdout: JSON.stringify({ schemaVersion: 1, revision: 3, items: [item] }) });
 await opening;
 assert.match(h.pending[0].command, /rule-catalog refresh$/);
 h.pending.shift().resolve({ errno: 1, stdout: 'offline' });
 await new Promise(setImmediate);
 assert.equal(h.state.catalog.revision, 3, 'the local catalog must survive a failed background refresh');
 assert.equal(h.state.catalogError, '', 'a silent failure must not surface an error');
 assert.equal(h.state.catalogLoading, false);
 assert.equal(toastNode.textContent, 'unchanged');
});

test('subscription rename and edit link actions open full-width modal form dialogs', async () => {
 const h = harness();
 const local = '/data/adb/adblockpro/bin/userfilters/adblock-pro-source-demo.txt';
 const url = 'https://rules.example/very-long-subscription-path/filter.txt';
 h.state.sources = [{ id: 'custom', label: '示例订阅', url, enabled: 'enabled' }];
 h.state.status = {
  module_source_map: `${url}\t${local}`,
  dns_filter_json: { filters: [{ name: '示例订阅', url: local, enabled: true, rules_count: 10 }], whitelist_filters: null },
 };
 const modal = { open: false, innerHTML: '', showModal() { this.open = true; }, close() { this.open = false; }, querySelector() { return null; } };
 h.context.document.querySelector = sel => (sel === '#modal' ? modal : null);

 const subKey = `agh:block:${local}`;
 const editBtn = { dataset: { action: 'subscription-edit-open', subKey } };
 await h.handlers.click({ target: { closest: sel => sel.includes('[data-action]') ? editBtn : null } });
 assert.equal(modal.open, true);
 assert.match(modal.innerHTML, /class="subscription-edit-form dialog-form"/);
 assert.match(modal.innerHTML, /<textarea class="field dialog-url-field" name="url"/);
 assert.match(modal.innerHTML, /very-long-subscription-path\/filter\.txt/);

 modal.open = false;
 const renameBtn = { dataset: { action: 'subscription-rename-open', subKey } };
 await h.handlers.click({ target: { closest: sel => sel.includes('[data-action]') ? renameBtn : null } });
 assert.equal(modal.open, true);
 assert.match(modal.innerHTML, /class="subscription-rename-form dialog-form"/);
 assert.match(modal.innerHTML, /name="name" maxlength="64" value="示例订阅"/);
});

test('consecutive subscription URL edits chain from pendingReplaceTo and hide duplicate pending_add card', async () => {
 const h = harness();
 const local = '/data/adb/adblockpro/bin/userfilters/adblock-pro-source-a.txt';
 const urlA = 'https://a.example/rules.txt';
 const urlB = 'https://b.example/rules.txt';
 const urlC = 'https://c.example/rules.txt';
 h.state.sources = [{ id: 'custom', label: '示例订阅', url: urlB, enabled: 'enabled' }];
 h.state.pendingSourceAdds = [urlB];
 h.state.pendingSourceReplaces = [{ oldUrl: urlA, newUrl: urlB }];
 h.state.status = {
  module_source_map: `${urlA}\t${local}`,
  dns_filter_json: { filters: [{ name: '示例订阅', url: local, enabled: true, rules_count: 10 }], whitelist_filters: [] },
 };

 const html = h.externalSubscriptionsMarkup();
 assert.equal((html.match(/data-subscription-key=/g) || []).length, 1, 'replacement target must not render a duplicate pending card');
 assert.doesNotMatch(html, /pending:https:\/\/b\.example\/rules\.txt/);

 const toast = { textContent: '', hidden: true };
 const modal = { open: true, close() { this.open = false; } };
 h.context.document.querySelector = sel => (sel === '#modal' ? modal : sel === '#toast' ? toast : null);
 h.context.setTimeout = () => 1;
 h.context.FormData = class { get(k) { return k === 'url' ? urlC : ''; } };
 const form = {
  matches: sel => sel === '.subscription-edit-form',
  dataset: { subKey: `agh:block:${local}` },
  querySelector: () => null,
 };
 const submitPromise = h.handlers.submit({ target: form, preventDefault() {} });
 assert.match(h.pending[0].command, /config edit-source 'https:\/\/b\.example\/rules\.txt' 'https:\/\/c\.example\/rules\.txt'/);
 h.pending.shift().resolve({ errno: 0, stdout: 'ok' });
 await new Promise(setImmediate);
 for (const cmd of h.pending.splice(0)) cmd.resolve({ errno: 0, stdout: `mode\tbalanced\npending_add\t${urlC}\npending_replace\t${urlA}\t${urlC}\n` });
 await submitPromise;
 assert.equal(modal.open, false);
 assert.match(toast.textContent, /订阅链接已保存/);
});

test('personal lists use a segmented 2-tab switch and render only the active list', () => {
  const h = harness();
  h.state.lists = { blacklist: ['ads.example.com'], whitelist: ['ok.example.com'] };
  const blocked = h.personalRulesPage();
  assert.match(blocked, /class="segmented" role="tablist"/);
  assert.match(blocked, /data-action="list-tab" data-kind="blacklist" aria-selected="true"/);
  assert.match(blocked, /data-action="list-tab" data-kind="whitelist" aria-selected="false"/);
  assert.equal((blocked.match(/class="list-section"/g) || []).length, 1);
  assert.match(blocked, /data-list-results="blacklist"/);
  assert.doesNotMatch(blocked, /data-list-results="whitelist"/);
  assert.doesNotMatch(blocked, /data-action="personal-rules-apply"/, 'apply stays hidden unless it previously failed');
  h.state.listTab = 'whitelist';
  const allowed = h.personalRulesPage();
  assert.match(allowed, /data-action="list-tab" data-kind="whitelist" aria-selected="true"/);
  assert.match(allowed, /data-list-results="whitelist"/);
  assert.doesNotMatch(allowed, /data-list-results="blacklist"/);
});

test('rules header summarizes enabled subscriptions and falls back without an update time', () => {
  const h = harness();
  h.state.sources = [{ id: 'a', label: 'A', url: 'https://a.example/rules.txt', enabled: 'enabled' }];
  h.state.status = { dns_filter_json: { filters: [{ name: 'A', url: 'https://a.example/rules.txt', enabled: true, rules_count: 5 }], whitelist_filters: [] }, last_update: '1796443200' };
  const page = h.rulesPage();
  assert.match(page, /已启用 1 \/ 1/);
  assert.match(page, /更新于 \d\d\/\d\d \d\d:\d\d/);
  h.state.status = { dns_filter_json: { filters: [], whitelist_filters: [] } };
  assert.match(h.rulesPage(), /已启用 0 \/ 0/);
  assert.match(h.rulesPage(), /点击全部更新拉取最新规则/);
  assert.doesNotMatch(h.rulesPage(), /规则加载总量/);
});

test('log list translates debug output and strips redundant success prefixes while details stay raw', () => {
  const h = harness();
  h.state.logs = [
    '1\tsuccess\t--diagnose\t\tdiag_mem_pid=13069',
    '2\tsuccess\t--update\t\t[成功] 规则更新完成，规则数：14741',
    '3\tsuccess\t--filtering\t\tDNS filtering on; DNS resolver remains available.',
    '4\tsuccess\t--observe\t100\tObservation completed',
  ];
  const page = h.logsPage();
  assert.match(page, /环境诊断完成/);
  assert.match(page, /规则更新完成，规则数：14741/);
  assert.match(page, /已开启广告过滤/);
  assert.match(page, /域名观察完成/);
  assert.doesNotMatch(page, /diag_mem_pid|DNS filtering on|\[成功\]|Observation completed/);
  assert.doesNotMatch(page, /log-tag">成功</);
});

test('unified subscriptions surface rewrite_filters as DNS 映射 with original source mapping', () => {
  const h = harness();
  const local = '/data/adb/adblockpro/bin/userfilters/adblock-pro-source-gh.txt';
  h.state.sources = [
    { id: 'custom', label: 'GitHub Hosts', url: 'https://hosts.example/github.txt', enabled: 'enabled', listType: 'rewrite' },
  ];
  h.state.status = {
    module_source_map: `https://hosts.example/github.txt\t${local}`,
    dns_filter_json: {
      filters: [],
      whitelist_filters: [],
      rewrite_filters: [
        { id: 9, name: 'GitHub Hosts', url: local, enabled: true, rules_count: 18 },
      ],
    },
  };
  const unified = h.buildUnifiedSubscriptions();
  const item = unified.items.find(x => x.list === 'rewrite');
  assert.ok(item);
  assert.equal(item.sourceUrl, 'https://hosts.example/github.txt');
  assert.equal(item.origin, 'module');
  const markup = h.externalSubscriptionsMarkup();
  assert.match(markup, /DNS 映射/);
  assert.match(markup, /18 条映射/);
});
