#!/usr/bin/env python3
"""Exercise personal rules and memory-only observation with the real ARM64 core.

Uses isolated temporary data and loopback ports; never reads device credentials
or downloads subscription lists. Intended for the native ARM64 package job.
"""
import argparse
import base64
import json
import os
import re
import shlex
import shutil
from pathlib import Path
import socket
import struct
import subprocess
import tempfile
import time
import urllib.parse
import urllib.request


def free_port():
    with socket.socket() as probe:
        probe.bind(('127.0.0.1', 0))
        return probe.getsockname()[1]


def exercise(engine, bootstrap, previous_engine=None):
    with tempfile.TemporaryDirectory(prefix='abp-personal-') as directory:
        root = Path(directory)
        runtime_bin = root / 'bin'
        runtime_bin.mkdir()
        shutil.copy2(bootstrap, runtime_bin / 'adblock-bootstrap')
        config, auth = root / 'AdGuardHome.yaml', root / 'admin.auth'
        subprocess.run([str(bootstrap), str(config), str(auth)], check=True, capture_output=True)
        personal = root / 'bin/userfilters/adblock-pro-user-rules.txt'
        personal.parent.mkdir(parents=True)
        # Use generic test-only names instead of shipping a maintainer's
        # device-specific personal block list in the public repository.
        domains = ['first-boot-regression.example', 'second-boot-regression.example']
        personal.write_text('\n'.join('||' + domain + '^' for domain in domains) + '\n')
        shared = personal.with_name('adblock-pro-shared-app-rules.txt')
        bundled = Path(__file__).resolve().parents[1] / 'rules/shared-app-domains.txt'
        shared_domains = [row for row in bundled.read_text().splitlines() if row and not row.startswith('#')]
        assert shared_domains and len(shared_domains) == len(set(shared_domains))
        shared.write_text('\n'.join('||' + domain + '^' for domain in shared_domains) + '\n')
        text = config.read_text()
        assert 'url: /data/adb/adblockpro/bin/userfilters/adblock-pro-user-rules.txt' in text
        http_port, dns_port = free_port(), free_port()
        text = text.replace('/data/adb/adblockpro', str(root))
        text = text.replace('127.0.0.1:3000', f'127.0.0.1:{http_port}').replace('port: 5591', f'port: {dns_port}')
        # Retain only the local personal filter for this isolated test. Remote
        # production sources remain unchanged in the generated installer.
        before, filters = text.split('filters:\n', 1)
        _, after = filters.split('querylog:\n', 1)
        local = filters[filters.index('  - enabled: true\n    url: ' + str(shared)):].split('querylog:\n')[0]
        text = before + 'filters:\n' + local + 'querylog:\n' + after
        text += 'user_rules:\n  - "||native-regression.example^"\n'
        config.write_text(text)
        credential = base64.b64encode(auth.read_text().strip().encode()).decode()

        def api(route, body=None, *, parse_json=True, expect_json=None, method=None):
            if expect_json is not None:
                parse_json = expect_json
            request = urllib.request.Request(f'http://127.0.0.1:{http_port}/control' + route,
                data=None if body is None else json.dumps(body).encode(),
                headers={'Authorization': 'Basic ' + credential, 'Content-Type': 'application/json'}, method=method)
            with urllib.request.urlopen(request, timeout=5) as response:
                data = response.read()
                return json.loads(data) if data and parse_json else None

        # Run the shipped command against this isolated core, without Android
        # paths, real credentials, network subscriptions or a DNS service restart.
        module_source = Path(__file__).resolve().parents[1] / 'bindhosts.sh'
        bb = root / 'busybox-fixture'
        bb.write_text('#!/bin/sh\nif [ "$1" = --list ]; then printf "%s\\n" sh awk flock nohup setuidgid inotifyd; exit; fi\nexec "$@"\n')
        bb.chmod(0o700)
        entry = root / 'bindhosts.sh'
        script = module_source.read_text(encoding='utf-8')
        script = script.replace('AGH=/data/adb/adblockpro', 'AGH=' + str(root))
        script = script.replace('STATE=/data/adb/bindhosts_personal', 'STATE=' + str(root / 'state'))
        script = script.replace('API=http://127.0.0.1:3000/control', f'API=http://127.0.0.1:{http_port}/control')
        compat = Path(__file__).resolve().parents[1] / 'scripts/compat.sh'
        script = script.replace('. "$MODDIR/scripts/compat.sh" || exit 1',
            'BB=' + shlex.quote(str(bb)) + '\n. ' + shlex.quote(str(compat)) + ' || exit 1\nCURL=' + shlex.quote(shutil.which('curl')))
        entry.write_text(script, encoding='utf-8')
        state = root / 'state'
        state.mkdir()

        def apply_personal(blocklist, allowlist):
            (state / 'blacklist.txt').write_text('\n'.join(blocklist) + '\n')
            (state / 'whitelist.txt').write_text('\n'.join(allowlist) + '\n')
            applied = subprocess.run(['bash', str(entry), '--apply-personal'],
                env={**os.environ, 'ABP_UPDATE_LOCKED': '1'}, capture_output=True, text=True)
            assert applied.returncode == 0, 'Personal apply command failed: ' + applied.stderr
            assert process.poll() is None, 'Personal apply stopped the DNS core'

        def blocked(domain):
            result = api('/filtering/check_host?name=' + urllib.parse.quote(domain))
            return result['reason'].startswith('Filtered')

        def dns_query(domain, qtype=1):
            name = b''.join(bytes([len(label)]) + label.encode('ascii') for label in domain.split('.')) + b'\0'
            packet = struct.pack('!6H', 0x4142, 0x0100, 1, 0, 0, 0) + name + struct.pack('!2H', qtype, 1)
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as client:
                client.settimeout(5)
                client.sendto(packet, ('127.0.0.1', dns_port))
                reply, _ = client.recvfrom(4096)
            assert len(reply) >= 12 and reply[:2] == packet[:2] and reply[2] & 0x80, 'DNS probe did not receive a matching response'
            return reply

        def wait_until(check, message='Local filter application timeout'):
            for _ in range(100):
                if check():
                    return
                time.sleep(0.1)
            raise AssertionError(message)

        if previous_engine:
            # Upgrade the same isolated configuration and data directory.
            with (root / 'previous-engine.log').open('wb') as old_log:
                old = subprocess.Popen([str(previous_engine), '--config', str(config), '--work-dir', str(root)], stdout=old_log, stderr=old_log)
                try:
                    for _ in range(100):
                        if old.poll() is not None:
                            raise RuntimeError('Previous AdGuard Home exited before its API became ready')
                        try:
                            previous_dns = api('/dns_info')
                            previous_filters = api('/filtering/status')
                            break
                        except (OSError, ValueError):
                            time.sleep(0.1)
                    else:
                        raise RuntimeError('Previous AdGuard Home API readiness timeout')
                    # Explicit user settings must survive the core upgrade;
                    # an unset bootstrap list follows the core's own defaults.
                    keys = ('upstream_dns', 'bootstrap_dns', 'fallback_dns', 'upstream_mode')
                    saved_dns = {key: previous_dns[key] for key in keys}
                    saved_dns['bootstrap_dns'] = ['223.5.5.5', '119.29.29.29']
                    saved_dns['upstream_mode'] = 'parallel'
                    api('/dns_config', saved_dns)
                    previous_dns = api('/dns_info')
                finally:
                    old.terminate()
                    old.wait(timeout=10)
        with (root / 'engine.log').open('wb') as log:
            process = subprocess.Popen([str(engine), '--config', str(config), '--work-dir', str(root)], stdout=log, stderr=log)
            try:
                for _ in range(100):
                    if process.poll() is not None:
                        raise RuntimeError('AdGuard Home exited before its API became ready')
                    try:
                        api('/status')
                        break
                    except (OSError, ValueError):
                        time.sleep(0.1)
                else:
                    raise RuntimeError('AdGuard Home API readiness timeout')
                migrated_config = config.read_text()
                if previous_engine:
                    assert re.search(r'(?m)^schema_version: 35\s*$', migrated_config), 'v1 core did not migrate configuration to schema 35'
                    # An older core cannot consume a config touched by v1.
                    candidate = root / 'schema35-downgrade-check.yaml'
                    candidate.write_text(migrated_config)
                    check = subprocess.run([str(previous_engine), '--check-config', '--config', str(candidate), '--work-dir', str(root)], capture_output=True, text=True)
                    assert check.returncode != 0 and 'unknown current schema version 35' in (check.stdout + check.stderr), 'older core unexpectedly accepted v1 configuration'
                reverse_dns = api('/dns_info')
                if previous_engine:
                    for key in ('upstream_dns', 'bootstrap_dns', 'fallback_dns', 'upstream_mode'):
                        assert reverse_dns[key] == previous_dns[key], f'upgrade changed DNS setting {key}: {previous_dns[key]!r} -> {reverse_dns[key]!r}'
                    assert api('/filtering/status')['user_rules'] == previous_filters['user_rules'], 'upgrade changed native user rules'
                assert reverse_dns['use_private_ptr_resolvers'] is False, 'private PTR resolver discovery enabled on first boot'
                assert reverse_dns['resolve_clients'] is False, 'automatic client PTR probes enabled on first boot'
                private_ptr = dns_query('252.253.254.10.in-addr.arpa', qtype=12)
                assert private_ptr[3] & 0x0f == 3, 'disabled private PTR resolution must return NXDOMAIN locally'
                try:
                    api('/querylog/config')
                    querylog_route, querylog_write, querylog_method = '/querylog/config', '/querylog/config/update', 'PUT'
                except urllib.error.HTTPError as exc:
                    if exc.code != 404:
                        raise
                    querylog_route, querylog_write, querylog_method = '/querylog_info', '/querylog_config', 'POST'
                assert api(querylog_route)['enabled'] is False, 'fresh config migration re-enabled query logging'
                if querylog_method == 'PUT':
                    preferences = api(querylog_route)
                    probe = root / 'querylog-probe.sh'
                    prefix, separator, _ = script.rpartition('\ncase "$1" in\n')
                    assert separator, 'cannot locate module command dispatch'
                    probe.write_text(prefix + '\nquerylog_config && set_querylog_config "$querylog_interval" true true && set_querylog_config "$querylog_interval" false "$querylog_anonymize"\n')
                    result = subprocess.run(['bash', str(probe)], capture_output=True, text=True)
                    assert result.returncode == 0, 'Module failed with default query-log settings: ' + result.stderr
                    preferences.update(ignored=['ignore-regression.example'], ignored_enabled=True)
                    api(querylog_write, preferences, method='PUT')
                    result = subprocess.run(['bash', str(probe)], capture_output=True, text=True)
                    assert result.returncode == 0, 'Module query-log API compatibility failed: ' + result.stderr
                    restored = api(querylog_route)
                    assert restored['enabled'] is False and restored['ignored'] == preferences['ignored'] and restored['ignored_enabled'] is True, 'Module changed query-log exclusions'
                persisted_querylog = config.read_text().split('querylog:\n', 1)[1].split('statistics:\n', 1)[0]
                assert 'file_enabled: false' in persisted_querylog, 'fresh config migration re-enabled disk query logging'
                wait_until(lambda: blocked(domains[0]))
                for domain in domains:
                    assert blocked(domain), 'bundled personal domain not applied: ' + domain
                assert blocked('native-regression.example')
                for domain in shared_domains:
                    assert blocked(domain), 'offline shared domain not applied: ' + domain
                # Exercise the same memory-only API snapshot and actual WebUI
                # parser as observation, without using an Android device.
                previous = api(querylog_route)
                started_at = int(time.time() * 1000)
                try:
                    api(querylog_write, {**previous, 'enabled': True, 'anonymize_client_ip': True}, method=querylog_method)
                    assert api(querylog_route)['enabled'] is True, 'temporary query logging did not enable'
                    dns_query(domains[0])
                    def has_probe():
                        return any(entry.get('question', {}).get('name', '').rstrip('.') == domains[0]
                                   for entry in api('/querylog?limit=200')['data'])
                    wait_until(has_probe, 'Memory-only DNS query was not captured')
                    snapshot = api('/querylog?limit=200')
                    parser_test = r"""
const fs = require('node:fs'), vm = require('node:vm');
const source = fs.readFileSync(process.argv[1], 'utf8');
const begin = source.indexOf('function validObservedDomain(');
const end = source.indexOf('async function loadObservationResult(');
if (begin < 0 || end <= begin) throw new Error('Observation parser functions missing');
const parse = vm.runInNewContext(source.slice(begin, end) + ';parseObservationSnapshot');
const result = parse(fs.readFileSync(0, 'utf8'), Number(process.argv[3])).domains;
const observed = result.find(item => item.domain === process.argv[2]);
if (!observed) throw new Error('Live core snapshot lost the probe domain in WebUI parsing');
if (!observed.ruleText || !observed.reason.startsWith('Filtered')) throw new Error('Live core snapshot lost the matched rule or filtering reason');
"""
                    subprocess.run(['node', '-e', parser_test,
                                    str(Path(__file__).resolve().parents[1] / 'webroot/app.js'),
                                    domains[0], str(started_at)], input=json.dumps(snapshot),
                                   text=True, capture_output=True, check=True)
                finally:
                    api(querylog_write, previous, method=querylog_method)
                restored = api(querylog_route)
                for key in ('enabled', 'interval', 'anonymize_client_ip'):
                    assert restored[key] == previous[key], 'temporary query-log preference not restored: ' + key
                assert not list(root.rglob('querylog.json*')), 'memory-only observation wrote a disk query log'
                # Repeated edits reread only the personal file, preserving ID,
                # global pause preference, shared sources and native user_rules.
                original_id = next(f['id'] for f in api('/filtering/status')['filters'] if f['url'] == str(personal))
                filtering = api('/filtering/status')
                api('/filtering/config', {'enabled': False, 'interval': filtering['interval']})
                apply_personal(['custom-regression.example', 'allowed-regression.example'], ['allowed-regression.example', shared_domains[0]])
                assert api('/filtering/status')['enabled'] is False, 'personal apply enabled paused filtering'
                api('/filtering/config', {'enabled': True, 'interval': filtering['interval']})
                wait_until(lambda: blocked('custom-regression.example') and not blocked(domains[0]))
                assert blocked('custom-regression.example')
                assert not blocked('allowed-regression.example')
                assert not blocked(domains[0]), 'removed personal rule still active'
                assert blocked('native-regression.example'), 'native custom rules overwritten'
                assert not blocked(shared_domains[0]), 'personal whitelist cannot override shared filter'
                filters = api('/filtering/status')['filters']
                assert sum(item['url'] == str(personal) for item in filters) == 1
                assert next(f['id'] for f in filters if f['url'] == str(personal)) == original_id
                apply_personal(['second-edit.example'], [])
                wait_until(lambda: blocked('second-edit.example') and not blocked('custom-regression.example'))
                apply_personal(['custom-regression.example'], [])
                wait_until(lambda: blocked('custom-regression.example') and not blocked('second-edit.example'))
                assert sum(item['url'] == str(shared) for item in filters) == 1
                shared.write_text('||shared-refresh-regression.example^\n')
                api('/filtering/refresh', {'whitelist': False, 'force': True})
                wait_until(lambda: blocked('shared-refresh-regression.example') and not blocked(shared_domains[1]))
                assert blocked('custom-regression.example'), 'shared refresh removed a personal rule'
                assert blocked('native-regression.example'), 'shared refresh removed a native rule'
                assert api(querylog_route)['enabled'] is False, 'filter refresh altered query-log preference'
                apply_personal([], [])
                wait_until(lambda: not blocked('custom-regression.example'))
                assert not any(f['url'] == str(personal) for f in api('/filtering/status')['filters'])
                assert blocked('native-regression.example') and blocked('shared-refresh-regression.example')
                apply_personal(['readded-personal.example'], [])
                wait_until(lambda: blocked('readded-personal.example'))
                # Verify the real bundled API accepts only our four editable
                # DNS fields without altering filters or query-log preferences.
                dns_before = api('/dns_info')
                keys = ('upstream_dns', 'bootstrap_dns', 'fallback_dns', 'upstream_mode')
                original_dns = {key: dns_before[key] for key in keys}
                candidate_dns = {**original_dns, 'upstream_mode': 'parallel'}
                filter_urls = [item['url'] for item in api('/filtering/status')['filters']]
                try:
                    api('/dns_config', candidate_dns)
                    assert api('/dns_info')['upstream_mode'] == 'parallel', 'DNS mode did not apply'
                    assert process.poll() is None, 'DNS settings stopped the core'
                    assert api(querylog_route)['enabled'] is False, 'DNS settings changed observation privacy'
                    assert [item['url'] for item in api('/filtering/status')['filters']] == filter_urls, 'DNS settings replaced filters'
                    api('/cache_clear', {}, expect_json=False)
                finally:
                    api('/dns_config', original_dns)
                dns_restored = api('/dns_info')
                assert all(dns_restored[key] == original_dns[key] for key in keys), 'DNS API rollback lost original settings'

                # The optional GOODBYEADS source combines unchanged @@ exceptions
                # with its DNS blocklist in one ordinary local filter.
                paired = personal.with_name('paired-regression.txt')
                paired.write_text('||paired-ad.example^\n||paired-safe.example^\n'
                    '||paired-browser.example^\n||paired-important.example^$important\n'
                    '@@||paired-safe.example^\n@@||paired-browser.example^$domain=site.example\n'
                    '@@||paired-important.example^\n')
                api('/filtering/add_url', {'name': 'Paired source regression', 'url': str(paired), 'whitelist': False}, parse_json=False)
                wait_until(lambda: blocked('paired-ad.example'))
                safe = api('/filtering/check_host?name=paired-safe.example')
                assert safe['reason'] == 'NotFilteredWhiteList', safe
                assert blocked('paired-browser.example'), 'unsupported browser modifier widened an exception'
                assert blocked('paired-important.example'), 'ordinary exception incorrectly overrode important block'
                apply_personal(['readded-personal.example'], ['paired-ad.example'])
                wait_until(lambda: not blocked('paired-ad.example'))
                api('/filtering/remove_url', {'url': str(paired), 'whitelist': False}, parse_json=False)
                wait_until(lambda: not blocked('paired-browser.example'))
                assert blocked('readded-personal.example') and blocked('native-regression.example')
            finally:
                process.terminate()
                try:
                    process.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait()
    print('Native core: reverse DNS defaults, personal rules, DNS configuration API preservation, paired subscription exceptions and memory-only observation parsing passed.')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--engine', type=Path, required=True)
    parser.add_argument('--bootstrap', type=Path, required=True)
    parser.add_argument('--previous-engine', type=Path)
    args = parser.parse_args()
    exercise(args.engine.resolve(), args.bootstrap.resolve(), args.previous_engine.resolve() if args.previous_engine else None)
