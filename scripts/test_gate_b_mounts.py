"""Filesystem and topology checks for the local operator; no daemon access or credentials."""
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import paper_gate_b_permit as permit


class MountIdentityTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name).resolve()
        self.ledger = self.root / "ledger"
        self.ledger.mkdir()
        self.session = self.root / "session"
        self.session.mkdir()
        self.key = self.root / "keys.private.properties"
        self.key.write_text("fixture")
        self.mounts = [{"Source": str(self.root / name), "Destination": target, "Type": "bind", "RW": writable}
                       for target, (name, _, writable) in permit.MOUNTS.items()]

    def matches(self, source, expected, directory=False):
        return permit.mount_path({"Source": str(source)}, expected, directory)

    def validate(self):
        with patch.object(permit, "OP", self.root):
            return permit.checked_mounts({"Mounts": self.mounts})

    def test_native_files_and_directories(self):
        self.assertEqual(len(self.validate()), 3)

    def test_normal_absolute_spelling(self):
        self.assertTrue(self.matches(str(self.ledger) + os.sep + ".", self.ledger, True))

    def compare_case(self, original, directory):
        other = original.with_name(original.name.upper())
        if not other.exists():
            if directory:
                other.mkdir()
            else:
                other.write_text("different")
        identical = original.samefile(other)
        if os.environ.get("REQUIRE_CASE_DISTINCT") == "1":
            self.assertFalse(identical, "Case-sensitive test filesystem required")
        self.assertEqual(self.matches(other, original, directory), identical)

    def test_ledger_case_identity(self):
        self.compare_case(self.ledger, True)

    def test_approval_file_case_identity(self):
        p = self.session / "approval.json"
        p.write_text("synthetic")
        self.compare_case(p, False)

    def test_credential_file_case_identity(self):
        self.compare_case(self.key, False)

    def test_different_existing_object(self):
        self.assertFalse(self.matches(self.ledger, self.session, True))

    def test_missing_object(self):
        self.assertFalse(self.matches(self.root / "missing", self.key))

    def test_type_mismatch(self):
        self.assertFalse(self.matches(self.key, self.key, True))
        self.assertFalse(self.matches(self.ledger, self.ledger))

    def test_unrecognized_source_and_parent_traversal(self):
        for raw in ["ledger", "//unknown/dir", "unknown:drive", "/host_mnt/c/unknown",
                    str(self.ledger) + os.sep + ".." + os.sep + "ledger"]:
            self.assertFalse(self.matches(raw, self.ledger, True))

    def test_desktop_drive_spelling(self):
        if os.name == "nt":
            path = self.key.as_posix()
            vm_path = "/run/desktop/mnt/host/" + path[0].lower() + path[2:]
            self.assertTrue(self.matches(vm_path, self.key))
        else:
            self.assertFalse(self.matches("/run/desktop/mnt/host/c/unknown", self.key))

    def test_identity_failure(self):
        with patch.object(Path, "samefile", side_effect=OSError("test")):
            self.assertFalse(self.matches(self.key, self.key))

    def test_wrong_destination_or_nested_mount(self):
        self.mounts[0]["Destination"] = "/run/gate-b/review.json"
        with self.assertRaises(SystemExit):
            self.validate()

    def test_extra_tmpfs_denied(self):
        with patch.object(permit, "OP", self.root), self.assertRaises(SystemExit):
            permit.checked_mounts({"Mounts": self.mounts, "HostConfig": {"Tmpfs": {"/run/gate-b": "ro"}}})

    def test_incorrect_read_only_contract(self):
        for mount in self.mounts:
            mount["RW"] = not mount["RW"]
            with self.assertRaises(SystemExit):
                self.validate()
            mount["RW"] = not mount["RW"]

    def test_volume_is_not_a_bind(self):
        self.mounts[0]["Type"] = "volume"
        with self.assertRaises(SystemExit):
            self.validate()

    def test_remote_context_rejected_before_daemon_query(self):
        with patch.dict(os.environ, {"DOCKER_HOST": "tcp://example.invalid:2376"}), patch.object(permit, "docker") as docker:
            with self.assertRaises(SystemExit):
                permit.local_engine()
            docker.assert_not_called()
        with patch.dict(os.environ, {}, clear=True), patch.object(permit, "docker", side_effect=[b"untrusted", b"ssh://example.invalid"]) as docker:
            with self.assertRaises(SystemExit):
                permit.local_engine()
            self.assertEqual(docker.call_count, 2)

    def test_linked_parent_denied(self):
        alias = self.root / "alias"
        if os.name == "nt":
            import subprocess
            subprocess.run(["cmd", "/c", "mklink", "/J", str(alias), str(self.ledger)], check=True, capture_output=True)
        else:
            alias.symlink_to(self.ledger, target_is_directory=True)
        self.assertFalse(self.matches(alias, self.ledger, True))
        self.assertFalse(self.matches(alias, alias, True))
