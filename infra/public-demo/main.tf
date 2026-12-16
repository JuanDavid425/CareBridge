locals {
  web_origin = "https://${var.domain}"

  registry_credential_id = var.registry_username == "" ? null : render_registry_credential.images[0].id

  # Render hands out libpq/redis URLs; the API takes a JDBC URL plus user and password, and a
  # Redis host and port.
  pg_parts = regex("^postgres(?:ql)?://[^@]+@([^/?]+)/([^?]+)", render_postgres.main.connection_info.internal_connection_string)
  pg_host  = length(regexall(":", local.pg_parts[0])) > 0 ? local.pg_parts[0] : "${local.pg_parts[0]}:5432"
  jdbc_url = "jdbc:postgresql://${local.pg_host}/${local.pg_parts[1]}?sslmode=${var.postgres_sslmode}"

  redis_parts = regex("^rediss?://(?:[^@]*@)?([^:/]+):([0-9]+)", render_keyvalue.redis.connection_info.internal_connection_string)

  # Secret files are mounted read-only under /etc/secrets.
  seed_path = "/etc/secrets/demo-seed.json"

  # The API's private address; browsers only reach it through the web service's /api/ proxy.
  api_url = "http://${render_private_service.api.slug}:8080"
}

resource "render_project" "main" {
  name = var.name
  environments = {
    demo = {
      name             = "demo"
      protected_status = "unprotected"
      network_isolated = true
    }
  }
}

# --- Data -------------------------------------------------------------------

# Synthetic data only. Reset = drop this database and empty the note disk together (runbook §4).
resource "render_postgres" "main" {
  name           = "${var.name}-postgres"
  region         = var.region
  plan           = var.postgres_plan
  version        = "17"
  database_name  = "carebridge"
  database_user  = "carebridge"
  environment_id = render_project.main.environments["demo"].id
  # No access from outside Render: only the API on the private network.
  ip_allow_list = []
}

# Part of the API's readiness check.
resource "render_keyvalue" "redis" {
  name              = "${var.name}-redis"
  region            = var.region
  plan              = "starter"
  max_memory_policy = "noeviction"
  environment_id    = render_project.main.environments["demo"].id
  ip_allow_list     = []
}

# --- Secrets ----------------------------------------------------------------

# Shared with presenters on request (terraform output -raw demo_password). Regenerate to revoke:
# terraform apply -replace=random_password.demo
resource "random_password" "demo" {
  length  = 28
  special = false
}

resource "render_registry_credential" "images" {
  count      = var.registry_username == "" ? 0 : 1
  name       = "${var.name}-registry"
  registry   = "GITHUB"
  username   = var.registry_username
  auth_token = var.registry_token
}

# --- Services ---------------------------------------------------------------

# One instance: sessions live in process memory and the note disk attaches to one instance.
resource "render_private_service" "api" {
  name                       = "${var.name}-api"
  region                     = var.region
  plan                       = var.service_plan
  num_instances              = 1
  environment_id             = render_project.main.environments["demo"].id
  max_shutdown_delay_seconds = 30

  runtime_source = {
    image = {
      image_url              = "${var.image_repository}/carebridge-api"
      tag                    = var.image_tag
      registry_credential_id = local.registry_credential_id
    }
  }

  disk = {
    name       = "${var.name}-documents"
    mount_path = "/data/documents"
    size_gb    = var.document_disk_gb
  }

  secret_files = {
    "demo-seed.json" = {
      content = file("${path.module}/../../packages/synthetic-data/seed/demo-seed.json")
    }
  }

  notification_override = {
    notifications_to_send = "failure"
  }

  # DeploymentGuard refuses CAREBRIDGE_ENV=demo without Secure cookies, forwarded headers, TLS to
  # the database, the mock model and a demo password of 16+ characters.
  env_vars = {
    CAREBRIDGE_ENV              = { value = "demo" }
    CAREBRIDGE_DB_URL           = { value = local.jdbc_url }
    CAREBRIDGE_DB_USER          = { value = render_postgres.main.database_user }
    CAREBRIDGE_DB_PASSWORD      = { value = render_postgres.main.connection_info.password }
    CAREBRIDGE_REDIS_HOST       = { value = local.redis_parts[0] }
    CAREBRIDGE_REDIS_PORT       = { value = local.redis_parts[1] }
    CAREBRIDGE_SECURE_COOKIES   = { value = "true" }
    CAREBRIDGE_FORWARD_HEADERS  = { value = "native" }
    AI_PROVIDER                 = { value = var.ai_provider }
    CAREBRIDGE_DEMO_SEED        = { value = "true" }
    CAREBRIDGE_DEMO_SEED_FILE   = { value = local.seed_path }
    CAREBRIDGE_DEMO_PASSWORD    = { value = random_password.demo.result }
    CAREBRIDGE_DOCUMENT_STORAGE = { value = "filesystem" }
    CAREBRIDGE_DOCUMENT_DIR     = { value = "/data/documents" }
    JAVA_TOOL_OPTIONS           = { value = "-XX:MaxRAMPercentage=75" }
  }
}

resource "render_web_service" "web" {
  name              = "${var.name}-web"
  region            = var.region
  plan              = var.service_plan
  num_instances     = 1
  environment_id    = render_project.main.environments["demo"].id
  health_check_path = "/healthz"

  runtime_source = {
    image = {
      image_url              = "${var.image_repository}/carebridge-web"
      tag                    = var.image_tag
      registry_credential_id = local.registry_credential_id
    }
  }

  # Render serves the domain over HTTPS only (managed certificate, http redirects to https).
  custom_domains = [{ name = var.domain }]

  notification_override = {
    notifications_to_send = "failure"
  }

  env_vars = {
    PORT    = { value = "8080" }
    API_URL = { value = local.api_url }
  }

  depends_on = [render_private_service.api]
}
