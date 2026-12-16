variable "name" {
  description = "Prefix for every demo resource."
  type        = string
  default     = "carebridge-demo"

  validation {
    condition     = can(regex("^[a-z][a-z0-9-]{2,40}$", var.name))
    error_message = "name: lower-case letters, digits and dashes, 3–41 characters."
  }
}

variable "domain" {
  description = "Public host name of the demo (DNS CNAME to the web service; Render issues its TLS certificate)."
  type        = string

  validation {
    condition     = can(regex("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$", var.domain))
    error_message = "domain must be a bare host name such as demo.carebridge.example."
  }
}

variable "region" {
  description = "Render region for every resource (private networking works within one region)."
  type        = string
  default     = "frankfurt"
}

variable "image_repository" {
  description = "Registry path the image workflow pushes to, e.g. ghcr.io/<owner>."
  type        = string
}

variable "image_tag" {
  description = "Immutable image tag to deploy (the git commit SHA)."
  type        = string

  validation {
    condition     = can(regex("^[0-9a-f]{40}$", var.image_tag))
    error_message = "image_tag must be a full 40-character commit SHA; mutable tags like latest are refused."
  }
}

variable "registry_username" {
  description = "Registry user for private images; empty for public images."
  type        = string
  default     = ""
}

variable "registry_token" {
  description = "Read-only registry token for private images (TF_VAR_registry_token)."
  type        = string
  default     = ""
  sensitive   = true
}

variable "service_plan" {
  description = "Render instance plan for the API and web services."
  type        = string
  default     = "starter"
}

variable "postgres_plan" {
  description = "Managed PostgreSQL plan."
  type        = string
  default     = "basic_256mb"
}

variable "postgres_sslmode" {
  description = "JDBC sslmode; the API refuses to start a hosted environment without TLS to its database."
  type        = string
  default     = "require"

  validation {
    condition     = contains(["require", "verify-ca", "verify-full"], var.postgres_sslmode)
    error_message = "postgres_sslmode must be require, verify-ca or verify-full."
  }
}

variable "ai_provider" {
  description = "Model provider. The public demo runs the deterministic mock only: notes never leave the API."
  type        = string
  default     = "mock"

  validation {
    condition     = var.ai_provider == "mock"
    error_message = "The public demo only runs AI_PROVIDER=mock (no hosted or local model is wired in for v1)."
  }
}

variable "document_disk_gb" {
  description = "Size of the persistent disk for synthetic note files (content-addressed, one per note version)."
  type        = number
  default     = 1

  validation {
    condition     = var.document_disk_gb >= 1 && var.document_disk_gb <= 10
    error_message = "document_disk_gb must be between 1 and 10."
  }
}
