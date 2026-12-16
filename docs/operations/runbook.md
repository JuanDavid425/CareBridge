# Runbook: deployment, demo walkthrough and synthetic fixture reset

How to run CareBridge as a shared demo, check it is healthy, reset it to the seeded state and
run the end-to-end walkthrough. Read the [no-real-PHI notice](../security/no-real-phi.md) first:
every environment holds synthetic data only, including staging.

**Status:** the hosted public demo (Render, HTTPS, mock model) is described in
[public-demo.md](public-demo.md): images, Terraform, startup guard and the outside-in smoke check.
Everything below has been run on a single machine (API jar + PostgreSQL 17 + the built web app,
see [week 6](../progress/week-06.md)); nothing has been applied to a hosted account yet.

## 1. What gets deployed

| Part | Artifact | Notes |
|---|---|---|
| API | `apps/api/Dockerfile` (`carebridge-api` jar on Temurin 21 JRE, user `carebridge`, port 8080) | Applies Flyway migrations on startup; forward-only, `flyway clean` disabled |
| Web | `apps/web/Dockerfile` (nginx-unprivileged serving `apps/web/dist`, config in `apps/web/deploy/`) | Must be served from the **same origin** as `/api` (session cookie is `SameSite=Lax`, CSRF token cookie read by the app) |
| Database | PostgreSQL 17 with pgvector (`pgvector/pgvector:0.8.0-pg17` in Compose) | One database per environment |
| Redis | Redis 7 | Part of the readiness check |
| Note storage | Directory at `CAREBRIDGE_DOCUMENT_DIR` (`/data/documents` in the image), mode 700 | Content-addressed files, one per note version; keep it with the database |

A reverse proxy in front of both serves `dist/` for every path except `/api/` (and optionally
`/actuator/health/`), which go to the API. Fall back to `index.html` for unknown paths (client
routes such as `/patient/tasks`). Serve over HTTPS only.

## 2. Configuration and secrets

| Variable | Staging value | Secret |
|---|---|---|
| `CAREBRIDGE_ENV` | `staging` | no |
| `CAREBRIDGE_DB_URL`, `CAREBRIDGE_DB_USER` | the environment's database | no |
| `CAREBRIDGE_DB_PASSWORD` | generated per environment | **yes** |
| `CAREBRIDGE_REDIS_HOST`, `CAREBRIDGE_REDIS_PORT` | the environment's Redis | no |
| `CAREBRIDGE_SECURE_COOKIES` | `true` (HTTPS) | no |
| `CAREBRIDGE_FORWARD_HEADERS` | `native` (behind the TLS-terminating proxy) | no |
| `AI_PROVIDER` | `mock` — the only provider today (see below) | no |
| `CAREBRIDGE_DEMO_SEED` | `true` | no |
| `CAREBRIDGE_DEMO_SEED_FILE` | `/app/seed/demo-seed.json` (mounted read-only from `packages/synthetic-data/seed/`) | no |
| `CAREBRIDGE_DEMO_PASSWORD` | generated, at least 12 characters; shared only with demo presenters | **yes** |
| `CAREBRIDGE_DOCUMENT_DIR` | the mounted note volume | no |

- Keep secrets in the platform's secret store, never in `.env` files in the repository;
  `python3 scripts/check_secrets.py .` runs in CI and fails on committed credentials.
- The API refuses to seed with an empty demo password or one starting with `change-me`.
- With `CAREBRIDGE_ENV` = `staging` or `demo` the API refuses to start without secure cookies,
  `native` forwarded headers, TLS to a remote database and a demo password of 16+ characters (and,
  for `demo`, the mock model); the codes are listed in [public-demo.md](public-demo.md#startup-guard).
- `AI_PROVIDER` other than `mock` stops startup ("required a bean of type
  `ExtractionProvider`"): no hosted or local model is wired in yet, so a typo cannot silently
  send notes anywhere.

## 3. Start order and health checks

1. PostgreSQL and Redis healthy (`pg_isready`, `redis-cli ping` — the Compose health checks).
2. Start the API. Flyway applies pending migrations, then the demo seed loads care units,
   accounts, memberships, patients and cases. Expect one log line
   `Seeded demo data: 3 care units, 8 accounts, 6 memberships, 12 patients, 12 cases`.
3. Health:

   | Endpoint | Use | Expected |
   |---|---|---|
   | `GET /actuator/health/liveness` | restart the container when it fails | `{"status":"UP"}` |
   | `GET /actuator/health/readiness` | send traffic only when it passes | `{"status":"UP"}`; `DOWN` while the database **or Redis** is unreachable |
   | `GET /api/v1/system/info` | smoke check | `"dataMode":"SYNTHETIC_ONLY"`, `"aiProvider":"mock"` |

   Health responses carry no details (`show-details: never`).
4. Serve the web build and open `/sign-in`; every screen shows the DEMO banner.
5. Run the walkthrough (section 5) once against the fresh environment.

Logs: one line per request with the `X-Request-Id` in brackets. They contain ids, sizes and
hashes, never note text or task instructions; if you ever find note text in a log, treat it as a
defect.

## 4. Reset to the seeded state

The demo keeps nothing worth saving, and the walkthrough only starts from a fresh seed. A reset
always clears **the database and the note directory together**: database rows without files fail
their integrity check (500 `integrity_check_failed`), files without rows are never shown.

Compose (local or a single host):

```bash
docker compose --profile api down -v      # removes postgres-data, document-data and redis-data
docker compose --profile api up -d --build
curl -s localhost:8080/actuator/health/readiness
```

Hosted staging: stop the API, drop and recreate the database (same owner, `UTF8`), empty the
note directory, start the API. Migrations and the seed run on startup.

**Restarting is not a reset.** On restart the seed puts seeded cases back to their seeded fields
and status, but leaves everything created during a demo in place: uploaded notes, proposals,
care-plan tasks and publications. After a demo, Case 008 is back to `open` while its published
plan stays visible in the patient portal, and the walkthrough refuses to start ("reset the demo
first"). Always reset as above between presentations.

## 5. End-to-end demo walkthrough

`scripts/demo_walkthrough.py` (Python 3 standard library only) drives the whole flow through
the API and checks every step. It only talks to loopback addresses unless `--allow-remote` is
given, never prints the password, note text or task instructions, and exits 2 when the demo is
not in its starting state.

```bash
CAREBRIDGE_DEMO_PASSWORD=<demo password> python3 scripts/demo_walkthrough.py --api http://127.0.0.1:8080
```

| Step | Who | What is checked |
|---|---|---|
| 1 | — | Liveness and `SYNTHETIC_ONLY` mode |
| 2 | Maya (coordinator) | Uploads `docs/documents/samples/discharge-summary-v1.md` to Case 008, starts a model run, waits for it |
| 3 | — | Model output is pending only: plan has no tasks, nothing published |
| 4 | Dr. Okafor (reviewer) | Accepts proposals in note order (adding a due date when the note gave none) and rejects the last one with a reason |
| 4′ | Maya | **Manual fallback** when the run failed or proposed nothing: adds the task by hand. Force it with `--note <a synthetic note without task wording>` |
| 5 | Maya | Assigns every open task to herself, sends the plan to review |
| 6 | Dr. Okafor | Publishes version 1, activates the case |
| 7 | Maya | Adds a draft task after publication |
| 8 | Alvarez patient + caregiver | See exactly the approved tasks, `Cache-Control: no-store`; the draft and the rejected proposal are absent |
| 9 | Case 003 patient | Does not see Case 008 |

To present the same flow in the browser, reset, then follow the steps by hand as Maya: Case 008
→ Start planning → Source documents → Upload a note → open it → Find tasks in this note. As
Dr. Okafor: `/staff/review` → the note → Accept / Accept with changes / Reject proposal (keys
A/E/R). As Maya: assign each task on the care plan board → Send for review. As Dr. Okafor:
Publish revision N → Approve and activate. Finally sign in as `alvarez.patient` →
`/patient/tasks` (check it at phone width).

## 6. Before calling an environment ready

- [ ] `python3 scripts/demo_smoke.py --url https://<host>` passes (with `CAREBRIDGE_DEMO_PASSWORD`).
- [ ] Readiness `UP`, `system/info` shows `SYNTHETIC_ONLY` and `mock`.
- [ ] Session cookie has `Secure` (HTTPS) and the app loads from the same origin as `/api`.
- [ ] The walkthrough passes on a fresh reset.
- [ ] `pnpm e2e` (with `CAREBRIDGE_WEB_URL` pointing at the environment) passes, including
      `permissions.spec.ts` and `portal.spec.ts`.
- [ ] The API log of the run contains no note text (search it for a line of the sample note).
- [ ] Reset once more, so the next presenter starts clean.
