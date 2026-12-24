import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

const source = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8')
  .replace(/^import[^\n]*\n/, '')
  .replace(/\ninit\(\);[\s\S]*$/, '\n');
const style = readFileSync(new URL('../webroot/style.css', import.meta.url), 'utf8');

function modalHarness() {
  const handlers = {};
  const classes = new Set();
  const timers = new Map();
  const extraDialogs = [];
  let timerSeq = 0;
  let focused = false;
  const toastNode = { textContent: '', hidden: true, parentNode: null };
  const body = {
    appendChild(child) { child.parentNode = body; return child; },
    classList: {
      add(name) { classes.add(name); },
      remove(name) { classes.delete(name); },
      contains(name) { return classes.has(name); },
      toggle(name, force) {
        const enabled = force === undefined ? !classes.has(name) : Boolean(force);
        if (enabled) classes.add(name); else classes.delete(name);
        return enabled;
      },
    },
  };
  const field = {
    tagName: 'TEXTAREA',
    value: 'https://example.com/rules.txt',
    focus() { focused = true; },
    setSelectionRange() {},
  };
  const modal = {
    id: 'modal',
    open: false,
    innerHTML: '',
    callback: null,
    querySelector(selector) {
      if (selector === 'input, textarea') return field;
      if (selector === '[data-modal="cancel"]') return { focus() {} };
      return null;
    },
    showModal() { this.open = true; },
    close() { this.open = false; },
    replaceChildren() { this.innerHTML = ''; },
    appendChild(child) { child.parentNode = modal; return child; },
  };
  const document = {
    documentElement: {},
    body,
    hidden: false,
    activeElement: body,
    addEventListener(type, handler) { (handlers[type] ||= []).push(handler); },
    querySelector(selector) {
      if (selector === '#modal') return modal;
      if (selector === '#toast') return toastNode;
      return null;
    },
    querySelectorAll(selector) {
      if (selector === 'dialog[open]') {
        return [...(modal.open ? [modal] : []), ...extraDialogs.filter(dialog => dialog.open)];
      }
      return [];
    },
  };
  const vvHandlers = {};
  const visualViewport = {
    height: 800,
    addEventListener(type, handler) { (vvHandlers[type] ||= []).push(handler); },
  };
  const window = { innerHeight: 800, visualViewport };
  const context = vm.createContext({
    document,
    window,
    localStorage: { getItem() { return null; }, setItem() {}, removeItem() {} },
    requestAnimationFrame() { return 1; },
    cancelAnimationFrame() {},
    setTimeout(callback, delay) { const id = ++timerSeq; timers.set(id, { callback, delay }); return id; },
    clearTimeout(id) { timers.delete(id); },
    setInterval() {},
  });
  vm.runInContext(source, context);
  const fire = (type, event) => (handlers[type] || []).forEach(handler => handler(event));
  const fireVisualViewport = type => (vvHandlers[type] || []).forEach(handler => handler({ type }));
  return {
    context, document, body, classes, modal, field, handlers, timers, extraDialogs, window, visualViewport, toastNode, fire, fireVisualViewport,
    get focused() { return focused; },
    flushTimers() {
      for (const [id, timer] of [...timers]) {
        timers.delete(id);
        timer.callback();
      }
    },
  };
}

test('mobile nav hide rules cover keyboard-open and modal-open up to the 790px breakpoint without :has()', () => {
  const media = style.match(
    /@media\(max-width:790px\)\{\s*body\.keyboard-open \.mobile-nav,body\.modal-open \.mobile-nav\{display:none\}\s*body\.keyboard-open \.container,body\.modal-open \.container\{padding-bottom:var\(--space-4\)\}\s*\}/,
  );
  assert.ok(media, 'expected the 790px mobile breakpoint to hide the bottom nav for keyboard/modal states');
  assert.doesNotMatch(media[0], /:has\(/);
  assert.match(style, /\.mobile-nav\{display:none/);
});

test('openFormDialog marks modal-open before focusing and keeps the nav hidden through a blur race', () => {
  const h = modalHarness();
  vm.runInContext(
    `openFormDialog('修改订阅链接', '仅支持 HTTPS 订阅链接', 'subscription-edit-form', 'sub-key', '<textarea class="field"></textarea>', '保存')`,
    h.context,
  );

  assert.equal(h.modal.open, true);
  assert.equal(h.classes.has('modal-open'), true, 'showModal synchronously hides the fixed bottom nav');
  assert.equal(h.focused, true, 'the form field still receives focus');

  // WebView focusing a dialog textarea may blur/resize the host page; keyboard-open can
  // be cleared by the delayed focusout while modal-open must keep the bottom nav hidden.
  h.fire('focusin', { target: h.field });
  assert.equal(h.classes.has('keyboard-open'), true);
  h.document.activeElement = h.body;
  h.fire('focusout', {});
  h.flushTimers();
  assert.equal(h.classes.has('keyboard-open'), false);
  assert.equal(h.classes.has('modal-open'), true);

  h.modal.open = false;
  h.fire('close', { target: h.modal });
  assert.equal(h.classes.has('modal-open'), false, 'closing the dialog restores the bottom nav');
});

test('confirm dialogs track modal-open and stacked dialogs keep it until the last one closes', () => {
  const h = modalHarness();
  vm.runInContext(`confirm('删除订阅？', '确定移除订阅吗？', '删除', () => {})`, h.context);
  assert.equal(h.modal.open, true);
  assert.equal(h.classes.has('modal-open'), true);

  const secondary = { id: 'notice-modal', open: true };
  h.extraDialogs.push(secondary);
  h.modal.open = false;
  h.fire('close', { target: h.modal });
  assert.equal(h.classes.has('modal-open'), true, 'another open dialog keeps the bottom nav hidden');

  secondary.open = false;
  h.fire('close', { target: secondary });
  assert.equal(h.classes.has('modal-open'), false);
});

test('switching text inputs keeps the shrink signal so dismissing the IME clears keyboard-open', () => {
  const h = modalHarness();
  const fieldA = { tagName: 'INPUT', type: 'text', getAttribute: () => 'text' };
  const fieldB = { tagName: 'INPUT', type: 'text', getAttribute: () => 'text' };

  h.document.activeElement = fieldA;
  h.fire('focusin', { target: fieldA });
  assert.equal(h.classes.has('keyboard-open'), true);

  h.visualViewport.height = 500;
  h.fireVisualViewport('resize');

  // Focus moves directly to fieldB while the keyboard stays open; WebView may not
  // emit focusout for fieldA and focusin must not forget the observed shrink.
  h.document.activeElement = fieldB;
  h.fire('focusin', { target: fieldB });
  assert.equal(h.classes.has('keyboard-open'), true);

  // System back dismisses the keyboard: viewport returns to full height, fieldB keeps
  // focus (no focusout), and the bottom navigation must be restored.
  h.visualViewport.height = 800;
  h.fireVisualViewport('resize');
  assert.equal(h.classes.has('keyboard-open'), false);
  assert.equal(h.classes.has('modal-open'), false);
});

test('returning to the foreground with a full-height viewport clears stale keyboard-open', () => {
  const h = modalHarness();
  const field = { tagName: 'INPUT', type: 'text', getAttribute: () => 'text' };
  h.document.activeElement = field;
  h.fire('focusin', { target: field });
  assert.equal(h.classes.has('keyboard-open'), true);

  // Still shrunk while backgrounded: visibilitychange must not clear it.
  h.visualViewport.height = 500;
  h.fireVisualViewport('resize');
  h.document.hidden = false;
  h.fire('visibilitychange', {});
  assert.equal(h.classes.has('keyboard-open'), true);

  // Foreground with full height after an IME dismissal that never fired focusout.
  h.visualViewport.height = 800;
  h.document.hidden = false;
  h.fire('visibilitychange', {});
  assert.equal(h.classes.has('keyboard-open'), false);
});

test('closing a dialog after its input loses focus clears keyboard-open and modal-open', () => {
  const h = modalHarness();
  vm.runInContext(`confirm('删除订阅？', '确定移除订阅吗？', '删除', () => {})`, h.context);
  h.fire('focusin', { target: h.field });
  h.document.activeElement = h.body;
  assert.equal(h.classes.has('keyboard-open'), true);
  assert.equal(h.classes.has('modal-open'), true);

  h.modal.open = false;
  h.fire('close', { target: h.modal });
  assert.equal(h.classes.has('keyboard-open'), false);
  assert.equal(h.classes.has('modal-open'), false);
});

test('toast mounts inside the open dialog top layer and returns to body after close', () => {
  const h = modalHarness();
  vm.runInContext(`confirm('删除订阅？', '确定移除订阅吗？', '删除', () => {})`, h.context);
  assert.equal(h.modal.open, true);

  vm.runInContext(`toast('反馈编号已复制')`, h.context);
  assert.equal(h.toastNode.parentNode, h.modal, 'toast stays visible above the modal top layer');
  assert.equal(h.toastNode.hidden, false);
  assert.equal(h.toastNode.textContent, '反馈编号已复制');

  h.modal.open = false;
  h.fire('close', { target: h.modal });
  assert.equal(h.toastNode.parentNode, h.body, 'closing the dialog returns toast to document.body');
});

test('responsive layout prevents narrow overflow, short-screen clipping and keeps breakpoints unified', () => {
  const appCss = readFileSync(new URL('../webroot/app.css', import.meta.url), 'utf8');
  assert.match(style, /html\{[^}]*overflow-x:clip/);
  assert.match(style, /body\{[^}]*overflow-x:clip/);
  assert.match(style, /\.mobile-item svg\{[^}]*box-sizing:border-box;[^}]*width:58px;max-width:100%;/);
  assert.match(style, /:root\[data-ui-style="miuix"\] \.mobile-item svg\{width:48px;height:30px;max-width:100%;/);
  assert.match(style, /@media\(max-width:380px\)\{[\s\S]*?\.mobile-item svg\{padding-left:8px;padding-right:8px\}/);
  assert.match(style, /\.mobile-brand\{[^}]*flex:1 1 auto;[^}]*white-space:nowrap;[^}]*overflow:hidden/);
  assert.match(style, /\.mobile-brand \.conn-label\{overflow:hidden;text-overflow:ellipsis\}/);
  assert.match(style, /\.dialog-backdrop\[open\]\{display:flex;flex-direction:column;/);
  assert.match(style, /\.dialog\{display:flex;flex-direction:column;flex:1 1 auto;min-height:0;max-height:calc\(100dvh - 2rem - var\(--safe-bottom\) - var\(--safe-top\)\)/);
  assert.match(style, /\.dialog-body\{min-height:0;flex:1 1 auto;overflow-y:auto;overscroll-behavior:contain\}/);
  assert.match(style, /\.dialog-actions\{display:flex;flex:none;flex-wrap:wrap/);
  assert.match(style, /@media\(max-height:500px\)\{[\s\S]*?--nav-height:60px/);
  assert.match(appCss, /\.dialog-form\{display:flex;flex-direction:column;align-items:stretch;[\s\S]*?\.dialog-form \.dialog-body\{/);
  assert.match(appCss, /\.dialog-form \.field\{display:block;width:100%\}/);
  assert.doesNotMatch(appCss, /\.subscription-(?:rename|edit)-form[^}]*align-items\s*:\s*center/);
  assert.match(appCss, /\.dialog-url-field\{[^}]*resize:none/);
  assert.match(appCss, /\.top-blocked-dialog\{width:100%;max-width:100%\}/);
  const allCss = `${style}\n${appCss}`;
  const definedVars = new Set([...allCss.matchAll(/(--[a-z0-9-]+)\s*:/gi)].map(m => m[1]));
  const undefinedVars = [...allCss.matchAll(/var\(\s*(--[a-z0-9-]+)/gi)]
    .map(m => m[1])
    .filter(v => !definedVars.has(v));
  assert.deepEqual([...new Set(undefinedVars)], [], 'every CSS custom property referenced in webroot must be defined');
  assert.match(appCss, /@media\(max-width:380px\)\{\.observe-controls\{grid-template-columns:minmax\(0,1fr\)\}\.feedback-receipt-code\{flex-wrap:wrap\}/);
  assert.match(appCss, /@media\(max-height:500px\)\{/);
  assert.match(appCss, /\.notice-modal\[open\]\{[^}]*max-height:min\(70vh,calc\(100dvh - 2rem - var\(--safe-top\) - var\(--safe-bottom\)\)\)/);
  assert.match(appCss, /\.feedback-sheet\{[^}]*max-height:calc\(100dvh - 1rem - var\(--safe-top\) - var\(--safe-bottom\)\)/);
  assert.doesNotMatch(style, /@media\(max-width:840px\)/);
  assert.doesNotMatch(appCss, /@media\(max-width:840px\)/);
});

test('safe-area tokens and top/side padding cover viewport-fit=cover across breakpoints', () => {
  assert.match(style, /--safe-top:env\(safe-area-inset-top,0px\)/);
  assert.match(style, /--safe-left:env\(safe-area-inset-left,0px\)/);
  assert.match(style, /--safe-right:env\(safe-area-inset-right,0px\)/);
  assert.match(style, /\.sidebar\{[^}]*padding-top:calc\(var\(--space-4\) \+ var\(--safe-top\)\)/);
  assert.match(style, /\.sidebar\{[^}]*padding-left:max\(var\(--space-4\),var\(--safe-left\)\)/);
  assert.match(style, /\.container\{[^}]*padding:var\(--safe-top\) max\(2\.375rem,var\(--safe-right\)\) 3rem max\(2\.375rem,var\(--safe-left\)\)/);
  assert.match(style, /@media\(max-width:1050px\)\{\.container\{padding:var\(--safe-top\) max\(25px,var\(--safe-right\)\) 45px max\(25px,var\(--safe-left\)\)\}\}/);
  assert.match(style, /@media\(max-width:790px\)\{[\s\S]*?\.container\{padding:var\(--safe-top\) max\(var\(--page-gutter\),var\(--safe-right\)\) calc\(var\(--nav-height\) \+ var\(--safe-bottom\) \+ var\(--space-4\)\) max\(var\(--page-gutter\),var\(--safe-left\)\)\}/);
});
