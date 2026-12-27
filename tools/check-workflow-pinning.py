#!/usr/bin/env python3
"""Enforce GitHub Actions SHA pinning and checkout credential hardening.

Validates every workflow file under `.github/workflows/` using only the
Python 3 standard library:
  1. Every external `uses:` reference must pin to a 40-character lowercase
     hexadecimal commit SHA with a trailing version comment (e.g. `# v7.0.1`).
  2. Every `actions/checkout` step must set `persist-credentials: false`,
     except for explicitly allowlisted push checkouts (currently the primary
     `linkpoint-pc` checkout in `build-release.yml`, which pushes `update.json`
     to `main`).

Exits 0 when all workflow files comply; prints every violation and exits 1
otherwise.
"""

from __future__ import annotations

import argparse
import re
import sys
from dataclasses import dataclass, field
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DEFAULT_WORKFLOWS_DIR = ROOT / ".github" / "workflows"

# Explicit allowlist of (workflow_filename, job_id, step_name) tuples that
# legitimately require persisted git credentials for pushing commits.
ALLOWLIST_PERSIST_CREDENTIALS: frozenset[tuple[str, str, str]] = frozenset(
    {
        ("build-release.yml", "publish", "Check out linkpoint-pc (main)"),
    }
)

SHA40_RE = re.compile(r"^[0-9a-f]{40}$")
BLOCK_SCALAR_RE = re.compile(r":\s*[|>][+-]?\d*\s*(?:#.*)?$")
KEY_VALUE_RE = re.compile(r"^([A-Za-z0-9_.-]+)\s*:\s*(.*)$")
USES_VALUE_RE = re.compile(r"""^(?P<quote>['"]?)(?P<spec>[^'"\s#]+)(?P=quote)(?:\s+#\s*(?P<comment>\S.*))?$""")


@dataclass
class ActionRef:
    workflow: str
    job_id: str
    step_name: str
    line_no: int
    raw_uses: str


@dataclass
class WorkflowStep:
    workflow: str
    job_id: str
    start_line: int
    name: str = ""
    uses_line: int | None = None
    raw_uses: str | None = None
    with_map: dict[str, str] = field(default_factory=dict)


@dataclass
class CheckResult:
    files_checked: int = 0
    actions_checked: int = 0
    checkouts_checked: int = 0
    allowlisted_checkouts: int = 0
    problems: list[str] = field(default_factory=list)


def _strip_yaml_scalar(value: str) -> str:
    """Strip inline comments and surrounding quotes from a simple YAML scalar."""
    text = value.strip()
    if not text:
        return ""
    if text[0] in ("'", '"'):
        quote = text[0]
        end = text.find(quote, 1)
        if end != -1:
            return text[1:end].strip()
        return text.strip(quote).strip()
    if " #" in text:
        text = text.split(" #", 1)[0]
    elif "\t#" in text:
        text = text.split("\t#", 1)[0]
    return text.strip()


def _parse_workflow(workflow_path: Path) -> tuple[list[ActionRef], list[WorkflowStep]]:
    """Parse job-level `uses:` references and job steps from a GitHub Actions YAML file."""
    workflow_name = workflow_path.name
    lines = workflow_path.read_text(encoding="utf-8").splitlines()

    job_uses: list[ActionRef] = []
    steps: list[WorkflowStep] = []

    in_block_scalar = False
    block_indent = -1

    in_jobs = False
    jobs_indent = -1
    job_indent: int | None = None
    current_job: str | None = None

    in_steps = False
    steps_indent = -1
    step_dash_indent: int | None = None
    current_step: WorkflowStep | None = None

    in_with = False
    with_indent = -1

    def flush_step() -> None:
        nonlocal current_step, in_with, with_indent
        if current_step is not None:
            steps.append(current_step)
            current_step = None
        in_with = False
        with_indent = -1

    for line_no, raw_line in enumerate(lines, start=1):
        stripped = raw_line.strip()
        if not stripped:
            continue

        indent = len(raw_line) - len(raw_line.lstrip(" "))

        if in_block_scalar:
            if indent > block_indent:
                continue
            in_block_scalar = False
            block_indent = -1

        if stripped.startswith("#"):
            continue

        if BLOCK_SCALAR_RE.search(stripped):
            in_block_scalar = True
            block_indent = indent

        # Top-level key transition
        if indent == 0:
            flush_step()
            in_steps = False
            steps_indent = -1
            step_dash_indent = None
            current_job = None
            job_indent = None
            if stripped == "jobs:" or stripped.startswith("jobs: "):
                in_jobs = True
                jobs_indent = 0
            else:
                in_jobs = False
                jobs_indent = -1
            continue

        if not in_jobs:
            continue

        if indent <= jobs_indent:
            flush_step()
            in_jobs = False
            in_steps = False
            continue

        # Detect job ID at the first indentation level inside `jobs:`
        if job_indent is None and not stripped.startswith("-"):
            match = KEY_VALUE_RE.match(stripped)
            if match:
                job_indent = indent
                current_job = match.group(1)
                continue

        if job_indent is not None and indent == job_indent and not stripped.startswith("-"):
            flush_step()
            in_steps = False
            steps_indent = -1
            step_dash_indent = None
            match = KEY_VALUE_RE.match(stripped)
            if match:
                current_job = match.group(1)
            continue

        if current_job is None:
            continue

        # Inside a job, before or after `steps:`
        if in_steps and indent <= steps_indent:
            flush_step()
            in_steps = False
            steps_indent = -1
            step_dash_indent = None

        if not in_steps:
            match = KEY_VALUE_RE.match(stripped)
            if match:
                key, val = match.group(1), match.group(2)
                if key == "steps":
                    in_steps = True
                    steps_indent = indent
                    step_dash_indent = None
                elif key == "uses" and val.strip():
                    job_uses.append(
                        ActionRef(
                            workflow=workflow_name,
                            job_id=current_job,
                            step_name="(job-level)",
                            line_no=line_no,
                            raw_uses=val.strip(),
                        )
                    )
            continue

        # Inside `steps:`
        if stripped.startswith("- ") or stripped == "-":
            if step_dash_indent is None:
                step_dash_indent = indent
            if indent == step_dash_indent:
                flush_step()
                current_step = WorkflowStep(
                    workflow=workflow_name,
                    job_id=current_job,
                    start_line=line_no,
                )
                after_dash = stripped[1:].lstrip(" ")
                if after_dash:
                    match = KEY_VALUE_RE.match(after_dash)
                    if match:
                        key, val = match.group(1), match.group(2)
                        if key == "name":
                            current_step.name = _strip_yaml_scalar(val)
                        elif key == "uses":
                            current_step.uses_line = line_no
                            current_step.raw_uses = val.strip()
                        elif key == "with":
                            in_with = True
                            with_indent = indent + 2
                continue

        if current_step is None or step_dash_indent is None:
            continue

        if in_with:
            if indent <= with_indent:
                in_with = False
                with_indent = -1
            else:
                match = KEY_VALUE_RE.match(stripped)
                if match:
                    wkey, wval = match.group(1), match.group(2)
                    current_step.with_map[wkey] = _strip_yaml_scalar(wval)
                continue

        # Direct step-level keys (indented past the `-`)
        if indent > step_dash_indent:
            match = KEY_VALUE_RE.match(stripped)
            if match:
                key, val = match.group(1), match.group(2)
                if key == "name":
                    current_step.name = _strip_yaml_scalar(val)
                elif key == "uses":
                    current_step.uses_line = line_no
                    current_step.raw_uses = val.strip()
                elif key == "with":
                    in_with = True
                    with_indent = indent

    flush_step()
    return job_uses, steps


def _validate_uses(ref: ActionRef, problems: list[str]) -> str | None:
    """Validate a single `uses:` value and return the action name (before `@`) if external."""
    match = USES_VALUE_RE.match(ref.raw_uses)
    if not match:
        problems.append(f"{ref.workflow}:{ref.line_no}: unable to parse uses reference {ref.raw_uses!r}")
        return None

    spec = match.group("spec")
    comment = match.group("comment")

    # Local actions and Docker image references do not use GitHub commit SHAs.
    if spec.startswith(("./", "docker://")):
        return None

    if "@" not in spec:
        problems.append(f"{ref.workflow}:{ref.line_no}: action '{spec}' is missing '@<40-char-sha>' pin")
        return spec

    action_name, git_ref = spec.rsplit("@", 1)
    if not SHA40_RE.match(git_ref):
        problems.append(
            f"{ref.workflow}:{ref.line_no}: action '{spec}' uses mutable or invalid ref '{git_ref}' "
            f"(must be a 40-character lowercase hexadecimal commit SHA)"
        )
    if not comment:
        problems.append(
            f"{ref.workflow}:{ref.line_no}: action '{spec}' must include a trailing version comment (e.g. '# v1.2.3')"
        )
    return action_name


def check_workflows(
    workflows_dir: Path = DEFAULT_WORKFLOWS_DIR,
    allowlist: frozenset[tuple[str, str, str]] = ALLOWLIST_PERSIST_CREDENTIALS,
    *,
    check_stale_allowlist: bool = True,
) -> CheckResult:
    """Validate all workflow YAML files in `workflows_dir`."""
    result = CheckResult()
    if not workflows_dir.is_dir():
        result.problems.append(f"workflows directory not found: {workflows_dir}")
        return result

    workflow_files = sorted(p for p in workflows_dir.iterdir() if p.is_file() and p.suffix in {".yml", ".yaml"})
    if not workflow_files:
        result.problems.append(f"no workflow files found in {workflows_dir}")
        return result

    seen_allowlist: set[tuple[str, str, str]] = set()

    for workflow_path in workflow_files:
        result.files_checked += 1
        job_uses, steps = _parse_workflow(workflow_path)

        for ref in job_uses:
            action_name = _validate_uses(ref, result.problems)
            if action_name is not None:
                result.actions_checked += 1

        for step in steps:
            if step.raw_uses is None or step.uses_line is None:
                continue
            ref = ActionRef(
                workflow=step.workflow,
                job_id=step.job_id,
                step_name=step.name or "(unnamed)",
                line_no=step.uses_line,
                raw_uses=step.raw_uses,
            )
            action_name = _validate_uses(ref, result.problems)
            if action_name is not None:
                result.actions_checked += 1

            if action_name == "actions/checkout":
                result.checkouts_checked += 1
                key = (step.workflow, step.job_id, step.name)
                persist_val = step.with_map.get("persist-credentials", "").lower()
                if key in allowlist:
                    seen_allowlist.add(key)
                    result.allowlisted_checkouts += 1
                    if persist_val == "false":
                        result.problems.append(
                            f"{step.workflow}:{step.uses_line}: allowlisted push checkout "
                            f"'{step.name}' in job '{step.job_id}' sets 'persist-credentials: false', "
                            f"which breaks git push"
                        )
                elif persist_val != "false":
                    label = step.name or "(unnamed)"
                    result.problems.append(
                        f"{step.workflow}:{step.uses_line}: read-only checkout step '{label}' in job "
                        f"'{step.job_id}' must set 'persist-credentials: false'"
                    )

    if check_stale_allowlist:
        for entry in sorted(allowlist - seen_allowlist):
            result.problems.append(
                f"stale persist-credentials allowlist entry: workflow={entry[0]!r}, job={entry[1]!r}, step={entry[2]!r}"
            )

    return result


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Verify GitHub Actions workflows pin actions to 40-char commit SHAs and harden checkouts."
    )
    parser.add_argument(
        "--workflows-dir",
        type=Path,
        default=DEFAULT_WORKFLOWS_DIR,
        help="Path to the .github/workflows directory (default: repo .github/workflows).",
    )
    parser.add_argument(
        "--no-check-stale-allowlist",
        action="store_true",
        help="Do not fail if an allowlisted push checkout entry is not present in --workflows-dir.",
    )
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv)
    result = check_workflows(
        workflows_dir=args.workflows_dir,
        check_stale_allowlist=not args.no_check_stale_allowlist,
    )
    if result.problems:
        for problem in result.problems:
            print(f"FAIL: {problem}")
        return 1

    print(
        f"OK: verified {result.files_checked} workflow file(s), "
        f"{result.actions_checked} SHA-pinned action reference(s), "
        f"and {result.checkouts_checked} checkout step(s) "
        f"({result.allowlisted_checkouts} allowlisted push checkout)"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
