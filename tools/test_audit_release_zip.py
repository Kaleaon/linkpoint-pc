#!/usr/bin/env python3
"""Unit tests for tools/audit-release-zip.py."""

from __future__ import annotations

import importlib.util
import tempfile
import unittest
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
AUDIT_PATH = ROOT / "tools" / "audit-release-zip.py"

spec = importlib.util.spec_from_file_location("audit_release_zip", AUDIT_PATH)
assert spec is not None and spec.loader is not None
audit_mod = importlib.util.module_from_spec(spec)
spec.loader.exec_module(audit_mod)


def _write_zip(path: Path, entries: dict[str, bytes]) -> Path:
    with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for name, data in entries.items():
            zf.writestr(name, data)
    return path


class AuditReleaseZipTest(unittest.TestCase):
    def _base_entries(self) -> dict[str, bytes]:
        return {
            "LinkpointPC.exe": b"MZ",
            "LinkpointPC.bat": b"@echo off\r\n",
            "README.txt": b"Linkpoint PC\n",
            "app/linkpoint-pc.jar": b"jar",
            "runtime/bin/java.exe": b"MZ",
        }

    def test_updater_zip_passes_allowlist(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            z = _write_zip(Path(tmp) / "linkpoint-pc-app-6.0.6.zip", self._base_entries())
            self.assertEqual(audit_mod.audit_zip(z), [])
            self.assertEqual(audit_mod.main(["audit-release-zip.py", str(z)]), 0)

    def test_updater_zip_rejects_portable_marker(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            entries = self._base_entries()
            entries["portable.txt"] = b"# portable\n"
            z = _write_zip(Path(tmp) / "linkpoint-pc-app-6.0.6.zip", entries)
            self.assertEqual(audit_mod.audit_zip(z), ["portable.txt"])
            self.assertEqual(audit_mod.main(["audit-release-zip.py", str(z)]), 1)

    def test_updater_zip_rejects_user_state_and_traversal(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            entries = self._base_entries()
            entries["linkpoint-pc.properties"] = b"grid=agni\n"
            entries["Cache/textures.bin"] = b"123"
            entries["../escape.txt"] = b"bad"
            z = _write_zip(Path(tmp) / "bad.zip", entries)
            violations = audit_mod.audit_zip(z)
            self.assertEqual(
                violations,
                ["linkpoint-pc.properties", "Cache/textures.bin", "../escape.txt"],
            )

    def test_portable_zip_passes_with_marker(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            entries = self._base_entries()
            entries["portable.txt"] = b"# portable mode\n"
            z = _write_zip(Path(tmp) / "linkpoint-pc-portable-6.0.6.zip", entries)
            self.assertEqual(audit_mod.audit_zip(z, portable=True), [])
            self.assertEqual(audit_mod.main(["audit-release-zip.py", "--portable", str(z)]), 0)

    def test_portable_zip_fails_when_marker_missing(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            z = _write_zip(Path(tmp) / "linkpoint-pc-portable-6.0.6.zip", self._base_entries())
            violations = audit_mod.audit_zip(z, portable=True)
            self.assertEqual(violations, ["<missing-portable-marker: portable.txt>"])
            self.assertEqual(audit_mod.main(["audit-release-zip.py", "--portable", str(z)]), 1)

    def test_portable_zip_rejects_portable_dir_or_extra_files(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            entries = self._base_entries()
            entries["portable.txt/nested.txt"] = b"nope"
            entries["linkpoint-pc.log"] = b"log"
            z = _write_zip(Path(tmp) / "bad-portable.zip", entries)
            violations = audit_mod.audit_zip(z, portable=True)
            self.assertEqual(
                violations,
                [
                    "portable.txt/nested.txt",
                    "linkpoint-pc.log",
                    "<missing-portable-marker: portable.txt>",
                ],
            )


if __name__ == "__main__":
    unittest.main()
