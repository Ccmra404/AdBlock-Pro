import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const observeScreen = readFileSync(
  new URL('../app/src/main/kotlin/com/ccmra/adblockpro/ui/screens/ObserveAndListsScreen.kt', import.meta.url),
  'utf8',
);
const parsers = readFileSync(
  new URL('../app/src/main/kotlin/com/ccmra/adblockpro/data/AppDataParsers.kt', import.meta.url),
  'utf8',
);
const webui = readFileSync(
  new URL('../webroot/app.js', import.meta.url),
  'utf8',
);

test('AppDataParsers builds privacy-safe external AI prompt and newline domain list', () => {
  assert.match(parsers, /fun buildExternalAiPrompt\(domains: List<String>\): String\?/);
  assert.match(parsers, /fun formatDomainsForCopy\(domains: List<String>\): String\?/);
  assert.match(parsers, /\[拦截名单\]/);
  assert.match(parsers, /\[放行名单\]/);
  assert.match(parsers, /候选域名：/);
  assert.match(parsers, /isValidDomain\(it\)/);
});

test('ObserveAndListsScreen exposes external AI share/copy and batch domain copy in timed observation', () => {
  assert.match(observeScreen, /label = "分享给外部 AI"/);
  assert.match(observeScreen, /label = "复制给外部 AI"/);
  assert.match(observeScreen, /label = "复制域名"/);
  assert.match(observeScreen, /Intent\.ACTION_SEND/);
  assert.match(observeScreen, /type = "text\/plain"/);
  assert.match(observeScreen, /无法调起系统分享，已复制 AI 分析模板到剪贴板/);
});

test('TimedObservationRow supports single-domain copy and QueryDetailModal supports external AI share/copy', () => {
  const rowStart = observeScreen.indexOf('private fun TimedObservationRow(');
  const rowEnd = observeScreen.indexOf('private fun LiveStreamSection(');
  assert.ok(rowStart > 0 && rowEnd > rowStart, 'TimedObservationRow block must exist');
  const rowBody = observeScreen.slice(rowStart, rowEnd);
  assert.match(rowBody, /onCopyDomain: \(\) -> Unit/);
  assert.match(rowBody, /Icons\.Rounded\.ContentCopy/);
  assert.match(rowBody, /clickable\(onClick = onCopyDomain\)/);

  const modalStart = observeScreen.indexOf('private fun QueryDetailModal(');
  const modalEnd = observeScreen.indexOf('private fun formatQueryTimestamp(');
  assert.ok(modalStart > 0 && modalEnd > modalStart, 'QueryDetailModal block must exist');
  const modalBody = observeScreen.slice(modalStart, modalEnd);
  assert.match(modalBody, /label = "复制域名"/);
  assert.match(modalBody, /label = "分享给外部 AI"/);
  assert.match(modalBody, /label = "复制给外部 AI"/);
});

test('WebUI retains observe-copy-ai and observe-copy-domains parity', () => {
  assert.match(webui, /data-action="observe-copy-ai"[^>]*>复制给外部 AI<\/button>/);
  assert.match(webui, /data-action="observe-copy-domains"[^>]*>复制域名<\/button>/);
});
