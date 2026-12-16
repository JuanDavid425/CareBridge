# Penetration-style tests and dependency checks

CareBridge runs on synthetic data only, but the API is tested as if it held real records. This page
lists the attack-style tests that run on every build, the SQL checks, the dependency and container
scans, and what the first full run found and changed (2026-12-16).

All of these run in CI: the Java tests in the `api` job (`mvn verify`), the scans in the
`dependency-scan` job.

## Attack-style API tests

`apps/api/src/test/java/org/carebridge/api/security/PenetrationStyleTest.java` probes **every route**
listed in [authorization-audit.md](authorization-audit.md) (the same table `AuthorizationAuditTest`
keeps equal to the registered routes), signed in as a coordinator who is on Case 008's care team, so
refusals come from input handling and not from a missing permission.

The attack strings: SQL injection (`' OR '1'='1`, `; DROP TABLE`, `UNION SELECT`, error-based casts),
path traversal, script and attribute injection, `${jndi:…}`, template expressions, CR/LF header
injection, a NUL byte, and a 4,096-character value.

| Probe | Sent to | Expected |
|---|---|---|
| Hostile path segments | every path variable of every route | 4xx; the case unchanged |
| Hostile query values | every GET route, every parameter any controller reads | < 500 |
| Literal search | `GET /api/v1/cases?search=` with `'`, `%`, `_`, `\` | no case matches (or 400) |
| Hostile bodies | every write route: malformed JSON, arrays, bare strings, wrong types, `1e999999`, 3,000 levels of nesting, `__proto__` keys | 4xx for anything that is not a JSON object; objects < 500; the case unchanged |
| Missing or forged CSRF token | every write route | 403 `csrf_token_invalid`; nothing changed |
| Other content types | every write route: XML with an external entity, form data, plain text, JSON to upload routes | 4xx in the envelope; the entity is never resolved |
| Unregistered methods | `PUT`/`DELETE` on every route, with `X-HTTP-Method-Override` | 403/404/405 in the envelope |
| Hostile and override headers | `If-None-Match`, `X-Forwarded-*`, `X-Original-URL`, `X-Rewrite-URL`, `Referer` | the coordinator still gets Case 008, never the admin area; CR/LF/NUL → 400 `request_rejected` |
| Sign-in probes | injection strings as handle and password; a real handle with an injected password | the same 401 for all; no session cookie |
| Upload file names | `../`, `..\`, markup, NUL, injection, reserved names | < 500; stored notes are addressed by content hash, never by name |

Every response must also:

- carry `X-Content-Type-Options: nosniff` and, when it has a body, be `application/json`;
- not repeat the attack string;
- not contain exception names, stack frames, `SQLState`, driver or framework package names, or
  password columns;
- set no header containing the injected `Set-Cookie` value.

## SQL checks

- **Static** (`SqlConstructionTest`): in every class that uses `JdbcClient`, the text passed to
  `jdbc.sql(...)` is made of string literals and constants only, plus the local `where`/`from`
  builders, which may only `append` literals (and `kindClause(kind)`, a switch over literals). SQL
  constants may only join other constants. `String.format`, `.formatted(`, `MessageFormat`,
  `java.sql.Statement`, `createStatement`, native queries and `JdbcTemplate` are refused. Values
  always travel as named parameters. A test checks that the scanner catches a value spliced into
  `sql(...)` or `append(...)`; splicing `query.searchKey()` into the case search fails the suite.
- **On PostgreSQL** (`SqlInjectionIT`): the attack strings go through the stores that read request
  values — the sign-in handle lookup and the case search (with `%`, `_` and `\` too). Each is matched
  literally, finds nothing, and the row count of every table is the same afterwards.

## Dependency and container scans

The `dependency-scan` CI job installs a checksum-verified Trivy release and fails on HIGH or CRITICAL
findings:

1. `trivy rootfs apps/api/target/` — the Spring Boot fat jar, i.e. exactly the Java libraries that
   ship. (Scanning `pom.xml` instead makes Trivy resolve every BOM from Maven Central, which
   rate-limits it.)
2. `trivy config .` — Dockerfile misconfiguration.
3. `docker build` + `trivy image --ignore-unfixed` — the runtime image's OS packages and jar.

The web app's production dependencies are checked by `pnpm audit --prod --audit-level high` in the
`web` job.

### Dependency findings

First run, 2026-12-16 (Trivy 0.77.0):

| Finding | Severity | Action |
|---|---|---|
| Spring Boot 3.5.7 (Spring Security, Spring Framework, Spring Data, Tomcat advisories) | CRITICAL/HIGH | Spring Boot → 3.5.16, springdoc → 2.8.17 |
| Tomcat 10.1.55, Jackson 2.21.4, Netty 4.1.135, pgjdbc 42.7.11 as managed by Boot 3.5.16 | CRITICAL/HIGH | pinned in `apps/api/pom.xml`: Tomcat 10.1.63, Jackson 2.21.10, Netty 4.1.142.Final, pgjdbc 42.7.15 — drop each pin once Boot manages the same or newer |
| `eclipse-temurin:21-jre` glibc (fixed package published after the image) | HIGH | the runtime stage runs `apt-get upgrade` |
| `eclipse-temurin:21-jre` `/usr/bin/pebble` (Go standard library) | HIGH | removed in the runtime stage; the container runs one java process |
| spring-webmvc 6.2.19: CVE-2026-47884 (XsltView SSRF/RCE), CVE-2026-47890 (SSE view fragments) | CRITICAL | no public 6.2.x fix (only 7.0.9). Not reachable: the API renders no views and sends no Server-Sent Events. Accepted in `apps/api/.trivyignore` until 2027-03-31; `DependencyExposureTest` fails if the code starts using `XsltView`, view resolvers, `ModelAndView`, `SseEmitter` or view fragments, and requires an expiry on every entry |

The Dockerfile had no HIGH/CRITICAL misconfiguration.

## Findings in the API

The first runs found four problems, all fixed:

1. **Refusals by the HTTP firewall** (`;` or encoded dots in a path, CR/LF or NUL in a header) were an
   empty 400 without `X-Content-Type-Options` or `Cache-Control`, because the firewall runs before
   the security headers filter. They now get the envelope (`request_rejected`) and both headers
   (`JsonSecurityHandlers.rejected()`, registered as the `RequestRejectedHandler`).
2. **Framework refusals** — unsupported content type (415), unregistered method (405), unknown
   path (404), missing parameter/part/header (400), unreadable multipart body (400) — were empty
   responses or the generic `/error` body instead of the envelope. `ApiExceptionHandler` now maps
   each to a stable code (`unsupported_media_type`, `method_not_allowed`, `not_found`,
   `malformed_request`) without repeating what was sent.

3. **Tomcat's own refusals** (an encoded `/` or `\`, a NUL byte in the path — refused by the
   connector before Spring runs) were Tomcat's HTML error page without `nosniff`. Found by the live
   check below, since MockMvc has no connector. `JsonErrorReportValve` (installed by `TomcatConfig`
   in place of Boot's plain `ErrorReportValve`) now answers with the envelope and the same headers;
   `TomcatErrorReportTest` sends such requests over a raw socket to a real server.
4. **Spring Security 6.5.11** (from the dependency upgrade) compares the password before it checks
   whether the account is enabled. An account without a password (`password_hash` NULL) then made
   the password encoder throw instead of failing the sign-in (`AuthFlowTest` caught it).
   `AccountUserDetailsService` now gives such accounts a bcrypt hash of a random value made at
   startup: the attempt costs the same as any other and fails as `invalid_credentials`.

Nothing reached a 5xx, leaked internals, repeated an attack string, or changed data.

### Live check

The upgraded jar against PostgreSQL 17 with the demo seed (real Tomcat, not MockMvc): injection in
the sign-in handle → 401 `invalid_credentials`; `;` in the path and `TRACE` → 400
`request_rejected`; an encoded `/` → 400 `request_rejected` (after fix 3); XML to `POST /cases` →
415 `unsupported_media_type`; `DELETE /cases` → 405 `method_not_allowed`; unknown path → 404
`not_found`; `search=' OR '1'='1` → no cases. Every answer JSON with `nosniff` and `no-store`.

## Not covered yet

- A scan of the running staging deployment (TLS settings, headers through the proxy).
- Rate limiting of sign-in attempts and AI requests (D72).
- The web app's own attack surface beyond `pnpm audit` (its pages only show what the API returns,
  rendered by React, which escapes text).
