"""Tests for the pure parts of scripts/demo_walkthrough.py (the walkthrough itself needs an API)."""

from __future__ import annotations

import datetime as dt
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import demo_walkthrough as demo  # noqa: E402


def proposal(pid: str, start: int, due_in_days: int | None = 3) -> dict:
    return {"id": pid, "kind": "education", "dueInDays": due_in_days, "source": {"start": start}}


class LoopbackTest(unittest.TestCase):
    def test_loopback_hosts_allowed(self):
        for url in ("http://127.0.0.1:8080", "http://localhost:18460", "http://[::1]:8080/", "http://127.4.5.6"):
            self.assertTrue(demo.is_loopback_url(url), url)

    def test_other_hosts_refused(self):
        for url in ("https://staging.example.test", "http://10.0.0.5:8080", "http://localhost.example.test",
                    "http://0.0.0.0:8080", "not a url"):
            self.assertFalse(demo.is_loopback_url(url), url)

    def test_main_refuses_remote_api_without_flag(self):
        import os
        os.environ["CAREBRIDGE_DEMO_PASSWORD"] = "walkthrough-test-pass"
        try:
            self.assertEqual(demo.main(["--api", "https://staging.example.test"]), 2)
        finally:
            del os.environ["CAREBRIDGE_DEMO_PASSWORD"]

    def test_main_needs_password(self):
        import os
        os.environ.pop("CAREBRIDGE_DEMO_PASSWORD", None)
        self.assertEqual(demo.main(["--api", "http://127.0.0.1:1"]), 2)


class DecisionPlanTest(unittest.TestCase):
    def test_single_proposal_is_accepted(self):
        self.assertEqual([d for _, d in demo.plan_decisions([proposal("a", 5)])], ["accept"])

    def test_last_proposal_in_note_order_is_rejected(self):
        plan = demo.plan_decisions([proposal("c", 90), proposal("a", 10), proposal("b", 40)])
        self.assertEqual([(p["id"], d) for p, d in plan], [("a", "accept"), ("b", "accept"), ("c", "reject")])

    def test_no_proposals_means_no_decisions(self):
        self.assertEqual(demo.plan_decisions([]), [])

    def test_due_date_added_only_without_timing(self):
        discharge = dt.date(2026, 3, 1)
        self.assertIsNone(demo.due_date_for(proposal("a", 0, 7), discharge))
        self.assertIsNone(demo.due_date_for(proposal("a", 0, 0), discharge))
        self.assertEqual(demo.due_date_for(proposal("a", 0, None), discharge), "2026-03-04")


class MultipartTest(unittest.TestCase):
    def test_each_field_once_and_file_last(self):
        body, content_type = demo.multipart({"kind": "discharge_summary", "title": "T"}, "file", "n.md",
                                            b"# SYNTHETIC\n", boundary="b0")
        self.assertEqual(content_type, "multipart/form-data; boundary=b0")
        text = body.decode()
        self.assertEqual(text.count('name="kind"'), 1)
        self.assertEqual(text.count('name="title"'), 1)
        self.assertIn('name="file"; filename="n.md"', text)
        self.assertTrue(text.endswith("# SYNTHETIC\n\r\n--b0--\r\n"))

    def test_version_tag_matches_api_etag(self):
        self.assertEqual(demo.version_tag(3), '"v3"')

    def test_sample_note_exists_and_is_marked_synthetic(self):
        head = demo.SAMPLE_NOTE.read_text(encoding="utf-8").splitlines()[0]
        self.assertIn("SYNTHETIC", head)


if __name__ == "__main__":
    unittest.main()
