import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const toolSh = readFileSync(new URL('../scripts/tool.sh', import.meta.url), 'utf8');
const customizeSh = readFileSync(new URL('../customize.sh', import.meta.url), 'utf8');
const preflightKt = readFileSync(new URL('../app/src/main/kotlin/com/ccmra/adblockpro/web/StartupPreflight.kt', import.meta.url), 'utf8');

test('tool.sh falls back to staged modules_update for temp-root / no-reboot start', () => {
  assert.match(toolSh, /active_mod_path\(\) \{[\s\S]*\/data\/adb\/modules_update\/bindhosts_personal/);
  assert.match(toolSh, /start_requested\(\) \{[\s\S]*mod_dir=\$\(active_mod_path\)/);
  assert.match(toolSh, /ensure_service_watchdog\(\) \{[\s\S]*\/data\/adb\/modules_update\/bindhosts_personal/);
});

test('StartupPreflight distinguishes staged modules_update pending reboot from missing module', () => {
  assert.match(preflightKt, /MODULE_PENDING_REBOOT/);
  assert.match(preflightKt, /\/data\/adb\/modules_update\/bindhosts_personal/);
  assert.match(preflightKt, /__ABP_MODULE_PENDING__/);
});

test('customize.sh guidance documents soft reboot and upgrade restart', () => {
  assert.match(customizeSh, /Soft reboot \(KernelSU \/ temp-root\)/);
});
