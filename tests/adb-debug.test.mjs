import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

const appSource = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8')
  .replace(/^import[^\n]*\n/, '').replace(/\ninit\(\);/, '\n');
const jobSource = readFileSync(new URL('../webui-job.sh', import.meta.url), 'utf8');
const installer = readFileSync(new URL('../customize.sh', import.meta.url), 'utf8');
const debugScript = readFileSync(new URL('../scripts/adb-debug.sh', import.meta.url), 'utf8');
const workflow = readFileSync(new URL('../.github/workflows/debug-release.yml', import.meta.url), 'utf8');
const debugDocs = readFileSync(new URL('../docs/adb-debug.md', import.meta.url), 'utf8');

function harness(debugBuild = false) {
  const pending = [], storage = new Map();
  const context = vm.createContext({
    TextEncoder,
    btoa: value => Buffer.from(value, 'binary').toString('base64'),
    document: { documentElement: {}, body: {}, addEventListener() {}, querySelector() { return null; }, querySelectorAll() { return []; } },
    localStorage: { getItem: key => storage.get(key) ?? null, setItem: (key, value) => storage.set(key, value), removeItem: key => storage.delete(key) },
    window: { ABP_DEBUG_BUILD: debugBuild },
    exec: command => new Promise(resolve => pending.push({ command, resolve })),
    setTimeout, clearTimeout, setInterval() { return 1; }, requestAnimationFrame() {}, cancelAnimationFrame() {},
  });
  vm.runInContext(appSource, context);
  return { context, pending, ...vm.runInContext('({state,loadObservationResult,observationDebugText,observationPanel})', context) };
}

test('debug summary contains only aggregated domains and validated fields', () => {
  const h = harness(true);
  const text = h.observationDebugText([
    { domain: 'ads.example', count: 2, time: 1700000001000, reason: 'FilteredBlackList', filterId: 123 },
    { domain: 'api.example', count: 1, time: 1700000002000, reason: 'Bad\nInjected', filterId: '123\ncat' },
    { domain: 'bad;domain.example', count: 99 },
  ], 1700000000000, true);
  assert.match(text, /domain_count\t2/);
  assert.match(text, /included_count\t2/);
  assert.match(text, /source_truncated\t1/);
  assert.match(text, /ads\.example\t2\t1700000001\tFilteredBlackList\t123/);
  assert.match(text, /api\.example\t1\t1700000002\t\t/);
  assert.doesNotMatch(text, /bad;domain|client|192\.0\.2\.1|com\.private\.app/);
});

test('Debug build saves the sanitized observation before the temporary raw result is cleaned', async () => {
  const h = harness(true), startedAt = 1700000000000;
  h.state.observation = { id: '123', startedAt, active: false, appLabel: 'Private App', appPackage: 'com.private.app' };
  const loading = h.loadObservationResult('123');
  const fetch = h.pending.shift();
  assert.match(fetch.command, /observe-result 123/);
  const result = [{ time: new Date(startedAt + 1000).toISOString(), question: { name: 'ads.example' }, reason: 'FilteredBlackList', filterId: 7, client: '192.0.2.1' }];
  fetch.resolve({ errno: 0, stdout: JSON.stringify(result) });
  await new Promise(setImmediate);
  const save = h.pending.shift();
  assert.match(save.command, /debug-save/);
  const encoded = save.command.match(/debug-save '([^']+)'$/)[1];
  const payload = Buffer.from(encoded, 'base64').toString('utf8');
  assert.match(payload, /ads\.example\t1\t1700000001\tFilteredBlackList\t7/);
  assert.doesNotMatch(payload, /Private App|com\.private\.app|192\.0\.2\.1|"question"/);
  save.resolve({ errno: 0, stdout: 'saved' });
  await new Promise(setImmediate);
  const clean = h.pending.shift();
  assert.match(clean.command, /observe-clean 123/);
  clean.resolve({ errno: 0, stdout: 'cleaned' });
  await loading;
});

test('formal build skips debug persistence and shows no debug-only notice', async () => {
  const h = harness(false), startedAt = 1700000000000;
  h.state.observation = { id: '123', startedAt, active: false };
  const loading = h.loadObservationResult('123');
  h.pending.shift().resolve({ errno: 0, stdout: JSON.stringify([{ time: new Date(startedAt + 1000).toISOString(), question: { name: 'ads.example' } }]) });
  await new Promise(setImmediate);
  const clean = h.pending.shift();
  assert.match(clean.command, /observe-clean 123/);
  clean.resolve({ errno: 0, stdout: 'cleaned' });
  await loading;
  assert.doesNotMatch(h.observationPanel(), /调试版会在本机保留/);
});

test('debug storage is opt-in, validates a bounded TSV, and uses private atomic files', () => {
  assert.match(jobSource, /\[ -f "\$MODDIR\/debug-build" \] \|\| exit 0/);
  assert.match(jobSource, /\[ \$\{#encoded\} -le 100000 \]/);
  assert.match(jobSource, /chmod 700 "\$debug_dir"/);
  assert.match(jobSource, /chmod 600 "\$tmp" && mv -f "\$tmp"/);
  assert.match(jobSource, /Invalid debug observation summary/);
  assert.match(debugScript, /latest-observation\.tsv/);
  assert.match(debugScript, /dns_listener\|dns_listener_udp\|dns_listener_tcp\|dns_api/);
  assert.match(debugScript, /86400/);
  assert.match(debugScript, /abp_timestamp_window_elapsed "\$now" "\$captured" 86400 gt/);
  assert.doesNotMatch(debugScript, /\[ \"\$captured\" -gt \"\$now\"|\$\(\(now - captured\)\)/);
  assert.match(installer, /scripts\/adb-debug\.sh" -d "\$MODPATH/);
  assert.match(installer, /unzip -l "\$ZIPFILE" \| grep -Eq/);
  assert.doesNotMatch(installer, /unzip -Z1/);
  assert.doesNotMatch(debugScript, /debug\.log|AdGuardHome\.yaml|admin\.auth|ip addr|iptables -t nat -L/);
});

test('Debug ZIP is published to dedicated repo as an immutable prerelease without modifying formal release', () => {
  const formalWorkflow = readFileSync(new URL('../.github/workflows/release.yml', import.meta.url), 'utf8');
  assert.match(workflow, /workflow_run:/);
  assert.match(workflow, /github\.event\.workflow_run\.head_branch == 'main'/);
  assert.match(workflow, /github\.event\.workflow_run\.event == 'workflow_dispatch'/);
  assert.match(workflow, /concurrency:\s*\r?\n\s*group:\s*debug-release-publish\s*\r?\n\s*cancel-in-progress:\s*false/);
  assert.doesNotMatch(workflow, /contents:\s*write/);
  assert.match(workflow, /DEBUG_REPO:\s*Ccmra404\/AdBlock-Pro-Debug/);
  assert.match(workflow, /DEBUG_REPO_TOKEN:\s*\$\{\{\s*secrets\.DEBUG_REPO_TOKEN\s*\}\}/);
  assert.match(workflow, /debug-build\.js/);
  assert.match(workflow, /DEBUG_TAG="debug-\$\{TAG\}"/);
  assert.match(workflow, /DEBUG_ZIP="AdBlock-Pro-debug-\$\{TAG\}-arm64\.zip"/);
  assert.match(workflow, /DEBUG_SUM="\$\{DEBUG_ZIP\}\.sha256"/);
  assert.match(workflow, /sha256sum "\$DEBUG_ZIP" > "\$DEBUG_SUM" && sha256sum -c "\$DEBUG_SUM"/);
  assert.match(workflow, /gh api -i "repos\/\$\{DEBUG_REPO\}\/releases\/tags\/\$\{DEBUG_TAG\}"/);
  assert.match(workflow, /"\$status_code" = "200"/);
  assert.match(workflow, /"\$status_code" != "404"/);
  assert.match(workflow, /GH_TOKEN="\$DEBUG_REPO_TOKEN" gh release create "\$DEBUG_TAG" "dist\/\$DEBUG_ZIP" "dist\/\$DEBUG_SUM"/);
  assert.match(workflow, /--repo "\$DEBUG_REPO"/);
  assert.match(workflow, /--prerelease/);
  assert.match(workflow, /--latest=false/);
  assert.doesNotMatch(workflow, /gh release upload|--clobber|^\s+push:/im);
  assert.doesNotMatch(formalWorkflow, /AdBlock-Pro-Debug|debug-build/);
  assert.match(debugDocs, /Ccmra404\/AdBlock-Pro-Debug/);
  assert.match(debugDocs, /debug-<version>/);
});

test('KernelSU module.yaml assetPattern selects only the formal release ZIP and excludes Debug ZIPs', () => {
  const manifest = readFileSync(new URL('../module.yaml', import.meta.url), 'utf8');
  assert.match(manifest, /^id:\s*bindhosts_personal$/m);
  assert.match(manifest, /^license:\s*GPL-3\.0-only$/m);
  assert.match(manifest, /^description:\s*docs\/kernelsu-listing\.md$/m);
  const m = manifest.match(/assetPattern:\s*"([^"]+)"/);
  assert.ok(m);
  const re = new RegExp('^' + m[1].replace(/[.+^${}()|[\]\\]/g, '\\$&').replace(/\*/g, '.*') + '$');
  assert.equal(re.test('AdBlock-Pro-v0.14.9-arm64.zip'), true);
  assert.equal(re.test('AdBlock-Pro-debug-v0.14.9-arm64.zip'), false);
});
