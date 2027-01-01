"""Regression tests for release guards in .github/workflows/ci.yml."""

import re
import unittest
from pathlib import Path

WORKFLOW_PATH = Path(__file__).resolve().parents[1] / ".github" / "workflows" / "ci.yml"


def _extract_job_block(text: str, job_name: str) -> str:
    """Return the indented YAML block for a top-level job under `jobs:`."""
    lines = text.splitlines()
    start = None
    for idx, line in enumerate(lines):
        if line == f"  {job_name}:":
            start = idx + 1
            break
    if start is None:
        raise AssertionError(f"Job {job_name!r} not found in {WORKFLOW_PATH}")

    block = []
    for line in lines[start:]:
        if line and not line.startswith("    "):
            break
        block.append(line)
    return "\n".join(block)


def _extract_job_if_expression(job_block: str) -> str:
    """Extract a single-line or folded (`>` / `>-`) `if:` expression from a job block."""
    lines = job_block.splitlines()
    for idx, line in enumerate(lines):
        if line.startswith("    if:"):
            value = line.split("if:", 1)[1].strip()
            if value in (">", ">-", "|", "|-"):
                parts = []
                for cont in lines[idx + 1 :]:
                    if cont.startswith("      "):
                        parts.append(cont.strip())
                    else:
                        break
                return " ".join(parts)
            return value
    raise AssertionError("No `if:` condition found in job block")


def _eval_github_expr(expr: str, *, ref: str, event_name: str, publish_release: bool | None) -> bool:
    """Evaluate the subset of GitHub Actions expression syntax used in release job guards."""
    py_expr = expr
    py_expr = re.sub(
        r"startsWith\(\s*([^,]+?)\s*,\s*([^)]+?)\s*\)",
        r"(\1).startswith(\2)",
        py_expr,
    )
    py_expr = py_expr.replace("&&", " and ").replace("||", " or ")
    py_expr = re.sub(r"\btrue\b", "True", py_expr)
    py_expr = re.sub(r"\bfalse\b", "False", py_expr)

    namespace = {
        "github": type("GitHubContext", (), {"ref": ref, "event_name": event_name})(),
        "inputs": type("InputsContext", (), {"publish_release": publish_release})(),
    }
    return bool(eval(py_expr, {"__builtins__": {}}, namespace))


class CiWorkflowReleaseGuardTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.workflow_text = WORKFLOW_PATH.read_text(encoding="utf-8")

    def test_workflow_dispatch_publish_release_input(self):
        match = re.search(
            r"(?ms)^  workflow_dispatch:\n"
            r"    inputs:\n"
            r"      publish_release:\n"
            r"(?P<body>(?:        .*\n)+)",
            self.workflow_text,
        )
        self.assertIsNotNone(match, "workflow_dispatch.inputs.publish_release must be defined")
        body = match.group("body")
        self.assertRegex(body, r"(?m)^        description: .+$")
        self.assertRegex(body, r"(?m)^        type: boolean$")
        self.assertRegex(body, r"(?m)^        default: false$")

    def test_workflow_level_permissions_stay_read_only(self):
        self.assertIn("permissions:\n  contents: read\n", self.workflow_text)

    def test_release_jobs_bind_production_release_environment(self):
        for job_name in ("sign-and-package-release", "publish-release"):
            with self.subTest(job=job_name):
                block = _extract_job_block(self.workflow_text, job_name)
                self.assertIn("\n    environment: production-release\n", f"\n{block}\n")

    def test_release_job_conditions_guard_refs_and_dispatch_opt_in(self):
        cases = [
            # Automated pushes on trusted refs run releases.
            ("refs/heads/master", "push", None, True),
            ("refs/heads/main", "push", None, True),
            ("refs/tags/v1.2.3", "push", None, True),
            # Pushes on non-release refs never run releases.
            ("refs/heads/feature/test", "push", None, False),
            ("refs/tags/beta-1", "push", None, False),
            # Pull requests never run releases.
            ("refs/pull/42/merge", "pull_request", None, False),
            # Manual dispatch on non-release refs never runs releases, even with publish_release=true.
            ("refs/heads/feature/test", "workflow_dispatch", False, False),
            ("refs/heads/feature/test", "workflow_dispatch", True, False),
            ("refs/tags/beta-1", "workflow_dispatch", True, False),
            # Manual dispatch on trusted refs skips releases by default (publish_release=false).
            ("refs/heads/master", "workflow_dispatch", False, False),
            ("refs/heads/main", "workflow_dispatch", False, False),
            ("refs/tags/v1.2.3", "workflow_dispatch", False, False),
            # Manual dispatch on trusted refs runs releases only when publish_release=true.
            ("refs/heads/master", "workflow_dispatch", True, True),
            ("refs/heads/main", "workflow_dispatch", True, True),
            ("refs/tags/v1.2.3", "workflow_dispatch", True, True),
        ]

        for job_name in ("sign-and-package-release", "publish-release"):
            block = _extract_job_block(self.workflow_text, job_name)
            expr = _extract_job_if_expression(block)
            for ref, event_name, publish_release, expected in cases:
                with self.subTest(
                    job=job_name,
                    ref=ref,
                    event_name=event_name,
                    publish_release=publish_release,
                ):
                    actual = _eval_github_expr(
                        expr,
                        ref=ref,
                        event_name=event_name,
                        publish_release=publish_release,
                    )
                    self.assertEqual(expected, actual, f"Expression {expr!r} gave {actual}")


if __name__ == "__main__":
    unittest.main()
