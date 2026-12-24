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

test('both dual-theme modals register modal presence and preserve Compose redlines', () => {
  assert.match(dualComponents, /class ModalPresenceState/);
  assert.match(dualComponents, /val LocalModalPresence = staticCompositionLocalOf<ModalPresenceState\?>/);
  assert.match(dualComponents, /fun ModalPresenceEffect\(/);
  assert.match(
    dualComponents,
    /DisposableEffect\(presence\)\s*\{[\s\S]*?presence\?\.acquire\(\)[\s\S]*?onDispose \{ presence\?\.release\(\) \}/,
  );

  const confirmDialog = block(dualComponents, 'fun DualConfirmDialog(', 'enum class ModalPresentation');
  assert.match(confirmDialog, /ModalPresenceEffect\(\)/);
  assert.match(confirmDialog, /CompositionLocalProvider\(LocalDensity provides scaledDensity\)/);
  assert.match(confirmDialog, /BackHandler\(enabled = !dismissable\) \{\}/);

  const sheetModal = dualComponents.slice(dualComponents.indexOf('fun DualSheetModal('));
  assert.match(sheetModal, /ModalPresenceEffect\(\)/);
  assert.match(sheetModal, /allowDismiss = dismissable/);
  assert.match(sheetModal, /CompositionLocalProvider\(LocalDensity provides scaledDensity\)/);
});

test('AdBlockProApp hides both bottom bars while a modal is open and keeps normal IME padding', () => {
  assert.match(app, /val modalPresence = remember \{ ModalPresenceState\(\) \}/);
  assert.match(app, /LocalModalPresence provides modalPresence/);
  assert.match(app, /val modalOpen = modalPresence\.isOpen/);
  assert.match(app, /val hideBottomBar = imeVisible \|\| modalOpen/);
  assert.match(app, /LocalFloatingBottomInset provides if \(hideBottomBar\) 0\.dp else 88\.dp \+ navBarBottom/);
  assert.ok(
    (app.match(/if \(!hideBottomBar\) \{/g) || []).length >= 2,
    'both MiuixFloatingBottomBar and Material 3 NavigationBar must be gated',
  );
  assert.match(app, /\.imePadding\(\)/);

  const spotlight = block(app, 'private fun NoticeSpotlightDialog(', 'private fun NoticeHistoryModal(');
  assert.match(spotlight, /ModalPresenceEffect\(\)/);
});

test('MainActivity keeps adjustResize for non-dialog main-screen inputs', () => {
  assert.match(manifest, /android:windowSoftInputMode="adjustResize"/);
});
