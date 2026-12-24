import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

const source = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8').replace(/^import[^\n]*\n/, '').replace(/\ninit\(\);/, '\n');
function fixture() {
  const handlers = {};
  const context = vm.createContext({ TextEncoder, URL, btoa: s => Buffer.from(s).toString('base64'),
    document: { documentElement: {}, body: {}, addEventListener(n, fn) { handlers[n] = fn; }, querySelector() { return null; }, querySelectorAll() { return []; } },
    localStorage: { getItem() { return null; }, setItem() {}, removeItem() {} }, window: {}, exec() {}, setTimeout, clearTimeout, setInterval() {}, requestAnimationFrame() {} });
  vm.runInContext(source, context);
  const api = vm.runInContext('({state, filteredObservationDomains, observationRows, selectedObservationDomains, observationSelectionTools, parseObservationSnapshot})', context);
  api.state.observationDomains = [
    {domain:'ads.example', reason:'FilteredBlackList', count:2},
    {domain:'safe.example', reason:'NotFilteredNotFound', count:1},
    {domain:'rewrite.example', reason:'FilteredSafeSearch', count:1},
  ];
  return {...api, handlers};
}

test('search and blocked filter narrow observation results without losing selection', () => {
  const h=fixture(); h.state.selectedObservationDomains=['safe.example'];
  h.state.observationFilter='blocked';
  assert.deepEqual(Array.from(h.filteredObservationDomains(), x=>x.domain), ['ads.example']);
  assert.deepEqual(Array.from(h.selectedObservationDomains()), ['safe.example']);
  assert.match(h.observationRows(), /ads\.example/);
  assert.doesNotMatch(h.observationRows(), /safe\.example|rewrite\.example/);
  h.state.observationFilter='all'; h.state.observationSearch='SAFE';
  assert.deepEqual(Array.from(h.filteredObservationDomains(), x=>x.domain), ['safe.example']);
  assert.deepEqual(Array.from(h.selectedObservationDomains()), ['safe.example']);
});

test('empty filtered results render a useful message while retaining selected domains', () => {
  const h=fixture(); h.state.selectedObservationDomains=['ads.example']; h.state.observationSearch='not-found';
  assert.match(h.observationRows(), /没有符合条件的域名/);
  assert.deepEqual(Array.from(h.selectedObservationDomains()), ['ads.example']);
  assert.match(h.observationSelectionTools(), /1 个已选/);
});

test('select all adds only the filtered domains and keeps earlier selections', async () => {
  const h=fixture(); h.state.selectedObservationDomains=['safe.example']; h.state.observationFilter='blocked';
  const button={dataset:{action:'observe-select-all'}};
  await h.handlers.click({target:{closest(selector){return selector === '[data-action], [data-filter]' ? button : null;}}});
  assert.deepEqual(Array.from(h.selectedObservationDomains()).sort(), ['ads.example','safe.example']);
  assert.match(h.observationSelectionTools(), /全选筛选结果/);
});

test('v1 query-log matched rules retain their source ID in observation results', () => {
  const h=fixture();
  const input=JSON.stringify({data:[{time:'2026-11-28T10:00:00Z', question:{name:'ads.example'}, reason:'FilteredBlackList', rules:[{text:'||ads.example^',filter_list_id:123}]}]});
  const result=h.parseObservationSnapshot(input, 0);
  assert.equal(result.domains[0].filterId, '123');
  assert.equal(result.domains[0].ruleText, '||ads.example^');
  assert.equal(result.domains[0].reason, 'FilteredBlackList');
});

test('allowed filter isolates unblocked domains and preserves selection', () => {
  const h = fixture();
  h.state.selectedObservationDomains = ['ads.example'];
  h.state.observationFilter = 'allowed';
  assert.deepEqual(Array.from(h.filteredObservationDomains(), x => x.domain), ['safe.example', 'rewrite.example']);
  assert.deepEqual(Array.from(h.selectedObservationDomains()), ['ads.example']);
  assert.match(h.observationRows(), /safe\.example/);
  assert.doesNotMatch(h.observationRows(), /ads\.example/);
  assert.match(h.observationSelectionTools(), /全选筛选结果/);
});

test('displayed matched rule text is escaped', () => {
  const h=fixture(); h.state.observationDomains=[{domain:'ads.example',reason:'FilteredBlackList',count:1,ruleText:'<script>alert(1)</script>'}];
  const markup=h.observationRows();
  assert.match(markup, /命中规则：&lt;script&gt;/);
  assert.doesNotMatch(markup, /<script>/);
});

test('companion app TimedObservationRow hides redundant block/allow actions and empty action row', () => {
  const kotlin = readFileSync(
    new URL('../app/src/main/kotlin/com/ccmra/adblockpro/ui/screens/ObserveAndListsScreen.kt', import.meta.url),
    'utf8',
  );
  const start = kotlin.indexOf('private fun TimedObservationRow(');
  assert.ok(start > 0, 'TimedObservationRow composable should exist');
  const end = kotlin.indexOf('private fun LiveStreamSection(', start);
  assert.ok(end > start, 'LiveStreamSection should follow TimedObservationRow');
  const body = kotlin.slice(start, end);
  assert.match(body, /val actions = observationRowActions\(/);
  assert.match(body, /if \(actions\.hasAny\)/);
  assert.match(body, /if \(actions\.showBlock\)[\s\S]*?label = "拦截"/);
  assert.match(body, /if \(actions\.showAllow\)[\s\S]*?label = "放行"/);
});
