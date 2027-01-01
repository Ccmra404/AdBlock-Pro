import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const dualComponents = readFileSync(
  new URL('../app/src/main/kotlin/com/ccmra/adblockpro/ui/theme/DualComponents.kt', import.meta.url),
  'utf8',
);
const app = readFileSync(
  new URL('../app/src/main/kotlin/com/ccmra/adblockpro/ui/AdBlockProApp.kt', import.meta.url),
  'utf8',
);
const manifest = readFileSync(
  new URL('../app/src/main/AndroidManifest.xml', import.meta.url),
  'utf8',
);

function block(source, startMarker, endMarker) {
  const start = source.indexOf(startMarker);
  const end = source.indexOf(endMarker, start + startMarker.length);
  assert.ok(start >= 0 && end > start, `expected block ${startMarker}`);
  return source.slice(start, end);
}

test('MainActivity keeps Compose state across rotation, folds and uiMode changes', () => {
  const activity = block(manifest, '<activity\n            android:name=".MainActivity"', '</activity>');
  assert.match(
    activity,
    /android:configChanges="orientation\|screenSize\|smallestScreenSize\|screenLayout\|density\|keyboardHidden\|uiMode"/,
  );
  assert.match(activity, /android:windowSoftInputMode="adjustResize"/);
});

test('NoticeSpotlightDialog recovers when dismiss fails and never opens links after failure', () => {
  const spotlight = block(app, 'private fun NoticeSpotlightDialog(', 'private fun NoticeHistoryModal(');
  assert.match(
    spotlight,
    /LaunchedEffect\(busy\)\s*\{\s*if \(!busy && closing\)\s*\{\s*closing = false\s+visible = true\s*\}\s*\}/,
  );
  assert.match(spotlight, /LocalModalSnackbarHostState\.current\?\.let \{[\s\S]*?SnackbarHost\(it\)/);
  assert.match(spotlight, /windowInsetsPadding\(WindowInsets\.navigationBars\.union\(WindowInsets\.ime\)\)/);

  const followLink = block(app, 'onFollowLink = { notice ->', 'onBackdropDismiss = {');
  const errNullIdx = followLink.indexOf('if (err == null)');
  const openIdx = followLink.indexOf('openExternalUrl(targetUrl)');
  const outerElseIdx = followLink.lastIndexOf('} else {');
  assert.ok(errNullIdx >= 0 && openIdx > errNullIdx, 'openExternalUrl must be after err == null check');
  assert.ok(outerElseIdx > openIdx, 'openExternalUrl must stay inside the err == null branch');
  assert.equal(followLink.indexOf('openExternalUrl('), openIdx, 'only one openExternalUrl call expected');
});

test('DualConfirmDialog bounds height without nesting verticalScroll and renders modal snackbar', () => {
  const confirmDialog = block(dualComponents, 'fun DualConfirmDialog(', 'enum class ModalPresentation');
  assert.match(confirmDialog, /val maxDialogHeight = \(LocalConfiguration\.current\.screenHeightDp \* 0\.85f\)\.dp/);
  assert.match(
    confirmDialog,
    /CompositionLocalProvider\(LocalDensity provides scaledDensity\) \{\s*MiuixSuperDialog\(/,
  );
  assert.match(confirmDialog, /heightIn\(max = maxDialogHeight\)/);
  assert.match(confirmDialog, /val effectiveMaxWidth = if \(LocalConfiguration\.current\.screenWidthDp >= 600\) 520\.dp else 380\.dp/);
  assert.match(
    confirmDialog,
    /\.fillMaxWidth\(0\.88f\)\s*\.widthIn\(max = effectiveMaxWidth\)\s*\.heightIn\(max = maxDialogHeight\)/,
  );
  assert.match(confirmDialog, /\.imePadding\(\)/);
  assert.ok(
    (confirmDialog.match(/Box\(modifier = Modifier\.weight\(1f, fill = false\)\)/g) || []).length >= 2,
    'both Miuix and M3 body slots must be bounded with weight(1f, fill = false)',
  );
  assert.ok(
    !confirmDialog.includes('.verticalScroll('),
    'DualConfirmDialog must not wrap caller bodies in a nested verticalScroll',
  );
  assert.ok(
    (confirmDialog.match(/SnackbarHost\(/g) || []).length >= 2,
    'both dialog branches must render the modal SnackbarHost',
  );
  assert.match(confirmDialog, /BackHandler\(enabled = !dismissable\) \{\}/);
});

test('DualSheetModal passes LocalDensity outside Miuix sheet, locks back, and bounds all 3 branches', () => {
  const sheetModal = dualComponents.slice(dualComponents.indexOf('fun DualSheetModal('));
  assert.match(sheetModal, /val maxModalHeight = \(LocalConfiguration\.current\.screenHeightDp \* 0\.85f\)\.dp/);
  assert.match(
    sheetModal,
    /CompositionLocalProvider\(LocalDensity provides scaledDensity\) \{\s*MiuixSuperBottomSheet\(/,
  );
  assert.match(sheetModal, /defaultWindowInsetsPadding = false/);
  assert.match(sheetModal, /allowDismiss = dismissable/);
  assert.match(sheetModal, /onDismissRequest = \{ if \(dismissable && !dismissing\) requestDismiss\(\) \}/);
  assert.match(sheetModal, /BackHandler\(enabled = !dismissable\) \{\}/);
  assert.ok(
    (sheetModal.match(/heightIn\(max = maxModalHeight\)/g) || []).length >= 3,
    'CENTER, Miuix sheet and M3 sheet must all cap modal height by screen ratio',
  );
  assert.ok(
    (sheetModal.match(/\.imePadding\(\)/g) || []).length >= 3,
    'all 3 sheet branches must handle IME insets',
  );
  assert.ok(
    (sheetModal.match(/Box\(modifier = Modifier\.weight\(1f, fill = false\)\)/g) || []).length >= 3,
    'all 3 branches must bound the content slot with weight(1f, fill = false)',
  );
  assert.ok(
    (sheetModal.match(/SnackbarHost\(/g) || []).length >= 3,
    'all 3 branches must render the in-modal SnackbarHost above the footer',
  );
  assert.ok(!sheetModal.includes('verticalScroll'), 'DualSheetModal must not add nested verticalScroll');
});

test('App shell avoids landscape phone misclassification and hardens rail, top bar and safe areas', () => {
  assert.match(app, /val isWide = maxWidth >= 600\.dp && maxHeight >= 480\.dp/);

  const rail = block(app, 'NavigationRail(', 'NavigationRailItem(');
  assert.match(rail, /Column\(/);
  assert.match(rail, /\.verticalScroll\(rememberScrollState\(\)\)/);

  const topBar = block(app, 'private fun AppTopBar(', 'private fun TopBarCircleAction(');
  assert.match(topBar, /Crossfade\([\s\S]*?modifier = Modifier\.weight\(1f\)/);
  assert.match(
    topBar,
    /text = "AdBlock Pro"[\s\S]*?maxLines = 1,[\s\S]*?overflow = TextOverflow\.Ellipsis,[\s\S]*?modifier = Modifier\.weight\(1f, fill = false\)/,
  );
  assert.ok(
    (topBar.match(/maxLines = 1,\s*\n\s*overflow = TextOverflow\.Ellipsis,/g) || []).length >= 3,
    'brand and both title variants must ellipsize',
  );

  assert.ok(
    !app.includes('Modifier.consumeWindowInsets(WindowInsets.navigationBars).imePadding()'),
    'M3 snackbar hosts must use windowInsetsPadding union instead of consumeWindowInsets',
  );
  assert.ok(
    (app.match(/Modifier\.windowInsetsPadding\(WindowInsets\.navigationBars\.union\(WindowInsets\.ime\)\)/g) || [])
      .length >= 2,
    'both M3 Scaffold snackbar hosts must pad navigationBars union ime',
  );

  assert.match(app, /val navBarBottom = WindowInsets\.navigationBars\.asPaddingValues\(\)\.calculateBottomPadding\(\)/);
  assert.match(app, /miuixFloatingBarVisible = !isWide && !hideBottomBar/);
  assert.match(app, /bottom = if \(miuixFloatingBarVisible\) 14\.dp \+ 88\.dp else 14\.dp/);

  const m3Bar = block(app, 'NavigationBar(containerColor = tokens.navBar', 'NavigationBarItemDefaults.colors(');
  for (const label of ['总览', '规则', '名单', '设置', '日志']) {
    assert.match(m3Bar, new RegExp(`-> "${label}"`), `M3 bottom bar must use short label ${label}`);
  }
});

test('rapid double-taps are locked synchronously and notice history gating/updates are safe', () => {
  const domainCheck = block(app, 'onCheckDomain = { domain, uid ->', 'onEnsureInstalledApps = {');
  assert.match(domainCheck, /if \(domainCheckLoading\) return@RulesScreen\s+domainCheckLoading = true\s+scope\.launch \{/);

  const queryToggle = block(app, 'onToggleQueryLogEnabled = { enabled ->', 'onAddPersonalDomain = {');
  assert.match(
    queryToggle,
    /if \(busyAction != null\) return@ObserveAndListsScreen\s+busyAction = "querylog_toggle"\s+scope\.launch \{/,
  );

  const checkUpdate = block(app, 'onCheckUpdate = {', 'onInstallBundledCompanion = {');
  assert.match(
    checkUpdate,
    /if \(busyAction != null\) return@SettingsScreen\s+busyAction = "check_update"\s+scope\.launch \{/,
  );

  const historyModal = app.slice(app.indexOf('private fun NoticeHistoryModal('));
  assert.match(
    historyModal,
    /text = "全部标为已读",\s*onClick = onMarkAllRead,\s*enabled = !busy && !loading/,
  );

  const markAll = block(app, 'onMarkAllRead = {', 'onOpenUrl = { notice ->');
  assert.match(markAll, /val sourceItems = noticeHistory\.ifEmpty \{ notices \}/);
  assert.match(markAll, /val historyWasEmpty = noticeHistory\.isEmpty\(\)/);
  assert.match(markAll, /if \(historyWasEmpty\) sourceItems else noticeHistory/);
  assert.ok(!markAll.includes('noticeHistory = noticeHistory.map'), 'empty history must not be written back empty');
});
