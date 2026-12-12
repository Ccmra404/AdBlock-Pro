import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

// Keep the trailing listeners: the Private DNS event is registered after init().
const source = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8')
  .replace(/^import[^\n]*\n/, '')
  .replace(/\ninit\(\);/, '\n');

function harness(standalone) {
  const handlers = {};
  const simulateStandalone = standalone === true;
  const window = simulateStandalone
    ? { ksu: { haptic() {} }, addEventListener(type, handler) { handlers[type] = handler; } }
    : { addEventListener(type, handler) { handlers[type] = handler; } };
  const context = vm.createContext({
    document: {
      documentElement: {}, body: {}, addEventListener(type, handler) { handlers[type] = handler; },
      querySelector() { return null; }, querySelectorAll() { return []; },
    },
    localStorage: { getItem() { return null; }, setItem() {}, removeItem() {} },
    window,
    setTimeout, clearTimeout, setInterval() { return 1; }, requestAnimationFrame() {}, cancelAnimationFrame() {},
  });
  vm.runInContext(source, context);
  const api = vm.runInContext('({state, appFilterResultsMarkup, applicationResults, resolveApplication})', context);
  return { ...api, handlers };
}

const app = { label: '音乐', packageName: 'com.example.music' };

test('the standalone host renders real app icons in the app filter list', () => {
  const h = harness(true);
  h.state.apps = [app];
  h.state.appsLoaded = true;
  assert.match(
    h.appFilterResultsMarkup(),
    /<img class="app-icon" src="\/app-icon\/com\.example\.music\.png" loading="lazy" alt="" onerror="this\.remove\(\)">/,
  );
});

test('the standalone host renders app icons in the observation picker', () => {
  const h = harness(true);
  h.state.apps = [app];
  h.state.appsLoaded = true;
  h.state.appQuery = '音乐';
  h.resolveApplication();
  assert.match(h.applicationResults(), /class="app-icon" src="\/app-icon\/com\.example\.music\.png"/);
});

test('other WebUI hosts keep the text-only app lists without errors', () => {
  const h = harness(false);
  h.state.apps = [app];
  h.state.appsLoaded = true;
  assert.doesNotMatch(h.appFilterResultsMarkup(), /app-icon/);
  h.state.appQuery = '音乐';
  h.resolveApplication();
  assert.doesNotMatch(h.applicationResults(), /app-icon/);
});

test('the app Private DNS event updates the foreground status mode', () => {
  const h = harness(true);
  h.state.page = 'manage';
  h.state.status = { private_dns_mode: 'off' };
  h.handlers['abp:private-dns']({ detail: { active: true, server: 'dns.example' } });
  assert.equal(h.state.status.private_dns_mode, 'hostname');
  h.handlers['abp:private-dns']({ detail: { active: true, server: '' } });
  assert.equal(h.state.status.private_dns_mode, 'opportunistic');
  h.handlers['abp:private-dns']({ detail: { active: false } });
  assert.equal(h.state.status.private_dns_mode, 'off');
});
