"""Tests for demo_smoke.py against a small fake of the deployed demo (web proxy + API)."""

from __future__ import annotations

import http.cookiejar
import io
import json
import sys
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import ClassVar

sys.path.insert(0, str(Path(__file__).resolve().parent))

import demo_smoke

PASSWORD = "a-generated-demo-password-xyz"
HTML = b"<!doctype html><title>CareBridge (synthetic demo)</title><div id=root></div>"


class FakeDemo(BaseHTTPRequestHandler):
    """Behaves like the web image in front of the API; class attributes break it on purpose."""

    info: ClassVar[dict] = {"name": "carebridge-api", "version": "1.0.0-rc.1", "environment": "demo",
            "dataMode": "SYNTHETIC_ONLY", "aiProvider": "mock"}
    data_header = "synthetic-only"
    session_httponly = True
    logout_ends_session = True
    sessions: ClassVar[set[str]] = set()

    def log_message(self, *args):  # keep test output quiet
        pass

    def _send(self, status: int, body: bytes, content_type: str, cookies: list[str] = ()) -> None:
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        if self.data_header:
            self.send_header("X-CareBridge-Data", self.data_header)
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Content-Security-Policy", "default-src 'self'; frame-ancestors 'none'")
        for cookie in cookies:
            self.send_header("Set-Cookie", cookie)
        self.end_headers()
        self.wfile.write(body)

    def _json(self, status: int, payload: object, cookies: list[str] = ()) -> None:
        self._send(status, json.dumps(payload).encode(), "application/json", cookies)

    def _session(self) -> str | None:
        for part in (self.headers.get("Cookie") or "").split(";"):
            name, _, value = part.strip().partition("=")
            if name == "CAREBRIDGE_SESSION" and value in self.sessions:
                return value
        return None

    def do_GET(self):
        if self.path.startswith("/actuator/health/"):
            self._json(200, {"status": "UP"})
        elif self.path == "/api/v1/system/info":
            self._json(200, self.info)
        elif self.path == "/api/v1/auth/csrf":
            self._json(200, {"headerName": "X-XSRF-TOKEN"}, ["XSRF-TOKEN=t0k; Path=/"])
        elif self.path == "/api/v1/auth/me":
            if self._session():
                self._json(200, {"handle": "maya.coordinator"})
            else:
                self._json(401, {"error": {"code": "unauthenticated"}})
        elif self.path in ("/", "/patient/tasks"):
            self._send(200, HTML, "text/html; charset=utf-8")
        else:
            self._json(404, {"error": {"code": "not_found"}})

    def do_POST(self):
        length = int(self.headers.get("Content-Length") or 0)
        body = json.loads(self.rfile.read(length) or b"null")
        if self.headers.get("X-XSRF-TOKEN") != "t0k":
            self._json(403, {"error": {"code": "csrf"}})
        elif self.path == "/api/v1/auth/login":
            if body.get("password") != PASSWORD:
                self._json(401, {"error": {"code": "bad_credentials"}})
                return
            self.sessions.add("s1")
            flags = "; HttpOnly" if self.session_httponly else ""
            self._json(200, {"handle": "maya.coordinator"}, [f"CAREBRIDGE_SESSION=s1; Path=/{flags}"])
        elif self.path == "/api/v1/auth/logout":
            if self.logout_ends_session:
                self.sessions.discard("s1")
            self.send_response(204)
            self.end_headers()
        else:
            self._json(404, {"error": {"code": "not_found"}})


class DemoSmokeTest(unittest.TestCase):
    def setUp(self):
        self.handler = type("Handler", (FakeDemo,), {"sessions": set()})
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), self.handler)
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.url = f"http://127.0.0.1:{self.server.server_address[1]}"

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()

    def smoke(self, password: str | None = PASSWORD, version: str | None = "1.0.0-rc.1") -> tuple[int, str]:
        out = io.StringIO()
        code = demo_smoke.run(self.url, "demo", version, password, timeout=5, out=out)
        return code, out.getvalue()

    def test_a_healthy_demo_passes_every_check(self):
        code, out = self.smoke()
        self.assertEqual(code, 0, out)
        for name in ("liveness", "readiness", "system_info", "app_shell", "client_route", "signed_out",
                     "sign_in", "cookies", "sign_out"):
            self.assertIn(f"ok   {name}", out)
        self.assertNotIn(PASSWORD, out)

    def test_without_a_password_the_sign_in_checks_are_skipped(self):
        code, out = self.smoke(password=None)
        self.assertEqual(code, 0, out)
        self.assertIn("skip sign_in", out)

    def test_a_real_model_or_real_data_mode_fails(self):
        self.handler.info = {**FakeDemo.info, "aiProvider": "hosted", "dataMode": "LIVE"}
        code, out = self.smoke()
        self.assertEqual(code, 1)
        self.assertIn("FAIL system_info: dataMode is not SYNTHETIC_ONLY; aiProvider is not mock", out)

    def test_another_version_fails(self):
        code, out = self.smoke(version="1.0.0")
        self.assertEqual(code, 1)
        self.assertIn("version is '1.0.0-rc.1', expected '1.0.0'", out)

    def test_a_missing_synthetic_header_fails(self):
        self.handler.data_header = ""
        code, out = self.smoke()
        self.assertEqual(code, 1)
        self.assertIn("FAIL app_shell: X-CareBridge-Data header missing", out)

    def test_a_wrong_password_fails_without_echoing_it(self):
        code, out = self.smoke(password="not-the-password-123")
        self.assertEqual(code, 1)
        self.assertIn("FAIL sign_in: sign-in answered 401", out)
        self.assertNotIn("not-the-password-123", out)

    def test_a_session_cookie_readable_by_scripts_fails(self):
        self.handler.session_httponly = False
        code, out = self.smoke()
        self.assertEqual(code, 1)
        self.assertIn("FAIL cookies: CAREBRIDGE_SESSION is not HttpOnly", out)

    def test_a_session_that_survives_sign_out_fails(self):
        self.handler.logout_ends_session = False
        code, out = self.smoke()
        self.assertEqual(code, 1)
        self.assertIn("FAIL sign_out: session still valid after sign-out (200)", out)

    def test_an_unreachable_demo_exits_2(self):
        self.tearDown()
        code, out = self.smoke()
        self.setUp()
        self.assertEqual(code, 2)
        self.assertIn("FAIL unreachable", out)


class UrlAndCookieRulesTest(unittest.TestCase):
    def test_remote_demos_need_https_and_an_origin(self):
        self.assertIsNone(demo_smoke.refuse_url("https://demo.carebridge.example"))
        self.assertIsNone(demo_smoke.refuse_url("http://127.0.0.1:8080/"))
        self.assertIsNone(demo_smoke.refuse_url("http://localhost:5173"))
        for url in ("http://demo.carebridge.example", "ftp://demo.example", "https://demo.example/api",
                    "https://user:pw@demo.example", "https://demo.example?x=1", "demo.example"):
            self.assertIsNotNone(demo_smoke.refuse_url(url), url)

    def test_main_refuses_plain_http_to_a_remote_host(self):
        self.assertEqual(demo_smoke.main(["--url", "http://demo.carebridge.example"]), 2)

    @staticmethod
    def cookie(name: str, secure: bool, httponly: bool) -> http.cookiejar.Cookie:
        rest = {"HttpOnly": None} if httponly else {}
        return http.cookiejar.Cookie(0, name, "v", None, False, "demo.example", False, False, "/", True,
                                     secure, None, False, None, None, rest)

    def test_over_https_both_cookies_must_be_secure(self):
        good = [self.cookie("CAREBRIDGE_SESSION", True, True), self.cookie("XSRF-TOKEN", True, False)]
        self.assertEqual(demo_smoke.cookie_problems(good, https=True), [])
        weak = [self.cookie("CAREBRIDGE_SESSION", False, True), self.cookie("XSRF-TOKEN", False, False)]
        self.assertEqual(demo_smoke.cookie_problems(weak, https=True),
                         ["CAREBRIDGE_SESSION is not Secure", "XSRF-TOKEN is not Secure"])
        self.assertEqual(demo_smoke.cookie_problems(weak, https=False), [])
        self.assertEqual(demo_smoke.cookie_problems([], https=False),
                         ["no CAREBRIDGE_SESSION cookie", "no XSRF-TOKEN cookie"])


if __name__ == "__main__":
    unittest.main()
