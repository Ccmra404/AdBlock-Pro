import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const homeScreen = readFileSync(
  new URL('../app/src/main/kotlin/com/ccmra/adblockpro/ui/screens/HomeScreen.kt', import.meta.url),
  'utf8',
);
const app = readFileSync(
  new URL('../app/src/main/kotlin/com/ccmra/adblockpro/ui/AdBlockProApp.kt', import.meta.url),
  'utf8',
);
const observeScreen = readFileSync(
  new URL('../app/src/main/kotlin/com/ccmra/adblockpro/ui/screens/ObserveAndListsScreen.kt', import.meta.url),
  'utf8',
);

test('HomeScreen top-blocked modal exposes inspect query log and external AI actions with FlowRow', () => {
  const start = homeScreen.indexOf('if (showTopBlockedModal) {');
  const end = homeScreen.indexOf('private fun QuickActionsBlock(');
  assert.ok(start > 0 && end > start, 'top-blocked modal block must exist');
  const modal = homeScreen.slice(start, end);

  assert.match(modal, /label = "查记录"/);
  assert.match(modal, /label = "问 AI"/);
  assert.match(modal, /label = "放行"/);
  assert.match(modal, /label = "复制"/);
  assert.match(modal, /FlowRow\(/);
  assert.match(modal, /showTopBlockedModal = false\s*\n\s*onInspectDomainInQueryLog\(item\.domain\)/);
  assert.match(modal, /AppDataParsers\.buildExternalAiPrompt\(listOf\(item\.domain\)\)/);
  assert.match(modal, /shareTextToExternalApp\(context, prompt, "分享给外部 AI"\)/);
  assert.match(modal, /clipboard\.setText\(AnnotatedString\(prompt\)\)/);
  assert.match(modal, /已复制 AI 分析模板/);
  assert.ok(!modal.includes('%'), 'top-blocked modal must not contain any percent/block-rate copy');
});

test('AdBlockProApp wires pendingQueryLogDomain once from HomeScreen to ObserveAndListsScreen', () => {
  assert.match(app, /var pendingQueryLogDomain by remember \{ mutableStateOf<String\?>\(null\) \}/);
  assert.match(app, /var pendingQueryLogToken by remember \{ mutableIntStateOf\(0\) \}/);
  assert.match(
    app,
    /onInspectDomainInQueryLog = \{ domain ->\s*\n\s*selectedUid = null\s*\n\s*pendingQueryLogDomain = domain\s*\n\s*pendingQueryLogToken\+\+\s*\n\s*currentTab = MainTab\.LISTS/,
  );
  assert.match(app, /pendingQueryLogDomain = pendingQueryLogDomain/);
  assert.match(app, /pendingQueryLogToken = pendingQueryLogToken/);
  assert.match(app, /onConsumePendingQueryLogDomain = \{ pendingQueryLogDomain = null \}/);
});

test('ObserveAndListsScreen consumes pending domain once and switches to live query stream', () => {
  assert.match(observeScreen, /pendingQueryLogDomain: String\? = null/);
  assert.match(observeScreen, /pendingQueryLogToken: Int = 0/);
  assert.match(observeScreen, /onConsumePendingQueryLogDomain: \(\) -> Unit = \{\}/);

  const start = observeScreen.indexOf('LaunchedEffect(pendingQueryLogToken, pendingQueryLogDomain)');
  assert.ok(start > 0, 'pending query log LaunchedEffect must exist');
  const effect = observeScreen.slice(start, start + 900);
  assert.match(effect, /observeMode = 1/);
  assert.match(effect, /liveSearch = target/);
  assert.match(effect, /liveVerdict = VerdictFilter\.ALL/);
  assert.match(effect, /onSearchQueryLog\?\.invoke\(target, false\)/);
  assert.match(effect, /if \(queryLogEnabled != false\) onRefreshQueryLog\(\)/);
  assert.match(effect, /onConsumePendingQueryLogDomain\(\)/);

  assert.match(observeScreen, /internal fun shareTextToExternalApp\(/);
});
