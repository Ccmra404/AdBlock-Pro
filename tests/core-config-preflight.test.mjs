import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, writeFileSync, readFileSync, chmodSync, existsSync, rmSync, statSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { rootFixture, shellPath } from './shell-fixture.mjs';

const guard = new URL('../scripts/preflight-dns-config.sh', import.meta.url).pathname;
function fixture(t, code) {
  const dir=mkdtempSync(path.join(tmpdir(),'abp-preflight-')); t.after(()=>rmSync(dir,{recursive:true,force:true}));
  const work=path.join(dir,'work'), config=path.join(dir,'AdGuardHome.yaml'), binary=path.join(dir,'candidate');
  mkdirSync(work); writeFileSync(config,'schema_version: 35\nusers:\n  - name: fixture-private\n');
  writeFileSync(binary,`#!/bin/sh\n${code}\n`);chmodSync(binary,0o755);
  return {dir,work,config,binary,run:(...args)=>spawnSync('bash',[guard,binary,config,work,...args],{encoding:'utf8'})};
}

test('newer schema is rejected without replacing or exposing existing configuration', t=>{
  const f=fixture(t, 'echo "unknown current schema version 35" >&2; exit 1');
  const result=f.run(); assert.notEqual(result.status,0); assert.match(result.stderr,/配置版本.*核心/);
  assert.doesNotMatch(result.stderr,/fixture-private/); assert.match(readFileSync(f.config,'utf8'),/schema_version: 35/);
});

test('successful check can migrate its isolated copy without changing original data', t=>{
  const f=fixture(t, 'while [ "$1" != "--config" ]; do shift; done; printf "changed\\n" > "$2"; exit 0');
  const before=readFileSync(f.config,'utf8'); const result=f.run(); assert.equal(result.status,0,result.stderr);
  assert.equal(readFileSync(f.config,'utf8'),before);
});

test('upgrading a schema 34 configuration keeps one private pre-migration copy', t => {
  const f = fixture(t, 'while [ "$1" != "--config" ]; do shift; done; printf "schema_version: 35\\n" > "$2"');
  const original = 'schema_version: 34\nusers:\n  - name: fixture-private\n';
  const snapshot = path.join(f.dir, 'backups', 'AdGuardHome.before-v1.yaml');
  writeFileSync(f.config, original);

  const first = f.run(snapshot);
  assert.equal(first.status, 0, first.stderr);
  assert.equal(readFileSync(snapshot, 'utf8'), original);
  assert.equal(statSync(snapshot).mode & 0o777, 0o600);
  assert.equal(readFileSync(f.config, 'utf8'), original);

  writeFileSync(f.config, 'schema_version: 34\n');
  const retry = f.run(snapshot);
  assert.equal(retry.status, 0, retry.stderr);
  assert.equal(readFileSync(snapshot, 'utf8'), original);
});

test('failed or already migrated configurations do not create a rollback copy', t => {
  for (const [schema, candidate] of [[34, 'exit 1'], [35, 'exit 0']]) {
    const f = fixture(t, candidate);
    const snapshot = path.join(f.dir, 'backups', 'AdGuardHome.before-v1.yaml');
    writeFileSync(f.config, `schema_version: ${schema}\n`);
    assert.equal(f.run(snapshot).status, schema === 34 ? 1 : 0);
    assert.equal(existsSync(snapshot), false);
  }
});

test('unreadable or otherwise invalid existing configuration stops installation', t=>{
  const f=fixture(t, 'echo "parse error" >&2; exit 1');
  const result=f.run(); assert.notEqual(result.status,0); assert.match(result.stderr,/配置校验失败/);
  assert.equal(existsSync(f.config),true);
});

test('installer runs preflight before overwriting persistent files',()=>{
 const source=readFileSync(new URL('../customize.sh',import.meta.url),'utf8');
 const guardIndex=source.indexOf('preflight-dns-config.sh');
 assert(guardIndex >= 0 && guardIndex < source.indexOf('abp_current_state='));
 assert(source.includes('bin/AdGuardHome.yaml'));
});

test('KernelSU upgrade refuses schema mismatch before touching the installed core or settings', t=>{
  const f=rootFixture(t); f.addBusybox('KernelSU');
  const runtime=path.join(f.dir,'runtime'), config=path.join(runtime,'bin/AdGuardHome.yaml'), old=path.join(runtime,'bin/AdGuardHome');
  mkdirSync(path.dirname(config),{recursive:true}); writeFileSync(config,'schema_version: 35\n'); writeFileSync(old,'old-core');
  const source=readFileSync(new URL('../customize.sh',import.meta.url),'utf8').replaceAll('/data/adb/adblockpro',shellPath(runtime));
  const prefix=source.slice(0,source.indexOf('abp_current_state='));
  const shell=`ui_print() { :; }\nabort() { echo "$1" >&2; exit 1; }\ngetprop() { echo arm64-v8a; }\niptables() { :; }\nunzip() { case "$3" in\n scripts/compat.sh) cat "$COMPAT_FIXTURE";;\n bin/curl) printf '#!/bin/sh\\nexit 0\\n';;\n certs/cacert.pem) echo fixture;;\n bin/AdGuardHome) printf '#!/bin/sh\\necho "unknown current schema version 35" >&2\\nexit 1\\n';;\n scripts/preflight-dns-config.sh) cat "$GUARD_FIXTURE";;\n *) return 1;; esac; }\n${prefix}\necho SHOULD_NOT_REACH\n`;
  const result=spawnSync('bash',['-c',shell],{encoding:'utf8',env:{...f.env('KernelSU'),TMPDIR:shellPath(f.dir),ZIPFILE:'fixture.zip',COMPAT_FIXTURE:shellPath(f.compatFile),GUARD_FIXTURE:guard}});
  assert.notEqual(result.status,0); assert.match(result.stderr,/配置版本.*核心/); assert.doesNotMatch(result.stdout,/SHOULD_NOT_REACH/);
  assert.equal(readFileSync(config,'utf8'),'schema_version: 35\n'); assert.equal(readFileSync(old,'utf8'),'old-core');
});
