import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const appJs = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8');

test('webroot dnsPolicyMarkup splits script toggles out of abp-dns.json disabled fieldset and syncStatusView updates summary', () => {
  assert.match(appJs, /下方 DNS 核心策略已停用；其余防火墙\/接管开关仍可切换。/);
  assert.match(appJs, /<fieldset class="dns-policy-fields" \$\{state\.busy \? 'disabled' : ''\}>/);
  assert.match(appJs, /const policySummary = \$\('\[data-action="dns-policy-open"\] small'\);/);
  assert.match(appJs, /if \(hasSniRow !== wantSniRow\) renderDNSPolicy\(\);/);
  assert.match(appJs, /\[data-policy-field\], \[data-ipv6-mode\]/);
});

test('webroot supports batch allow on observed domains, persists/prunes dismissed storms, and guards log export timestamps', () => {
  assert.match(appJs, /data-action="observe-allow-personal" \$\{disabled\}>批量放行<\/button>/);
  assert.match(appJs, /case 'observe-allow-personal':/);
  assert.match(appJs, /const DISMISSED_STORMS_KEY = 'abp-dismissed-storms';/);
  assert.match(appJs, /pruneDismissedStormKeys\(state\.status\);/);
  assert.match(appJs, /Number\.isFinite\(ts\) && ts > 0 \? new Date\(ts\)\.toISOString\(\) : String\(id \|\| ''\)/);
  assert.match(appJs, /observation\?\.focus\?\.\(\{ preventScroll: true \}\);/);
});

test('webroot supports feedback ticket history, dev reply unread count, follow-up reply, and nav badge', () => {
  assert.match(appJs, /const FEEDBACK_TICKETS_KEY = 'abp-feedback-tickets';/);
  assert.match(appJs, /--feedback status --id/);
  assert.match(appJs, /--feedback reply --id/);
  assert.match(appJs, /收到 \$\{unread\} 条开发者新回复，点击查看/);
  assert.match(appJs, /function syncNavFeedbackBadge\(\)/);
  assert.match(appJs, /refreshFeedbackHistory\(false\)/);
  assert.doesNotMatch(appJs, /tag-good/);
  assert.match(appJs, /<span class="tag green">有回复<\/span>/);
  assert.match(appJs, /data-action="observe-close"/);
  assert.match(appJs, /activeOpenDialog\(\) \|\| document\.body/);
  assert.match(appJs, /MOBILE_NAV_LABELS/);
  assert.match(appJs, /function closeOtherSettingsPanels\(keep\)/);
  assert.match(appJs, /trustedWifiOpen: \['#trusted-wifi-panel', 'trusted-wifi-open'\]/);
  assert.match(appJs, /function confirm\(title, message, yesLabel, onYes, danger = false\)/);
  assert.match(appJs, /<div class="twocol">/);
  assert.match(appJs, /id="observe-progress"[\s\S]*progress-track/);
});
