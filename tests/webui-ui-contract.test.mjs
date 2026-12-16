import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const style = readFileSync(new URL('../webroot/style.css', import.meta.url), 'utf8');
const app = readFileSync(new URL('../webroot/app.css', import.meta.url), 'utf8');

function declarations(body) {
  const map = new Map();
  for (const part of body.split(';')) {
    const index = part.indexOf(':');
    if (index < 0) continue;
    const prop = part.slice(0, index).trim().toLowerCase();
    const value = part.slice(index + 1).trim();
    if (prop) map.set(prop, value);
  }
  return map;
}

function ruleBody(selector) {
  const escaped = selector.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  const match = app.match(new RegExp(escaped + '\\s*\\{([^{}]*)\\}'));
  assert.ok(match, `expected rule ${selector} in app.css`);
  return match[1];
}

function resolvedPx(value) {
  if (typeof value !== 'string') return null;
  const touch = style.match(/--touch:\s*([0-9.]+)px/);
  assert.ok(touch, 'style.css must define --touch');
  const normalized = value.trim().replace(/var\(--touch\)/g, `${touch[1]}px`);
  const match = normalized.match(/^([0-9.]+)px$/);
  return match ? Number(match[1]) : null;
}

test('every custom property used by app.css is defined by style.css or app.css', () => {
  const defined = new Set();
  for (const css of [style, app]) {
    for (const match of css.matchAll(/(--[a-z0-9-]+)\s*:/gi)) defined.add(match[1]);
  }
  const used = new Set();
  for (const match of app.matchAll(/var\(\s*(--[a-z0-9-]+)/gi)) used.add(match[1]);
  const missing = [...used].filter(name => !defined.has(name));
  assert.deepEqual(missing, [], `undefined CSS custom properties in app.css: ${missing.join(', ')}`);
  for (const legacy of ['--card', '--border', '--surface-subtle', '--surface-2', '--tonal-bg']) {
    assert.ok(!used.has(legacy), `legacy undefined token ${legacy} must not be referenced by app.css`);
  }
});

test('non-pinned interactive controls keep 48px touch targets', () => {
  // Content-sized buttons and disclosure summaries expose a 48px minimum height.
  const minHeightTargets = [
    '.source-more summary',
    '.source-menu .btn',
    '.observe-results-head',
    '.observe-row .btn',
    '.observe-sni-label',
    '.more-help summary',
    '.log-filter',
    '.dropdown-option',
    '.app-match',
    '.feedback-chip',
    '.feedback-preview-toggle',
    '.feedback-export-link',
    '.feedback-submit',
    '.paste-import>summary',
    '.diagnostic-details summary',
    '#trusted-wifi-editor .trusted-wifi-item .btn',
    '.companion-pill-card .link-chip',
  ];
  for (const selector of minHeightTargets) {
    const decls = declarations(ruleBody(selector));
    const height = Math.max(
      resolvedPx(decls.get('min-height')) ?? 0,
      resolvedPx(decls.get('height')) ?? 0,
    );
    assert.ok(height >= 48, `${selector} must expose at least 48px height (found ${height})`);
  }
  // Icon-sized controls need both axes covered; pinned .notice-action (40px) is
  // intentionally left to the existing notice/feedback contract tests.
  const squareTargets = [
    ['.companion-pill-card .dismiss-x', ['width', 'height']],
    ['.feedback-close', ['width', 'height']],
    ['.notice-bell', ['width', 'height']],
    ['.observe-select', ['width', 'min-height']],
    ['.btn-icon-round', ['width', 'height']],
    ['.btn-icon-danger.btn', ['width', 'height']],
    ['.log-detail-button', ['width', 'height']],
  ];
  for (const [selector, props] of squareTargets) {
    const decls = declarations(ruleBody(selector));
    for (const prop of props) {
      const px = resolvedPx(decls.get(prop));
      assert.ok(px >= 48, `${selector} ${prop} must be at least 48px (found ${px})`);
    }
  }
});

test('page-level cards use neutral single-layer surfaces and 16px corners', () => {
  for (const selector of ['.rules-summary', '.observation-card', '.personal-summary']) {
    const body = ruleBody(selector);
    assert.doesNotMatch(body, /var\(--primary-container\)|var\(--hero-sheen\)/, `${selector} must not use a heavy tonal hero surface`);
    assert.match(body, /background:\s*var\(--surface\)/, `${selector} must use the neutral surface`);
    assert.match(body, /border:\s*1px solid var\(--card-border\)/, `${selector} must have a thin border`);
    assert.match(body, /border-radius:\s*16px/, `${selector} must use 16px corners`);
  }
  assert.match(ruleBody('.service-card'), /border-radius:\s*16px/);
  assert.match(ruleBody('.companion-pill-card'), /background:\s*var\(--surface\)/);
  assert.match(ruleBody('.companion-pill-card'), /border:\s*1px solid var\(--card-border\)/);
  assert.doesNotMatch(ruleBody('.companion-pill-card'), /var\(--card\)/);
  assert.doesNotMatch(ruleBody('.companion-mini-icon'), /var\(--surface-subtle\)|var\(--surface-2\)/);
  assert.doesNotMatch(ruleBody('.companion-pill-card .link-chip'), /var\(--tonal-bg\)/);
});

test('legacy WebView safeguards: color-mix has static fallbacks and no :has() dependency', () => {
  for (const match of app.matchAll(/([^{}]+)\{([^{}]*)\}/g)) {
    const selector = match[1].trim();
    const seen = new Set();
    for (const part of match[2].split(';')) {
      const index = part.indexOf(':');
      if (index < 0) continue;
      const prop = part.slice(0, index).trim().toLowerCase();
      const value = part.slice(index + 1).trim();
      if (!prop) continue;
      if (value.includes('color-mix(')) {
        assert.ok(seen.has(prop), `${selector} uses color-mix() for ${prop} without a static fallback`);
      } else {
        seen.add(prop);
      }
    }
  }
  assert.doesNotMatch(app, /:has\(/);
});
