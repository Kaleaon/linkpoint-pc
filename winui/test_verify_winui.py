#!/usr/bin/env python3
"""Negative-fixture and regression tests for winui/verify_winui.py."""

from __future__ import annotations

import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
VERIFY_SCRIPT = REPO_ROOT / "winui" / "verify_winui.py"


def _run_verify(root: Path, checks: str) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        [sys.executable, str(VERIFY_SCRIPT), "--root", str(root), "--checks", checks],
        capture_output=True,
        text=True,
    )


class VerifyWinUINegativeFixtureTests(unittest.TestCase):
    def _copy_winui(self, dest_root: Path) -> Path:
        shutil.copytree(REPO_ROOT / "winui", dest_root / "winui")
        return dest_root

    def test_failing_int_policy_assertion_fails(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            proj = root / "winui" / "LinkpointWinUI"
            proj.mkdir(parents=True)
            (proj / "BrokenIntPolicy.h").write_text(
                "#pragma once\n"
                "namespace linkpoint::broken_int {\n"
                "inline int runBrokenIntPolicySelfTest() { return 2; }\n"
                "}\n",
                encoding="utf-8",
            )
            proc = _run_verify(root, "policy")
            self.assertNotEqual(proc.returncode, 0)
            self.assertIn("FAIL: policy BrokenIntPolicy.h", proc.stdout)
            self.assertIn("failures=2", proc.stdout)

    def test_failing_selftest_result_policy_assertion_fails(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            proj = root / "winui" / "LinkpointWinUI"
            proj.mkdir(parents=True)
            (proj / "BrokenStructPolicy.h").write_text(
                "#pragma once\n"
                "namespace linkpoint::broken_struct {\n"
                "struct SelfTestResult { int checks = 0; int failures = 0; };\n"
                "inline SelfTestResult brokenStructSelfTest() { return {5, 1}; }\n"
                "}\n",
                encoding="utf-8",
            )
            proc = _run_verify(root, "policy")
            self.assertNotEqual(proc.returncode, 0)
            self.assertIn("FAIL: policy BrokenStructPolicy.h", proc.stdout)
            self.assertIn("failures=1", proc.stdout)

    def test_missing_selftest_function_reports_clear_diagnostic(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            proj = root / "winui" / "LinkpointWinUI"
            proj.mkdir(parents=True)
            (proj / "MissingTestPolicy.h").write_text(
                "#pragma once\nnamespace linkpoint::missing_test {\ninline int helper() { return 0; }\n}\n",
                encoding="utf-8",
            )
            proc = _run_verify(root, "policy")
            self.assertNotEqual(proc.returncode, 0)
            self.assertIn("FAIL: policy MissingTestPolicy.h", proc.stdout)
            self.assertIn("expected exactly 1 self-test function", proc.stdout)

    def test_unsupported_selftest_return_type_reports_clear_diagnostic(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            proj = root / "winui" / "LinkpointWinUI"
            proj.mkdir(parents=True)
            (proj / "BadReturnPolicy.h").write_text(
                "#pragma once\n"
                "namespace linkpoint::bad_return {\n"
                "inline bool runBadReturnPolicySelfTest() { return true; }\n"
                "}\n",
                encoding="utf-8",
            )
            proc = _run_verify(root, "policy")
            self.assertNotEqual(proc.returncode, 0)
            self.assertIn("FAIL: policy BadReturnPolicy.h", proc.stdout)
            self.assertIn("unsupported self-test return type", proc.stdout)

    def test_missing_vcxproj_filters_entry_fails(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = self._copy_winui(Path(td))
            filters_path = root / "winui" / "LinkpointWinUI" / "LinkpointWinUI.vcxproj.filters"
            original = filters_path.read_text(encoding="utf-8")
            snippet = (
                '    <ClInclude Include="LoginMfaPolicy.h">\n      <Filter>Header Files</Filter>\n    </ClInclude>\n'
            )
            self.assertIn(snippet, original)
            filters_path.write_text(original.replace(snippet, ""), encoding="utf-8")

            proc = _run_verify(root, "manifest")
            self.assertNotEqual(proc.returncode, 0)
            self.assertIn("FAIL: manifest:", proc.stdout)
            self.assertIn("LoginMfaPolicy.h", proc.stdout)
            self.assertIn("missing from .vcxproj.filters", proc.stdout)

    def test_unlocalized_xaml_text_literal_fails(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = self._copy_winui(Path(td))
            xaml_path = root / "winui" / "LinkpointWinUI" / "MainWindow.xaml"
            original = xaml_path.read_text(encoding="utf-8")
            mutated = original.replace(
                'Text=""',
                'Text="Hardcoded English status message"',
                1,
            )
            self.assertNotEqual(original, mutated)
            xaml_path.write_text(mutated, encoding="utf-8")

            proc = _run_verify(root, "localization")
            self.assertNotEqual(proc.returncode, 0)
            self.assertIn("FAIL: localization:", proc.stdout)
            self.assertIn("Hardcoded English status message", proc.stdout)

    def test_unconverted_android_format_specifier_in_resw_fails(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = self._copy_winui(Path(td))
            resw_path = root / "winui" / "Strings" / "en" / "Resources.resw"
            original = resw_path.read_text(encoding="utf-8")
            mutated = original.replace("{0}", "%1$s", 1)
            self.assertNotEqual(original, mutated)
            resw_path.write_text(mutated, encoding="utf-8")

            proc = _run_verify(root, "localization")
            self.assertNotEqual(proc.returncode, 0)
            self.assertIn("FAIL: localization:", proc.stdout)
            self.assertIn("%N$", proc.stdout)

    def test_duplicate_package_reference_in_nuget_props_fails(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = self._copy_winui(Path(td))
            props_path = root / "winui" / "NuGetPackages.props"
            original = props_path.read_text(encoding="utf-8")
            dup_line = '    <PackageReference Include="Microsoft.WindowsAppSDK" Version="2.7.0" />\n'
            self.assertIn(dup_line, original)
            props_path.write_text(original.replace(dup_line, dup_line + dup_line, 1), encoding="utf-8")

            proc = _run_verify(root, "manifest")
            self.assertNotEqual(proc.returncode, 0)
            self.assertIn("FAIL: manifest:", proc.stdout)
            self.assertIn("duplicate PackageReference", proc.stdout)

    def test_missing_nuget_props_fails(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = self._copy_winui(Path(td))
            (root / "winui" / "NuGetPackages.props").unlink()

            proc = _run_verify(root, "manifest")
            self.assertNotEqual(proc.returncode, 0)
            self.assertIn("FAIL: manifest:", proc.stdout)
            self.assertIn("NuGetPackages.props", proc.stdout)

    def test_stray_props_under_winui_still_fails(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = self._copy_winui(Path(td))
            (root / "winui" / "Extra.props").write_text("<Project />\n", encoding="utf-8")

            proc = _run_verify(root, "manifest")
            self.assertNotEqual(proc.returncode, 0)
            self.assertIn("FAIL: manifest:", proc.stdout)
            self.assertIn("stray build manifest", proc.stdout)
            self.assertIn("Extra.props", proc.stdout)


if __name__ == "__main__":
    unittest.main()
