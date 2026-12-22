"""Security regression checks. Git repositories exist ONLY inside disposable test directories."""
import contextlib
import io
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
import publication_audit as audit

class PublicationAuditTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix='aio-audit-test-')
        self.original = audit.ROOT
        self.root = Path(self.temp.name) / 'workspace'
        self.root.mkdir()
        shutil.copyfile(self.original / '.gitignore', self.root / '.gitignore')
        audit.ROOT = self.root
        self.output = Path(self.temp.name) / 'results'

    def tearDown(self):
        audit.ROOT = self.original
        self.temp.cleanup()

    def scan(self):
        with contextlib.redirect_stdout(io.StringIO()):
            ok = audit.run_audit(self.output)
        return ok, json.loads((self.output / 'publication-audit.json').read_text())

    def test_known_private_value_in_public_document_is_rejected_without_echo(self):
        fixture = 'synthetic-audit-value-1234567890'
        (self.root / '.env').write_text('APP_SECRET=' + fixture)
        (self.root / 'README.md').write_text('accidental copy: ' + fixture)
        ok, data = self.scan()
        self.assertFalse(ok)
        self.assertTrue(any(x['rule'] == 'known-private-value' for x in data['findings']))
        self.assertNotIn(fixture, json.dumps(data))

    def test_official_provider_keys_are_detected_without_echo(self):
        for key in ['fred-key', 'naver-id', 'naver-key', 'ecos-key']:
            with self.subTest(key=key):
                fixture = 'synthetic-provider-credential-123456'
                (self.root / 'application-local-insights.properties').write_text('insights.' + key + '=' + fixture)
                (self.root / 'README.md').write_text('accidental copy: ' + fixture)
                ok, data = self.scan()
                self.assertFalse(ok)
                self.assertTrue(any(x['rule'] == 'known-private-value' for x in data['findings']))
                self.assertNotIn(fixture, json.dumps(data))

    def test_tracked_ignored_file_is_rejected(self):
        (self.root / '.env').write_text('PRIVATE_TEST=synthetic-only')
        subprocess.run(['git', 'init', str(self.root)], check=True, capture_output=True)
        subprocess.run(['git', '-C', str(self.root), 'add', '-f', '.env'], check=True, capture_output=True)
        ok, data = self.scan()
        self.assertFalse(ok)
        self.assertTrue(any(x['rule'] == 'private-file-already-tracked' for x in data['findings']))

    def test_modified_wrapper_is_rejected(self):
        p = self.root / 'AllInOneStocks/gradle/wrapper/gradle-wrapper.jar'
        p.parent.mkdir(parents=True); p.write_bytes(b'synthetic-corrupt-wrapper')
        ok, data = self.scan()
        self.assertFalse(ok)
        self.assertTrue(any(x['rule'] == 'wrapper-checksum-mismatch' for x in data['findings']))

    def test_existing_export_directory_is_never_overwritten(self):
        target = Path(self.temp.name) / 'existing'; target.mkdir()
        with contextlib.redirect_stdout(io.StringIO()), self.assertRaises(RuntimeError):
            audit.run_audit(self.output, target)

    def test_paper_local_reports_excluded_without_local_git_metadata(self):
        for name in ['docs/PHASE05G_KIS_MAIN_PROMOTION_REPORT.md',
                     'docs/PAPER_A_MARKET_DATA_RELIABILITY_REPORT.md', 'docs/PAPER_A_CLOSEOUT_REMOTE_CI_REPORT.md', 'docs/PAPER_A_MAIN_PROMOTION_REPORT.md', 'docs/paper-a/fixture.json', 'docs/PAPER_B_INTEGRATION_REPORT.md', 'docs/paper-b/fixture.json']:
            p = self.root / name
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text('synthetic local evidence')
        p = self.root / 'docs/KIS_READONLY_RUNBOOK.md'
        p.write_text('public contract')
        ok, data = self.scan()
        self.assertTrue(ok)
        candidates = (self.output / 'public-files.txt').read_text().splitlines()
        self.assertEqual(candidates, ['.gitignore', 'docs/KIS_READONLY_RUNBOOK.md'])

if __name__ == '__main__':
    unittest.main()
