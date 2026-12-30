import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const appJs = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8');

test('WebUI surfaces duplicate_rules, filter_hits, and retry_storms from existing status JSON without %', () => {
  assert.match(appJs, /function retryStormBanner\(/);
  assert.match(appJs, /dns_stats_json\?\.retry_storms/);
  assert.match(appJs, /检测到高频重试（可能增加耗电）/);
  assert.match(appJs, /dismiss-retry-storm/);
  assert.match(appJs, /暂不提醒/);
  assert.match(appJs, /function totalDuplicateRuleCount\(/);
  assert.match(appJs, /已自动去重 \$\{fmt\(dup\)\} 条/);
  assert.match(appJs, /已去重 \$\{fmt\(item\.duplicateRules\)\} 条/);
  assert.match(appJs, /本周命中 \$\{fmt\(weeklyHits\)\} 次/);
  assert.doesNotMatch(appJs.slice(appJs.indexOf('function retryStormBanner('), appJs.indexOf('function retryStormBanner(') + 1200), /%|拦截率/);
});

test('WebUI warns when 5+ block subscriptions or broken caches are active without extra shell calls or %', () => {
  const start = appJs.indexOf('function subscriptionHealthWarningMarkup(');
  assert.ok(start >= 0, 'expected subscriptionHealthWarningMarkup helper');
  const snippet = appJs.slice(start, start + 1100);
  assert.match(snippet, /enabledBlocks\.length >= 5/);
  assert.match(snippet, /data-sub-health-warn/);
  assert.match(snippet, /cache_missing|parse_error/);
  assert.doesNotMatch(snippet, /%|拦截率/);
});
