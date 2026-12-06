#!/usr/bin/env python3
"""Check that every CURRENT stored-file reference of a restored database exists in the backup bucket.

Inputs (both stay in an access-controlled temporary folder and are deleted after):
  --references  output of backup_references.sql: "<schema>.<table>.<column><TAB><value>" per line
  --bucket-keys `rclone lsf -R --files-only BACKUP:<bucket>` output: one object key per line

Prints COUNTS ONLY, never a key, a value or a file name (they can carry a patient's words).

Each owning column resolves its value to ONE canonical storage key, the way the application
does (FileUploadService.keyOfStoredReference, PatientPhotoServiceImpl.keyOf), and the key must
be in the listing exactly. No basename or fuzzy matching.

  * "uploads" columns store "/uploads/<subdir>/<name>" (or a URL ending so): key = "<subdir>/<name>".
  * clinical.patients.photo_file_path stores the bare file name: key = "patient-photos/<name>".
  * support.upload_records.storage_key is the upload LEDGER: it keeps rows for objects the
    application deleted on purpose (a replaced patient photo, for example), so it is reported
    as a diagnostic and never fails the check.
  * A storage column not in OWNING_COLUMNS is UNMAPPED: its references cannot be checked until
    the map is extended (from the code that writes and reads it), so the result is UNVERIFIED.

Exit status: 0 PASS (no missing, nothing unmapped); 1 FAIL (missing, unresolvable or unusable
input); 2 UNVERIFIED (references in unmapped columns, and nothing missing).
"""
import argparse
from collections import Counter, defaultdict
from pathlib import Path
import sys

UPLOADS = 'uploads'
BARE_NAME = 'bare-name'

# Owning record column -> (form, storage subdirectory). Keep in step with the code that
# writes and reads each column; a new storage column must be added here.
OWNING_COLUMNS = {
    'support.chat_attachments.storage_key': (UPLOADS, 'chat-attachments'),
    'clinical.imaging_study_images.storage_key': (UPLOADS, 'imaging-images'),
    'clinical.patient_uploaded_documents.file_path': (UPLOADS, 'patient-documents'),
    'clinical.patient_chart_attachments.storage_key': (UPLOADS, 'chart-attachments'),
    'public.referral_attachments.storage_key': (UPLOADS, 'referral-attachments'),
    'clinical.patients.photo_file_path': (BARE_NAME, 'patient-photos'),
}
LEDGER_COLUMNS = {'support.upload_records.storage_key'}


def valid_key(key):
    """The same rules as StorageKeys.requireValid: relative, no '..', no backslash, no ':'."""
    if not key or key.startswith('/') or '\\' in key or ':' in key:
        return False
    return all(part not in ('', '.', '..') for part in key.split('/'))


def canonical_key(column, value):
    """The one storage key a reference resolves to, or None when it cannot resolve."""
    form, subdirectory = OWNING_COLUMNS[column]
    value = value.strip()
    if form == BARE_NAME:
        key = None if '/' in value else subdirectory + '/' + value
    else:
        marker = '/uploads/' + subdirectory + '/'
        index = value.find(marker)
        key = None if index < 0 else subdirectory + '/' + value[index + len(marker):]
    return key if key and valid_key(key) else None


def check(reference_lines, bucket_lines):
    keys = {line.rstrip('\r\n') for line in bucket_lines}
    keys.discard('')
    keys = {key for key in keys if not key.endswith('/')}
    owning = defaultdict(Counter)
    ledger = Counter()
    unmapped = defaultdict(Counter)
    malformed = 0
    for line in reference_lines:
        line = line.rstrip('\r\n')
        if not line:
            continue
        column, sep, value = line.partition('\t')
        if not sep or not column or not value.strip():
            malformed += 1
            continue
        if column in LEDGER_COLUMNS:
            ledger['entries'] += 1
            ledger['present' if value.strip() in keys else 'absent'] += 1
            continue
        if column not in OWNING_COLUMNS:
            unmapped[column]['referenced'] += 1
            continue
        stats = owning[column]
        stats['referenced'] += 1
        key = canonical_key(column, value)
        if key is None:
            stats['unresolvable'] += 1
        elif key in keys:
            stats['present'] += 1
        else:
            stats['missing'] += 1
    return owning, ledger, unmapped, malformed, len(keys)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--references', type=Path, required=True)
    parser.add_argument('--bucket-keys', type=Path, required=True)
    args = parser.parse_args(argv)

    with args.references.open(encoding='utf-8') as refs, args.bucket_keys.open(encoding='utf-8') as listing:
        owning, ledger, unmapped, malformed, bucket_objects = check(refs, listing)

    total = Counter()
    print('owning column\treferenced\tpresent\tmissing\tunresolvable')
    for column in sorted(owning):
        stats = owning[column]
        total.update(stats)
        print(f"{column}\t{stats['referenced']}\t{stats['present']}\t{stats['missing']}\t{stats['unresolvable']}")
    print(f"TOTAL\t{total['referenced']}\t{total['present']}\t{total['missing']}\t{total['unresolvable']}")
    print(f"diagnostic, upload ledger (deleted-on-purpose objects stay listed): {ledger['entries']} entries, "
          f"{ledger['present']} in backup, {ledger['absent']} not in backup")
    for column in sorted(unmapped):
        print(f"UNMAPPED\t{column}\t{unmapped[column]['referenced']}")
    print(f'bucket objects listed: {bucket_objects}; unusable reference lines: {malformed}')

    if bucket_objects == 0 or malformed or total['missing'] or total['unresolvable']:
        print('RESULT: FAIL (missing or unresolvable references, unusable input or empty listing)')
        return 1
    if unmapped:
        print('RESULT: UNVERIFIED (references in columns the map does not cover; extend OWNING_COLUMNS)')
        return 2
    print('RESULT: PASS (every current reference resolves to a key present in the backup)')
    return 0


if __name__ == '__main__':
    sys.exit(main())
