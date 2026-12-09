#!/usr/bin/env python3
"""Validate rules/catalog.json schema, IDs, URLs, and field constraints."""
import json
from pathlib import Path
import re
import sys

from check_source_registry import valid_url

ROOT = Path(__file__).resolve().parents[1]
CATALOG_PATH = ROOT / 'rules' / 'catalog.json'
ID_PATTERN = re.compile(r'^[a-z0-9][a-z0-9-]{0,31}\Z')
ALLOWED_LIST_TYPES = {'block'}
ALLOWED_FORMATS = {'adblock-dns', 'domain-list'}


def validate_catalog(data):
    if not isinstance(data, dict):
        raise ValueError('catalog must be a JSON object')
    if data.get('schemaVersion') != 1:
        raise ValueError('schemaVersion must be 1')
    revision = data.get('revision')
    if not isinstance(revision, int) or isinstance(revision, bool) or revision <= 0:
        raise ValueError('revision must be a positive integer')
    items = data.get('items')
    if not isinstance(items, list) or not items or len(items) > 64:
        raise ValueError('items must be a non-empty list of at most 64 entries')
    seen_ids = set()
    seen_urls = set()
    for item in items:
        if not isinstance(item, dict):
            raise ValueError('catalog item must be an object')
        item_id = item.get('id')
        if not isinstance(item_id, str) or not ID_PATTERN.fullmatch(item_id):
            raise ValueError(f'invalid catalog id: {item_id!r}')
        if item_id in seen_ids:
            raise ValueError(f'duplicate catalog id: {item_id}')
        seen_ids.add(item_id)
        for field in ('name', 'category', 'description', 'format', 'source'):
            val = item.get(field)
            if not isinstance(val, str) or not val.strip() or len(val) > 256:
                raise ValueError(f'invalid {field} on {item_id}')
        if item.get('listType') not in ALLOWED_LIST_TYPES:
            raise ValueError(f'invalid listType on {item_id}')
        if item.get('format') not in ALLOWED_FORMATS:
            raise ValueError(f'invalid format on {item_id}')
        url = item.get('url')
        if not isinstance(url, str):
            raise ValueError(f'invalid url on {item_id}')
        if url in seen_urls:
            raise ValueError(f'duplicate url on {item_id}')
        seen_urls.add(url)
        if item.get('special') == 'shared':
            if url != 'shared':
                raise ValueError('shared catalog entry must use url "shared"')
        elif not valid_url(url):
            raise ValueError(f'invalid HTTPS url on {item_id}: {url}')
        for note_field in ('companionNote', 'overlapNote'):
            note = item.get(note_field)
            if note is not None and (not isinstance(note, str) or not note.strip() or len(note) > 256):
                raise ValueError(f'invalid {note_field} on {item_id}')
    return data


def main():
    raw = CATALOG_PATH.read_bytes()
    if len(raw) > 65536:
        raise ValueError('catalog.json exceeds 64 KiB')
    data = json.loads(raw.decode('utf-8'))
    validate_catalog(data)
    print(f'[+] Validated {CATALOG_PATH.relative_to(ROOT)} (revision={data["revision"]}, items={len(data["items"])})')


if __name__ == '__main__':
    try:
        main()
    except Exception as exc:
        print(f'[!] {exc}', file=sys.stderr)
        sys.exit(1)
