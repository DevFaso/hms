#!/usr/bin/env python3
"""Check that every stored-file reference of a restored database exists in the backup bucket.

Inputs (both stay in an access-controlled temporary folder and are deleted after):
  --references  output of backup_references.sql: "<schema>.<table>.<column><TAB><value>" per line
  --bucket-keys `rclone lsf -R --files-only BACKUP:<bucket>` output: one object key per line

Prints COUNTS ONLY, per column and in total: referenced, present, missing, external.
Never prints a key, a value or a file name (they can carry a patient's words).

Matching, per reference value:
  1. exact key, after removing a leading '/' and a leading upload-root prefix
     ('/data/uploads/', 'uploads/');
  2. otherwise the last path segment, when exactly one bucket key ends with it (columns such
     as photo_file_path store the bare file name; the key adds a folder prefix).
A value starting with http:// or https:// is EXTERNAL: not a bucket file, reported apart.

Exit status: 0 when nothing is missing; 1 when anything is missing or an input is unusable.
"""
import argparse
from collections import Counter, defaultdict
from pathlib import Path
import sys

UPLOAD_ROOT_PREFIXES = ('data/uploads/', 'uploads/')


def candidates(value):
    key = value.strip().lstrip('/')
    found = [key]
    for prefix in UPLOAD_ROOT_PREFIXES:
        if key.startswith(prefix):
            found.append(key[len(prefix):])
    return found


def check(reference_lines, bucket_lines):
    keys = {line.rstrip('\r\n') for line in bucket_lines if line.strip()}
    keys = {key for key in keys if not key.endswith('/')}
    by_name = Counter(key.rsplit('/', 1)[-1] for key in keys)

    per_column = defaultdict(Counter)
    malformed = 0
    for line in reference_lines:
        line = line.rstrip('\r\n')
        if not line:
            continue
        column, sep, value = line.partition('\t')
        if not sep or not column or not value.strip():
            malformed += 1
            continue
        stats = per_column[column]
        stats['referenced'] += 1
        if value.strip().lower().startswith(('http://', 'https://')):
            stats['external'] += 1
            continue
        options = candidates(value)
        if any(option in keys for option in options):
            stats['present'] += 1
            continue
        name = options[0].rsplit('/', 1)[-1]
        if name and by_name.get(name) == 1:
            stats['present_by_name'] += 1
            continue
        stats['missing'] += 1
    return per_column, malformed, len(keys)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--references', type=Path, required=True)
    parser.add_argument('--bucket-keys', type=Path, required=True)
    args = parser.parse_args(argv)

    with args.references.open(encoding='utf-8') as refs, args.bucket_keys.open(encoding='utf-8') as listing:
        per_column, malformed, bucket_objects = check(refs, listing)

    total = Counter()
    print('column\treferenced\tpresent\tpresent_by_name\tmissing\texternal')
    for column in sorted(per_column):
        stats = per_column[column]
        total.update(stats)
        print(f"{column}\t{stats['referenced']}\t{stats['present']}\t{stats['present_by_name']}\t{stats['missing']}\t{stats['external']}")
    print(f"TOTAL\t{total['referenced']}\t{total['present']}\t{total['present_by_name']}\t{total['missing']}\t{total['external']}")
    print(f'bucket objects listed: {bucket_objects}; unusable reference lines: {malformed}')

    if bucket_objects == 0 or malformed or total['missing']:
        print('RESULT: FAIL (missing references, unusable input or empty listing)')
        return 1
    print('RESULT: PASS (every bucket reference is present in the backup; external references are listed apart)')
    return 0


if __name__ == '__main__':
    sys.exit(main())
