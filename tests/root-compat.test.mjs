import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, mkdirSync, existsSync, chmodSync } from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { setTimeout as delay } from 'node:timers/promises';
import { shellPath, rootFixture } from './shell-fixture.mjs';

test('KernelSU description updates provide the module context expected by ksud', () => {
  const base = readFileSync(new URL('../scripts/base.sh', import.meta.url), 'utf8');
  assert.match(base, /KSU_MODULE="\$module_id" \/data\/adb\/ksud module config set override\.description/);
  assert.doesNotMatch(base, /MODULE_ID="\$module_id" \/data\/adb\/ksud/);
});

test('KernelSU WebUI jobs and personal rules work when absolute mkdir -p fails', t => {
  if (process.platform === 'win32') return t.skip('Unix shell fixture');
  const fixture = rootFixture(t);
  fixture.addBusybox('KernelSU');
  const state = path.join(fixture.dir, 'state');
  mkdirSync(state);
  const mockBin = path.join(fixture.dir, 'mock-bin');
  mkdirSync(mockBin);
  const mockMkdir = path.join(mockBin, 'mkdir');
  writeFileSync(mockMkdir, `#!/bin/sh
if [ "$1" = -p ]; then
  case "$2" in /*) echo "mkdir: can't create directory '/': Invalid argument" >&2; exit 1;; esac
fi
exec /bin/mkdir "$@"
`);
  chmodSync(mockMkdir, 0o755);
  for (const file of ['webui-job.sh', 'webui-config.sh']) {
    const source = readFileSync(new URL('../' + file, import.meta.url), 'utf8')
      .replaceAll('/data/adb/bindhosts_personal', shellPath(state))
      .replaceAll('/system/bin/sh', 'bash');
    writeFileSync(path.join(fixture.dir, file), source);
  }
  const env = { ...fixture.env('KernelSU'), PATH: mockBin + path.delimiter + process.env.PATH };
  const control = spawnSync('mkdir', ['-p', shellPath(path.join(state, 'control'))], { encoding: 'utf8', env });
  assert.notEqual(control.status, 0);
  assert.match(control.stderr, /Invalid argument/);
  const job = shellPath(path.join(fixture.dir, 'webui-job.sh'));
  const result = spawnSync('bash', [job, 'config', 'add-whitelist', 'login.example.com', '1001'],
    { encoding: 'utf8', env, timeout: 10000 });
  assert.equal(result.status, 0, result.stderr + result.stdout);
  assert.equal(readFileSync(path.join(state, 'whitelist.txt'), 'utf8').trim(), 'login.example.com');
  assert.equal(readFileSync(path.join(state, 'webui-jobs', '1001.done'), 'utf8').trim(), '0');
});

for (const family of ['KernelSU', 'Magisk', 'APatch']) {
  test(family + ': reads logs, saves personal rules and launches workers with its own tools', async t => {
    const fixture = rootFixture(t);
    fixture.addBusybox(family);
    const state = path.join(fixture.dir, 'state');
    const jobs = path.join(state, 'webui-jobs');
    mkdirSync(jobs, { recursive: true });
    for (const file of ['webui-job.sh', 'webui-config.sh']) {
      const source = readFileSync(new URL('../' + file, import.meta.url), 'utf8')
        .replaceAll('/data/adb/bindhosts_personal', shellPath(state))
        .replaceAll('/system/bin/sh', 'bash');
      writeFileSync(path.join(fixture.dir, file), source);
    }
    function run(script, args) {
      const result = spawnSync('bash', [shellPath(path.join(fixture.dir, script)), ...args],
        { encoding: 'utf8', env: fixture.env(family), timeout: 10000 });
      assert.equal(result.status, 0, result.stderr + result.stdout);
      return result.stdout;
    }
    run('webui-config.sh', ['init-profiles']);
    run('webui-job.sh', ['config', 'add-whitelist', 'login.example.com', '1001']);
    assert.equal(readFileSync(path.join(state, 'whitelist.txt'), 'utf8').trim(), 'login.example.com');
    assert.match(run('webui-job.sh', ['recent']), /1001\tsuccess\tadd-whitelist/);
    assert.match(run('webui-job.sh', ['list']), /1001/);
    assert.match(run('webui-job.sh', ['config', 'list-sources', 'balanced']), /秋风 AdGuard 全规则/);
    assert.equal(existsSync(path.join(jobs, '1001.done')), true);
    const oldSource = 'https://edgeone.gh-proxy.org/https://raw.githubusercontent.com/lingeringsound/10007_auto/master/reward';
    const newSource = 'https://mirror.example/ads.txt';
    run('webui-job.sh', ['config', 'edit-source', oldSource, newSource, '1003']);
    assert.match(run('webui-job.sh', ['config', 'list-sources', 'balanced']), /mirror\.example/);
    assert.equal(readFileSync(path.join(jobs, '1003.done'), 'utf8').trim(), '0');
    writeFileSync(path.join(fixture.dir, 'bindhosts.sh'), '#!/bin/sh\nprintf "worker-action=%s %s\\n" "$1" "$2"\n');
    run('webui-job.sh', ['start', '1002', '--filtering', 'on']);
    for (let i = 0; i < 100 && !existsSync(path.join(jobs, '1002.done')); i++) await delay(20);
    assert.equal(readFileSync(path.join(jobs, '1002.done'), 'utf8').trim(), '0');
    assert.match(run('webui-job.sh', ['poll', '1002']), /worker-action=--filtering[\s\S]*JOB_DONE=0/);
    run('webui-job.sh', ['start', '1004', '--factory-reset']);
    for (let i = 0; i < 100 && !existsSync(path.join(jobs, '1004.done')); i++) await delay(20);
    assert.equal(readFileSync(path.join(jobs, '1004.done'), 'utf8').trim(), '0');
    assert.match(run('webui-job.sh', ['poll', '1004']), /worker-action=--factory-reset 1004[\s\S]*JOB_DONE=0/);
  });

  test(family + ': current manager takes priority over stale tool directories', t => {
    const fixture = rootFixture(t);
    for (const root of ['KernelSU', 'Magisk', 'APatch']) fixture.addBusybox(root);
    const result = spawnSync('bash', ['-c', '. "$1" || exit; printf "%s\\n%s" "$BB" "$(abp_root_family)"',
      'compat-test', shellPath(fixture.compatFile)], { encoding: 'utf8', env: fixture.env(family) });
    assert.equal(result.status, 0, result.stderr);
    assert.equal(result.stdout.trim(), shellPath(fixture.paths[family]) + '\n' + family);
  });

  test(family + ': ordinary root shells use the installed family without manager variables', t => {
    const fixture = rootFixture(t);
    for (const root of ['KernelSU', 'Magisk', 'APatch']) fixture.addBusybox(root);
    writeFileSync(path.join(fixture.dir, 'root-family'), family + '\n');
    const result = spawnSync('bash', ['-c', '. "$1" || exit; printf "%s\\n%s" "$BB" "$(abp_root_family)"',
      'compat-test', shellPath(fixture.compatFile)], { encoding: 'utf8', env: fixture.env() });
    assert.equal(result.status, 0, result.stderr);
    assert.equal(result.stdout.trim(), shellPath(fixture.paths[family]) + '\n' + family);
  });
}

test('missing locking tools fail before configuration writes', t => {
  const fixture = rootFixture(t, 'flock');
  fixture.addBusybox('Magisk');
  const result = spawnSync('bash', ['-c', '. "$1" || exit 1; touch "$2"', 'compat-test',
    shellPath(fixture.compatFile), shellPath(path.join(fixture.dir, 'modified'))],
    { encoding: 'utf8', env: fixture.env('Magisk') });
  assert.notEqual(result.status, 0);
  assert.match(result.stderr, /complete BusyBox/);
  assert.equal(existsSync(path.join(fixture.dir, 'modified')), false);
});

test('installer uses bundled ARM64 curl when the device has no system curl', t => {
  const fixture = rootFixture(t);
  fixture.addBusybox('Magisk');
  const curl = path.join(fixture.dir, 'curl');
  writeFileSync(curl, '#!/bin/sh\necho "curl fixture"\n');
  chmodSync(curl, 0o755);
  const source = readFileSync(new URL('../customize.sh', import.meta.url), 'utf8');
  const prefix = source.slice(0, source.indexOf('ui_print "[AdBlock Pro] Preparing'));
  assert(prefix.includes('abp_find_curl'));
  const script = `ui_print() { printf '%s\\n' "$*"; }
abort() { echo "$1" >&2; exit 1; }
command() { [ "$1" = -v ] && [ "$2" = iptables ] && return 0; builtin command "$@"; }
unzip() {
  case "$3" in
    scripts/compat.sh) cat "$COMPAT_FIXTURE" ;;
    bin/curl) cat "$BUNDLED_CURL" ;;
    certs/cacert.pem) printf '%s\\n' 'fixture-only-public-certificates' ;;
    *) return 1 ;;
  esac
}
${prefix}
printf '%s\\n' "$(abp_find_curl)" > "$TMPDIR/selected-curl"
touch "$TMPDIR/modified"
`;
  const result = spawnSync('bash', ['-c', script], { encoding: 'utf8', env: {
    ...fixture.env('Magisk'), TMPDIR: shellPath(fixture.dir),
    COMPAT_FIXTURE: shellPath(fixture.compatFile), ZIPFILE: 'fixture.zip',
    BUNDLED_CURL: shellPath(curl),
  } });
  assert.equal(result.status, 0, result.stderr + result.stdout);
  assert.equal(readFileSync(path.join(fixture.dir, 'selected-curl'), 'utf8').trim(), shellPath(path.join(fixture.dir, 'adblock-pro-curl')));
  assert.equal(existsSync(path.join(fixture.dir, 'modified')), true);
});

for (const ca of ['missing', 'empty']) {
  test('installer rejects ' + ca + ' CA certificates before changing user data', t => {
    const fixture = rootFixture(t);
    fixture.addBusybox('Magisk');
    const source = readFileSync(new URL('../customize.sh', import.meta.url), 'utf8');
    const prefix = source.slice(0, source.indexOf('ui_print "[AdBlock Pro] Preparing'));
    const script = `ui_print() { printf '%s\\n' "$*"; }
abort() { echo "$1" >&2; exit 1; }
command() { [ "$1" = -v ] && [ "$2" = iptables ] && return 0; builtin command "$@"; }
unzip() {
  case "$3" in
    scripts/compat.sh) cat "$COMPAT_FIXTURE" ;;
    bin/curl) printf '#!/bin/sh\\nexit 0\\n' ;;
    certs/cacert.pem) ${ca === 'missing' ? 'return 1' : 'return 0'} ;;
    *) return 1 ;;
  esac
}
${prefix}
touch "$TMPDIR/modified"
`;
    const result = spawnSync('bash', ['-c', script], { encoding: 'utf8', env: {
      ...fixture.env('Magisk'), TMPDIR: shellPath(fixture.dir),
      COMPAT_FIXTURE: shellPath(fixture.compatFile), ZIPFILE: 'fixture.zip',
    } });
    assert.notEqual(result.status, 0);
    assert.match(result.stdout, /CA certificate bundle/);
    assert.equal(existsSync(path.join(fixture.dir, 'modified')), false);
  });
}

test('installer rejects a package that omits its bundled curl binary', t => {
  const fixture = rootFixture(t);
  fixture.addBusybox('Magisk');
  const source = readFileSync(new URL('../customize.sh', import.meta.url), 'utf8');
  const prefix = source.slice(0, source.indexOf('ui_print "[AdBlock Pro] Preparing'));
  const script = `ui_print() { printf '%s\\n' "$*"; }
abort() { echo "$1" >&2; exit 1; }
unzip() { [ "$3" = scripts/compat.sh ] && cat "$COMPAT_FIXTURE" || return 1; }
${prefix}
touch "$TMPDIR/modified"
`;
  const result = spawnSync('bash', ['-c', script], { encoding: 'utf8', env: {
    ...fixture.env('Magisk'), TMPDIR: shellPath(fixture.dir), COMPAT_FIXTURE: shellPath(fixture.compatFile), ZIPFILE: 'fixture.zip',
  } });
  assert.notEqual(result.status, 0);
  assert.match(result.stdout, /missing its ARM64 curl binary/);
  assert.equal(existsSync(path.join(fixture.dir, 'modified')), false);
});

for (const stopResult of [0, 1]) {
  test('uninstall ' + (stopResult ? 'retains resolver files after failed shutdown' : 'removes safely stopped runtime files'), t => {
    const fixture = rootFixture(t);
    fixture.addBusybox('Magisk');
    const runtime = path.join(fixture.dir, 'runtime');
    mkdirSync(path.join(runtime, 'scripts'), { recursive: true });
    writeFileSync(path.join(runtime, 'scripts/compat.sh'), readFileSync(fixture.compatFile, 'utf8'));
    const tool = path.join(runtime, 'scripts/tool.sh');
    writeFileSync(tool, '#!/bin/sh\nexit ' + stopResult + '\n');
    chmodSync(tool, 0o755);
    const source = readFileSync(new URL('../uninstall.sh', import.meta.url), 'utf8')
      .replaceAll('/data/adb/adblockpro', shellPath(runtime))
      .replaceAll('/data/adb/bindhosts_personal', shellPath(path.join(fixture.dir, 'state')));
    const commands = path.join(fixture.dir, 'commands');
    mkdirSync(commands);
    for (const [name, body] of [
      ['iptables', "case \"$*\" in *PREROUTING*) printf '%s\\n' '-P PREROUTING ACCEPT';; *) printf '%s\\n' '-P OUTPUT ACCEPT';; esac"],
      ['ip6tables', "echo \"ip6tables: can't initialize ip6tables table nat: Table does not exist\" >&2; exit 3"],
    ]) {
      const file = path.join(commands, name);
      writeFileSync(file, '#!/bin/sh\n' + body + '\n');
      chmodSync(file, 0o755);
    }
    const uninstall = path.join(fixture.dir, 'uninstall.sh');
    writeFileSync(uninstall, source);
    const result = spawnSync('bash', [shellPath(uninstall)], { encoding: 'utf8', env: {
      ...fixture.env('Magisk'), PATH: commands + path.delimiter + process.env.PATH,
    } });
    assert.equal(result.status, stopResult, result.stderr);
    assert.equal(existsSync(runtime), stopResult !== 0);
  });
}
