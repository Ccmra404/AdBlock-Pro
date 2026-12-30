import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const home = readFileSync(
  new URL('../app/src/main/kotlin/com/ccmra/adblockpro/ui/screens/HomeScreen.kt', import.meta.url),
  'utf8',
);
const parsers = readFileSync(
  new URL('../app/src/main/kotlin/com/ccmra/adblockpro/data/AppDataParsers.kt', import.meta.url),
  'utf8',
);
const stormGo = readFileSync(
  new URL('../core/abp-dns/internal/querylog/retrystorm.go', import.meta.url),
  'utf8',
);
const statusGo = readFileSync(
  new URL('../core/abp-dns/internal/api/status.go', import.meta.url),
  'utf8',
);

test('abp-dns tracks bounded sliding-window retry storms and exposes them on /control/stats', () => {
  assert.match(stormGo, /RetryStormBackoffThreshold\s+uint64\s*=\s*100/);
  assert.match(stormGo, /RetryStormThreshold\s+uint64\s*=\s*240/);
  assert.match(stormGo, /maxTrackedStormKeys\s*=\s*64/);
  assert.match(stormGo, /func \(l \*Log\) RetryStorms\(/);
  assert.match(statusGo, /"retry_storms"/);
  assert.match(statusGo, /RetryStorms\s+\[\]retryStormJSON\s+`json:"retry_storms,omitempty"`/);
});

test('Companion App parses retry_storms and surfaces zero-percent dismissible warning on HomeScreen', () => {
  assert.match(parsers, /private fun parseRetryStorms\(body: String\): List<RetryStormStat>/);
  assert.match(parsers, /extractArrayObjects\(body, "retry_storms"\)/);
  assert.match(home, /item\(key = "retry_storm_alert"\)/);
  assert.match(home, /检测到高频重试（可能增加耗电）/);
  assert.match(home, /暂不提醒/);
  assert.match(home, /AppDataParsers\.matchSdkHint\(topStorm\.domain\)/);
  assert.match(home, /onInspectDomainInQueryLog\(topStorm\.domain\)/);
  assert.match(home, /onNavigateTab\(MainTab\.SETTINGS\)/);
  const blockStart = home.indexOf('if (visibleRetryStorms.isNotEmpty()) {');
  const blockEnd = home.indexOf('if (bundledCompanionUpdate?.hasUpdate == true) {', blockStart);
  assert.ok(blockStart > 0 && blockEnd > blockStart);
  assert.ok(!home.slice(blockStart, blockEnd).includes('%'), 'retry storm alert must not include %');
});
