#!/usr/bin/env python3
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("ci", Path(__file__).with_name("ci-release.py"))
ci = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ci)


class DraftTests(unittest.TestCase):
    def setUp(self):
        self.current = dict(ci.FLOOR, version="0.7.3", versionCode=10)
        self.tag = "v0.7.3"
        self.env = dict(GITHUB_REF="refs/tags/" + self.tag, GITHUB_REPOSITORY=ci.REPO, GITHUB_EVENT_NAME="push")
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.apk = Path(directory.name) / "anthology-0.7.3-android.apk"
        self.apk.write_bytes(b"fixture")
        self.meta = self.apk.with_suffix(".apk.json")
        self.checksum = self.apk.with_suffix(".apk.sha256")
        digest = ci.release.digest(self.apk)
        self.verified = dict(self.current, sha256=digest)
        self.meta.write_text(json.dumps(self.verified))
        self.checksum.write_text(f"{digest}  {self.apk.name}\n")
        self.paths = [self.checksum, self.meta, self.apk]
        self.draft = dict(draft=True, tag_name=self.tag, html_url="fixture",
                          assets=[dict(name=p.name, id=i) for i, p in enumerate(self.paths)])

    def test_only_matching_tag_push_can_sign(self):
        self.assertEqual(ci.validate_target(self.env, self.current), self.tag)
        for change in [dict(GITHUB_REF="refs/heads/main"), dict(GITHUB_REF="refs/tags/v1.0.0"),
                       dict(GITHUB_REPOSITORY="fork/android"), *[dict(GITHUB_EVENT_NAME=e) for e in
                       ("pull_request", "pull_request_target", "workflow_dispatch", "release")]]:
            with self.subTest(change=change), self.assertRaises(RuntimeError):
                ci.validate_target(dict(self.env, **change), self.current)

    def test_first_release_still_checks_installed_version(self):
        with self.assertRaises(RuntimeError):
            ci.validate_target(dict(self.env, GITHUB_REF="refs/tags/v0.7.2"), ci.FLOOR)

    def test_published_or_duplicate_target_rejected(self):
        for rows in [[dict(self.draft, draft=False)], [self.draft, self.draft]]:
            with patch.object(ci, "api", return_value=json.dumps([rows])), self.assertRaises(RuntimeError):
                ci.release_state(self.current, self.tag)

    def test_prior_metadata_checked_across_pages(self):
        older = dict(self.draft, draft=False, tag_name="v0.7.1")
        with patch.object(ci, "api", return_value=json.dumps([[], [older]])), patch.object(
                ci, "download", return_value=json.dumps(dict(ci.FLOOR, version="0.7.1", versionCode=11))):
            with self.assertRaises(RuntimeError):
                ci.release_state(self.current, self.tag)

    def test_existing_draft_must_match(self):
        with patch.object(ci, "download", return_value=b"corrupt"), self.assertRaises(RuntimeError):
            ci.pending_assets(self.draft, self.paths)

    def test_unexpected_or_duplicate_files(self):
        for extra in [self.draft["assets"][0], dict(name="debug.apk")]:
            with patch.object(ci, "download", side_effect=lambda a: self.paths[a["id"]].read_bytes()), self.assertRaises(RuntimeError):
                ci.pending_assets(dict(self.draft, assets=self.draft["assets"]+[extra]), self.paths)

    def test_create_resume_and_repeat(self):
        for existing in [None, dict(self.draft, assets=self.draft["assets"][:2]), self.draft]:
            with patch.object(ci, "gh") as gh, patch.object(ci.release, "validate", return_value=self.verified), patch.object(
                    ci, "release_state", return_value=self.draft), patch.object(
                    ci, "download", side_effect=lambda a: self.paths[a["id"]].read_bytes()):
                ci.prepare(self.current, self.tag, existing, self.apk)
                if existing is None:
                    self.assertIn("--draft", gh.call_args.args)
                    self.assertIn("--verify-tag", gh.call_args.args)
                elif existing is self.draft:
                    gh.assert_not_called()
                else:
                    gh.assert_called_once_with("release", "upload", self.tag, "--repo", ci.REPO, str(self.apk))

    def test_incomplete_upload_rejected(self):
        with patch.object(ci, "gh"), patch.object(ci.release, "validate", return_value=self.verified), patch.object(
                ci, "release_state", return_value=dict(self.draft, assets=[])), self.assertRaises(RuntimeError):
            ci.prepare(self.current, self.tag, None, self.apk)

    def test_corrupt_checksum_prevents_creation(self):
        self.checksum.write_text("corrupt")
        with patch.object(ci, "gh") as gh, patch.object(ci.release, "validate", return_value=self.verified), self.assertRaises(RuntimeError):
            ci.prepare(self.current, self.tag, None, self.apk)
        gh.assert_not_called()


if __name__ == "__main__":
    unittest.main()
