import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, mkdirSync, chmodSync, existsSync } from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { rootFixture, shellPath } from './shell-fixture.mjs';
function fixture(t) {
 const f=rootFixture(t);f.addBusybox('Magisk');
 const runtime=path.join(f.dir,'runtime'),state=path.join(f.dir,'state');mkdirSync(path.join(runtime,'bin'),{recursive:true});mkdirSync(path.join(runtime,'scripts'),{recursive:true});
 writeFileSync(path.join(runtime,'bin/adblock-bootstrap'), `#!/bin/sh
case "$1" in
 querylog-update-body)
  cat >/dev/null
  printf '{"interval":%s,"enabled":%s,"anonymize_client_ip":%s,"ignored":["keep.example"],"ignored_enabled":true}' "$2" "$3" "$4"
  ;;
 querylog-config-patch)
  sed -e "s/\\"enabled\\":[[:space:]]*\\(true\\|false\\)/\\"enabled\\": $2/" -e "s/\\"anonymize_client_ip\\":[[:space:]]*\\(true\\|false\\)/\\"anonymize_client_ip\\": $3/"
  ;;
 *) exit 2 ;;
esac
`);chmodSync(path.join(runtime,'bin/adblock-bootstrap'),0o755);
 writeFileSync(path.join(runtime,'abp-dns.json'),'{"version":1,"filtering_enabled":true,"querylog":{"enabled":false,"interval":86400000,"anonymize_client_ip":false,"ignored":[],"size":2000}}\n');
 writeFileSync(path.join(runtime,'scripts/detach.sh'),'exit 0\n');chmodSync(path.join(runtime,'scripts/detach.sh'),0o755);
 const original=readFileSync(new URL('../bindhosts.sh',import.meta.url),'utf8');
 const functions=original.slice(0,original.lastIndexOf('\ncase "$1" in\n')).replaceAll('/data/adb/adblockpro',shellPath(runtime)).replaceAll('/data/adb/bindhosts_personal',shellPath(state));
 const script=path.join(f.dir,'bindhosts.sh'),trace=path.join(f.dir,'trace');
 writeFileSync(script,functions+`
api() {
 printf '%s %s %s\\n' "$1" "$2" "$3" >> "$TRACE"
 [ "$RECOVER_TEST" != 1 ] || return 1
 if [ "$QUERYLOG_FAIL" = 1 ]; then case "$2" in /querylog/config|/querylog_info) return 1 ;; esac; fi
 case "$2" in
 /querylog/config) [ "$QUERYLOG_API_V1" = 1 ] || return 1; printf '{"interval":86400000,"enabled":false,"anonymize_client_ip":false,"ignored":["keep.example"],"ignored_enabled":true}' ;;
 /querylog/config/update) [ "$QUERYLOG_API_V1" = 1 ] && [ "$1" = PUT ] || return 1 ;;
 /querylog_info) printf '{"interval":24,"enabled":false,"anonymize_client_ip":false}' ;;
 /querylog_config) return 0 ;;
 /querylog*)
  case "$QUERYLOG_MODE:$2" in
   paginate:*offset=0|fail-later:*offset=0)
    printf '{"data":['
    i=0
    while [ "$i" -lt 200 ]; do
     [ "$i" -eq 0 ] || printf ','
     printf '{"time":"2026-10-18T11:00:00Z","question":{"name":"d%s.example"}}' "$i"
     i=$((i + 1))
    done
    printf '],"oldest":"cursor-1"}'
    ;;
   paginate:*older_than=cursor-1) printf '{"data":[{"time":"2026-10-18T11:00:00Z","question":{"name":"older.example"}}]}' ;;
   fail-later:*older_than=cursor-1) return 1 ;;
   cap:*querylog*)
    if echo "$2" | grep -q 'older_than='; then cursor=$(echo "$2" | sed 's/.*older_than=//'); n=$(echo "$cursor" | sed 's/^cursor-//'); else n=0; fi
    next=$((n + 1))
    printf '{"data":['
    i=0
    while [ "$i" -lt 200 ]; do
     [ "$i" -eq 0 ] || printf ','
     printf '{"time":"2026-10-18T11:00:00Z","question":{"name":"d%s.example"}}' "$i"
     i=$((i + 1))
    done
    printf '],"oldest":"cursor-%s"}' "$next"
    ;;
   *) printf '{"data":[]}' ;;
  esac
  ;;
 esac
}
cmd() { [ "$NO_ACTIVITY" != 1 ] && echo com.coolapk.market/.MainActivity; }
am() { if [ "$STRICT_BINDER_FDS" = 1 ] && [ -f /dev/fd/1 ]; then return 2; fi; printf 'am %s\\n' "$*" >> "$TRACE"; if [ "$LAUNCH_ERROR" = 1 ] && [ "$1" = start ]; then echo 'Error: unavailable'; fi; }
sleep() { :; }
if [ "$RECOVER_TEST" = 1 ]; then observe_restore "$2"; else observe_capture "$1" "$2" "$3"; fi
`);
 const run=(seconds='10',pkg='com.coolapk.market',extra={})=>spawnSync('bash',[shellPath(script),seconds,'123',pkg],{env:{...f.env('Magisk'),TRACE:shellPath(trace),...extra},encoding:'utf8',timeout:10000});
 return {run,trace,state};
}
test('ten-second observation logs before reopening the selected app and restores preferences',t=>{
 const f=fixture(t),r=f.run();assert.equal(r.status,0,r.stderr);
 const trace=readFileSync(f.trace,'utf8');assert.match(trace,/anonymize_client_ip":true[\s\S]*am force-stop[\s\S]*am start[\s\S]*enabled":false/);
 assert.equal(existsSync(path.join(f.state,'observations/active')),false);assert.equal(existsSync(path.join(f.state,'observations/lock')),false);
});
test('an orphaned lock from an interrupted older observation does not block a new one', t => {
 const f = fixture(t), lock = path.join(f.state, 'observations/lock');
 mkdirSync(lock, { recursive: true });
 const result = f.run();
 assert.equal(result.status, 0, result.stderr);
 assert.equal(existsSync(lock), false);
});
test('v1 query-log API retains ignored domains while enabling and restoring observation',t=>{
 const f=fixture(t),r=f.run('10','com.coolapk.market',{QUERYLOG_API_V1:'1'});assert.equal(r.status,0,r.stderr);
 const trace=readFileSync(f.trace,'utf8');assert.match(trace,/PUT \/querylog\/config\/update .*"enabled":true.*"ignored":\["keep\.example"\]/);
 assert.match(trace,/PUT \/querylog\/config\/update .*"enabled":false.*"ignored":\["keep\.example"\]/);
 assert.doesNotMatch(trace,/\/querylog_info|\/querylog_config/);
});
test('after core exit JSON recovery restores both original logging preferences',t=>{
 for (const existing of [true, false]) {
  const f=fixture(t), json=path.join(path.dirname(f.trace),'runtime/abp-dns.json');
  mkdirSync(path.join(f.state,'observations'),{recursive:true});
  writeFileSync(path.join(f.state,'observations/123.meta'),'24\nfalse\nfalse\n123\n10\n');
  writeFileSync(json,`{"version":1,"filtering_enabled":true,"querylog":{"enabled":true,"interval":86400000,"anonymize_client_ip":${existing},"ignored":[],"size":2000}}\n`);
  const r=f.run('10','com.coolapk.market',{RECOVER_TEST:'1'}); assert.equal(r.status,0,r.stderr);
  const data=readFileSync(json,'utf8'); assert.match(data,/"enabled": false/);
  assert.match(data,/"anonymize_client_ip": false/); assert.match(data,/"filtering_enabled":true/);
 }
});
test('Android zero-exit Error launch output fails safely and restores query logging',t=>{
 const f=fixture(t),r=f.run('5','com.coolapk.market',{LAUNCH_ERROR:'1'});assert.notEqual(r.status,0);
 assert.match(readFileSync(f.trace,'utf8'),/am start[\s\S]*enabled":false/);
 assert.equal(existsSync(path.join(f.state,'observations/active')),false);
});
test('only debug builds show endpoint diagnostics when both query-log APIs fail', t => {
 const f=fixture(t);
 const normal=f.run('10','com.coolapk.market',{QUERYLOG_FAIL:'1'});
 assert.notEqual(normal.status,0); assert.doesNotMatch(normal.stdout,/\[诊断\]/);
 writeFileSync(path.join(path.dirname(f.trace),'debug-build'),'debug\n');
 const debug=f.run('10','com.coolapk.market',{QUERYLOG_FAIL:'1'});
 assert.notEqual(debug.status,0); assert.match(debug.stdout,/\[诊断\] module_version=/);
 assert.match(debug.stdout,/api=\/querylog_info http=unavailable/);
 assert.doesNotMatch(readFileSync(f.trace,'utf8'),/am force-stop|am start/);
});
test('debug builds also show endpoint diagnostics when observation succeeds', t => {
 const f=fixture(t);
 writeFileSync(path.join(path.dirname(f.trace),'debug-build'),'debug\n');
 const result=f.run('10','com.coolapk.market',{QUERYLOG_API_V1:'1'});
 assert.equal(result.status,0,result.stderr);
 assert.match(result.stdout,/\[诊断\] module_version=/);
 assert.match(result.stdout,/api=\/querylog\/config http=unavailable/);
});
test('invalid package, missing launcher and unsupported duration cannot alter query-log settings',t=>{
 for(const args of [['10','com.coolapk;bad'],['10','com.coolapk.market',{NO_ACTIVITY:'1'}],['2','com.coolapk.market']]) {
  const f=fixture(t),r=f.run(...args);assert.notEqual(r.status,0);assert.equal(existsSync(f.trace),false);
 }
});

test('abp-dns keeps query logs in memory so no disk-logging refusal path exists',t=>{
 const f=fixture(t),r=f.run();
 assert.equal(r.status,0,r.stderr);
 assert.doesNotMatch(r.stderr,/磁盘/);
});


test('activity commands use pipes when Android refuses regular-file stdout',t=>{
 const f=fixture(t),r=f.run('10','com.coolapk.market',{STRICT_BINDER_FDS:'1'});
 assert.equal(r.status,0,r.stderr);assert.match(readFileSync(f.trace,'utf8'),/am force-stop[\s\S]*am start/);
 assert.equal(existsSync(path.join(f.state,'observations/active')),false);
});

test('observation snapshots every query-log page and marks the configured upper bound',t=>{
 const f=fixture(t),r=f.run('10','com.coolapk.market',{QUERYLOG_MODE:'paginate'});assert.equal(r.status,0,r.stderr);
 const snapshot=readFileSync(path.join(f.state,'observations/123.result'),'utf8');
 assert.match(readFileSync(f.trace,'utf8'),/\/querylog\?limit=200&offset=0[\s\S]*\/querylog\?limit=200&older_than=cursor-1/);
 assert.equal((snapshot.match(/__ABP_PAGE__/g)||[]).length,1);
 assert.match(snapshot,/older\.example/);assert.match(snapshot,/__ABP_META__truncated=0/);
 const capped=fixture(t),c=capped.run('10','com.coolapk.market',{QUERYLOG_MODE:'cap'});assert.equal(c.status,0,c.stderr);
 const cappedSnapshot=readFileSync(path.join(capped.state,'observations/123.result'),'utf8');
 assert.equal((cappedSnapshot.match(/__ABP_PAGE__/g)||[]).length,9);
 assert.match(cappedSnapshot,/__ABP_META__truncated=1/);
});

test('later query-log page failure preserves captured domains and marks incomplete results',t=>{
 const f=fixture(t),r=f.run('10','com.coolapk.market',{QUERYLOG_MODE:'fail-later'});assert.equal(r.status,0,r.stderr);
 const snapshot=readFileSync(path.join(f.state,'observations/123.result'),'utf8');
 assert.match(snapshot,/d0\.example/);assert.match(snapshot,/__ABP_META__truncated=1/);
});
