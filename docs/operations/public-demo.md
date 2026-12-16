# Public demo over HTTPS

How the CareBridge public demo is deployed, what keeps it synthetic-only and on the mock model,
and how to check it from outside. The general runbook (configuration, reset, walkthrough) is
[runbook.md](runbook.md); read the [no-real-PHI notice](../security/no-real-phi.md) first.

**Status:** the configuration below is tested (Terraform against mocked providers, the API guard
in unit tests, and the whole chain — TLS edge → web image config → API jar on PostgreSQL 17 —
on one machine, see [Verification](#verification)). It has not been applied to a hosted account.

## Shape

```text
browser ──HTTPS──▶ Render edge (managed certificate, http → https)
                     │
                     ▼
               web service  carebridge-web  (nginx: app files, /api/ + /actuator/health/ proxy,
                     │                        synthetic-only + security headers)
                     ▼  private network, http
               private service  carebridge-api  (CAREBRIDGE_ENV=demo, AI_PROVIDER=mock,
                     │                             one instance, note disk /data/documents)
           ┌─────────┴─────────┐
   managed PostgreSQL 17   Key Value (Redis)        both refuse connections from outside Render
```

| Part | Where | Notes |
|---|---|---|
| Web image | `apps/web/Dockerfile` → `nginx-unprivileged`, config `apps/web/deploy/` | One origin for the app and `/api` (session cookie `SameSite=Lax`, CSRF cookie read by the app). Client routes fall back to `index.html` |
| API image | `apps/api/Dockerfile` | Private: browsers only reach it through the web service |
| Infrastructure | `infra/public-demo/` (Render, Terraform) | Images pinned to a 40-character commit SHA; state in an encrypted bucket (`backend.hcl.example`) |
| Images | `.github/workflows/public-demo-images.yml` (manual) | Builds, scans (Trivy HIGH/CRITICAL) and pushes both images for one commit |
| Monitor | `.github/workflows/demo-monitor.yml` (every 30 min) | Runs `scripts/demo_smoke.py` against the public URL |

## Synthetic-only, said everywhere

- Every response from the web service carries `X-CareBridge-Data: synthetic-only`; the page title
  is "CareBridge (synthetic demo)"; every screen shows the DEMO banner; patients see "Demo only —
  not a real care plan" above their steps.
- `GET /api/v1/system/info` answers `"dataMode": "SYNTHETIC_ONLY"`, `"environment": "demo"`,
  `"aiProvider": "mock"`.
- Only the synthetic seed is loaded (`packages/synthetic-data/seed/demo-seed.json`, mounted as the
  secret file `/etc/secrets/demo-seed.json`). Uploads must carry a `SYNTHETIC` or `(DEMO)` marker.

## Model: mock by default, mock only

The public demo never sends a note anywhere. Three layers hold that:

1. `infra/public-demo` accepts only `ai_provider = "mock"` (`terraform plan` fails otherwise).
2. The API refuses to start `CAREBRIDGE_ENV=demo` with any other provider (`model_not_mock`).
3. No other provider is wired in for v1: any other `AI_PROVIDER` already fails startup.

## Startup guard

`DeploymentGuard` checks hosted environments (`CAREBRIDGE_ENV` = `staging` or `demo`) before the
API serves anything, and stops startup with the list of problem codes — never the values:

```text
refusing to start CAREBRIDGE_ENV=demo: insecure_cookies, forwarded_headers_off (see docs/operations/public-demo.md)
```

| Code | Means | Fix |
|---|---|---|
| `insecure_cookies` | `CAREBRIDGE_SECURE_COOKIES` is not `true`: the session cookie would also travel over http | Set it to `true` |
| `forwarded_headers_off` | `CAREBRIDGE_FORWARD_HEADERS` is not `native`: behind the proxy every request looks like http, so the CSRF cookie loses `Secure` | Set it to `native` (the proxy sends `X-Forwarded-Proto: https`; Tomcat trusts private-network proxies only) |
| `database_not_encrypted` | The JDBC URL points at a non-loopback host without `sslmode=require`, `verify-ca` or `verify-full` | Add `?sslmode=require` (Terraform does) |
| `model_not_mock` | `CAREBRIDGE_ENV=demo` with an `AI_PROVIDER` other than `mock` | Use `mock` |
| `weak_demo_password` | The demo seed runs with a password shorter than 16 characters | Use the generated password (`random_password.demo`, 28 characters) |

Local, CI and test runs are not checked. Staging may name another model once one exists; the
public demo may not.

## Deploy

```bash
# 1. Images for the commit to deploy (GitHub → Actions → Public demo images → Run workflow).
# 2. Infrastructure (credentials in RENDER_API_KEY / RENDER_OWNER_ID, never in files):
cd infra/public-demo
terraform init -backend-config=backend.hcl
terraform apply -var-file=demo.tfvars -var image_tag=<commit SHA>
# 3. DNS: CNAME the domain to `terraform output -raw web_onrender_url`; Render issues the certificate.
# 4. Check it from outside:
CAREBRIDGE_DEMO_PASSWORD=$(terraform output -raw demo_password) \
  python3 scripts/demo_smoke.py --url https://<domain> --expect-version "$(cat ../../VERSION)"
```

The API applies Flyway migrations and the seed on startup (expect `Deployment checks passed for
CAREBRIDGE_ENV=demo` and `Seeded demo data: …` in its log). The demo password goes to presenters
only; rotate it with `terraform apply -replace=random_password.demo` (the seed resets every demo
account's password on the next start).

**Reset** works as in [runbook §4](runbook.md#4-reset-to-the-seeded-state): stop the API, drop and
recreate the database, empty the note disk, start the API. A restart alone is not a reset.

## Outside-in check

`scripts/demo_smoke.py` is read-only apart from one coordinator session. Remote URLs must use
https; plain http is accepted for loopback addresses only. It never follows redirects and never
prints the password.

| Check | Passes when |
|---|---|
| `liveness`, `readiness` | `/actuator/health/{liveness,readiness}` through the web proxy answer `UP` |
| `system_info` | `SYNTHETIC_ONLY`, `mock`, the expected environment (`--environment`, default `demo`) and version (`--expect-version`) |
| `app_shell`, `client_route` | `/` and `/patient/tasks` return the app as HTML titled "synthetic demo", with `X-CareBridge-Data: synthetic-only`, `nosniff`, a CSP with `frame-ancestors 'none'` and, over HTTPS, HSTS |
| `signed_out` | `/api/v1/auth/me` answers 401 without a session |
| `sign_in`, `cookies`, `sign_out` | With `CAREBRIDGE_DEMO_PASSWORD`: the demo coordinator signs in; the session cookie is HttpOnly and, over HTTPS, both it and the CSRF cookie are Secure; signing out ends the session |

Exit codes: 0 every check passed, 1 a check failed, 2 unreachable or arguments refused.

The monitor workflow runs it every 30 minutes once the repository variable `DEMO_URL` is set
(plus `DEMO_EXPECT_VERSION` and the secret `DEMO_SMOKE_PASSWORD`). A failed run is the alert;
Render e-mails on failed deploys and crashes (`notification_override = failure`).

## Verification

Run on one machine on 2026-12-16 (no hosted account): nginx with the web image's configuration
(`apps/web/deploy/`) serving the production build, behind a second nginx standing in for Render's
TLS edge (self-signed certificate), in front of the API jar with the Terraform environment
(`CAREBRIDGE_ENV=demo`, secure cookies, `native` forwarded headers, mock model, generated
28-character password) on PostgreSQL 17 + Redis 7.

- The API refused to start with insecure cookies and forwarded headers off, naming both codes and
  neither the database URL nor the password.
- `demo_smoke.py` passed all 9 checks over HTTPS; the CSRF cookie was `Secure` through the edge
  and not when calling the API directly over http.
- `demo_walkthrough.py` passed 19/19 through the HTTPS origin.
- Each security header appeared once on proxied API responses (nginx hides Spring's copies).
- No password in the API or nginx logs.

Not run: `docker build`, a real `terraform apply`, Render's certificate and the monitor workflow
on GitHub.
