#!/usr/bin/env python3
"""Run the CareBridge demo end to end against a running API and check every step.

The walkthrough follows Case 008 (Tomás Alvarez, DEMO) from a synthetic discharge note to the
patient portal:

  1. health and synthetic-only mode;
  2. the coordinator uploads the sample discharge summary and asks the mock model for proposals;
  3. the reviewer accepts proposals (adding a due date where the note gave none) and rejects one;
     when the model run fails or proposes nothing, the coordinator adds one task by hand instead
     (the "manual fallback");
  4. the coordinator assigns every open task, moves the case to review;
  5. the reviewer publishes version 1 and activates the case;
  6. a draft added afterwards stays private; the patient and caregiver see exactly the approved
     tasks, another patient sees none of them.

It needs a freshly seeded demo (Case 008 never published, see docs/operations/runbook.md) and
the demo password in CAREBRIDGE_DEMO_PASSWORD. It never prints the password, note text or
task instructions. Only loopback addresses are accepted unless --allow-remote is given.

Usage: CAREBRIDGE_DEMO_PASSWORD=… python3 scripts/demo_walkthrough.py [--api http://127.0.0.1:8080]
       [--note docs/documents/samples/discharge-summary-v1.md] [--allow-remote]
Exit codes: 0 all checks passed, 1 a check failed, 2 the demo is not in its starting state or
the API cannot be used.
"""

from __future__ import annotations

import argparse
import datetime as dt
import http.cookiejar
import ipaddress
import json
import os
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SAMPLE_NOTE = ROOT / "docs" / "documents" / "samples" / "discharge-summary-v1.md"
CASE_REFERENCE = "DEMO-CASE-008"
COORDINATOR = "maya.coordinator"
REVIEWER = "okafor.reviewer"
PATIENT = "alvarez.patient"
CAREGIVER = "alvarez.caregiver"
OTHER_PATIENT = "case003.patient"
REJECT_REASON = "Not needed for this stay (demo walkthrough rejection)."


class NotReady(Exception):
    """The API or the demo data is not in the state the walkthrough starts from."""


def is_loopback_url(url: str) -> bool:
    host = urllib.parse.urlsplit(url).hostname or ""
    if host == "localhost":
        return True
    try:
        return ipaddress.ip_address(host).is_loopback
    except ValueError:
        return False


def version_tag(version: int) -> str:
    return f'"v{version}"'


def multipart(fields: dict[str, str], file_field: str, file_name: str, data: bytes,
              boundary: str | None = None) -> tuple[bytes, str]:
    """Encode a multipart/form-data body with each field once and one file part."""
    boundary = boundary or uuid.uuid4().hex
    parts: list[bytes] = []
    for name, value in fields.items():
        parts.append(
            f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"\r\n\r\n{value}\r\n'.encode()
        )
    parts.append(
        (f'--{boundary}\r\nContent-Disposition: form-data; name="{file_field}"; '
         f'filename="{file_name}"\r\nContent-Type: text/markdown\r\n\r\n').encode()
        + data + b"\r\n"
    )
    parts.append(f"--{boundary}--\r\n".encode())
    return b"".join(parts), f"multipart/form-data; boundary={boundary}"


def due_date_for(proposal: dict, discharge: dt.date) -> str | None:
    """The due date a reviewer adds when the note gave no timing (None: keep the proposal's)."""
    if proposal.get("dueInDays") is not None:
        return None
    return (discharge + dt.timedelta(days=3)).isoformat()


def plan_decisions(proposals: list[dict]) -> list[tuple[dict, str]]:
    """Accept every proposal in note order except the last one when there are two or more: that
    one is rejected, so the demo shows both decisions."""
    ordered = sorted(proposals, key=lambda p: (p["source"]["start"], p["id"]))
    if len(ordered) >= 2:
        return [(p, "accept") for p in ordered[:-1]] + [(ordered[-1], "reject")]
    return [(p, "accept") for p in ordered]


class Session:
    def __init__(self, api: str, handle: str, password: str):
        self.api = api.rstrip("/")
        self.handle = handle
        self.jar = http.cookiejar.CookieJar()
        self.opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(self.jar))
        self.request("GET", "/api/v1/auth/csrf")
        status, _, _ = self.request("POST", "/api/v1/auth/login", {"handle": handle, "password": password})
        if status != 200:
            raise NotReady(f"sign-in as {handle} answered {status} (is CAREBRIDGE_DEMO_PASSWORD the API's?)")
        self.request("GET", "/api/v1/auth/csrf")  # the token rotates with the session

    def _csrf(self) -> str:
        return next((c.value for c in self.jar if c.name == "XSRF-TOKEN"), "")

    def request(self, method: str, path: str, body: object = None, headers: dict | None = None,
                raw: tuple[bytes, str] | None = None) -> tuple[int, dict, object]:
        h = {"X-XSRF-TOKEN": self._csrf(), "Accept": "application/json"}
        data = None
        if raw is not None:
            data, h["Content-Type"] = raw
        elif body is not None:
            data, h["Content-Type"] = json.dumps(body).encode(), "application/json"
        h.update(headers or {})
        req = urllib.request.Request(self.api + path, data=data, method=method, headers=h)
        try:
            with self.opener.open(req, timeout=30) as resp:
                payload = resp.read()
                return resp.status, dict(resp.headers), json.loads(payload or b"null")
        except urllib.error.HTTPError as err:
            payload = err.read()
            try:
                parsed = json.loads(payload or b"null")
            except ValueError:
                parsed = None
            return err.code, dict(err.headers), parsed


class Walkthrough:
    def __init__(self, api: str, password: str, timeout: float, note: Path = SAMPLE_NOTE):
        self.api = api
        self.note = note
        self.password = password
        self.timeout = timeout
        self.results: list[bool] = []

    def check(self, name: str, ok: bool, detail: str = "") -> bool:
        self.results.append(ok)
        print(f"{'PASS' if ok else 'FAIL'}  {name}" + (f" ({detail})" if detail and not ok else ""))
        return ok

    def sign_in(self, handle: str) -> Session:
        return Session(self.api, handle, self.password)

    def run(self) -> int:
        anon = urllib.request.build_opener()
        try:
            with anon.open(self.api + "/actuator/health/liveness", timeout=10) as resp:
                live = json.loads(resp.read())
            with anon.open(self.api + "/api/v1/system/info", timeout=10) as resp:
                info = json.loads(resp.read())
        except (urllib.error.URLError, ValueError) as err:
            raise NotReady(f"API not reachable at {self.api}: {err}") from err
        self.check("API live", live.get("status") == "UP")
        self.check("synthetic-only data mode", info.get("dataMode") == "SYNTHETIC_ONLY")

        maya = self.sign_in(COORDINATOR)
        okafor = self.sign_in(REVIEWER)
        _, _, me = maya.request("GET", "/api/v1/auth/me")
        maya_id = me.get("id") or me.get("user", {}).get("id")

        _, _, page = maya.request("GET", "/api/v1/cases?search=" + CASE_REFERENCE)
        items = [c for c in (page or {}).get("items", []) if c.get("reference") == CASE_REFERENCE]
        if not items:
            raise NotReady(f"{CASE_REFERENCE} not visible to {COORDINATOR}; is CAREBRIDGE_DEMO_SEED=true?")
        case = items[0]
        base = f"/api/v1/cases/{case['id']}"
        _, _, plan = maya.request("GET", base + "/plan")
        if case["status"] not in ("open", "planning") or plan.get("publishedVersion") is not None:
            raise NotReady(f"{CASE_REFERENCE} is {case['status']} with published version "
                           f"{plan.get('publishedVersion')}; reset the demo first (docs/operations/runbook.md)")
        discharge = dt.date.fromisoformat(case["dischargeDate"])

        # 2. Note upload and mock extraction.
        body = multipart({"kind": "discharge_summary", "title": "Discharge summary (demo walkthrough)"},
                         "file", self.note.name, self.note.read_bytes())
        status, _, doc = maya.request("POST", base + "/documents", raw=body)
        if not self.check("coordinator uploads the sample note", status == 201, f"HTTP {status}"):
            return 1
        version = doc["current"]["version"]
        text_sha = doc["current"]["textSha256"]
        status, _, job = maya.request("POST", base + "/extractions",
                                      {"documentId": doc["id"], "version": version})
        self.check("extraction started", status in (200, 202), f"HTTP {status}")
        deadline = time.monotonic() + self.timeout
        while job.get("status") in ("queued", "running") and time.monotonic() < deadline:
            time.sleep(0.5)
            _, _, job = maya.request("GET", f"{base}/extractions/{job['id']}")
        print(f"      model run: provider={job.get('provider')} status={job.get('status')} "
              f"proposals={job.get('proposalCount')} refused={job.get('rejectedCount')}")
        _, _, listed = okafor.request("GET", f"{base}/proposals?status=pending&documentId={doc['id']}")
        proposals = (listed or {}).get("items", [])

        # Case into planning so tasks can be added and assigned.
        if case["status"] == "open":
            _, headers, _ = maya.request("GET", base)
            status, _, _ = maya.request("POST", base + "/status", {"status": "planning"},
                                        {"If-Match": headers.get("ETag", "")})
            self.check("coordinator starts planning", status == 200, f"HTTP {status}")

        # 3. Reviewer decisions, or the manual fallback.
        accepted: list[str] = []
        if job.get("status") == "succeeded" and proposals:
            _, _, before = okafor.request("GET", base + "/plan")
            self.check("model output stays pending, the plan is untouched",
                       all(p["status"] == "pending" for p in proposals) and before["tasks"] == []
                       and before["publishedVersion"] is None)
            for proposal, decision in plan_decisions(proposals):
                request: dict = {"decision": decision, "sourceTextSha256": text_sha}
                if decision == "reject":
                    request["reason"] = REJECT_REASON
                else:
                    due = due_date_for(proposal, discharge)
                    if due is not None:
                        request["edits"] = {"dueDate": due}
                status, _, result = okafor.request(
                    "POST", f"{base}/proposals/{proposal['id']}/decision", request)
                ok = status in (200, 201)
                self.check(f"reviewer {decision}s proposal '{proposal['kind']}'", ok, f"HTTP {status}")
                if ok and decision == "accept":
                    accepted.append(result["taskId"])
        else:
            print("      manual fallback: no usable proposals, the coordinator adds the task by hand")
            status, _, task = maya.request("POST", base + "/plan/tasks", {
                "kind": "follow_up_appointment", "title": "Book follow-up visit (manual fallback)",
                "instructions": "Call the clinic to book the follow-up visit.", "audience": "patient",
                "dueDate": (discharge + dt.timedelta(days=5)).isoformat(), "assigneeId": maya_id})
            if self.check("manual fallback task created", status == 201, f"HTTP {status}"):
                accepted.append(task["id"])
        self.check("at least one task to publish", len(accepted) > 0)

        # 4. Assign every open task, then hand the plan to review.
        _, _, plan = maya.request("GET", base + "/plan")
        for task in plan["tasks"]:
            if task["status"] in ("todo", "in_progress") and task["assignee"] is None:
                status, _, _ = maya.request("PUT", f"{base}/plan/tasks/{task['id']}/assignee",
                                            {"assigneeId": maya_id}, {"If-Match": version_tag(task["version"])})
                self.check(f"coordinator assigns task '{task['kind']}'", status == 200, f"HTTP {status}")
        _, headers, _ = maya.request("GET", base)
        status, _, _ = maya.request("POST", base + "/status", {"status": "review"},
                                    {"If-Match": headers.get("ETag", "")})
        self.check("coordinator sends the plan to review", status == 200, f"HTTP {status}")

        # 5. Publication and activation.
        _, _, plan = okafor.request("GET", base + "/plan")
        status, _, publication = okafor.request("POST", base + "/plan/publish", {"planRevision": plan["revision"]})
        self.check("reviewer publishes version 1", status == 201 and publication.get("version") == 1,
                   f"HTTP {status}")
        _, headers, _ = okafor.request("GET", base)
        status, _, _ = okafor.request("POST", base + "/status", {"status": "active"},
                                      {"If-Match": headers.get("ETag", "")})
        self.check("reviewer activates the case", status == 200, f"HTTP {status}")
        published = {t["id"] for t in plan["tasks"] if t["status"] != "cancelled"}

        # 6. Draft after publication stays private; the portal shows the approved tasks only.
        status, _, _ = maya.request("POST", base + "/plan/tasks", {
            "kind": "education", "title": "Unpublished draft (demo walkthrough)",
            "instructions": "Not shared until the next publication.", "audience": "patient",
            "dueDate": (discharge + dt.timedelta(days=2)).isoformat(), "assigneeId": maya_id})
        self.check("coordinator adds a draft after publication", status == 201, f"HTTP {status}")
        for handle in (PATIENT, CAREGIVER):
            status, headers, portal = self.sign_in(handle).request("GET", "/api/v1/patient-portal/me/tasks")
            stays = [c for c in (portal or {}).get("cases", []) if c["reference"] == CASE_REFERENCE]
            seen = {t["id"] for t in stays[0]["tasks"]} if stays else set()
            self.check(f"{handle} sees exactly the {len(published)} approved task(s)",
                       status == 200 and seen == published, f"HTTP {status}, saw {len(seen)}")
            self.check(f"{handle} response is not cached", "no-store" in headers.get("Cache-Control", ""))
        status, _, portal = self.sign_in(OTHER_PATIENT).request("GET", "/api/v1/patient-portal/me/tasks")
        refs = [c["reference"] for c in (portal or {}).get("cases", [])]
        self.check(f"{OTHER_PATIENT} does not see {CASE_REFERENCE}", status == 200 and CASE_REFERENCE not in refs)

        passed = sum(self.results)
        print(f"{passed}/{len(self.results)} checks passed")
        return 0 if all(self.results) else 1


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--api", default=os.environ.get("CAREBRIDGE_API_URL", "http://127.0.0.1:8080"))
    parser.add_argument("--allow-remote", action="store_true",
                        help="allow a non-loopback API (a staging demo with synthetic data only)")
    parser.add_argument("--note", type=Path, default=SAMPLE_NOTE,
                        help="synthetic .md/.txt note to upload (default: the sample discharge summary)")
    parser.add_argument("--timeout", type=float, default=30.0, help="seconds to wait for the model run")
    args = parser.parse_args(argv)
    password = os.environ.get("CAREBRIDGE_DEMO_PASSWORD", "")
    if not password:
        print("set CAREBRIDGE_DEMO_PASSWORD to the API's demo password", file=sys.stderr)
        return 2
    if not is_loopback_url(args.api) and not args.allow_remote:
        print(f"refusing non-loopback API {args.api} without --allow-remote", file=sys.stderr)
        return 2
    try:
        return Walkthrough(args.api, password, args.timeout, args.note).run()
    except NotReady as err:
        print(f"not ready: {err}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
