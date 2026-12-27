import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const observeScreen = readFileSync(
  new URL('../app/src/main/kotlin/com/ccmra/adblockpro/ui/screens/ObserveAndListsScreen.kt', import.meta.url),
  'utf8',
);
const adBlockApp = readFileSync(
  new URL('../app/src/main/kotlin/com/ccmra/adblockpro/ui/AdBlockProApp.kt', import.meta.url),
  'utf8',
);
const controlClient = readFileSync(
  new URL('../app/src/main/kotlin/com/ccmra/adblockpro/data/AppControlClient.kt', import.meta.url),
  'utf8',
);
const appRepo = readFileSync(
  new URL('../app/src/main/kotlin/com/ccmra/adblockpro/data/AppRepository.kt', import.meta.url),
  'utf8',
);
const controlClientTest = readFileSync(
  new URL('../app/src/test/kotlin/com/ccmra/adblockpro/data/AppControlClientTest.kt', import.meta.url),
  'utf8',
);
const helper = readFileSync(
  new URL('../app/src/main/kotlin/com/ccmra/adblockpro/ui/screens/FalsePositiveTroubleshooting.kt', import.meta.url),
  'utf8',
);
const unitTest = readFileSync(
  new URL('../app/src/test/kotlin/com/ccmra/adblockpro/ui/screens/FalsePositiveTroubleshootingTest.kt', import.meta.url),
  'utf8',
);

function slice(source, startMarker, endMarker) {
  const start = source.indexOf(startMarker);
  assert.ok(start >= 0, `expected marker: ${startMarker}`);
  const end = endMarker ? source.indexOf(endMarker, start + startMarker.length) : source.length;
  assert.ok(end > start, `expected end marker after ${startMarker}: ${endMarker}`);
  return source.slice(start, end);
}

test('FalsePositiveTroubleshooting defines candidate model and false-positive priority sorting', () => {
  assert.match(helper, /data class BlockedDomainCandidate\(/);
  assert.match(helper, /fun aggregateBlockedCandidates\(/);
  assert.match(helper, /sdkMatcher: \(String\) -> String\? = AppDataParsers::matchSdkHint/);
  assert.match(helper, /domainMatchesPersonalList\(acc\.domain, normalizedWhitelist\)/);
  assert.match(
    helper,
    /compareBy<BlockedDomainCandidate>\s*\{\s*it\.alreadyWhitelisted\s*\}\s*\.thenBy\s*\{\s*it\.sdkHint != null\s*\}\s*\.thenByDescending\s*\{\s*it\.hitCount\s*\}\s*\.thenBy\s*\{\s*it\.domain\s*\}/,
  );
  assert.ok(!helper.includes('%'), 'FalsePositiveTroubleshooting.kt must not contain any percent copy');
});

test('LiveStreamSection exposes false-positive entry pill inside FlowRow', () => {
  assert.match(observeScreen, /@OptIn\(ExperimentalLayoutApi::class\)\s*\n@Composable\s*\nprivate fun LiveStreamSection\(/);
  const liveSection = slice(observeScreen, 'private fun LiveStreamSection(', 'private fun LiveQueryCompactRow(');
  assert.match(liveSection, /FlowRow\(/);
  assert.match(liveSection, /label = "排误杀"/);
  assert.match(liveSection, /onClick = onOpenFalsePositiveWizard/);
});

test('FalsePositiveTroubleshootModal enforces height cap, external AI reuse, actions, and zero percent', () => {
  assert.match(
    observeScreen,
    /@OptIn\(ExperimentalLayoutApi::class\)\s*\n@Composable\s*\nprivate fun FalsePositiveTroubleshootModal\(/,
  );
  const modal = slice(observeScreen, 'private fun FalsePositiveTroubleshootModal(');
  assert.match(modal, /DualSheetModal\(/);
  assert.match(modal, /screenHeightDp \* 0\.52f\)\.dp\.coerceIn\(140\.dp, 360\.dp\)/);
  assert.match(modal, /选择异常应用，优先试放行非广告被拦域名并清缓存复测；若仍无效可直接点「撤销放行」回退。/);
  assert.match(modal, /aggregateBlockedCandidates\(/);
  assert.match(modal, /text = "疑似误杀"/);
  assert.match(modal, /text = "广告 SDK · \$\{candidate\.sdkHint\}"/);
  assert.match(modal, /text = if \(isTrial\) "已试放行" else "已放行"/);
  assert.match(modal, /\$\{candidate\.hitCount\} 次拦截/);
  assert.match(modal, /subscriptionNames::get/);
  assert.match(modal, /FlowRow\(/);
  assert.match(modal, /label = "试放行"/);
  assert.match(modal, /label = "撤销放行"/);
  assert.match(modal, /candidate\.exactWhitelisted/);
  assert.match(modal, /label = "问 AI"/);
  assert.match(modal, /label = "复制"/);
  assert.match(modal, /开启实时查询记录/);
  assert.ok(!modal.includes('%'), 'FalsePositiveTroubleshootModal must not contain any percent/block-rate copy');

  const wiring = slice(observeScreen, 'if (showFalsePositiveModal && !showFalsePositiveAppPicker && clearCacheTarget == null)', 'if (showSharedDialog)');
  assert.match(wiring, /onClearAppCache = \{ app -> clearCacheTarget = app \}/);
  assert.match(wiring, /onRefresh = \{ onSelectQueryLogVerdict\("blocked", true\) \}/);
  assert.match(wiring, /onAllowDomain = \{ domain ->[\s\S]*?onAddPersonalDomain\(false, domain\)/);
  assert.match(wiring, /onRevokeAllowDomain = \{ domain ->[\s\S]*?onRemovePersonalDomain\(false, domain\)/);
  assert.match(wiring, /onAskExternalAi = \{ domain -> shareExternalAiPrompt\(listOf\(domain\)\) \}/);
  assert.match(wiring, /onCopyDomain = \{ domain -> copyDomainsToClipboard\(listOf\(domain\)\) \}/);
  assert.match(wiring, /onDismiss = \{ dismissFalsePositiveWizard\(true\) \}/);
  assert.match(wiring, /AppPickerDialog\(/);
  assert.match(wiring, /onSelectQueryLogVerdict\("blocked", false\)\s*\n\s*onSelectUid\(app\?\.uid\)/);
  assert.match(observeScreen, /AppDataParsers\.buildExternalAiPrompt\(domains\)/);
  assert.match(observeScreen, /shareTextToExternalApp\(context, prompt, "分享给外部 AI"\)/);
});

test('AppControlClient and AppRepository pass optional verdict and fall back once on 400', () => {
  assert.match(controlClient, /fun fetchQueryLog\(\s*uid: Int\? = null,\s*limit: Int = 200,\s*verdict: String\? = null,/);
  assert.match(controlClient, /it\.isEmpty\(\) \|\| it == "all"/);
  assert.match(controlClient, /"\$baseQuery&verdict=\$normalizedVerdict"/);
  assert.match(controlClient, /if \(!response\.ok && response\.statusCode == 400 && normalizedVerdict != null\)/);
  assert.match(controlClient, /request\("GET", "\/api\/v1\/querylog\?\$baseQuery"\)/);
  assert.match(controlClient, /"blocked",\s*"allowed",\s*"whitelisted",\s*"rewritten",/);

  const repoLoadQueryLog = slice(appRepo, 'suspend fun loadQueryLog(', 'suspend fun setFiltering(');
  assert.match(repoLoadQueryLog, /verdict: String\? = null/);
  assert.match(repoLoadQueryLog, /search: String\? = null/);
  assert.match(repoLoadQueryLog, /appControl\.fetchQueryLog\(uid = uid, limit = limit, verdict = verdict, search = search\)/);
  assert.match(repoLoadQueryLog, /val safeVerdict = normalizeQueryLogVerdict\(verdict\)/);
  assert.match(repoLoadQueryLog, /val safeSearch = normalizeQueryLogSearch\(search\)/);
  assert.match(repoLoadQueryLog, /if \(!fallback\.ok && safeVerdict != null && fallback\.error\.contains\("400"\)\)/);

  assert.match(controlClientTest, /falls back once without verdict on 400 from older core/);
  assert.match(controlClientTest, /does not retry 400 when verdict was not sent/);
});

test('ObserveAndListsScreen and AdBlockProApp wire server-side verdict filtering and wizard clear-cache action', () => {
  assert.match(adBlockApp, /var queryLogVerdict by remember \{ mutableStateOf<String\?>\(null\) \}/);
  assert.match(adBlockApp, /var queryLogSearch by remember \{ mutableStateOf<String\?>\(null\) \}/);
  assert.match(adBlockApp, /fun refreshQueryLog\(\s*uid: Int\? = selectedUid,\s*verdict: String\? = queryLogVerdict,\s*search: String\? = queryLogSearch,?\s*\)/);
  assert.match(adBlockApp, /repository\.loadQueryLog\(uid = uid, limit = 200, verdict = verdict, search = search\)/);
  assert.match(adBlockApp, /onSelectQueryLogVerdict = \{ verdict, refresh ->/);
  assert.match(adBlockApp, /onSearchQueryLog = \{ search, refresh ->/);

  const verdictEnum = slice(observeScreen, 'private enum class VerdictFilter(', 'private enum class ObservationFilter(');
  assert.match(verdictEnum, /ALL\("全部", null\)/);
  assert.match(verdictEnum, /BLOCKED\("已拦截", "blocked"\)/);
  assert.match(verdictEnum, /ALLOWED\("未拦截", "allowed"\)/);
  assert.match(verdictEnum, /WHITELISTED\("白名单", "whitelisted"\)/);
  assert.match(verdictEnum, /REWRITTEN\("已重写", "rewritten"\)/);

  assert.match(observeScreen, /onVerdictChange = \{ next ->\s*\n\s*liveVerdict = next\s*\n\s*onSelectQueryLogVerdict\(next\.apiValue, queryLogEnabled != false\)/);
  assert.match(observeScreen, /onOpenFalsePositiveWizard = \{\s*\n\s*showFalsePositiveModal = true\s*\n\s*onSearchQueryLog\?\.invoke\(null, false\)\s*\n\s*onSelectQueryLogVerdict\("blocked", queryLogEnabled != false\)/);
  assert.match(observeScreen, /val restored = liveVerdict\.apiValue/);

  const modal = slice(observeScreen, 'private fun FalsePositiveTroubleshootModal(');
  assert.match(modal, /onClearAppCache: \(\(InstalledAppInfo\) -> Unit\)\? = null/);
  assert.match(modal, /selectedApp != null && onClearAppCache != null/);
  assert.match(modal, /selectedApp\.packageName != "android"/);
  assert.match(modal, /selectedApp\.packageName != "com\.android\.systemui"/);
  assert.match(modal, /label = "清缓存"/);
  assert.match(modal, /onClick = \{ onClearAppCache\(selectedApp\) \}/);
});

test('FalsePositiveTroubleshootingTest covers JUnit4 core false-positive sorting cases', () => {
  assert.match(unitTest, /import org\.junit\.Assert\.assertEquals/);
  assert.match(unitTest, /import org\.junit\.Assert\.assertFalse/);
  assert.match(unitTest, /import org\.junit\.Assert\.assertTrue/);
  assert.match(unitTest, /aggregateBlockedCandidates\(/);
});
