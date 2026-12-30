import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, mkdirSync, readFileSync, writeFileSync, readdirSync, statSync, chmodSync, rmSync, lstatSync, realpathSync, symlinkSync } from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { rootFixture, shellPath } from './shell-fixture.mjs';

function installFixture(t, family, preference, failWrite = false, failPermission = false, mkdirFault = '', failMkdir = false) {
  const root = rootFixture(t); root.addBusybox(family);
  const state = path.join(root.dir, 'state'), runtime = path.join(root.dir, 'runtime');
  const module = path.join(root.dir, 'module'), stage = path.join(root.dir, 'stage');
  if (failMkdir) {
    const busybox = root.paths[family];
    const source = readFileSync(busybox, 'utf8');
    const hook = `  mkdir) shift; if [ "$1" = -- ] && [ "$2" = '${shellPath(runtime)}' ]; then echo 'mkdir fixture refusal: ${shellPath(runtime)}' >&2; exit 1; fi; exec /bin/mkdir "$@" ;;\n`;
    writeFileSync(busybox, source.replace('case "$1" in\n', 'case "$1" in\n' + hook));
  }
  for (const dir of [state, module, stage]) mkdirSync(dir);
  if (preference !== undefined) writeFileSync(path.join(state, 'dns-takeover'), preference);
  const remap = text => text.replaceAll('/data/adb/adblockpro', shellPath(runtime))
    .replaceAll('/data/adb/bindhosts_personal', shellPath(state))
    .replaceAll('/data/adb/modules/AdGuardHome', shellPath(path.join(root.dir, 'absent')));
  const files = ['action.sh', 'module.prop', 'post-fs-data.sh', 'service.sh', 'uninstall.sh', 'bindhosts.sh', 'webui-config.sh', 'webui-job.sh',
    'settings.conf', 'config-blacklist.txt', 'config-whitelist.txt',
    'rules/shared-app-domains.txt', 'rules/source-registry.tsv', 'certs/cacert.pem',
    ...readdirSync(new URL('../scripts/', import.meta.url)).map(name => 'scripts/' + name),
    ...readdirSync(new URL('../webroot/', import.meta.url)).map(name => 'webroot/' + name)];
  for (const file of files) {
    const target = path.join(stage, file); mkdirSync(path.dirname(target), { recursive: true });
    writeFileSync(target, remap(readFileSync(file === 'scripts/compat.sh' ? root.compatFile : new URL('../' + file, import.meta.url), 'utf8')));
  }
  mkdirSync(path.join(stage, 'bin/data/filters'), { recursive: true });
  const personalUrl = shellPath(path.join(runtime, 'bin/userfilters/adblock-pro-user-rules.txt'));
  writeFileSync(path.join(stage, 'bin/abp-dns'), `#!/bin/sh
config=
while [ "$#" -gt 0 ]; do
  case "$1" in -config) config=$2; shift 2 ;; -legacy-yaml|-legacy-cache|-listen|-control-listen|-cache-dir) shift 2 ;; *) shift ;; esac
done
cat > "$config" <<'ABP_JSON'
{"version":1,"filtering_enabled":true,"querylog":{"enabled":false,"interval":86400000,"anonymize_client_ip":false,"ignored":[],"size":2000},"filters":[{"url":"https://rules.example/ads.txt","id":10007,"name":"Example","enabled":true},{"url":"PERSONAL_URL","id":10001,"name":"Personal","enabled":true}]}
ABP_JSON
`);
  const corePath = path.join(stage, 'bin/abp-dns');
  writeFileSync(corePath, readFileSync(corePath, 'utf8').replaceAll('PERSONAL_URL', personalUrl));
  writeFileSync(path.join(stage, 'bin/curl'), '#!/bin/sh\necho "curl fixture"\n');
  for (const file of ['10007.txt', '1791638912.txt']) writeFileSync(path.join(stage, 'bin/data/filters', file), '||ads.cache.example^\n');
  writeFileSync(path.join(stage, 'bin/adblock-apps.dex'), 'application-label-fixture');
  writeFileSync(path.join(stage, 'bin/adblock-bootstrap'), '#!/bin/sh\nexit 0\n');
  const zip = path.join(root.dir, 'candidate.zip');
  const packed = spawnSync(process.platform === 'win32' ? 'python' : 'python3', ['-c',
    'from pathlib import Path\nimport sys,zipfile\np=Path(sys.argv[1])\nwith zipfile.ZipFile(sys.argv[2],"w") as z:\n for f in p.rglob("*"):\n  if f.is_file(): z.write(f,f.relative_to(p).as_posix())', stage, zip], { encoding: 'utf8' });
  assert.equal(packed.status, 0, packed.stderr);
  const script = path.join(root.dir, 'install.sh');
  writeFileSync(script, 'ui_print() { echo "$1"; }\nabort() { echo "$1" >&2; exit 1; }\ngetprop() { echo arm64-v8a; }\niptables() { return 0; }\nchown() { :; }\n' +
    (failPermission ? `chmod() { if [ "$1" = 700 ] && [ "$2" = '${shellPath(runtime)}/bin' ]; then return 1; fi; command chmod "$@"; }\n` : '') +
    (failWrite ? 'mv() { case "$2" in */dns-takeover) return 1;; esac; command mv "$@"; }\n' : '') + remap(readFileSync(new URL('../customize.sh', import.meta.url), 'utf8')));
  let mockPath = process.env.PATH;
  if (mkdirFault) {
    const mockBin = path.join(root.dir, 'mock-bin');
    mkdirSync(mockBin);
    const mockMkdir = path.join(mockBin, 'mkdir');
    writeFileSync(mockMkdir, `#!/bin/sh
if [ "$1" = -p ]; then
  case "$2" in /*) echo "mkdir: can't create directory '/': Invalid argument" >&2; exit 1;; esac
fi
if [ "\${ABP_TEST_BLOCKED:-}" = "$2" ] && [ "$1" = -- ]; then
  echo 'simulated permission denied' >&2; exit 1
fi
exec /bin/mkdir "$@"
`);
    chmodSync(mockMkdir, 0o755);
    mockPath = mockBin + path.delimiter + mockPath;
  }
  const install = () => spawnSync('bash', [shellPath(script)], { timeout: 20000, encoding: 'utf8', env: {
    ...root.env(family), MODPATH: shellPath(module), TMPDIR: shellPath(root.dir), ZIPFILE: shellPath(zip),
    PATH: mockPath, ABP_TEST_BLOCKED: mkdirFault === 'deny' ? shellPath(runtime) : '',
  } });
  return { state, runtime, module, install, mockPath };
}

test('reinstall repairs the known dangling state link without deleting it', t => {
  if (process.platform === 'win32') return t.skip('Unix shell fixture');
  const f = installFixture(t, 'KernelSU');
  rmSync(f.state, { recursive: true });
  symlinkSync(path.join(f.runtime, 'state'), f.state);
  const result = f.install();
  assert.equal(result.status, 0, result.stderr + result.stdout);
  assert.equal(lstatSync(f.state).isSymbolicLink(), true);
  assert.equal(realpathSync(f.state), path.join(f.runtime, 'state'));
});

test('reinstall rejects an unknown dangling state link without changing it', t => {
  if (process.platform === 'win32') return t.skip('Unix shell fixture');
  const f = installFixture(t, 'KernelSU');
  rmSync(f.state, { recursive: true });
  const target = path.join(f.runtime, 'unexpected');
  symlinkSync(target, f.state);
  const result = f.install();
  assert.notEqual(result.status, 0);
  assert.match(result.stdout, /Existing state directory link is unavailable/);
  assert.equal(lstatSync(f.state).isSymbolicLink(), true);
  assert.equal(existsSync(target), false);
});

test('fresh installation works when BusyBox mkdir -p rejects absolute paths', t => {
  if (process.platform === 'win32') return t.skip('Unix shell fixture');
  const f = installFixture(t, 'KernelSU', undefined, false, false, 'root');
  const control = spawnSync('mkdir', ['-p', shellPath(path.join(f.runtime, 'control'))],
    { encoding: 'utf8', env: { ...process.env, PATH: f.mockPath } });
  assert.notEqual(control.status, 0);
  assert.match(control.stderr, /Invalid argument/);
  const result = f.install();
  assert.equal(result.status, 0, result.stderr + result.stdout);
  assert.equal(existsSync(path.join(f.runtime, 'bin/userfilters/adblock-pro-user-rules.txt')), true);
  assert.equal(existsSync(path.join(f.state, 'shared-app-domains.txt')), true);
});

test('fresh installation still stops on a real directory creation failure', t => {
  if (process.platform === 'win32') return t.skip('Unix shell fixture');
  const f = installFixture(t, 'KernelSU', undefined, false, false, 'deny');
  const result = f.install();
  assert.notEqual(result.status, 0);
  assert.match(result.stdout, /Cannot create module data directories/);
  assert.match(result.stdout, /mkdir: simulated permission denied/);
  assert.equal(existsSync(f.runtime), false);
});

for (const family of ['KernelSU', 'Magisk', 'APatch']) {
  test(family + ': first install enables takeover without bundling device-specific personal rules', t => {
    const f = installFixture(t, family);
    const installed = f.install(); assert.equal(installed.status, 0, installed.stderr + installed.stdout);
    if (process.platform !== 'win32') assert.equal(statSync(path.join(f.runtime, 'bin')).mode & 0o777, 0o700);
    assert.equal(readFileSync(path.join(f.runtime, 'certs/cacert.pem'), 'utf8'), readFileSync(new URL('../certs/cacert.pem', import.meta.url), 'utf8'));
    assert.match(readFileSync(path.join(f.runtime, 'defaults/settings.conf'), 'utf8'), /enable_ipv6_dns=false/);
    assert.equal(existsSync(path.join(f.runtime, 'defaults/filters/10007.txt')), true);
    assert.equal(existsSync(path.join(f.runtime, 'bin/adblock-bootstrap')), true);
    assert.equal(existsSync(path.join(f.runtime, 'bin/adblock-ai')), false);
    assert.equal(readFileSync(path.join(f.runtime, 'bin/adblock-apps.dex'), 'utf8'), 'application-label-fixture');
    assert.equal(readFileSync(path.join(f.state, 'dns-takeover'), 'utf8'), 'on\n');
    assert.equal(readFileSync(path.join(f.state, 'vpn-compat'), 'utf8'), 'on\n');
    assert.equal(readFileSync(path.join(f.state, 'vpn-compat-default-v2'), 'utf8'), 'v1\n');
    assert.match(installed.stdout, /DNS takeover: on \(initialized\)/);
    assert.equal(existsSync(path.join(f.runtime, 'scripts/source-registry.sh')), true);
    assert.equal(existsSync(path.join(f.module, 'rules/source-registry.tsv')), true);
    mkdirSync(path.join(f.state, 'ai'), { recursive: true });
    writeFileSync(path.join(f.state, 'ai/config.json'), 'fixture-private-config');
    const personal = path.join(f.runtime, 'bin/userfilters/adblock-pro-user-rules.txt');
    const defaults = readFileSync(new URL('../config-blacklist.txt', import.meta.url), 'utf8').split('\n').filter(row => row && !row.startsWith('#'));
    const rules = readFileSync(personal, 'utf8').split('\n').filter(row => row.startsWith('||'));
    assert.equal(rules.length, defaults.length);
    assert.deepEqual(defaults, []);
    const shared = readFileSync(path.join(f.runtime, 'bin/userfilters/adblock-pro-shared-app-rules.txt'), 'utf8');
    const expectedShared = readFileSync(new URL('../rules/shared-app-domains.txt', import.meta.url), 'utf8').split(/\r?\n/).flatMap(raw => {
      const row = raw.trim().toLowerCase();
      if (!row) return [];
      const m = row.match(/^#\s*@(allow|badfilter|badfilter-hosts)\s+(\S+)$/);
      if (m) return [m[1] === 'allow' ? `@@||${m[2]}^` : m[1] === 'badfilter' ? `||${m[2]}^$badfilter` : `0.0.0.0 ${m[2]}$badfilter`];
      return row.startsWith('#') ? [] : [`||${row}^`];
    }).sort();
    assert.deepEqual(shared.trim().split('\n').sort(), expectedShared);
    assert.match(shared, /\|\|adsmind\.ugdtimg\.com\^/);
    assert.deepEqual(rules, [...new Set(defaults.map(domain => '||' + domain + '^'))].sort());
    assert.match(readFileSync(path.join(f.runtime, 'abp-dns.json'), 'utf8'), new RegExp(shellPath(personal).replace(/[.*+?^${}()|[\]\\]/g, '\\$&')));
    assert.equal(readFileSync(path.join(f.state, 'user-filter-applied'), 'utf8').trim(), shellPath(personal));
    // Reinstall must neither re-add a deleted default nor overwrite a whitelist.
    writeFileSync(path.join(f.state, 'blacklist.txt'), 'custom.personal.example\ncustom.personal.example\n');
    writeFileSync(path.join(f.state, 'whitelist.txt'), 'login.personal.example\n');
    writeFileSync(path.join(f.state, 'dns-takeover'), 'off\n');
    writeFileSync(path.join(f.state, 'vpn-compat'), 'off\n');
    const json = path.join(f.runtime, 'abp-dns.json');
    const customDns = readFileSync(json, 'utf8').replace('"filtering_enabled":true', '"filtering_enabled":false');
    assert.match(customDns, /"filtering_enabled":false/);
    writeFileSync(json, customDns);
    chmodSync(path.join(f.runtime, 'bin'), 0o755);
    const again = f.install(); assert.equal(again.status, 0, again.stderr + again.stdout);
    assert.equal(readFileSync(json, 'utf8'), customDns, 'upgrade replaced custom DNS settings');
    if (process.platform !== 'win32') assert.equal(statSync(path.join(f.runtime, 'bin')).mode & 0o777, 0o700);
    assert.equal(readFileSync(path.join(f.state, 'blacklist.txt'), 'utf8'), 'custom.personal.example\ncustom.personal.example\n');
    assert.equal(readFileSync(path.join(f.runtime, 'bin/userfilters/adblock-pro-shared-app-rules.txt'), 'utf8'), shared);
    assert.equal(readFileSync(path.join(f.state, 'dns-takeover'), 'utf8'), 'off\n');
    assert.equal(readFileSync(path.join(f.state, 'vpn-compat'), 'utf8'), 'off\n');
    assert.equal(readFileSync(path.join(f.state, 'ai/config.json'), 'utf8'), 'fixture-private-config');
    assert.match(again.stdout, /DNS takeover: off \(preserved\)/);
    assert.equal(readFileSync(personal, 'utf8').split('||custom.personal.example^').length, 2);
    assert.match(readFileSync(personal, 'utf8'), /@@\|\|login.personal.example\^/);
  });
}

test('fresh installation generates a random API password and upgrades preserve it', t => {
  const f = installFixture(t, 'KernelSU');
  const installed = f.install();
  assert.equal(installed.status, 0, installed.stderr + installed.stdout);
  const auth = path.join(f.runtime, 'admin.auth');
  const content = readFileSync(auth, 'utf8');
  assert.match(content, /^admin:[0-9a-f]{48}\n$/);
  assert.notEqual(content, 'admin:password\n');
  if (process.platform !== 'win32') assert.equal(statSync(auth).mode & 0o777, 0o600);

  const upgraded = f.install();
  assert.equal(upgraded.status, 0, upgraded.stderr + upgraded.stdout);
  assert.equal(readFileSync(auth, 'utf8'), content, 'upgrade replaced existing credentials');
});

test('reinstall always installs the bundled engine and preserves its configuration', t => {
  const f = installFixture(t, 'KernelSU');
  const installed = f.install();
  assert.equal(installed.status, 0, installed.stderr + installed.stdout);
  const core = path.join(f.runtime, 'bin/abp-dns');
  const config = path.join(f.runtime, 'abp-dns.json');
  const original = readFileSync(config, 'utf8');
  const bundledCore = readFileSync(core, 'utf8');
  writeFileSync(core, '#!/bin/sh\nexit 0\n');

  const upgraded = f.install();
  assert.equal(upgraded.status, 0, upgraded.stderr + upgraded.stdout);
  assert.equal(readFileSync(core, 'utf8'), bundledCore);
  assert.equal(readFileSync(config, 'utf8'), original);
  assert.equal(existsSync(path.join(f.runtime, 'bin/AdGuardHome')), false);
});

test('a retained off preference is not overwritten even without an existing DNS installation', t => {
  const f = installFixture(t, 'Magisk', 'off\n');
  const result = f.install(); assert.equal(result.status, 0, result.stderr);
  assert.equal(readFileSync(path.join(f.state, 'dns-takeover'), 'utf8'), 'off\n');
});

test('upgrading old default-off VPN compatibility enables auto bypass once and preserves later opt-out', t => {
  const f = installFixture(t, 'Magisk', 'on\n');
  writeFileSync(path.join(f.state, 'vpn-compat'), 'off\n');
  const migrated = f.install(); assert.equal(migrated.status, 0, migrated.stderr + migrated.stdout);
  assert.equal(readFileSync(path.join(f.state, 'vpn-compat'), 'utf8'), 'on\n');
  assert.equal(readFileSync(path.join(f.state, 'vpn-compat-default-v2'), 'utf8'), 'v1\n');

  writeFileSync(path.join(f.state, 'vpn-compat'), 'off\n');
  const optedOut = f.install(); assert.equal(optedOut.status, 0, optedOut.stderr + optedOut.stdout);
  assert.equal(readFileSync(path.join(f.state, 'vpn-compat'), 'utf8'), 'off\n');
});

test('invalid persisted takeover state is retained and installation fails explicitly', t => {
  const f = installFixture(t, 'Magisk', '');
  const result = f.install(); assert.notEqual(result.status, 0);
  assert.match(result.stdout, /Invalid saved dns-takeover/);
  assert.equal(readFileSync(path.join(f.state, 'dns-takeover'), 'utf8'), '');
});

test('failed preference persistence stops installation instead of claiming a working default', t => {
  const f = installFixture(t, 'Magisk', undefined, true);
  const result = f.install(); assert.notEqual(result.status, 0);
  assert.match(result.stdout, /Cannot initialize dns-takeover/);
});

test('failed DNS working directory protection stops installation explicitly', t => {
  const f = installFixture(t, 'Magisk', undefined, false, true);
  const result = f.install();
  assert.notEqual(result.status, 0);
  assert.match(result.stdout, /Cannot protect local DNS working directory/);
});

test('restores the old state path to the existing data directory without overwriting user lists', t => {
  const f = installFixture(t, 'Magisk');
  const currentState = path.join(f.runtime, 'state');
  mkdirSync(currentState, { recursive: true });
  rmSync(f.state, { recursive: true, force: true });
  const blacklist = 'keep.this.personal.rule\n';
  const whitelist = 'keep.this.personal.allow\n';
  writeFileSync(path.join(currentState, 'blacklist.txt'), blacklist);
  writeFileSync(path.join(currentState, 'whitelist.txt'), whitelist);
  writeFileSync(path.join(currentState, 'v3-installed'), '');

  const result = f.install();
  assert.equal(result.status, 0, result.stderr + result.stdout);
  assert.equal(lstatSync(f.state).isSymbolicLink(), true);
  assert.equal(realpathSync(f.state), realpathSync(currentState));
  assert.equal(readFileSync(path.join(f.state, 'blacklist.txt'), 'utf8'), blacklist);
  assert.equal(readFileSync(path.join(f.state, 'whitelist.txt'), 'utf8'), whitelist);
});

test('rejects two real state directories and preserves both sides', t => {
  const f = installFixture(t, 'Magisk');
  const currentState = path.join(f.runtime, 'state');
  mkdirSync(currentState, { recursive: true });
  const oldData = 'old-state-data\n';
  const currentData = 'current-state-data\n';
  writeFileSync(path.join(f.state, 'blacklist.txt'), oldData);
  writeFileSync(path.join(currentState, 'blacklist.txt'), currentData);

  const result = f.install();
  assert.notEqual(result.status, 0);
  assert.match(result.stdout, /Conflicting state directories; both were preserved/);
  assert.equal(readFileSync(path.join(f.state, 'blacklist.txt'), 'utf8'), oldData);
  assert.equal(readFileSync(path.join(currentState, 'blacklist.txt'), 'utf8'), currentData);
});

test('reports the failed mkdir target and captured mkdir error', t => {
  const f = installFixture(t, 'Magisk', undefined, false, false, '', true);
  const result = f.install();
  assert.notEqual(result.status, 0);
  assert.ok(result.stdout.includes(`Cannot create directory: ${shellPath(f.runtime)}`));
  assert.ok(result.stdout.includes(`mkdir: mkdir fixture refusal: ${shellPath(f.runtime)}`));
  assert.match(result.stdout, /Cannot create module data directories/);
});
