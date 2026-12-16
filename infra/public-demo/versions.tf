terraform {
  required_version = ">= 1.10"

  required_providers {
    render = {
      source  = "render-oss/render"
      version = "~> 1.9"
    }
    random = {
      source  = "hashicorp/random"
      version = "~> 3.9"
    }
  }

  # State holds the generated database and demo passwords, so it lives in an encrypted,
  # access-controlled bucket — never in the repository:
  #   terraform init -backend-config=backend.hcl
  backend "s3" {}
}

# Credentials come from the environment, never from files in the repository:
#   RENDER_API_KEY / RENDER_OWNER_ID
provider "render" {
  # The web service starts only once the API (and its Flyway migrations) is live.
  wait_for_deploy_completion = true
}
