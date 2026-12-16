# Plans the public demo against mocked providers: no cloud account or credentials needed, so CI
# runs it on every change (`terraform test`).

mock_provider "render" {
  mock_resource "render_postgres" {
    defaults = {
      connection_info = {
        internal_connection_string = "postgresql://carebridge:dbsecret@dpg-demo-a/carebridge"
        password                   = "dbsecret"
      }
    }
  }
  mock_resource "render_keyvalue" {
    defaults = {
      connection_info = {
        internal_connection_string = "redis://red-demo:6379"
      }
    }
  }
  mock_resource "render_private_service" {
    defaults = {
      slug = "carebridge-demo-api"
    }
  }
}

variables {
  domain           = "demo.carebridge.example"
  image_repository = "ghcr.io/example"
  image_tag        = "629f70daaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
}

run "wires_a_synthetic_https_demo" {
  command = apply

  assert {
    condition     = render_private_service.api.env_vars["CAREBRIDGE_DB_URL"].value == "jdbc:postgresql://dpg-demo-a:5432/carebridge?sslmode=require"
    error_message = "the API must reach the managed database on the private network over TLS"
  }
  assert {
    condition     = render_private_service.api.env_vars["CAREBRIDGE_DB_USER"].value == "carebridge" && render_private_service.api.env_vars["CAREBRIDGE_DB_PASSWORD"].value == "dbsecret"
    error_message = "the API must use the managed database's own credentials"
  }
  assert {
    condition     = render_private_service.api.env_vars["CAREBRIDGE_REDIS_HOST"].value == "red-demo" && render_private_service.api.env_vars["CAREBRIDGE_REDIS_PORT"].value == "6379"
    error_message = "the API must reach Key Value by host and port"
  }
  assert {
    condition     = render_private_service.api.env_vars["CAREBRIDGE_ENV"].value == "demo" && render_private_service.api.env_vars["AI_PROVIDER"].value == "mock"
    error_message = "the public demo runs as CAREBRIDGE_ENV=demo with the mock model"
  }
  assert {
    condition     = render_private_service.api.env_vars["CAREBRIDGE_SECURE_COOKIES"].value == "true" && render_private_service.api.env_vars["CAREBRIDGE_FORWARD_HEADERS"].value == "native"
    error_message = "cookies must be Secure and the API must trust the proxy's X-Forwarded-Proto"
  }
  assert {
    condition     = length(render_private_service.api.env_vars["CAREBRIDGE_DEMO_PASSWORD"].value) >= 16 && render_private_service.api.env_vars["CAREBRIDGE_DEMO_PASSWORD"].value == random_password.demo.result
    error_message = "demo accounts must use the generated password (the API refuses fewer than 16 characters)"
  }
  assert {
    condition     = render_private_service.api.env_vars["CAREBRIDGE_DEMO_SEED_FILE"].value == "/etc/secrets/demo-seed.json" && can(jsondecode(render_private_service.api.secret_files["demo-seed.json"].content).users)
    error_message = "the synthetic seed must be mounted as a secret file where the API reads it"
  }
  assert {
    condition     = render_private_service.api.disk.mount_path == render_private_service.api.env_vars["CAREBRIDGE_DOCUMENT_DIR"].value && render_private_service.api.num_instances == 1
    error_message = "notes go to the persistent disk, and the API (in-memory sessions, one disk) runs as one instance"
  }
  assert {
    condition     = render_web_service.web.env_vars["API_URL"].value == "http://carebridge-demo-api:8080" && render_web_service.web.health_check_path == "/healthz"
    error_message = "the web service must proxy /api/ to the API on the private network"
  }
  assert {
    condition     = contains([for d in render_web_service.web.custom_domains : d.name], "demo.carebridge.example")
    error_message = "the web service must serve the demo domain"
  }
  assert {
    condition     = length(render_postgres.main.ip_allow_list) == 0 && length(render_keyvalue.redis.ip_allow_list) == 0
    error_message = "PostgreSQL and Key Value must refuse connections from outside Render"
  }
  assert {
    condition     = render_private_service.api.runtime_source.image.tag == var.image_tag && render_web_service.web.runtime_source.image.tag == var.image_tag
    error_message = "both services must run the same commit"
  }
  assert {
    condition     = render_private_service.api.notification_override.notifications_to_send == "failure" && render_web_service.web.notification_override.notifications_to_send == "failure"
    error_message = "failed deploys must notify the owner"
  }
  assert {
    condition     = length(render_registry_credential.images) == 0 && render_web_service.web.runtime_source.image.registry_credential_id == null
    error_message = "public images need no registry credential"
  }
  assert {
    condition     = output.web_url == "https://demo.carebridge.example"
    error_message = "the demo is published over HTTPS"
  }
}

run "a_database_url_with_a_port_keeps_it" {
  command = apply
  # Its own state: the first run already created the database with the default mock values.
  state_key = "explicit_port"

  override_resource {
    target = render_postgres.main
    values = {
      connection_info = {
        internal_connection_string = "postgres://carebridge:dbsecret@dpg-demo-b:6543/carebridge?connect_timeout=5"
        password                   = "dbsecret"
      }
    }
  }

  variables {
    postgres_sslmode = "verify-full"
  }

  assert {
    condition     = render_private_service.api.env_vars["CAREBRIDGE_DB_URL"].value == "jdbc:postgresql://dpg-demo-b:6543/carebridge?sslmode=verify-full"
    error_message = "the JDBC URL must keep an explicit port and the chosen sslmode"
  }
}

run "private_images_use_a_registry_credential" {
  command = plan

  variables {
    registry_username = "example"
    registry_token    = "read-only-token"
  }

  assert {
    condition     = length(render_registry_credential.images) == 1
    error_message = "a registry user creates one credential"
  }
}

run "refuses_a_real_model" {
  command = plan

  variables {
    ai_provider = "hosted"
  }

  expect_failures = [var.ai_provider]
}

run "refuses_plain_database_connections" {
  command = plan

  variables {
    postgres_sslmode = "prefer"
  }

  expect_failures = [var.postgres_sslmode]
}

run "refuses_mutable_image_tags" {
  command = plan

  variables {
    image_tag = "latest"
  }

  expect_failures = [var.image_tag]
}

run "refuses_a_domain_with_a_scheme" {
  command = plan

  variables {
    domain = "https://demo.carebridge.example"
  }

  expect_failures = [var.domain]
}
