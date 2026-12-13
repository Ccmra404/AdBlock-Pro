import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import vm from 'node:vm';

const source = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8');
const init = source.slice(source.indexOf('async function init() {'), source.indexOf('\ninit();'));
for (const action of ['--factory-reset', '--update', '--observe', '--invalid']) {
  test(`WebUI reopens with pending ${action}`, async () => {
    const storage = new Map([['abp-pending-job', '123:' + action]]);
    const polls = [], loads = [], state = {};
    const context = vm.createContext({
      state, AI_PENDING_KEY:'ai-pending', OBSERVE_SESSION_KEY:'observation',
      localStorage:{getItem:k => storage.get(k), removeItem:k => storage.delete(k)},
      render() {}, syncStatusView() {}, refreshStatus() {},
      loadNotices() {},
      // init() probes the bundled companion app through the Root bridge; this
      // test only exercises pending-job recovery, so the probe is a no-op stub.
      detectCompanionApp() { return Promise.resolve(); },
      loadSources() { loads.push('sources'); },
      loadList(kind) { loads.push('list:' + kind); },
      monitorAI() {},
      setBusy(value) {state.busy = value;}, monitorJob(...args) {polls.push(args);},
    });
    await vm.runInContext(init + '\ninit()', context);
    if (action === '--invalid') {
      assert.equal(polls.length, 0);
      assert.equal(loads.length, 0);
      assert.equal(storage.has('abp-pending-job'), false);
    } else {
      assert.equal(state.busy, true);
      assert.equal(state.job.action, action);
      assert.deepEqual(polls, [['123', action]]);
      assert.deepEqual(loads, action === '--update' ? ['sources'] : action === '--observe' ? ['list:whitelist', 'list:blacklist'] : []);
      assert.equal(storage.has('abp-pending-job'), true);
    }
  });
}
