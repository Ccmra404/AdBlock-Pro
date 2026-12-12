import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

const source = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8')
  .replace(/^import[^\n]*\n/, '')
  .replace(/\ninit\(\);[\s\S]*$/, '\n');

// Minimal page harness: the status-card row and its change branch only need the
// settings page, the toast node and the captured `change` listener. A normal
// module WebUI host (window.ksu without the bridge methods) must stay unchanged.
function harness({ bridge = null, enabled = false } = {}) {
  const changeListeners = [];
  const toastNode = {};
  const calls = [];
  const window = bridge
    ? {
        ksu: {
          getStatusNotificationEnabled: () => enabled,
          setStatusNotificationEnabled(value) {
            calls.push(value);
            return bridge(value);
          },
        },
      }
    : {};
  const document = {
    documentElement: {},
    body: {},
    hidden: false,
    addEventListener(type, listener) { if (type === 'change') changeListeners.push(listener); },
    querySelector(selector) { return selector === '#toast' ? toastNode : null; },
    querySelectorAll() { return []; },
  };
  const context = vm.createContext({
    document,
    localStorage: { getItem() { return null; }, setItem() {}, removeItem() {} },
    window,
    exec() { return new Promise(() => {}); },
    requestAnimationFrame() { return 1; },
    cancelAnimationFrame() {},
    setTimeout() { return 1; },
    clearTimeout() {},
    setInterval() {},
  });
  vm.runInContext(source, context);
  const { state, managePage } = vm.runInContext('({ state, managePage })', context);
  return {
    state,
    managePage,
    calls,
    async toggle(checked) {
      const input = {
        checked,
        disabled: false,
        dataset: { toggle: 'status-notification' },
        matches(selector) { return selector === '.switch input' || selector === '[data-toggle]'; },
        closest() { return { classList: { add() {}, remove() {} } }; },
      };
      for (const listener of changeListeners) await listener({ target: input });
      return input;
    },
  };
}

test('status card row is absent without the native bridge', () => {
  const h = harness();
  const markup = h.managePage();
  assert.doesNotMatch(markup, /status-notification/);
  assert.doesNotMatch(markup, /通知栏状态卡片/);
});

test('status card row renders and mirrors the host preference', () => {
  const markup = harness({ bridge: () => true, enabled: true }).managePage();
  assert.match(markup, /通知栏状态卡片/);
  assert.match(markup, /可选，事件驱动零后台耗电/);
  assert.match(markup, /data-toggle="status-notification" checked/);
  assert.doesNotMatch(harness({ bridge: () => true, enabled: false }).managePage(), /data-toggle="status-notification" checked/);
});

test('toggling the card calls the bridge and follows the returned state', async () => {
  const granted = harness({ bridge: () => true, enabled: false });
  const on = await granted.toggle(true);
  assert.deepEqual(granted.calls, [true]);
  assert.equal(on.checked, true);

  const pending = harness({ bridge: () => false, enabled: false });
  const asked = await pending.toggle(true);
  assert.deepEqual(pending.calls, [true], 'the host still receives the enable request');
  assert.equal(asked.checked, false, 'permission pending leaves the switch off');

  const off = harness({ bridge: () => false, enabled: true });
  const disabled = await off.toggle(false);
  assert.deepEqual(off.calls, [false]);
  assert.equal(disabled.checked, false);
});
