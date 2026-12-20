"""Deterministic draft-publication regressions; never contacts GitHub or runs a build."""
import hashlib
import importlib.util
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
SPEC = importlib.util.spec_from_file_location('afei_release', ROOT / 'release.py')
RELEASE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(RELEASE)
HEAD = 'a' * 40
TAG = 'v1.00'
DRAFT_ID = 123


def draft(**changes):
    result = {'id': DRAFT_ID, 'tag_name': TAG, 'target_commitish': HEAD,
              'draft': True, 'prerelease': False, 'assets': []}
    result.update(changes)
    return result


class ReleaseTest(unittest.TestCase):
    def test_draft_listing_not_tag_endpoint(self):
        def answer(endpoint):
            self.assertIn('/releases?per_page=100&page=1', endpoint)
            return [draft()]
        with patch.object(RELEASE, 'api', side_effect=answer):
            with self.assertRaises(RuntimeError):
                RELEASE.require_new_tag(TAG)

    def test_listing_paginates(self):
        first = [draft(id=i, tag_name='v0.' + str(i)) for i in range(100)]
        with patch.object(RELEASE, 'api', side_effect=[first, [draft()]]) as request:
            self.assertEqual(RELEASE.release_by_tag(TAG)['id'], DRAFT_ID)
            self.assertEqual(request.call_count, 2)

    def test_ambiguous_tag_rejected(self):
        with patch.object(RELEASE, 'api', return_value=[draft(), draft(id=456)]):
            with self.assertRaises(RuntimeError):
                RELEASE.release_by_tag(TAG)

    def test_created_draft_resolved_by_list_and_id(self):
        with patch.object(RELEASE, 'run') as command, patch.object(RELEASE, 'api', side_effect=[[draft()], draft()]):
            self.assertEqual(RELEASE.create_draft('1.00', TAG, HEAD), DRAFT_ID)
            self.assertIn('--draft', command.call_args.args)
            self.assertIn(HEAD, command.call_args.args)

    def test_missing_created_draft_stops(self):
        with patch.object(RELEASE, 'run'), patch.object(RELEASE, 'api', return_value=[]):
            with self.assertRaises(RuntimeError):
                RELEASE.create_draft('1.00', TAG, HEAD)

    def test_wrong_target_rejected(self):
        with patch.object(RELEASE, 'api', return_value=draft(target_commitish='b' * 40)):
            with self.assertRaises(RuntimeError):
                RELEASE.require_draft(DRAFT_ID, TAG, HEAD)

    def test_published_release_rejected(self):
        with patch.object(RELEASE, 'api', return_value=draft(draft=False)):
            with self.assertRaises(RuntimeError):
                RELEASE.require_draft(DRAFT_ID, TAG, HEAD)

    def test_prerelease_rejected(self):
        with patch.object(RELEASE, 'api', return_value=draft(prerelease=True)):
            with self.assertRaises(RuntimeError):
                RELEASE.require_draft(DRAFT_ID, TAG, HEAD)

    def test_wrong_tag_rejected(self):
        with patch.object(RELEASE, 'api', return_value=draft(tag_name='v1.01')):
            with self.assertRaises(RuntimeError):
                RELEASE.require_draft(DRAFT_ID, TAG, HEAD)

    def test_invalid_id_never_queries(self):
        with patch.object(RELEASE, 'api') as request:
            with self.assertRaises(ValueError):
                RELEASE.require_draft(0, TAG, HEAD)
            request.assert_not_called()

    def test_empty_assets_upload_once(self):
        with patch.object(RELEASE, 'require_draft', return_value=draft()), \
                patch.object(RELEASE, 'upload_assets') as upload, patch.object(RELEASE, 'verify_assets') as verify:
            RELEASE.upload_empty_draft(DRAFT_ID, TAG, HEAD, 3, 'hash')
            upload.assert_called_once_with(TAG)
            verify.assert_called_once_with(DRAFT_ID, 3, 'hash')

    def test_existing_assets_are_never_uploaded_over(self):
        with patch.object(RELEASE, 'require_draft', return_value=draft(assets=[{'name': 'existing'}])), \
                patch.object(RELEASE, 'upload_assets') as upload, \
                patch.object(RELEASE, 'verify_assets') as verify:
            with self.assertRaises(RuntimeError):
                RELEASE.upload_empty_draft(DRAFT_ID, TAG, HEAD, 3, 'hash')
            upload.assert_not_called()
            verify.assert_not_called()

    def test_asset_matching_and_partial_failure(self):
        with tempfile.TemporaryDirectory() as folder:
            metadata = Path(folder) / 'update.properties'
            metadata.write_bytes(b'meta')
            digest = hashlib.sha256(b'apk').hexdigest()
            assets = [{'name': 'afei-detector.apk', 'state': 'uploaded', 'size': 3, 'digest': 'sha256:' + digest},
                      {'name': 'update.properties', 'state': 'uploaded', 'size': 4,
                       'digest': 'sha256:' + hashlib.sha256(b'meta').hexdigest()}]
            with patch.object(RELEASE, 'METADATA', metadata), patch.object(RELEASE, 'api', return_value=draft(assets=assets)):
                RELEASE.verify_assets(DRAFT_ID, 3, digest)
                assets[0]['size'] = 2
                with self.assertRaises(RuntimeError):
                    RELEASE.verify_assets(DRAFT_ID, 3, digest)
                assets.pop()
                with self.assertRaises(RuntimeError):
                    RELEASE.verify_assets(DRAFT_ID, 3, digest)

    def test_wrong_resume_id_stops_before_build(self):
        with patch.object(RELEASE, 'source_head', return_value=HEAD), \
                patch.object(RELEASE, 'release_by_tag', return_value=draft(id=456)), \
                patch.object(RELEASE.subprocess, 'run') as process:
            with self.assertRaises(RuntimeError):
                RELEASE.publish('1.00', 4, TAG, DRAFT_ID)
            process.assert_not_called()

    def test_nonempty_resume_stops_before_build(self):
        with patch.object(RELEASE, 'source_head', return_value=HEAD), \
                patch.object(RELEASE, 'release_by_tag', return_value=draft()), \
                patch.object(RELEASE, 'require_draft', return_value=draft(assets=[{'name': 'existing'}])), \
                patch.object(RELEASE.subprocess, 'run') as process:
            with self.assertRaises(RuntimeError):
                RELEASE.publish('1.00', 4, TAG, DRAFT_ID)
            process.assert_not_called()


if __name__ == '__main__':
    unittest.main()
