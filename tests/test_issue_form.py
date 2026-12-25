"""The issue form check (.github/scripts/issue_form_check.mjs): GPU labels, and the forms it reads.

usage: python -m unittest tests.test_issue_form   (needs node)
"""
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SCRIPT = ROOT / ".github/scripts/issue_form_check.mjs"
BUG = ROOT / ".github/ISSUE_TEMPLATE/bug_report.yml"
FEATURE = ROOT / ".github/ISSUE_TEMPLATE/feature_request.yml"
OLD_ENDING = "; not supported by this port (only Adreno)"


def field_labels(form):
    """The labels of the form's fields: GitHub writes them as the headings of the issue body."""
    return re.findall(r"^      label: (.+)$", form.read_text(encoding="utf-8"), re.M)


def options(form, field):
    text = form.read_text(encoding="utf-8")
    block = text.split(f"    id: {field}\n", 1)[1].split("  - type:", 1)[0]
    return re.findall(r"^        - (.+)$", block, re.M)


def bug_body(gpu, line=None):
    values = {"Existing issues": "- [x] yes", "One problem per issue": "- [x] yes", "Project priorities": "- [x] yes",
              "What happens": "It stops.", "Device": "A phone", "Port version": "0.2.1", "GPU": gpu, "Renderer": "OpenGL ES",
              "Diagnostic report": f"```text\nABI: arm64-v8a\nGPU: {line}\nRenderer: gles\n```" if line else "_No response_"}
    return "\n\n".join(f"### {name}\n\n{value}" for name, value in values.items())


@unittest.skipUnless(shutil.which("node"), "node is not installed")
class IssueForm(unittest.TestCase):
    def labels(self, body):
        """The labels the check would add to a new issue, from its dry run."""
        with tempfile.TemporaryDirectory() as folder:
            event = Path(folder, "event.json")
            event.write_text(json.dumps({"issue": {"number": 7, "body": body, "author_association": "NONE"}}), encoding="utf-8")
            run = subprocess.run(["node", str(SCRIPT), "check"], capture_output=True, text=True, encoding="utf-8", timeout=60,
                                 env=dict(os.environ, DRY_RUN="1", GITHUB_REPOSITORY="example/example", GITHUB_TOKEN="none",
                                          GITHUB_EVENT_PATH=str(event)))
        self.assertEqual(run.returncode, 0, run.stderr)
        return [label for found in re.findall(r"POST issues/7/labels (\{.*\})", run.stdout) for label in json.loads(found)["labels"]]

    def test_gpu_choices(self):
        expected = {"Adreno": [], "Mali or Immortalis (experimental)": ["gpu-mali"], "Other (not supported)": ["gpu-unsupported"]}
        self.assertEqual(options(BUG, "gpu"), list(expected))
        for choice, gpu in dict(expected, Other=["gpu-unsupported"]).items():
            with self.subTest(choice):
                self.assertEqual(self.labels(bug_body(choice)), ["needs-triage"] + gpu)

    def test_report_decides(self):
        cases = [("Other", "Mali-G78 (ARM); Vulkan=1.1" + OLD_ENDING, ["gpu-mali"]),
                 ("Adreno", "Immortalis-G715 (ARM); Vulkan=1.3; experimental support in this port", ["gpu-mali"]),
                 ("Mali or Immortalis (experimental)", "Samsung Xclipse 940 (Samsung); Vulkan=1.3" + OLD_ENDING, ["gpu-unsupported"]),
                 ("Adreno", "PowerVR B-Series BXM-8-256 (Imagination Technologies); Vulkan=1.3" + OLD_ENDING, ["gpu-unsupported"]),
                 ("Other (not supported)", "Adreno (TM) 740 (Qualcomm); Vulkan=1.3", []),
                 ("Mali or Immortalis (experimental)", "not checked", ["gpu-mali"])]
        for choice, line, gpu in cases:
            with self.subTest(line):
                self.assertEqual(self.labels(bug_body(choice, line)), ["needs-triage"] + gpu)

    def test_feature_request_and_missing_fields(self):
        feature = "\n\n".join(f"### {name}\n\n- [x] yes" for name in
                              ("Existing issues", "One request per issue", "Project priorities", "Request"))
        self.assertEqual(self.labels(feature), ["needs-triage"])
        self.assertEqual(self.labels(bug_body("_No response_")), ["needs-triage", "needs-form"])

    def test_required_fields_are_in_the_forms(self):
        source = SCRIPT.read_text(encoding="utf-8")
        for form, name in ((BUG, "bug"), (FEATURE, "feature")):
            block = re.search(name + r": \{\s*detect: .*?required: \[(.*?)\]", source, re.S).group(1)
            self.assertLessEqual(set(re.findall(r"'([^']+)'", block)), set(field_labels(form)))


if __name__ == "__main__":
    unittest.main()
