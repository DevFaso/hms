"""Counts-only check of restored file references against a backup bucket listing (synthetic data)."""
import contextlib
import io
from pathlib import Path
import tempfile
import unittest

import check_backup_references as checker

KEYS = ['patient-documents/a.pdf', 'patient-photos/p1_photo_x.jpg', 'imaging-images/1.png',
        'chat-attachments/c.pdf', 'other/p2_photo_y.jpg']
DOCS = 'clinical.patient_uploaded_documents.file_path'
PHOTO = 'clinical.patients.photo_file_path'
IMAGES = 'clinical.imaging_study_images.storage_key'
LEDGER = 'support.upload_records.storage_key'


def run(references, keys=KEYS):
    with tempfile.TemporaryDirectory() as folder:
        refs = Path(folder, 'refs.tsv')
        listing = Path(folder, 'keys.txt')
        refs.write_text(''.join(f'{column}\t{value}\n' for column, value in references), encoding='utf-8')
        listing.write_text(''.join(f'{key}\n' for key in keys), encoding='utf-8')
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            status = checker.main(['--references', str(refs), '--bucket-keys', str(listing)])
        return status, out.getvalue()


class CheckBackupReferencesTest(unittest.TestCase):
    def test_current_references_resolve_to_exact_canonical_keys(self):
        status, out = run([(DOCS, '/uploads/patient-documents/a.pdf'),
                           (DOCS, 'https://api.example.org/api/uploads/patient-documents/a.pdf'),
                           (IMAGES, '/uploads/imaging-images/1.png'),
                           (PHOTO, 'p1_photo_x.jpg')])
        self.assertEqual(0, status, out)
        self.assertIn('TOTAL\t4\t4\t0\t0', out)

    def test_a_missing_reference_fails(self):
        status, out = run([(DOCS, '/uploads/patient-documents/gone.pdf')])
        self.assertEqual(1, status)
        self.assertIn('TOTAL\t1\t0\t1\t0', out)

    def test_no_basename_fallback_for_a_key_in_another_folder(self):
        # The same file name exists, but under another folder than the column's prefix.
        status, out = run([(PHOTO, 'p2_photo_y.jpg'), (DOCS, '/uploads/patient-documents/1.png')])
        self.assertEqual(1, status)
        self.assertIn('TOTAL\t2\t0\t2\t0', out)

    def test_a_value_outside_the_column_prefix_is_unresolvable(self):
        status, out = run([(DOCS, '/uploads/chat-attachments/c.pdf'), (PHOTO, 'patient-photos/p1_photo_x.jpg'),
                           (DOCS, '/uploads/patient-documents/../x.pdf')])
        self.assertEqual(1, status)
        self.assertIn('TOTAL\t3\t0\t0\t3', out)

    def test_ledger_entries_of_deleted_objects_never_fail(self):
        status, out = run([(PHOTO, 'p1_photo_x.jpg'), (LEDGER, 'patient-photos/replaced_photo.jpg'),
                           (LEDGER, 'patient-photos/p1_photo_x.jpg')])
        self.assertEqual(0, status, out)
        self.assertIn('2 entries, 1 in backup, 1 not in backup', out)

    def test_unmapped_columns_make_the_result_unverified(self):
        status, out = run([(DOCS, '/uploads/patient-documents/a.pdf'),
                           ('clinical.obgyn_referrals.letter_storage_path', 'x')])
        self.assertEqual(2, status)
        self.assertIn('UNVERIFIED', out)

    def test_an_empty_listing_fails(self):
        status, _ = run([(DOCS, '/uploads/patient-documents/a.pdf')], keys=[])
        self.assertEqual(1, status)

    def test_no_key_or_value_is_printed(self):
        _, out = run([(DOCS, '/uploads/patient-documents/secret-name.pdf'), (PHOTO, 'p1_photo_x.jpg'),
                      (LEDGER, 'patient-photos/hidden.jpg')])
        for word in ('secret-name', 'p1_photo_x', 'hidden', 'a.pdf'):
            self.assertNotIn(word, out)


if __name__ == '__main__':
    unittest.main()
