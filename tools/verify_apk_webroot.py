#!/usr/bin/env python3
"""Verify that a companion APK's bundled assets/ exactly match repo webroot/."""
import argparse
import hashlib
from pathlib import Path
import sys
import zipfile

ASSETS_PREFIX = 'assets/'
# AGP 8.x packages ART baseline profiles from AndroidX dependencies under
# assets/dexopt/; they are build-system artifacts, not WebUI files.
ALLOWED_NON_WEBROOT_ASSETS = frozenset({
    'dexopt/baseline.prof',
    'dexopt/baseline.profm',
})


class VerificationError(Exception):
    pass


def webroot_digests(root):
    """Return webroot-relative POSIX path -> SHA-256 hex digest for every file."""
    root = Path(root)
    if not root.is_dir():
        raise VerificationError(f'webroot directory not found: {root}')
    digests = {}
    for path in sorted(root.rglob('*')):
        if not path.is_file():
            continue
        relative = path.relative_to(root).as_posix()
        digests[relative] = hashlib.sha256(path.read_bytes()).hexdigest()
    if not digests:
        raise VerificationError(f'webroot directory contains no files: {root}')
    return digests


def apk_asset_digests(apk_path):
    """Return APK assets-relative path -> SHA-256 hex digest of uncompressed bytes."""
    apk_path = Path(apk_path)
    if not apk_path.is_file():
        raise VerificationError(f'APK not found: {apk_path}')
    digests = {}
    try:
        with zipfile.ZipFile(apk_path) as archive:
            for info in archive.infolist():
                name = info.filename
                if not name.startswith(ASSETS_PREFIX) or name.endswith('/'):
                    continue
                relative = name[len(ASSETS_PREFIX):]
                if not relative or relative in ALLOWED_NON_WEBROOT_ASSETS:
                    continue
                if relative in digests:
                    raise VerificationError(f'duplicate APK asset entry: assets/{relative}')
                digest = hashlib.sha256()
                with archive.open(info) as handle:
                    for chunk in iter(lambda: handle.read(65536), b''):
                        digest.update(chunk)
                digests[relative] = digest.hexdigest()
    except zipfile.BadZipFile as error:
        raise VerificationError(f'not a readable APK/ZIP: {apk_path}') from error
    return digests


def verify(apk_path, webroot):
    expected = webroot_digests(webroot)
    actual = apk_asset_digests(apk_path)
    missing = sorted(set(expected) - set(actual))
    extra = sorted(set(actual) - set(expected))
    changed = sorted(
        name for name in set(expected) & set(actual) if expected[name] != actual[name]
    )
    problems = []
    if missing:
        problems.append('missing from APK assets/: ' + ', '.join(missing))
    if extra:
        problems.append('unexpected files in APK assets/: ' + ', '.join(extra))
    if changed:
        problems.append('content mismatch (SHA-256 differs): ' + ', '.join(changed))
    if problems:
        raise VerificationError('; '.join(problems))
    return len(expected)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk', type=Path, help='built companion APK')
    parser.add_argument('webroot', type=Path, help='repository webroot directory')
    args = parser.parse_args(argv)
    try:
        count = verify(args.apk, args.webroot)
    except VerificationError as error:
        print(f'APK webroot verification failed: {error}', file=sys.stderr)
        return 1
    print(f'APK assets/ matches webroot/ ({count} files, SHA-256 verified).')
    return 0


if __name__ == '__main__':
    sys.exit(main())
