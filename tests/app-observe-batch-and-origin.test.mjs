import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const observeScreen = readFileSync(
  new URL('../app/src/main/kotlin/com/ccmra/adblockpro/ui/screens/ObserveAndListsScreen.kt', import.meta.url),
  'utf8',
);
const store = readFileSync(
  new URL('../app/src/main/kotlin/com/ccmra/adblockpro/ui/screens/DomainOriginStore.kt', import.meta.url),
  'utf8',
);
const unitTest = readFileSync(
  new URL('../app/src/test/kotlin/com/ccmra/adblockpro/ui/screens/DomainOriginStoreTest.kt', import.meta.url),
  'utf8',
);

test('DomainOriginStore keeps pure domain lists untouched and stores provenance in SharedPreferences', () => {
  assert.match(store, /data class DomainOrigin\(/);
  assert.match(store, /internal fun recordDomainOrigins\(/);
  assert.match(store, /internal fun removeDomainOrigin\(/);
  assert.match(store, /internal fun matchesPersonalDomainSearch\(/);
  assert.match(store, /internal fun formatDomainOriginsSummary\(/);
  assert.match(store, /internal object DomainOriginPrefs/);
  assert.match(store, /PREFS_NAME = "abp_domain_origins"/);
});

test('ObserveAndListsScreen adds timed observation batch block/allow and personal list origin search', () => {
  assert.match(observeScreen, /label = "批量拦截 \(\$\{orderedSelectedDomains\.size\}\)"/);
  assert.match(observeScreen, /label = "批量放行 \(\$\{orderedSelectedDomains\.size\}\)"/);
  assert.match(observeScreen, /recordOriginsForApp\(orderedSelectedDomains, selectedObserveApp\)/);
  assert.match(observeScreen, /onBatchImportPersonal\(true, orderedSelectedDomains\)/);
  assert.match(observeScreen, /onBatchImportPersonal\(false, orderedSelectedDomains\)/);

  assert.match(observeScreen, /DomainOriginPrefs\.load\(context\)/);
  assert.match(observeScreen, /DomainOriginPrefs\.save\(context, updated\)/);
  assert.match(observeScreen, /matchesPersonalDomainSearch\(domain, origins, listSearch\)/);
  assert.match(observeScreen, /搜索拦截域名或来源应用/);
  assert.match(observeScreen, /搜索放行域名或来源应用/);
  assert.match(observeScreen, /formatDomainOriginsSummary\(origins\)/);
});

test('DomainOriginStoreTest covers JUnit4 provenance deduplication, cap, search, and encoding', () => {
  assert.match(unitTest, /recordDomainOrigins_dedupesMovesNewestFirstAndCapsPerDomain/);
  assert.match(unitTest, /recordDomainOrigins_enforcesMaxDomainsLruCap/);
  assert.match(unitTest, /matchesPersonalDomainSearch_matchesDomainLabelAndPackage/);
  assert.match(unitTest, /encodeAndDecodeDomainOrigins_roundTripsSpecialCharactersLosslessly/);
});
