#!/usr/bin/env python3
"""Validate a candidate installer without executing it or reading device data."""
import argparse
import hashlib
from pathlib import Path
import re
import ssl
import struct
import zipfile

REQUIRED = {
    'module.prop', 'customize.sh', 'post-fs-data.sh', 'service.sh', 'uninstall.sh', 'action.sh',
    'bindhosts.sh', 'webui-config.sh', 'webui-job.sh', 'settings.conf',
    'config-blacklist.txt', 'config-whitelist.txt', 'webroot/index.html',
    'webroot/app.js', 'webroot/kernelsu.js', 'scripts/compat.sh',
    'scripts/tool.sh', 'scripts/base.sh', 'scripts/iptables.sh', 'scripts/adb-debug.sh',
    'scripts/rule-store.sh', 'scripts/source-registry.sh', 'scripts/factory-reset.sh', 'scripts/config-backup.sh',
    'scripts/preflight-dns-config.sh',
    'rules/shared-app-domains.txt', 'rules/source-registry.tsv', 'rules/catalog.json',
    'scripts/footprint.sh', 'scripts/memory.sh', 'scripts/detach.sh', 'scripts/network-diagnostics.sh',
    'META-INF/com/google/android/update-binary',
    'bin/abp-dns', 'bin/adblock-bootstrap',
    'bin/curl', 'bin/adblock-apps.dex', 'certs/cacert.pem',
    'bin/data/filters/10007.txt', 'bin/data/filters/1791638912.txt',
    'LICENSE', 'THIRD_PARTY_NOTICES.md', 'licenses/AWAvenue-GPL-3.0.txt',
    'licenses/curl-COPYING.txt', 'licenses/openssl-LICENSE.txt', 'licenses/cacert-MPL-2.0.txt',
    'licenses/go-openai-Apache-2.0.txt',
    'licenses/go-BSD-3-Clause.txt', 'licenses/go-crypto-BSD-3-Clause.txt',
}
CA_SHA256 = 'a41b5d356aea97a529fe27e0f7316d2f9d946d75927476cf9cf1b90637d00505'


def validate(path, version, version_code, require_combined_helper=False):
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        if any(item.compress_type not in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED) for item in archive.infolist()):
            raise ValueError("unsupported ZIP compression")
        if len(names) != len(set(names)):
            raise ValueError('duplicate ZIP entries')
        for name in names:
            parts = name.split('/')
            if name.startswith('/') or '..' in parts or '\\' in name:
                raise ValueError('unsafe ZIP path')
            if re.search(r'(^|/)(admin\.auth|AdGuardHome\.yaml|abp-dns\.json|[^/]+\.auth)$', name):
                raise ValueError('private credentials/configuration in ZIP')
            if 'ai' in parts[:-1]:
                raise ValueError('private AI configuration/results in ZIP')
        if not REQUIRED.issubset(names):
            raise ValueError('missing installer files: ' + ', '.join(sorted(REQUIRED - set(names))))
        if archive.testzip() is not None:
            raise ValueError('corrupt ZIP entry')
        dex = archive.read('bin/adblock-apps.dex')
        if (len(dex) < 112 or dex[:4] != b'dex\n' or dex[4:7] not in (b'035', b'037', b'038', b'039', b'040')
                or dex[7] != 0 or struct.unpack_from('<II', dex, 32) != (len(dex), 112)):
            raise ValueError('invalid application label DEX helper')
        ca_data = archive.read('certs/cacert.pem')
        if hashlib.sha256(ca_data).hexdigest() != CA_SHA256:
            raise ValueError('incorrect CA certificate bundle checksum')
        # Loading the PEM proves the package contains usable roots, not just a file.
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        pem = b'\n'.join(re.findall(rb'-----BEGIN CERTIFICATE-----.*?-----END CERTIFICATE-----', ca_data, re.S))
        context.load_verify_locations(cadata=pem.decode('ascii'))
        if not context.cert_store_stats()['x509_ca']:
            raise ValueError('empty CA certificate store')
        props = dict(line.split('=', 1) for line in archive.read('module.prop').decode().splitlines() if '=' in line)
        if props.get('id') != 'bindhosts_personal':
            raise ValueError('module identity changed')
        if props.get('version') != version or props.get('versionCode') != str(version_code):
            raise ValueError('incorrect candidate version metadata')
        if props.get('updateJson') != 'https://github.com/Ccmra404/AdBlock-Pro/releases/latest/download/update.json':
            raise ValueError('incorrect Root-manager update URL')
        binaries = ['bin/abp-dns', 'bin/adblock-bootstrap', 'bin/curl']
        # The debug workflow can repackage a previous release.
        if 'bin/adblock-ai' in names:
            if require_combined_helper:
                raise ValueError('new installer includes the legacy AI helper')
            binaries.append('bin/adblock-ai')
        for name in binaries:
            with archive.open(name) as binary:
                header = binary.read(64)
            if len(header) < 64 or header[:6] != b'\x7fELF\x02\x01' or struct.unpack_from('<H', header, 18)[0] != 183:
                raise ValueError('not an ARM64 ELF: ' + name)
            if not (archive.getinfo(name).external_attr >> 16) & 0o111:
                raise ValueError('binary lacks execute permission: ' + name)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('path', type=Path)
    parser.add_argument('--version', required=True)
    parser.add_argument('--version-code', required=True)
    parser.add_argument('--require-combined-helper', action='store_true')
    args = parser.parse_args()
    validate(args.path, args.version, args.version_code, args.require_combined_helper)
    print('Installer ZIP integrity, ARM64, metadata and credential checks passed.')


if __name__ == '__main__':
    main()
