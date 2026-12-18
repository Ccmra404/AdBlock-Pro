import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, mkdtempSync, rmSync, writeFileSync, existsSync, statSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import vm from 'node:vm';

const appSource = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8')
  .replace(/^import[^\n]*\n/, '')
  .replace(/\ninit\(\);[\s\S]*$/, '\n');

const workflow = readFileSync(new URL('../.github/workflows/release.yml', import.meta.url), 'utf8');
const customizeSh = readFileSync(new URL('../customize.sh', import.meta.url), 'utf8');

function harness({ standalone = false, execImpl, initialStorage = {} } = {}) {
  const pending = [];
  const toastNode = { textContent: '', hidden: true };
  const storage = new Map(Object.entries(initialStorage));
  const win = standalone ? { ksu: { haptic() {} } } : {};
  const context = vm.createContext({
    document: {
      documentElement: {},
      body: {},
      hidden: false,
      addEventListener() {},
      querySelector: selector => (selector === '#toast' ? toastNode : null),
      querySelectorAll: () => [],
    },
    localStorage: {
      getItem: k => (storage.has(k) ? storage.get(k) : null),
      setItem: (k, v) => { storage.set(k, String(v)); },
      removeItem: k => { storage.delete(k); },
    },
    window: win,
    exec: execImpl || (command => new Promise(resolve => pending.push({ command, resolve }))),
    requestAnimationFrame: () => 1,
    cancelAnimationFrame() {},
    setTimeout: () => 1,
    clearTimeout() {},
    setInterval() {},
  });
  vm.runInContext(appSource, context);
  vm.runInContext('render = () => {};', context);
  const api = vm.runInContext(
    '({ state, detectCompanionApp, installCompanionApp, companionGuideVisible, companionHomeBannerMarkup, companionAboutRowMarkup })',
    context,
  );
  return {
    state: api.state,
    pending,
    storage,
    toastText: () => toastNode.textContent,
    visible: forHome => api.companionGuideVisible(forHome),
    banner: () => api.companionHomeBannerMarkup(),
    aboutRow: () => api.companionAboutRowMarkup(),
    detect: () => api.detectCompanionApp(),
    install: () => api.installCompanionApp(),
  };
}

test('1. not installed with bundled APK shows one-click install in WebUI', async () => {
  const h = harness();
  const done = h.detect();
  const cmd = h.pending.shift();
  assert.match(cmd.command, /pm path com\.ccmra\.adblockpro/);
  assert.match(cmd.command, /dumpsys package com\.ccmra\.adblockpro/);
  assert.match(cmd.command, /companion\.version/);
  cmd.resolve({ errno: 0, stdout: '__ABP_BUNDLED__\n__ABP_BUNDLED_VER=2\n' });
  await done;

  assert.equal(h.state.companionInstalled, false);
  assert.equal(h.state.companionBundled, true);
  assert.equal(h.state.companionUpdateAvailable, false);
  assert.match(h.banner(), /独立伴侣 App/);
  assert.match(h.banner(), /一键安装/);
  assert.match(h.banner(), /data-action="install-companion-app"/);
  assert.match(h.aboutRow(), /获取独立伴侣 App/);
  assert.match(h.aboutRow(), /一键安装/);

  const installing = h.install();
  h.pending.shift().resolve({ errno: 0, stdout: '{"ok":true}\n' });
  await installing;
  assert.equal(h.state.companionInstalled, true);
  assert.equal(h.state.companionUpdateAvailable, false);
  assert.equal(h.toastText(), '伴侣 App 已安装');
});

test('2. installed at latest version hides both companion entries', async () => {
  for (const standalone of [false, true]) {
    const h = harness({ standalone });
    const done = h.detect();
    h.pending.shift().resolve({
      errno: 0,
      stdout: 'package:/data/app/com.ccmra.adblockpro/base.apk\n__ABP_INSTALLED_VER=3\n__ABP_BUNDLED__\n__ABP_BUNDLED_VER=3\n',
    });
    await done;

    assert.equal(h.state.companionInstalled, true);
    assert.equal(h.state.companionUpdateAvailable, false);
    assert.equal(h.banner(), '');
    assert.equal(h.aboutRow(), '');
  }
});

test('3. installed behind bundled version shows upgrade banner & about row in both WebUI and standalone host', async () => {
  for (const standalone of [false, true]) {
    const h = harness({ standalone, initialStorage: { 'abp-companion-guide-dismissed': '1' } });
    const done = h.detect();
    h.pending.shift().resolve({
      errno: 0,
      stdout: (standalone ? '' : 'package:/data/app/com.ccmra.adblockpro/base.apk\n') +
        '__ABP_INSTALLED_VER=1\n__ABP_BUNDLED__\n__ABP_BUNDLED_VER=2\n',
    });
    await done;

    assert.equal(h.state.companionInstalled, true);
    assert.equal(h.state.companionBundled, true);
    assert.equal(h.state.companionUpdateAvailable, true);

    const banner = h.banner();
    assert.match(banner, /伴侣 App 有新版/);
    assert.match(banner, /随模块内置新版 · 一键覆盖升级/);
    assert.match(banner, /一键更新/);
    assert.match(banner, /data-action="install-companion-app"/);

    const about = h.aboutRow();
    assert.match(about, /更新独立伴侣 App/);
    assert.match(about, /检测到模块内置新版，点击一键覆盖升级/);
    assert.match(about, /一键更新/);
    assert.match(about, /data-action="install-companion-app"/);

    // Dismissing version 2 hides only the home banner for version 2, keeping About visible.
    h.state.companionUpdateDismissedVersion = 2;
    assert.equal(h.banner(), '');
    assert.match(h.aboutRow(), /更新独立伴侣 App/);

    // Completing upgrade clears companionUpdateAvailable and shows the update toast.
    const upgrading = h.install();
    h.pending.shift().resolve({ errno: 0, stdout: '{"ok":true,"message":"伴侣 App 安装成功"}\n' });
    await upgrading;
    assert.equal(h.state.companionInstalled, true);
    assert.equal(h.state.companionUpdateAvailable, false);
    assert.equal(h.toastText(), '伴侣 App 已更新');
    assert.equal(h.banner(), '');
    assert.equal(h.aboutRow(), '');
  }
});

test('4. missing or corrupt companion.version never falsely prompts when installed (or in standalone host)', async () => {
  const cases = [
    ['missing companion.version', 'package:/data/app/com.ccmra.adblockpro/base.apk\n__ABP_INSTALLED_VER=1\n__ABP_BUNDLED__\n'],
    ['corrupt non-numeric version', 'package:/data/app/com.ccmra.adblockpro/base.apk\n__ABP_INSTALLED_VER=1\n__ABP_BUNDLED__\n__ABP_BUNDLED_VER=abc\n'],
    ['zero version', 'package:/data/app/com.ccmra.adblockpro/base.apk\n__ABP_INSTALLED_VER=1\n__ABP_BUNDLED__\n__ABP_BUNDLED_VER=0\n'],
    ['missing installed version', 'package:/data/app/com.ccmra.adblockpro/base.apk\n__ABP_BUNDLED__\n__ABP_BUNDLED_VER=2\n'],
    ['bundled APK absent', 'package:/data/app/com.ccmra.adblockpro/base.apk\n__ABP_INSTALLED_VER=1\n__ABP_BUNDLED_VER=2\n'],
  ];
  for (const [label, stdout] of cases) {
    for (const standalone of [false, true]) {
      const h = harness({ standalone });
      const done = h.detect();
      h.pending.shift().resolve({ errno: 0, stdout });
      await done;
      assert.equal(h.state.companionInstalled, true, `${label} (standalone=${standalone})`);
      assert.equal(h.state.companionUpdateAvailable, false, `${label} (standalone=${standalone})`);
      assert.equal(h.banner(), '', `${label} banner hidden`);
      assert.equal(h.aboutRow(), '', `${label} about hidden`);
    }
  }

  // In standalone host, even an empty stdout or bridge error must never show "install".
  for (const answer of [{ errno: 0, stdout: '' }, { errno: 1, stdout: '', stderr: 'denied' }]) {
    const h = harness({ standalone: true });
    const done = h.detect();
    h.pending.shift().resolve(answer);
    await done;
    assert.equal(h.state.companionInstalled, true);
    assert.equal(h.state.companionUpdateAvailable, false);
    assert.equal(h.banner(), '');
    assert.equal(h.aboutRow(), '');
  }
});

test('5. release workflow packages companion.version and customize.sh extracts it safely', t => {
  const packageJob = workflow.split('  package:')[1].split('  publish:')[0];
  assert.match(packageJob, /app\/build\.gradle\.kts/);
  assert.match(packageJob, /\$stage\/companion\.version/);
  assert.match(packageJob, /chmod 644 "\$stage\/companion\.version"/);
  assert.match(packageJob, /grep -Fxq "companion\.version" <<< "\$zip_entries"/);
  assert.match(packageJob, /grep -Fq '"companion\.version"' customize\.sh/);

  assert.match(customizeSh, /companion\\\.version\$/);
  assert.match(customizeSh, /unzip -oq "\$ZIPFILE" "companion\.version" -d "\$MODPATH"/);
  assert.match(customizeSh, /chmod 644 "\$MODPATH\/companion\.version"/);

  // Exercise the exact sed versionCode parser against valid and invalid gradle inputs.
  const dir = mkdtempSync(path.join(tmpdir(), 'abp-companion-ver-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const gradleFile = path.join(dir, 'build.gradle.kts');
  const parseCmd = `
    set -eu
    companion_ver="$(sed -n 's/^[[:space:]]*versionCode[[:space:]]*=[[:space:]]*\\([0-9][0-9]*\\)[[:space:]]*$/\\1/p' "$1" | head -n 1)"
    case "$companion_ver" in ''|*[!0-9]*) exit 1 ;; esac
    [ "$companion_ver" -gt 0 ]
    printf '%s\\n' "$companion_ver"
  `;
  writeFileSync(gradleFile, 'android {\n  defaultConfig {\n    versionCode = 12\n  }\n}\n');
  const okRes = spawnSync('sh', ['-c', parseCmd, '_', gradleFile], { encoding: 'utf8' });
  assert.equal(okRes.status, 0, okRes.stderr);
  assert.equal(okRes.stdout.trim(), '12');

  for (const bad of ['versionCode = 0\n', 'versionCode = abc\n', 'versionName = "1.0"\n']) {
    writeFileSync(gradleFile, bad);
    const badRes = spawnSync('sh', ['-c', parseCmd, '_', gradleFile], { encoding: 'utf8' });
    assert.notEqual(badRes.status, 0, `expected failure for ${JSON.stringify(bad)}`);
  }

  // Exercise the customize.sh extraction snippet when companion.version is present vs absent.
  const extractMatch = customizeSh.match(/if unzip -l "\$ZIPFILE" \| grep -Eq '\^\[\[:space:\]\]\*\[0-9\]\+\[\[:space:\]\]\.\*\[\[:space:\]\]companion\\\.version\$'; then[\s\S]*?fi/);
  assert.ok(extractMatch, 'customize.sh must guard companion.version extraction');
  const modPresent = path.join(dir, 'mod-present');
  const modAbsent = path.join(dir, 'mod-absent');
  const presentRes = spawnSync('sh', ['-c', `
    set -eu
    mkdir -p "$1"
    MODPATH="$1"; ZIPFILE=mock.zip
    fail() { echo "$1" >&2; exit 1; }
    unzip() {
      if [ "$1" = "-l" ]; then printf '       2  2026-01-01 00:00   companion.version\\n'; return 0; fi
      printf '5\\n' > "$MODPATH/companion.version"
    }
    ${extractMatch[0]}
  `, '_', modPresent], { encoding: 'utf8' });
  assert.equal(presentRes.status, 0, presentRes.stderr);
  assert.equal(readFileSync(path.join(modPresent, 'companion.version'), 'utf8').trim(), '5');
  assert.equal(statSync(path.join(modPresent, 'companion.version')).mode & 0o777, 0o644);

  const absentRes = spawnSync('sh', ['-c', `
    set -eu
    mkdir -p "$1"
    MODPATH="$1"; ZIPFILE=mock.zip
    fail() { echo "$1" >&2; exit 1; }
    unzip() {
      if [ "$1" = "-l" ]; then printf '    1024  2026-01-01 00:00   AdBlock-Pro.apk\\n'; return 0; fi
      exit 99
    }
    ${extractMatch[0]}
  `, '_', modAbsent], { encoding: 'utf8' });
  assert.equal(absentRes.status, 0, absentRes.stderr);
  assert.equal(existsSync(path.join(modAbsent, 'companion.version')), false);
});

test('6. self-upgrade uses --detach and prefers modules_update when present', async () => {
  const installerSh = readFileSync(new URL('../scripts/install-companion.sh', import.meta.url), 'utf8');
  assert.match(installerSh, /trap '' HUP PIPE/);
  assert.match(installerSh, /trap 'rm -f "\$\{TMP_APK:-\}"' EXIT/);
  assert.match(installerSh, /move_to_system_cgroup/);
  assert.match(installerSh, /"--detach"/);

  const h = harness({ standalone: true });
  const detectDone = h.detect();
  const detectCmd = h.pending.shift();
  assert.match(detectCmd.command, /modules_update\/bindhosts_personal/);
  detectCmd.resolve({ errno: 0, stdout: '__ABP_INSTALLED_VER=1\n__ABP_BUNDLED__\n__ABP_BUNDLED_VER=2\n' });
  await detectDone;

  const installDone = h.install();
  const installCmd = h.pending.shift();
  assert.match(installCmd.command, /modules_update\/bindhosts_personal/);
  assert.match(installCmd.command, /install-companion\.sh" --detach/);
  installCmd.resolve({
    errno: 0,
    stdout: '{"ok":true,"detached":true,"message":"正在后台更新伴侣 App，更新期间应用会自动关闭，几秒后重新打开即可"}\n',
  });
  await installDone;
  assert.match(h.toastText(), /正在后台更新伴侣 App/);
});
