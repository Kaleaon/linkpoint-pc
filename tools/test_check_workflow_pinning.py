#!/usr/bin/env python3
"""Unit tests for tools/check-workflow-pinning.py."""

from __future__ import annotations

import importlib.util
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SCRIPT_PATH = ROOT / "tools" / "check-workflow-pinning.py"

spec = importlib.util.spec_from_file_location("check_workflow_pinning", SCRIPT_PATH)
assert spec is not None and spec.loader is not None
pin_mod = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = pin_mod
spec.loader.exec_module(pin_mod)

VALID_SHA = "3d3c42e5aac5ba805825da76410c181273ba90b1"
VALID_SHA_2 = "0b201ec74fa43914dc39ae48a89fd1d8cb592756"


class CheckWorkflowPinningTest(unittest.TestCase):
    def test_repo_workflows_pass(self) -> None:
        result = pin_mod.check_workflows()
        self.assertEqual(result.problems, [])
        self.assertGreaterEqual(result.files_checked, 5)
        self.assertGreaterEqual(result.actions_checked, 30)
        self.assertEqual(result.allowlisted_checkouts, 1)

    def test_unpinned_tag_fails(self) -> None:
        workflow = f"""name: sample
on: push
jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - name: Check out
        uses: actions/checkout@{VALID_SHA} # v7.0.1
        with:
          persist-credentials: false
      - name: Unpinned step
        uses: ilammy/msvc-dev-cmd@v1
"""
        with tempfile.TemporaryDirectory() as tmpdir:
            wf_dir = Path(tmpdir)
            (wf_dir / "sample.yml").write_text(workflow, encoding="utf-8")
            result = pin_mod.check_workflows(wf_dir, allowlist=frozenset(), check_stale_allowlist=False)
            self.assertTrue(any("mutable or invalid ref 'v1'" in p for p in result.problems))
            rc = pin_mod.main(["--workflows-dir", str(wf_dir), "--no-check-stale-allowlist"])
            self.assertEqual(rc, 1)

    def test_missing_version_comment_fails(self) -> None:
        workflow = f"""name: sample
on: push
jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - name: Check out
        uses: actions/checkout@{VALID_SHA}
        with:
          persist-credentials: false
"""
        with tempfile.TemporaryDirectory() as tmpdir:
            wf_dir = Path(tmpdir)
            (wf_dir / "sample.yml").write_text(workflow, encoding="utf-8")
            result = pin_mod.check_workflows(wf_dir, allowlist=frozenset(), check_stale_allowlist=False)
            self.assertTrue(any("trailing version comment" in p for p in result.problems))

    def test_unhardened_readonly_checkout_fails(self) -> None:
        workflow = f"""name: sample
on: push
jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - name: Check out
        uses: actions/checkout@{VALID_SHA} # v7.0.1
"""
        with tempfile.TemporaryDirectory() as tmpdir:
            wf_dir = Path(tmpdir)
            (wf_dir / "sample.yml").write_text(workflow, encoding="utf-8")
            result = pin_mod.check_workflows(wf_dir, allowlist=frozenset(), check_stale_allowlist=False)
            self.assertTrue(any("persist-credentials: false" in p for p in result.problems))
            rc = pin_mod.main(["--workflows-dir", str(wf_dir), "--no-check-stale-allowlist"])
            self.assertEqual(rc, 1)

    def test_allowlisted_push_checkout_passes_without_persist_false(self) -> None:
        workflow = f"""name: build-release
on: workflow_dispatch
jobs:
  build:
    runs-on: windows-latest
    steps:
      - name: Check out linkpoint-pc
        uses: actions/checkout@{VALID_SHA} # v7.0.1
        with:
          path: linkpoint-pc
      - name: Check out linkpoint-base
        uses: actions/checkout@{VALID_SHA} # v7.0.1
        with:
          path: linkpoint-base
          persist-credentials: false
"""
        with tempfile.TemporaryDirectory() as tmpdir:
            wf_dir = Path(tmpdir)
            (wf_dir / "build-release.yml").write_text(workflow, encoding="utf-8")
            allowlist = frozenset({("build-release.yml", "build", "Check out linkpoint-pc")})
            result = pin_mod.check_workflows(wf_dir, allowlist=allowlist, check_stale_allowlist=True)
            self.assertEqual(result.problems, [])
            self.assertEqual(result.allowlisted_checkouts, 1)

    def test_uses_inside_run_block_scalar_is_ignored(self) -> None:
        workflow = f"""name: sample
on: push
jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@{VALID_SHA} # v7.0.1
        with:
          persist-credentials: false
      - name: Script mentioning uses
        run: |
          echo "uses: actions/checkout@v4"
          echo "uses: ilammy/msvc-dev-cmd@v1"
      - name: Valid MSVC
        uses: ilammy/msvc-dev-cmd@{VALID_SHA_2} # v1.13.0
"""
        with tempfile.TemporaryDirectory() as tmpdir:
            wf_dir = Path(tmpdir)
            (wf_dir / "sample.yml").write_text(workflow, encoding="utf-8")
            result = pin_mod.check_workflows(wf_dir, allowlist=frozenset(), check_stale_allowlist=False)
            self.assertEqual(result.problems, [])
            self.assertEqual(result.actions_checked, 2)
            self.assertEqual(result.checkouts_checked, 1)


if __name__ == "__main__":
    unittest.main()
