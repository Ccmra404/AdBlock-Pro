import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, rmSync, readFileSync, writeFileSync, existsSync, mkdirSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { shellPath, rootFixture } from './shell-fixture.mjs';

const source = readFileSync(new URL('../webui-job.sh', import.meta.url), 'utf8');

test('application scope config forwards both arguments and records the numeric job ID', t => {
  const root = rootFixture(t); root.addBusybox('Magisk');
  const jobs = path.join(root.dir, 'jobs'); mkdirSync(jobs);
  const script = path.join(root.dir, 'webui-job.sh');
  writeFileSync(script, source.replace('DIR=/data/adb/bindhosts_personal/webui-jobs', 'DIR=' + JSON.stringify(shellPath(jobs))));
  writeFileSync(path.join(root.dir, 'webui-config.sh'), '#!/bin/sh\nprintf "%s\\n" "$@"\n');
  const result = spawnSync('bash', [shellPath(script), 'config', 'app-filter-set', '0:com.example.app', 'off', '1791000000100'], {
    encoding: 'utf8', env: root.env('Magisk'), timeout: 10000,
  });
  assert.equal(result.status, 0, result.stderr);
  assert.equal(result.stdout, 'app-filter-set\n0:com.example.app\noff\n');
  assert.equal(readFileSync(path.join(jobs, '1791000000100.action'), 'utf8'), 'app-filter-set\n0:com.example.app\n');
  assert.equal(readFileSync(path.join(jobs, '1791000000100.done'), 'utf8'), '0\n');
  const invalid = spawnSync('bash', [shellPath(script), 'config', 'app-filter-set', '0:com.example;id', 'off', '1791000000101'], {
    encoding: 'utf8', env: root.env('Magisk'), timeout: 10000,
  });
  assert.notEqual(invalid.status, 0);
  assert.equal(existsSync(path.join(jobs, '1791000000101.done')), false);
});

test('clearing operation logs preserves running jobs for poll', t => {
  const fixture = rootFixture(t);
  fixture.addBusybox('Magisk');
  const dir = mkdtempSync(path.join(tmpdir(), 'adblockpro-jobs-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const script = path.join(fixture.dir, 'webui-job.sh');
  const modified = source
    .replace('DIR=/data/adb/bindhosts_personal/webui-jobs', 'DIR=' + JSON.stringify(shellPath(dir)));
  writeFileSync(script, modified);

  const completed = '1791000000000';
  const running = '1791000000001';
  for (const suffix of ['log', 'done', 'action'])
    writeFileSync(path.join(dir, completed + '.' + suffix), 'completed');
  for (const suffix of ['log', 'action'])
    writeFileSync(path.join(dir, running + '.' + suffix), 'running');

  const result = spawnSync('bash', [shellPath(script), 'clear'], { encoding: 'utf8', env: fixture.env('Magisk') });
  assert.equal(result.status, 0, result.stderr);
  assert.match(result.stdout, /进行中任务/);
  assert.equal(existsSync(path.join(dir, completed + '.log')), false);
  assert.equal(existsSync(path.join(dir, completed + '.done')), false);
  assert.equal(existsSync(path.join(dir, running + '.log')), true);
  assert.equal(existsSync(path.join(dir, running + '.action')), true);
});

test('clear-app-cache is reachable from every job stage and rejects bad packages', t => {
  const root = rootFixture(t); root.addBusybox('Magisk');
  const jobs = path.join(root.dir, 'jobs'); mkdirSync(jobs);
  const script = path.join(root.dir, 'webui-job.sh');
  writeFileSync(script, source.replace('DIR=/data/adb/bindhosts_personal/webui-jobs', 'DIR=' + JSON.stringify(shellPath(jobs))));

  // start, worker and execute each allow-list the action.
  const allowLists = source.match(/case "\$3" in --update\|[^)]*\)/g) || [];
  assert.equal(allowLists.length, 3);
  for (const line of allowLists) assert.match(line, /\|clear-app-cache\)/);

  for (const name of ['com.example.app/../other', '../escape', 'android', 'com.android.systemui', 'com..app', '']) {
    const result = spawnSync('bash', [shellPath(script), 'start', '1791000000200', 'clear-app-cache', name], {
      encoding: 'utf8', env: root.env('Magisk'), timeout: 10000,
    });
    assert.notEqual(result.status, 0, name);
    assert.equal(existsSync(path.join(jobs, '1791000000200.action')), false, 'a rejected package must not create a job');
  }
});

test('log readers put timestamp IDs ahead of shorter legacy IDs and bound detailed output', t => {
  const fixture = rootFixture(t);
  fixture.addBusybox('Magisk');
  const dir = mkdtempSync(path.join(tmpdir(), 'adblockpro-jobs-full-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const script = path.join(fixture.dir, 'webui-job.sh');
  writeFileSync(script, source.replace('DIR=/data/adb/bindhosts_personal/webui-jobs', 'DIR=' + JSON.stringify(shellPath(dir))));
  writeFileSync(path.join(dir, '1791000000001.action'), '--update\n\n');
  writeFileSync(path.join(dir, '1791000000001.done'), '1\n');
  writeFileSync(path.join(dir, '1791000000001.log'), 'x'.repeat(5000) + 'latest error');
  writeFileSync(path.join(dir, '9104.action'), 'diagnose\n\n');
  writeFileSync(path.join(dir, '9104.done'), '0\n');
  writeFileSync(path.join(dir, '9104.log'), 'older detail');

  for (const action of ['recent', 'list']) {
    const read = spawnSync('bash', [shellPath(script), action], { encoding: 'utf8', env: fixture.env('Magisk') });
    assert.equal(read.status, 0, read.stderr);
    assert.deepEqual(read.stdout.trim().split('\n').map(line => line.split('\t')[0]), ['1791000000001', '9104']);
  }
  const result = spawnSync('bash', [shellPath(script), 'recent-full'], { encoding: 'utf8', env: fixture.env('Magisk') });
  assert.equal(result.status, 0, result.stderr);
  assert.ok(result.stdout.indexOf('1791000000001') < result.stdout.indexOf('9104'));
  assert.match(result.stdout, /仅复制末尾 4 KiB/);
  assert.match(result.stdout, /latest error/);
  assert.match(result.stdout, /older detail/);
});

test('failed worker reports the action failure without falsely claiming a lock conflict', t => {
  const fixture = rootFixture(t);
  fixture.addBusybox('Magisk');
  const mod = path.join(fixture.dir, 'module');
  const dir = path.join(fixture.dir, 'jobs');
  mkdirSync(path.join(mod, 'scripts'), { recursive: true });
  mkdirSync(dir, { recursive: true });
  writeFileSync(path.join(mod, 'scripts', 'compat.sh'), readFileSync(fixture.compatFile, 'utf8'));
  writeFileSync(path.join(mod, 'bindhosts.sh'), '#!/bin/sh\necho "curl: (35) Recv failure: Connection reset by peer" >&2\nexit 1\n');
  const script = path.join(mod, 'webui-job.sh');
  const modified = source
    .replace('DIR=/data/adb/bindhosts_personal/webui-jobs', 'DIR=' + JSON.stringify(shellPath(dir)))
    .replaceAll('/system/bin/sh', '/bin/sh');
  writeFileSync(script, modified);
  const result = spawnSync('bash', [shellPath(script), 'worker', '1791000000002', '--update'], { encoding: 'utf8', env: fixture.env('Magisk'), timeout: 10000 });
  assert.equal(result.status, 0, result.stderr);
  const log = readFileSync(path.join(dir, '1791000000002.log'), 'utf8');
  assert.match(log, /curl: \(35\).*Connection reset by peer/);
  assert.match(log, /任务执行失败（退出码 1）；请查看上方具体错误/);
  assert.doesNotMatch(log, /another DNS operation is already running/);
});

test('recent formats status, action boundaries, control chars and caps at 120 newest numeric entries', t => {
  const fixture = rootFixture(t);
  fixture.addBusybox('Magisk');
  const dir = mkdtempSync(path.join(tmpdir(), 'adblockpro-jobs-recent-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const script = path.join(fixture.dir, 'webui-job.sh');
  writeFileSync(script, source.replace('DIR=/data/adb/bindhosts_personal/webui-jobs', 'DIR=' + JSON.stringify(shellPath(dir))));

  for (let i = 1; i <= 125; i++) {
    const id = String(1791000000000 + i);
    writeFileSync(path.join(dir, `${id}.log`), `line1\nlast_${i}`);
    writeFileSync(path.join(dir, `${id}.done`), '0\n');
    writeFileSync(path.join(dir, `${id}.action`), '--update\n\n');
  }
  // Override top entries to cover running, empty .done, missing/empty .action, control chars and >240 truncation.
  writeFileSync(path.join(dir, '1791000000125.log'), 'first\nhead\tmid\r' + 'a'.repeat(260));
  rmSync(path.join(dir, '1791000000125.done'));
  rmSync(path.join(dir, '1791000000125.action'));
  writeFileSync(path.join(dir, '1791000000124.done'), '');
  writeFileSync(path.join(dir, '1791000000124.action'), '');
  writeFileSync(path.join(dir, '1791000000123.action'), '--diagnose\narg\t1\n');
  writeFileSync(path.join(dir, 'not-a-job.log'), 'ignored');

  const result = spawnSync('bash', [shellPath(script), 'recent'], { encoding: 'utf8', env: fixture.env('Magisk') });
  assert.equal(result.status, 0, result.stderr);
  const lines = result.stdout.trimEnd().split('\n');
  assert.equal(lines.length, 120);
  const first = lines[0].split('\t');
  assert.equal(first[0], '1791000000125');
  assert.equal(first[1], 'running');
  assert.equal(first[2], 'unknown');
  assert.equal(first[3], '');
  assert.equal(first[4].length, 240);
  assert.equal(first[4].startsWith('head mid '), true);

  const second = lines[1].split('\t');
  assert.deepEqual(second.slice(0, 4), ['1791000000124', 'failure', '', '']);

  const third = lines[2].split('\t');
  assert.deepEqual(third.slice(0, 4), ['1791000000123', 'success', '--diagnose', 'arg 1']);
  assert.equal(lines[119].split('\t')[0], '1791000000006');
});

test('recent handles >64KiB logs and UTF-8 Chinese summaries cleanly', t => {
  const fixture = rootFixture(t);
  fixture.addBusybox('Magisk');
  const dir = mkdtempSync(path.join(tmpdir(), 'adblockpro-jobs-large-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const script = path.join(fixture.dir, 'webui-job.sh');
  writeFileSync(script, source.replace('DIR=/data/adb/bindhosts_personal/webui-jobs', 'DIR=' + JSON.stringify(shellPath(dir))));
  writeFileSync(path.join(dir, '1791000000200.log'), 'pad\n'.repeat(18000) + '完成更新：已加载规则 12968 条\n');
  writeFileSync(path.join(dir, '1791000000200.done'), '0\n');
  writeFileSync(path.join(dir, '1791000000200.action'), '--update\n\n');

  const result = spawnSync('bash', [shellPath(script), 'recent'], { encoding: 'utf8', env: fixture.env('Magisk') });
  assert.equal(result.status, 0, result.stderr);
  assert.equal(result.stdout.trimEnd(), '1791000000200\tsuccess\t--update\t\t完成更新：已加载规则 12968 条');
});
test('poll distinguishes missing logs and dead workers from a running job', t => {
  const fixture = rootFixture(t);
  fixture.addBusybox('Magisk');
  const dir = mkdtempSync(path.join(tmpdir(), 'adblockpro-jobs-stale-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const script = path.join(fixture.dir, 'webui-job.sh');
  writeFileSync(script, source.replace('DIR=/data/adb/bindhosts_personal/webui-jobs', 'DIR=' + JSON.stringify(shellPath(dir))));

  const missing = spawnSync('bash', [shellPath(script), 'poll', '1791000000400'], { encoding: 'utf8', env: fixture.env('Magisk') });
  assert.equal(missing.status, 0, missing.stderr);
  assert.match(missing.stdout, /JOB_INVALID=missing-log/);

  const stale = '1791000000401';
  const procDir = path.join(dir, 'proc');
  mkdirSync(path.join(procDir, String(process.pid)), { recursive: true });
  writeFileSync(path.join(procDir, String(process.pid), 'cmdline'), `sh\0${shellPath(script)}\0worker\0${stale}\0`);
  writeFileSync(path.join(dir, stale + '.log'), 'partial output\n');
  writeFileSync(path.join(dir, stale + '.pid'), process.pid + '\n');
  const live = spawnSync('bash', [shellPath(script), 'poll', stale], {
    encoding: 'utf8',
    env: { ...fixture.env('Magisk'), ABP_PROC_DIR: shellPath(procDir) },
  });
  assert.equal(live.status, 0, live.stderr);
  assert.doesNotMatch(live.stdout, /JOB_INVALID=/);

  writeFileSync(path.join(dir, stale + '.pid'), '99999999\n');
  const dead = spawnSync('bash', [shellPath(script), 'poll', stale], { encoding: 'utf8', env: fixture.env('Magisk') });
  assert.equal(dead.status, 0, dead.stderr);
  assert.match(dead.stdout, /partial output/);
  assert.match(dead.stdout, /JOB_INVALID=worker-exited/);
  assert.doesNotMatch(dead.stdout, /JOB_DONE=/);

  writeFileSync(path.join(dir, stale + '.done'), '0\n');
  const finished = spawnSync('bash', [shellPath(script), 'poll', stale], { encoding: 'utf8', env: fixture.env('Magisk') });
  assert.equal(finished.status, 0, finished.stderr);
  assert.match(finished.stdout, /JOB_DONE=0/);
  assert.doesNotMatch(finished.stdout, /JOB_INVALID=/);
});

test('poll verifies the worker argv before trusting a recycled PID', t => {
  const fixture = rootFixture(t);
  fixture.addBusybox('Magisk');
  const dir = mkdtempSync(path.join(tmpdir(), 'adblockpro-jobs-cmdline-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const script = path.join(fixture.dir, 'webui-job.sh');
  writeFileSync(script, source.replace('DIR=/data/adb/bindhosts_personal/webui-jobs', 'DIR=' + JSON.stringify(shellPath(dir))));

  // The helper keeps its own PID alive across exec, so the check works on
  // hosts where process.pid is not a shell-visible PID (Git Bash/MSYS).
  const procDir = mkdtempSync(path.join(tmpdir(), 'adblockpro-proc-'));
  t.after(() => rmSync(procDir, { recursive: true, force: true }));
  const helper = path.join(fixture.dir, 'poll-as-live-worker.sh');
  writeFileSync(helper, `#!/bin/sh
id=$1; jobs=$2; proc=$3; kind=$4; worker=$5
mkdir -p "$proc/$$"
printf '%s\\n' "$$" > "$jobs/$id.pid"
if [ "$kind" = recycled ]; then
  printf 'nginx\\0-g\\0daemon off;\\0' > "$proc/$$/cmdline"
else
  printf 'busybox\\0sh\\0/data/adb/modules/adblock-pro/webui-job.sh\\0worker\\0%s\\0--update\\0\\0' "$id" > "$proc/$$/cmdline"
fi
exec bash "$worker" poll "$id"
`);
  const env = { ...fixture.env('Magisk'), ABP_PROC_DIR: shellPath(procDir) };
  const id = '1791000000402';
  writeFileSync(path.join(dir, id + '.log'), 'partial output\n');

  const recycled = spawnSync('bash', [shellPath(helper), id, shellPath(dir), shellPath(procDir), 'recycled', shellPath(script)], { encoding: 'utf8', env });
  assert.equal(recycled.status, 0, recycled.stderr);
  assert.match(recycled.stdout, /partial output/);
  assert.match(recycled.stdout, /JOB_INVALID=worker-exited/);

  const running = spawnSync('bash', [shellPath(helper), id, shellPath(dir), shellPath(procDir), 'worker', shellPath(script)], { encoding: 'utf8', env });
  assert.equal(running.status, 0, running.stderr);
  assert.match(running.stdout, /partial output/);
  assert.doesNotMatch(running.stdout, /JOB_INVALID=/);

  // Unreadable procfs (hidepid) must degrade to trusting kill -0.
  const restricted = spawnSync('bash', [shellPath(helper), id, shellPath(dir), shellPath(procDir), 'worker', shellPath(script)], {
    encoding: 'utf8', env: { ...env, ABP_PROC_DIR: shellPath(path.join(procDir, 'restricted')) },
  });
  assert.equal(restricted.status, 0, restricted.stderr);
  assert.doesNotMatch(restricted.stdout, /JOB_INVALID=/);
});
