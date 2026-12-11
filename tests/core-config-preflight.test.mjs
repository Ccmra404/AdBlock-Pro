import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, writeFileSync, readFileSync, chmodSync, existsSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { rootFixture, shellPath } from './shell-fixture.mjs';

const guard = new URL('../scripts/preflight-dns-config.sh', import.meta.url).pathname;
function fixture(t, code) {
  const dir=mkdtempSync(path.join(tmpdir(),'abp-preflight-')); t.after(()=>rmSync(dir,{recursive:true,force:true}));
  const work=path.join(dir,'work'), config=path.join(dir,'abp-dns.json'), binary=path.join(dir,'candidate');
  mkdirSync(work); writeFileSync(config,'{"version":1,"marker":"fixture-private"}\n');
  writeFileSync(binary,`#!/bin/sh\n${code}\n`);chmodSync(binary,0o755);
  return {dir,work,config,binary,run:(...args)=>spawnSync('bash',[guard,binary,config,work,...args],{encoding:'utf8'})};
}

test('a failed check keeps the original configuration and never exposes it', t=>{
  const f=fixture(t, 'cat "$3/abp-dns.json" >&2; exit 1');
  const result=f.run(); assert.notEqual(result.status,0); assert.match(result.stderr,/配置校验失败/);
  assert.doesNotMatch(result.stderr,/fixture-private/); assert.match(readFileSync(f.config,'utf8'),/fixture-private/);
  assert.equal(readFileSync(path.join(f.work,'abp-dns.json'),'utf8'),'{"version":1,"marker":"fixture-private"}\n');
});

test('a successful check validates an isolated copy and leaves the original untouched', t=>{
  const f=fixture(t, 'while [ "$1" != "-config" ]; do shift; done; printf "changed\\n" > "$2"; exit 0');
  const before=readFileSync(f.config,'utf8'); const result=f.run(); assert.equal(result.status,0,result.stderr);
  assert.equal(readFileSync(f.config,'utf8'),before);
  assert.equal(readFileSync(path.join(f.work,'abp-dns.json'),'utf8'),'changed\n');
});

test('missing arguments or an unreadable configuration stop installation', t=>{
  const f=fixture(t, 'exit 0');
  assert.notEqual(spawnSync('bash',[guard],{encoding:'utf8'}).status,0);
  rmSync(f.config);
  const result=f.run(); assert.notEqual(result.status,0); assert.match(result.stderr,/配置不可读/);
});

test('installer runs the configuration preflight before touching persistent files',()=>{
 const source=readFileSync(new URL('../customize.sh',import.meta.url),'utf8');
 const guardIndex=source.indexOf('preflight-dns-config.sh');
 assert(guardIndex >= 0 && guardIndex < source.indexOf('abp_current_state='));
 assert(source.includes('abp-dns.json'));
 assert(source.includes('bin/abp-dns'));
});

test('upgrade refuses an invalid configuration before replacing the installed engine', t=>{
  const f=rootFixture(t); f.addBusybox('KernelSU');
  const runtime=path.join(f.dir,'runtime'), config=path.join(runtime,'abp-dns.json'), old=path.join(runtime,'bin/abp-dns');
  mkdirSync(path.dirname(config),{recursive:true}); mkdirSync(path.dirname(old),{recursive:true}); writeFileSync(config,'{"marker":"keep"}\n'); writeFileSync(old,'old-core');
  const source=readFileSync(new URL('../customize.sh',import.meta.url),'utf8').replaceAll('/data/adb/adblockpro',shellPath(runtime));
  const prefix=source.slice(0,source.indexOf('abp_current_state='));
  const shell=`ui_print() { :; }\nabort() { echo "$1" >&2; exit 1; }\ngetprop() { echo arm64-v8a; }\niptables() { :; }\nunzip() { case "$3" in\n scripts/compat.sh) cat "$COMPAT_FIXTURE";;\n bin/curl) printf '#!/bin/sh\\nexit 0\\n';;\n certs/cacert.pem) echo fixture;;\n bin/abp-dns) printf '#!/bin/sh\\nexit 1\\n';;\n scripts/preflight-dns-config.sh) cat "$GUARD_FIXTURE";;\n *) return 1;; esac; }\n${prefix}\necho SHOULD_NOT_REACH\n`;
  const result=spawnSync('bash',['-c',shell],{encoding:'utf8',env:{...f.env('KernelSU'),TMPDIR:shellPath(f.dir),ZIPFILE:'fixture.zip',COMPAT_FIXTURE:shellPath(f.compatFile),GUARD_FIXTURE:guard}});
  assert.notEqual(result.status,0); assert.match(result.stderr,/配置校验失败/); assert.doesNotMatch(result.stdout,/SHOULD_NOT_REACH/);
  assert.equal(readFileSync(config,'utf8'),'{"marker":"keep"}\n'); assert.equal(readFileSync(old,'utf8'),'old-core');
});
