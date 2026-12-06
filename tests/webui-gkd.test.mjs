import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

const source = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8')
  .replace(/^import[^\n]*\n/, '').replace(/\ninit\(\);[\s\S]*$/, '\n');

function setup(copyAllowed = true) {
  const field = { style: {}, setAttribute() {}, select() { this.selected = true; }, remove() { this.removed = true; } };
  const commands = [];
  const context = vm.createContext({
    document: {
      documentElement: {}, body: { appendChild() {} },
      querySelector() { return null; }, querySelectorAll() { return []; }, addEventListener() {},
      createElement(type) { assert.equal(type, 'textarea'); return field; },
      execCommand(command) { assert.equal(command, 'copy'); return copyAllowed; },
    },
    window: {}, localStorage: { getItem() { return null; } },
    exec(command) { commands.push(command); throw new Error('No shell request expected'); },
  });
  vm.runInContext(source, context);
  return { context, field, commands };
}

test('homePage hides duplicate loaded-rule metric and GKD row', () => {
  const h = setup();
  const html = vm.runInContext('homePage()', h.context);
  assert.doesNotMatch(html, /已加载规则条目/);
  assert.doesNotMatch(html, /GKD/);
  assert.match(html, /DNS 查询统计/);
  assert.match(html, /DNS 核心内存/);
});

test('managePage hides GKD and shows project link with author info without navigating WebView', async () => {
  const h = setup();
  const html = vm.runInContext('managePage()', h.context);
  assert.doesNotMatch(html, /GKD|copy-gkd-link/);
  assert.match(html, /data-action="copy-project-link"/);
  assert.match(html, /Ccmra/);
  assert.doesNotMatch(html, /href="https:\/\/github\.com\/Ccmra404\/AdBlock-Pro-next"/);
  await vm.runInContext("copyText('https://github.com/Ccmra404/AdBlock-Pro-next')", h.context);
  assert.equal(h.field.value, 'https://github.com/Ccmra404/AdBlock-Pro-next');
  assert.equal(h.field.selected, true);
  assert.equal(h.field.removed, true);
  assert.equal(h.commands.length, 0);
});

test('unsupported clipboard reports a useful error and removes the temporary field', async () => {
  const h = setup(false);
  await assert.rejects(() => vm.runInContext("copyText('https://github.com/Ccmra404/AdBlock-Pro-next')", h.context), /当前宿主无法复制/);
  assert.equal(h.field.removed, true);
  assert.equal(h.commands.length, 0);
});
