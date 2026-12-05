"""Counts-only check of restored file references against a backup bucket listing (synthetic data)."""
import contextlib
import io
from pathlib import Path
import tempfile
import unittest

import check_backup_references as checker

KEYS = ['patient-documents/a.pdf', 'patient-photos/p1_photo_x.jpg', 'imaging-images/s/1.dcm', 'dup/n.png', 'other/n.png']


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
    def test_every_reference_present_passes(self):
        status, out = run([('clinical.docs.storage_key', 'patient-documents/a.pdf'),
                           ('clinical.docs.storage_key', '/data/uploads/imaging-images/s/1.dcm'),
                           ('clinical.patients.photo_file_path', 'p1_photo_x.jpg')])
        self.assertEqual(0, status)
        self.assertIn('TOTAL\t3\t2\t1\t0\t0', out)

    def test_a_missing_reference_fails(self):
        status, out = run([('clinical.docs.storage_key', 'patient-documents/a.pdf'),
                           ('clinical.docs.storage_key', 'patient-documents/gone.pdf')])
        self.assertEqual(1, status)
        self.assertIn('TOTAL\t2\t1\t0\t1\t0', out)

    def test_an_ambiguous_bare_name_is_missing_not_guessed(self):
        status, out = run([('clinical.patients.photo_file_path', 'n.png')])
        self.assertEqual(1, status)
        self.assertIn('TOTAL\t1\t0\t0\t1\t0', out)

    def test_external_urls_are_counted_apart(self):
        status, out = run([('clinical.x.file_path', 'https://example.org/a.pdf'),
                           ('clinical.docs.storage_key', 'patient-documents/a.pdf')])
        self.assertEqual(0, status)
        self.assertIn('TOTAL\t2\t1\t0\t0\t1', out)

    def test_an_empty_listing_fails(self):
        status, _ = run([('clinical.docs.storage_key', 'patient-documents/a.pdf')], keys=[])
        self.assertEqual(1, status)

    def test_no_key_or_value_is_printed(self):
        _, out = run([('clinical.docs.storage_key', 'patient-documents/secret-name.pdf'),
                      ('clinical.docs.storage_key', 'patient-documents/a.pdf')])
        for word in ('secret-name', 'a.pdf', 'patient-documents', 'p1_photo_x'):
            self.assertNotIn(word, out)


if __name__ == '__main__':
    unittest.main()
