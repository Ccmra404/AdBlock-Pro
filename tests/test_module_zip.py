import importlib.util
import io
from pathlib import Path
import struct
import tempfile
import unittest
import zipfile

spec = importlib.util.spec_from_file_location(
    'validator', Path(__file__).resolve().parents[1] / 'tools/validate_module_zip.py')
validator = importlib.util.module_from_spec(spec)
spec.loader.exec_module(validator)
VERSION = 'v0.13.0-rc.3-dev.abcdef0'


class ModuleZipTests(unittest.TestCase):
    def fixture(self, extra=None, missing='', arm=True, version=VERSION, corrupt_ca=False, corrupt_dex=False,
                companion_apk=None,
                update_url='https://github.com/Ccmra404/AdBlock-Pro/releases/latest/download/update.json'):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        target = Path(folder.name) / 'candidate.zip'
        with zipfile.ZipFile(target, 'w') as archive:
            for name in sorted(validator.REQUIRED - {missing}):
                info = zipfile.ZipInfo(name)
                info.external_attr = 0o100755 << 16
                data = b'fixture'
                if name == 'module.prop':
                    props = f'id=bindhosts_personal\nversion={version}\nversionCode=45\n'
                    if update_url is not None:
                        props += 'updateJson=' + update_url + '\n'
                    data = props.encode()
                if name == 'certs/cacert.pem':
                    data = b'broken' if corrupt_ca else (Path(__file__).resolve().parents[1] / name).read_bytes()
                if name == 'bin/adblock-apps.dex' and not corrupt_dex:
                    data = bytearray(112)
                    data[:8] = b'dex\n038\0'
                    struct.pack_into('<II', data, 32, len(data), 112)
                if name in ['bin/abp-dns', 'bin/adblock-bootstrap', 'bin/curl', 'bin/adblock-ai']:
                    data = bytearray(64)
                    data[:6] = b'\x7fELF\x02\x01'
                    struct.pack_into('<H', data, 18, 183 if arm else 62)
                archive.writestr(info, data)
            if extra:
                archive.writestr(extra, b'fixture-only')
            if companion_apk is not None:
                archive.writestr('AdBlock-Pro.apk', companion_apk)
        return target

    def test_companion_apk_is_optional_unless_the_release_requires_it(self):
        validator.validate(self.fixture(), VERSION, 45)
        with self.assertRaisesRegex(ValueError, 'missing the bundled companion APK'):
            validator.validate(self.fixture(), VERSION, 45, require_companion_apk=True)

    def test_bundled_companion_apk_must_be_a_signed_zip(self):
        unsigned = self.companion(sign=True, signed_block=False)
        with self.assertRaisesRegex(ValueError, 'not signed'):
            validator.validate(self.fixture(companion_apk=unsigned), VERSION, 45, require_companion_apk=True)
        unreadable = b'not a zip' + b'APK Sig Block 42'
        with self.assertRaisesRegex(ValueError, 'not a readable ZIP'):
            validator.validate(self.fixture(companion_apk=unreadable), VERSION, 45, require_companion_apk=True)
        validator.validate(self.fixture(companion_apk=self.companion()), VERSION, 45, require_companion_apk=True)

    @staticmethod
    def companion(sign=True, signed_block=True):
        buffer = io.BytesIO()
        with zipfile.ZipFile(buffer, 'w') as apk:
            apk.writestr('AndroidManifest.xml', b'manifest')
            if sign:
                apk.writestr('classes.dex', b'dex\n038\0')
        blob = buffer.getvalue()
        return blob + (b'\0' * 8 + b'APK Sig Block 42') if signed_block else blob

    def test_complete_arm64_candidate(self):
        validator.validate(self.fixture(), VERSION, 45, require_combined_helper=True)

    def test_new_package_rejects_duplicate_ai_binary(self):
        with self.assertRaisesRegex(ValueError, "legacy AI helper"):
            validator.validate(self.fixture(extra='bin/adblock-ai'), VERSION, 45, require_combined_helper=True)

    def test_nonstandard_zip_compression_is_rejected(self):
        target = self.fixture()
        with zipfile.ZipFile(target, 'a') as archive:
            archive.writestr('extra.txt', b'payload', compress_type=zipfile.ZIP_BZIP2)
        with self.assertRaisesRegex(ValueError, 'unsupported ZIP compression'):
            validator.validate(target, VERSION, 45)

    def test_missing_or_invalid_application_label_helper_is_rejected(self):
        with self.assertRaisesRegex(ValueError, 'missing installer'):
            validator.validate(self.fixture(missing='bin/adblock-apps.dex'), VERSION, 45)
        with self.assertRaisesRegex(ValueError, 'DEX helper'):
            validator.validate(self.fixture(corrupt_dex=True), VERSION, 45)

    def test_credentials_and_unsafe_paths_are_rejected(self):
        for name in ['admin.auth', 'bin/AdGuardHome.yaml', 'abp-dns.json', 'config/api.auth', '../other', 'ai/config.json', 'private/ai/jobs/123/result.json']:
            with self.subTest(name=name), self.assertRaises(ValueError):
                validator.validate(self.fixture(extra=name), VERSION, 45)

    def test_missing_combined_helper_or_ai_license_is_rejected(self):
        for name in ['bin/adblock-bootstrap', 'licenses/go-openai-Apache-2.0.txt']:
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, 'missing installer'):
                validator.validate(self.fixture(missing=name), VERSION, 45)

    def test_missing_compat_layer_is_rejected(self):
        for name in ['scripts/compat.sh', 'scripts/network-diagnostics.sh']:
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, 'missing installer'):
                validator.validate(self.fixture(missing=name), VERSION, 45)

    def test_debug_interface_is_included_in_installable_archives(self):
        with self.assertRaisesRegex(ValueError, 'missing installer'):
            validator.validate(self.fixture(missing='scripts/adb-debug.sh'), VERSION, 45)

    def test_missing_upstream_notices_are_rejected(self):
        for name in ['THIRD_PARTY_NOTICES.md', 'licenses/AWAvenue-GPL-3.0.txt',
                     'licenses/curl-COPYING.txt', 'licenses/openssl-LICENSE.txt', 'licenses/cacert-MPL-2.0.txt',
                     'licenses/go-BSD-3-Clause.txt', 'licenses/go-crypto-BSD-3-Clause.txt']:
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, 'missing installer'):
                validator.validate(self.fixture(missing=name), VERSION, 45)

    def test_missing_or_modified_ca_bundle_is_rejected(self):
        with self.assertRaisesRegex(ValueError, 'missing installer'):
            validator.validate(self.fixture(missing='certs/cacert.pem'), VERSION, 45)
        with self.assertRaisesRegex(ValueError, 'certificate bundle checksum'):
            validator.validate(self.fixture(corrupt_ca=True), VERSION, 45)

    def test_missing_or_unexpected_update_endpoint_is_rejected(self):
        for url in [None, 'http://example.org/update.json', 'https://example.org/update.json']:
            with self.subTest(url=url), self.assertRaisesRegex(ValueError, 'Root-manager update URL'):
                validator.validate(self.fixture(update_url=url), VERSION, 45)

    def test_wrong_cpu_or_unmarked_test_version_is_rejected(self):
        for options in [{'arm': False}, {'version': 'v0.13.0-rc.3'}]:
            with self.subTest(options=options), self.assertRaises(ValueError):
                validator.validate(self.fixture(**options), VERSION, 45)
