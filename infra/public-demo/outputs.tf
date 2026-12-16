output "web_url" {
  description = "Public demo URL (after the DNS CNAME points at web_onrender_url)."
  value       = local.web_origin
}

output "web_onrender_url" {
  description = "Render's own URL of the web service; the CNAME target for var.domain."
  value       = render_web_service.web.url
}

output "demo_password" {
  description = "Password of every seeded demo account; share with presenters only."
  value       = random_password.demo.result
  sensitive   = true
}

output "smoke_command" {
  description = "Read-only outside-in check of the deployed demo."
  value       = "CAREBRIDGE_DEMO_PASSWORD=$(terraform output -raw demo_password) python3 scripts/demo_smoke.py --url ${local.web_origin} --expect-version <VERSION>"
}

output "service_ids" {
  description = "Render service IDs, for deploy hooks and log lookups."
  value = {
    api      = render_private_service.api.id
    web      = render_web_service.web.id
    postgres = render_postgres.main.id
  }
}
