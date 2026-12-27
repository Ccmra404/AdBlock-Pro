import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const appJs = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8');

test('WebUI surfaces duplicate_rules, filter_hits, and retry_storms from existing status JSON without %', () => {
  assert.match(appJs, /function retryStormBanner\(/);
  assert.match(appJs, /dns_stats_json\?\.retry_storms/);
  assert.match(appJs, /检测到高频重试（可能增加耗电）/);
  assert.match(appJs, /function totalDuplicateRuleCount\(/);
  assert.match(appJs, /已自动去重 \$\{fmt\(dup\)\} 条/);
  assert.match(appJs, /已去重 \$\{fmt\(item\.duplicateRules\)\} 条/);
  assert.match(appJs, /本周命中 \$\{fmt\(weeklyHits\)\} 次/);
  assert.doesNotMatch(appJs.slice(appJs.indexOf('function retryStormBanner('), appJs.indexOf('function retryStormBanner(') + 900), /%|拦截率/);
});
