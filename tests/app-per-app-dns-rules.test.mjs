import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const controlClient = readFileSync(
  new URL('../app/src/main/kotlin/com/ccmra/adblockpro/data/AppControlClient.kt', import.meta.url),
  'utf8',
);
const scopedRules = readFileSync(
  new URL('../app/src/main/kotlin/com/ccmra/adblockpro/data/AppScopedRules.kt', import.meta.url),
  'utf8',
);
const repo = readFileSync(
  new URL('../app/src/main/kotlin/com/ccmra/adblockpro/data/AppRepository.kt', import.meta.url),
  'utf8',
);
const observe = readFileSync(
  new URL('../app/src/main/kotlin/com/ccmra/adblockpro/ui/screens/ObserveAndListsScreen.kt', import.meta.url),
  'utf8',
);
const home = readFileSync(
  new URL('../app/src/main/kotlin/com/ccmra/adblockpro/ui/screens/HomeScreen.kt', import.meta.url),
  'utf8',
);
const adBlockApp = readFileSync(
  new URL('../app/src/main/kotlin/com/ccmra/adblockpro/ui/AdBlockProApp.kt', import.meta.url),
  'utf8',
);

test('AppControlClient and AppRepository wire zero-su loopback app_rules endpoints', () => {
  assert.match(controlClient, /"\/api\/v1\/filtering\/app_rules"/);
  assert.match(controlClient, /"\/api\/v1\/filtering\/set_app_rules"/);
  assert.match(repo, /suspend fun loadAppRulesOrNull\(\)/);
  assert.match(repo, /suspend fun loadAppRules\(\)/);
  assert.match(repo, /suspend fun setAppScopedDomainRule\(/);
  assert.match(repo, /val latestRules = loadAppRulesOrNull\(\)/);
  assert.match(repo, /AppDataParsers\.isValidDomain\(normalized\)/);
  assert.match(scopedRules, /fun parseAppRulesResponse\(/);
  assert.match(scopedRules, /fun upsertDomainRule\(/);
  assert.match(scopedRules, /fun removeDomainRule\(/);
  assert.match(scopedRules, /fun formatPackageBinding\(/);
  assert.match(adBlockApp, /hasCapability\("app_rule_packages"\)/);
});

test('ObserveAndListsScreen exposes per-app allow/block rules in wizard, detail modal, direct creator, and list section', () => {
  assert.match(observe, /hasCapability\("app_rules"\)/);
  assert.match(observe, /label = "仅此应用放行"/);
  assert.match(observe, /label = "撤销本应用放行"/);
  assert.match(observe, /label = "撤销本应用规则"/);
  assert.match(observe, /分应用专属规则/);
  assert.match(observe, /title = "添加分应用专属规则"/);
  assert.match(observe, /label = "\+ 添加"/);
});

test('HomeScreen retry-storm alert exposes 1-tap per-app allow action gated by app_rules capability', () => {
  assert.match(home, /core\?\.hasCapability\("app_rules"\) == true && topStorm\.uid > 0 && onAllowDomainForApp != null/);
  assert.match(home, /label = "仅此应用放行"/);
});
