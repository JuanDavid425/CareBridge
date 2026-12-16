#!/usr/bin/env python3
"""Read-only outside-in check of a deployed CareBridge demo, through its public origin.

Checks, in order:

  liveness, readiness   the API's probes through the web proxy answer UP;
  system_info           SYNTHETIC_ONLY data, the mock model, the expected environment and version;
  app_shell             the app loads as HTML titled "synthetic demo", with the X-CareBridge-Data:
                        synthetic-only header, nosniff, a frame-ancestors 'none' CSP and (over
                        HTTPS) HSTS;
  client_route          a client route (/patient/tasks) falls back to the app;
  signed_out            /api/v1/auth/me refuses an anonymous caller;
  sign_in, cookies,     with CAREBRIDGE_DEMO_PASSWORD set: the demo coordinator signs in, the
  sign_out              session and CSRF cookies are HttpOnly/Secure as they should be over HTTPS,
                        and signing out ends the session.

Nothing is written apart from the coordinator's session. The password is never printed.
Remote URLs must use https; plain http is accepted for loopback addresses only.

Usage: [CAREBRIDGE_DEMO_PASSWORD=…] python3 scripts/demo_smoke.py --url https://demo.example
       [--environment demo] [--expect-version 1.0.0-rc.1] [--timeout 20]
Exit codes: 0 every check passed, 1 a check failed, 2 the demo could not be reached or the
arguments were refused.
"""

from __future__ import annotations

import argparse
import http.cookiejar
import ipaddress
import json
import os
import sys
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass

COORDINATOR = "maya.coordinator"
SESSION_COOKIE = "CAREBRIDGE_SESSION"
CSRF_COOKIE = "XSRF-TOKEN"
DATA_HEADER = "X-CareBridge-Data"


class Unreachable(Exception):
    """The demo did not answer at all (DNS, TLS, connection refused, timeout)."""


@dataclass
class Response:
    status: int
    headers: dict[str, str]
    body: bytes

    def header(self, name: str) -> str:
        return next((v for k, v in self.headers.items() if k.lower() == name.lower()), "")

    def json(self) -> object:
        try:
            return json.loads(self.body or b"null")
        except ValueError:
            return None


def is_loopback_url(url: str) -> bool:
    host = urllib.parse.urlsplit(url).hostname or ""
    if host == "localhost":
        return True
    try:
        return ipaddress.ip_address(host).is_loopback
    except ValueError:
        return False


def refuse_url(url: str) -> str | None:
    """Why the URL is not accepted, or None."""
    parts = urllib.parse.urlsplit(url)
    if parts.scheme not in ("http", "https") or not parts.hostname:
        return "--url must be an http(s) URL with a host"
    if parts.path not in ("", "/") or parts.query or parts.fragment:
        return "--url must be the origin only (no path, query or fragment)"
    if parts.username or parts.password:
        return "--url must not carry credentials"
    if parts.scheme == "http" and not is_loopback_url(url):
        return "a remote demo must be checked over https"
    return None


def cookie_problems(cookies: list[http.cookiejar.Cookie], https: bool) -> list[str]:
    """Session cookie HttpOnly (+ Secure over HTTPS); CSRF cookie readable by the app (+ Secure)."""
    by_name = {c.name: c for c in cookies}
    problems = []
    session = by_name.get(SESSION_COOKIE)
    if session is None:
        problems.append(f"no {SESSION_COOKIE} cookie")
    else:
        if not session.has_nonstandard_attr("HttpOnly"):
            problems.append(f"{SESSION_COOKIE} is not HttpOnly")
        if https and not session.secure:
            problems.append(f"{SESSION_COOKIE} is not Secure")
    csrf = by_name.get(CSRF_COOKIE)
    if csrf is None:
        problems.append(f"no {CSRF_COOKIE} cookie")
    elif https and not csrf.secure:
        problems.append(f"{CSRF_COOKIE} is not Secure")
    return problems


class Client:
    def __init__(self, origin: str, timeout: float):
        self.origin = origin.rstrip("/")
        self.timeout = timeout
        self.jar = http.cookiejar.CookieJar()
        self.opener = urllib.request.build_opener(
            urllib.request.HTTPCookieProcessor(self.jar), NoRedirect())

    def csrf(self) -> str:
        return next((c.value for c in self.jar if c.name == CSRF_COOKIE), "")

    def request(self, method: str, path: str, body: object = None, accept: str = "application/json") -> Response:
        headers = {"Accept": accept, "X-XSRF-TOKEN": self.csrf()}
        data = None
        if body is not None:
            data, headers["Content-Type"] = json.dumps(body).encode(), "application/json"
        req = urllib.request.Request(self.origin + path, data=data, method=method, headers=headers)
        try:
            with self.opener.open(req, timeout=self.timeout) as resp:
                return Response(resp.status, dict(resp.headers), resp.read())
        except urllib.error.HTTPError as err:
            return Response(err.code, dict(err.headers or {}), err.read())
        except (urllib.error.URLError, OSError) as err:
            reason = getattr(err, "reason", err)
            raise Unreachable(f"{method} {path}: {type(reason).__name__}") from None


class NoRedirect(urllib.request.HTTPRedirectHandler):
    """A redirect is reported as the answer: the smoke check never follows one to another host."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


class Checks:
    def __init__(self, out=sys.stdout):
        self.failed = 0
        self.out = out

    def report(self, name: str, problems: list[str], skipped: str | None = None) -> None:
        if skipped:
            print(f"skip {name}: {skipped}", file=self.out)
        elif problems:
            self.failed += 1
            print(f"FAIL {name}: {'; '.join(problems)}", file=self.out)
        else:
            print(f"ok   {name}", file=self.out)


def check_probe(client: Client, path: str) -> list[str]:
    r = client.request("GET", path)
    body = r.json()
    if r.status != 200 or not isinstance(body, dict) or body.get("status") != "UP":
        return [f"{path} answered {r.status}"]
    return []


def check_system_info(client: Client, environment: str, version: str | None) -> list[str]:
    r = client.request("GET", "/api/v1/system/info")
    info = r.json()
    if r.status != 200 or not isinstance(info, dict):
        return [f"answered {r.status}"]
    problems = []
    if info.get("dataMode") != "SYNTHETIC_ONLY":
        problems.append("dataMode is not SYNTHETIC_ONLY")
    if info.get("aiProvider") != "mock":
        problems.append("aiProvider is not mock")
    if info.get("environment") != environment:
        problems.append(f"environment is {info.get('environment')!r}, expected {environment!r}")
    if version is not None and info.get("version") != version:
        problems.append(f"version is {info.get('version')!r}, expected {version!r}")
    return problems


def check_app_shell(client: Client, path: str, https: bool) -> list[str]:
    r = client.request("GET", path, accept="text/html")
    if r.status != 200:
        return [f"{path} answered {r.status}"]
    problems = []
    if not r.header("Content-Type").startswith("text/html"):
        problems.append("not served as text/html")
    if b"synthetic demo" not in r.body.lower():
        problems.append("page title does not say synthetic demo")
    if r.header(DATA_HEADER) != "synthetic-only":
        problems.append(f"{DATA_HEADER} header missing")
    if r.header("X-Content-Type-Options").lower() != "nosniff":
        problems.append("no X-Content-Type-Options: nosniff")
    if "frame-ancestors 'none'" not in r.header("Content-Security-Policy"):
        problems.append("CSP does not forbid framing")
    if https and "max-age=" not in r.header("Strict-Transport-Security"):
        problems.append("no Strict-Transport-Security")
    return problems


def run(origin: str, environment: str, version: str | None, password: str | None, timeout: float,
        out=sys.stdout) -> int:
    https = urllib.parse.urlsplit(origin).scheme == "https"
    client = Client(origin, timeout)
    checks = Checks(out)
    try:
        checks.report("liveness", check_probe(client, "/actuator/health/liveness"))
        checks.report("readiness", check_probe(client, "/actuator/health/readiness"))
        checks.report("system_info", check_system_info(client, environment, version))
        checks.report("app_shell", check_app_shell(client, "/", https))
        checks.report("client_route", check_app_shell(client, "/patient/tasks", https))
        me = client.request("GET", "/api/v1/auth/me")
        checks.report("signed_out", [] if me.status == 401 else [f"/api/v1/auth/me answered {me.status}"])

        if not password:
            for name in ("sign_in", "cookies", "sign_out"):
                checks.report(name, [], skipped="CAREBRIDGE_DEMO_PASSWORD not set")
        else:
            client.request("GET", "/api/v1/auth/csrf")
            login = client.request("POST", "/api/v1/auth/login", {"handle": COORDINATOR, "password": password})
            client.request("GET", "/api/v1/auth/csrf")  # the token rotates with the session
            me = client.request("GET", "/api/v1/auth/me")
            who = me.json() if me.status == 200 else None
            signed_in = login.status == 200 and isinstance(who, dict) and who.get("handle") == COORDINATOR
            checks.report("sign_in", [] if signed_in else [f"sign-in answered {login.status}"])
            if signed_in:
                checks.report("cookies", cookie_problems(list(client.jar), https))
                logout = client.request("POST", "/api/v1/auth/logout")
                after = client.request("GET", "/api/v1/auth/me")
                problems = []
                if logout.status != 204:
                    problems.append(f"sign-out answered {logout.status}")
                if after.status != 401:
                    problems.append(f"session still valid after sign-out ({after.status})")
                checks.report("sign_out", problems)
            else:
                checks.report("cookies", [], skipped="not signed in")
                checks.report("sign_out", [], skipped="not signed in")
    except Unreachable as err:
        print(f"FAIL unreachable: {err}", file=out)
        return 2
    print(f"{'all checks passed' if checks.failed == 0 else f'{checks.failed} check(s) failed'}", file=out)
    return 0 if checks.failed == 0 else 1


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--url", required=True, help="public origin of the demo, e.g. https://demo.example")
    parser.add_argument("--environment", default="demo", help="expected CAREBRIDGE_ENV (default demo)")
    parser.add_argument("--expect-version", help="expected API version, e.g. the contents of VERSION")
    parser.add_argument("--timeout", type=float, default=20.0)
    args = parser.parse_args(argv)
    refusal = refuse_url(args.url)
    if refusal:
        print(f"refused: {refusal}", file=sys.stderr)
        return 2
    return run(args.url, args.environment, args.expect_version, os.environ.get("CAREBRIDGE_DEMO_PASSWORD"),
               args.timeout)


if __name__ == "__main__":
    sys.exit(main())
