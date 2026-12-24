import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const fetcher = readFileSync(
  new URL('../app/src/main/kotlin/com/ccmra/adblockpro/data/NativeHttpFetcher.kt', import.meta.url),
  'utf8',
);
const repo = readFileSync(
  new URL('../app/src/main/kotlin/com/ccmra/adblockpro/data/AppRepository.kt', import.meta.url),
  'utf8',
);
const webuiConfig = readFileSync(new URL('../webui-config.sh', import.meta.url), 'utf8');
const moduleProp = readFileSync(new URL('../module.prop', import.meta.url), 'utf8');
const noticeScript = readFileSync(new URL('../scripts/notice.sh', import.meta.url), 'utf8');

function sliceFunction(source, signature, nextAnchor) {
  const start = source.indexOf(signature);
  assert.ok(start >= 0, `expected function signature: ${signature}`);
  const end = source.indexOf(nextAnchor, start + signature.length);
  assert.ok(end > start, `expected anchor after ${signature}: ${nextAnchor}`);
  return source.slice(start, end);
}

test('NativeHttpFetcher enforces HTTPS-only URLs, timeouts, byte cap, and system proxy', () => {
  assert.match(fetcher, /import java\.net\.HttpURLConnection/);
  assert.match(fetcher, /if \(!url\.startsWith\("https:\/\/", ignoreCase = false\)\) return false/);
  assert.match(fetcher, /parsed\.scheme == "https" && !parsed\.host\.isNullOrBlank\(\)/);
  assert.match(fetcher, /opened\.instanceFollowRedirects = false/);
  assert.match(fetcher, /if \(!NativeHttpFetcher\.isAllowedHttpsUrl\(resolved\)\) return null/);
  assert.match(fetcher, /DEFAULT_CONNECT_TIMEOUT_MS:\s*Int\s*=\s*6_000/);
  assert.match(fetcher, /DEFAULT_READ_TIMEOUT_MS:\s*Int\s*=\s*8_000/);
  assert.match(fetcher, /DEFAULT_MAX_BYTES:\s*Int\s*=\s*65_536/);
  assert.ok(!fetcher.includes('Proxy.NO_PROXY'), 'external HTTPS fetcher must respect system proxy');
});

test('NativeHttpFetcher URL lists stay 1:1 aligned with webui-config.sh and module.prop', () => {
  const catalogMatch = webuiConfig.match(/catalog_urls='([^']+)'/);
  assert.ok(catalogMatch, 'webui-config.sh must define catalog_urls');
  const scriptCatalogUrls = catalogMatch[1].trim().split(/\s+/);
  assert.ok(scriptCatalogUrls.length >= 2, 'catalog_urls should contain primary and mirrors');

  const fetcherCatalogBlock = sliceFunction(fetcher, 'val RULE_CATALOG_URLS', 'val UPDATE_JSON_URLS');
  const fetcherCatalogUrls = [...fetcherCatalogBlock.matchAll(/"(https:\/\/[^"]+)"/g)].map(m => m[1]);
  assert.deepEqual(fetcherCatalogUrls, scriptCatalogUrls);

  const propUpdateMatch = moduleProp.match(/^updateJson=(https:\/\/\S+)/m);
  assert.ok(propUpdateMatch, 'module.prop must define updateJson');
  const fetcherUpdateBlock = sliceFunction(fetcher, 'val UPDATE_JSON_URLS', 'val NOTICE_JSON_URLS');
  const fetcherUpdateUrls = [...fetcherUpdateBlock.matchAll(/"(https:\/\/[^"]+)"/g)].map(m => m[1]);
  assert.deepEqual(fetcherUpdateUrls, [propUpdateMatch[1]]);

  const noticePrimary = noticeScript.match(/NOTICE_URL=\$\{ABP_NOTICE_URL:-(https:\/\/[^}]+)\}/);
  const noticeFallbacks = noticeScript.match(/NOTICE_FALLBACK_URLS='([^']+)'/);
  assert.ok(noticePrimary && noticeFallbacks, 'scripts/notice.sh must define notice primary and fallback URLs');
  const scriptNoticeUrls = [noticePrimary[1], ...noticeFallbacks[1].trim().split(/\s+/)];
  const fetcherNoticeBlock = sliceFunction(fetcher, 'val NOTICE_JSON_URLS', 'val shared:');
  const fetcherNoticeUrls = [...fetcherNoticeBlock.matchAll(/"(https:\/\/[^"]+)"/g)].map(m => m[1]);
  assert.deepEqual(fetcherNoticeUrls, scriptNoticeUrls);
});

test('AppRepository.loadRuleCatalog tries memory cache and native HTTPS before Shell fallback', () => {
  const body = sliceFunction(repo, 'suspend fun loadRuleCatalog(', 'suspend fun toggleSubscription(');
  const cacheIdx = body.indexOf('CATALOG_CACHE_TTL_MS');
  const nativeIdx = body.indexOf('httpFetcher.fetchRuleCatalogJson()');
  const parseIdx = body.indexOf('AppDataParsers::parseRuleCatalog');
  const shellIdx = body.indexOf('Shell.run(cmd,');

  assert.ok(cacheIdx > 0, 'loadRuleCatalog must check in-memory cache TTL');
  assert.ok(nativeIdx > cacheIdx, 'loadRuleCatalog must try NativeHttpFetcher after cache miss');
  assert.ok(parseIdx > nativeIdx, 'loadRuleCatalog must parse native JSON via AppDataParsers.parseRuleCatalog');
  assert.ok(shellIdx > nativeIdx, 'loadRuleCatalog must preserve Shell.run fallback after native HTTPS');
  assert.match(body, /sh \$WEBUI_JOB config rule-catalog refresh/);
  assert.match(body, /sh \$WEBUI_JOB config rule-catalog"/);
});

test('AppRepository.checkModuleUpdate keeps zero-arg signature and tries native HTTPS before Shell fallback', () => {
  const body = sliceFunction(repo, 'suspend fun checkModuleUpdate(', 'suspend fun loadOperationLogs(');
  assert.match(body, /currentVersion:\s*String\?\s*=\s*null/);
  assert.match(body, /currentCode:\s*Int\?\s*=\s*null/);

  const nativeIdx = body.indexOf('httpFetcher.fetchUpdateJson()');
  const compareIdx = body.indexOf('NativeHttpFetcher.compareModuleUpdate(');
  const shellIdx = body.indexOf('Shell.run("sh $WEBUI_CONFIG check-update"');

  assert.ok(nativeIdx > 0, 'checkModuleUpdate must try NativeHttpFetcher.fetchUpdateJson()');
  assert.ok(compareIdx > nativeIdx, 'checkModuleUpdate must compare update.json via NativeHttpFetcher.compareModuleUpdate');
  assert.ok(shellIdx > compareIdx, 'checkModuleUpdate must preserve Shell.run fallback');
});
