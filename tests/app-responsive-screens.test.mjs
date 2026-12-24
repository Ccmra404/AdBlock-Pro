import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const readScreen = (name) =>
  readFileSync(new URL(`../app/src/main/kotlin/com/ccmra/adblockpro/ui/screens/${name}`, import.meta.url), 'utf8');

const home = readScreen('HomeScreen.kt');
const rules = readScreen('RulesScreen.kt');
const observe = readScreen('ObserveAndListsScreen.kt');
const settings = readScreen('SettingsScreen.kt');
const subpages = readScreen('SettingsSubpages.kt');
const logs = readScreen('LogsScreen.kt');
const startup = readScreen('StartupGuideScreen.kt');

function slice(source, startMarker, endMarker) {
  const start = source.indexOf(startMarker);
  assert.ok(start >= 0, `expected marker: ${startMarker}`);
  const end = source.indexOf(endMarker, start + startMarker.length);
  assert.ok(end > start, `expected end marker after ${startMarker}: ${endMarker}`);
  return source.slice(start, end);
}

test('HomeScreen hero counter, metric stack, width threshold, short timestamp and modal height adapt to small screens', () => {
  assert.match(home, /import androidx\.compose\.ui\.platform\.LocalConfiguration/);
  assert.match(home, /val configuration = LocalConfiguration\.current/);
  assert.match(home, /configuration\.screenWidthDp < 340 \|\| configuration\.fontScale >= 1\.25f/);
  assert.match(home, /val sideBySideSections = isWide && configuration\.screenWidthDp >= 720/);

  const heroCounter = slice(home, 'if (showBlockedCounter) {', '} else {');
  assert.match(heroCounter, /FlowRow\(/);
  assert.match(heroCounter, /horizontalArrangement = Arrangement\.spacedBy\(8\.dp\)/);
  assert.ok(!heroCounter.includes('%'), 'hero counter must not contain any percent/block-rate copy');

  const metricTile = slice(home, 'private fun MetricTile(', 'private fun formatMemoryView(');
  assert.match(metricTile, /maxLines = 2/);

  assert.match(home, /formatShortUpdateTime\(module\?\.lastUpdateEpoch \?: 0L\)/);
  assert.match(home, /SimpleDateFormat\("MM\/dd HH:mm"/);
  assert.ok(!home.includes('yyyy/MM/dd HH:mm:ss'), 'HomeScreen must not use 19-char full timestamp in status row');

  const modal = slice(home, 'if (showTopBlockedModal) {', 'private fun QuickActionsBlock(');
  assert.match(
    modal,
    /minOf\(400\.dp, \(LocalConfiguration\.current\.screenHeightDp \* 0\.52f\)\.dp\)\s*\.coerceAtLeast\(160\.dp\)/,
  );
  assert.ok(!modal.includes('heightIn(max = 400.dp)'), 'top-blocked modal must not use fixed 400dp height');
});

test('ObserveAndListsScreen separates secondary pills, wraps AI header buttons and scales modal heights', () => {
  assert.match(observe, /import androidx\.compose\.foundation\.layout\.ExperimentalLayoutApi/);
  assert.match(observe, /import androidx\.compose\.foundation\.layout\.FlowRow/);
  assert.match(observe, /import androidx\.compose\.ui\.platform\.LocalConfiguration/);
  assert.match(observe, /@OptIn\(ExperimentalLayoutApi::class\)\s*\n@Composable\s*\nfun ObserveAndListsScreen\(/);
  assert.match(observe, /@OptIn\(ExperimentalLayoutApi::class\)\s*\n@Composable\s*\nprivate fun TimedObservationRow\(/);

  const row = slice(observe, 'private fun TimedObservationRow(', 'private fun LiveStreamSection(');
  const firstRow = slice(row, 'Row(\n            modifier = Modifier.fillMaxWidth(),', 'if (showSniPill || showSuspectPill) {');
  assert.match(firstRow, /DualCheckbox\(/);
  assert.match(firstRow, /text = item\.domain/);
  assert.match(firstRow, /\.weight\(1f\)/);
  assert.ok(!firstRow.includes('text = "SNI"'), 'SNI pill must move out of the first row');
  assert.ok(!firstRow.includes('text = "疑似漏拦"'), 'suspect pill must move out of the first row');
  const secondary = slice(row, 'if (showSniPill || showSuspectPill) {', 'Spacer(Modifier.height(3.dp))');
  assert.match(secondary, /FlowRow\(/);
  assert.match(secondary, /text = "SNI"/);
  assert.match(secondary, /text = "疑似漏拦"/);

  const aiHeader = slice(observe, 'text = if (reverse) "AI 误杀排查结果" else "AI 域名分析结果"', 'if (aiRunning) DualLinearProgress()');
  assert.match(aiHeader, /FlowRow\(/);
  assert.match(aiHeader, /label = "返回结果"/);
  assert.match(aiHeader, /label = "接口设置"/);
  assert.ok(!aiHeader.includes('Arrangement.SpaceBetween'), 'AI header title and buttons must not share one squeezed row');

  assert.ok(!/heightIn\(max = (360|380|240)\.dp\)/.test(observe), 'modal bodies must not keep fixed dp caps');
  assert.match(observe, /screenHeightDp \* 0\.52f\)\.dp\.coerceIn\(140\.dp, 360\.dp\)/);
  assert.match(observe, /screenHeightDp \* 0\.52f\)\.dp\.coerceIn\(140\.dp, 380\.dp\)/);
  assert.match(observe, /screenHeightDp \* 0\.52f\)\.dp\.coerceIn\(140\.dp, 240\.dp\)/);
});

test('RulesScreen keeps the primary update button readable on narrow or large-font screens', () => {
  assert.match(rules, /import androidx\.compose\.ui\.platform\.LocalConfiguration/);
  assert.match(rules, /val configuration = LocalConfiguration\.current/);
  assert.match(rules, /val compactActionBar = configuration\.screenWidthDp < 360 \|\| configuration\.fontScale >= 1\.15f/);
  assert.match(rules, /text = if \(updatingRules\) "更新中…" else "全部更新"/);

  const compact = slice(rules, 'if (compactActionBar) {', '} else {');
  assert.match(compact, /updateButton\(Modifier\.fillMaxWidth\(\)\)/);
  assert.match(compact, /addButton\(Modifier\.weight\(1f\)\)/);
  assert.match(compact, /moreButton\(Modifier\.weight\(1f\)\)/);
});

test('SettingsScreen stacks donate buttons and scales policy dialog height', () => {
  assert.match(settings, /import androidx\.compose\.ui\.platform\.LocalConfiguration/);
  assert.match(settings, /val stackDonateButtons = configuration\.screenWidthDp < 360 \|\| configuration\.fontScale >= 1\.15f/);

  const about = slice(settings, 'text = "喜欢这个项目？"', 'if (showPolicyDialog) {');
  assert.match(about, /if \(stackDonateButtons\) \{/);
  assert.match(about, /Column\(verticalArrangement = Arrangement\.spacedBy\(10\.dp\)\)/);
  const stacked = slice(about, 'if (stackDonateButtons) {', '} else {');
  assert.match(stacked, /text = "GitHub Star"[\s\S]*?Modifier\.fillMaxWidth\(\)/);
  assert.match(stacked, /text = "支持维护"[\s\S]*?Modifier\.fillMaxWidth\(\)/);

  assert.ok(!settings.includes('heightIn(max = 420.dp)'), 'policy dialog must not keep fixed 420dp height');
  assert.match(settings, /screenHeightDp \* 0\.55f\)\.dp\.coerceIn\(160\.dp, 420\.dp\)/);
});

test('SettingsSubpages modal heights scale and feedback receipt handles long ids in short viewports', () => {
  assert.match(subpages, /import androidx\.compose\.ui\.platform\.LocalConfiguration/);
  assert.ok(!/heightIn\(max = (460|440|420|340)\.dp\)/.test(subpages), 'all modal bodies must use proportional height caps');
  assert.equal((subpages.match(/screenHeightDp \* 0\.55f\)\.dp\.coerceIn\(160\.dp, 460\.dp\)/g) || []).length, 2);
  assert.equal((subpages.match(/screenHeightDp \* 0\.55f\)\.dp\.coerceIn\(160\.dp, 440\.dp\)/g) || []).length, 2);
  assert.equal((subpages.match(/screenHeightDp \* 0\.55f\)\.dp\.coerceIn\(160\.dp, 420\.dp\)/g) || []).length, 1);

  const receipt = slice(subpages, 'if (receiptId != null) {', '} else {');
  assert.match(receipt, /heightIn\(max = \(LocalConfiguration\.current\.screenHeightDp \* 0\.58f\)\.dp\.coerceAtLeast\(180\.dp\)\)/);
  assert.match(receipt, /\.verticalScroll\(rememberScrollState\(\)\)/);
  assert.match(receipt, /maxLines = 2/);
  assert.match(receipt, /overflow = TextOverflow\.Ellipsis/);
  assert.match(receipt, /modifier = Modifier\.weight\(1f\)/);
  assert.match(receipt, /text = "复制编号"/);
});

test('LogsScreen scales detail height and blocks copying placeholder while loading', () => {
  assert.match(logs, /import androidx\.compose\.ui\.platform\.LocalConfiguration/);
  assert.ok(!logs.includes('heightIn(max = 320.dp)'), 'log detail must not keep fixed 320dp height');
  assert.match(logs, /screenHeightDp \* 0\.52f\)\.dp\.coerceIn\(140\.dp, 320\.dp\)/);

  const detail = slice(logs, 'if (selectedDetailTitle != null && selectedDetailBody != null) {', 'if (confirmClear) {');
  assert.match(detail, /confirmEnabled = !\(selectedDetailBody\.isBlank\(\) \|\| selectedDetailBody == "正在读取日志输出…"\)/);
  assert.match(detail, /onShowMessage\("已复制命令输出"\)/);
});

test('StartupGuideScreen help sheet scales with screen height', () => {
  assert.match(startup, /import androidx\.compose\.ui\.platform\.LocalConfiguration/);
  assert.ok(!startup.includes('heightIn(max = 380.dp)'), 'help sheet must not keep fixed 380dp height');
  assert.match(startup, /screenHeightDp \* 0\.52f\)\.dp\.coerceIn\(160\.dp, 380\.dp\)/);
});
