# Creates the GCS buckets that hold Terraform state for the main stack.
# Run once per project, before the main stack's first `terraform init`.
# This config keeps its own state locally: it can't store state in buckets
# it has not created yet.

terraform {
  required_version = ">= 1.9.0"

  required_providers {
    google = {
      source  = "hashicorp/google"
      version = ">= 5.0.0, < 7.0.0"
    }
  }
}

provider "google" {
  project = var.project_id
}

resource "google_project_service" "storage" {
  project            = var.project_id
  service            = "storage.googleapis.com"
  disable_on_destroy = false
}

# Prod is a separate resource because `prevent_destroy` must be a literal; it
# can't vary across `for_each` instances.
resource "google_storage_bucket" "prod" {
  project  = var.project_id
  name     = "${var.project_id}-tfstate-prod"
  location = var.location

  force_destroy               = false
  uniform_bucket_level_access = true
  public_access_prevention    = "enforced"

  versioning {
    enabled = true
  }

  lifecycle {
    prevent_destroy = true
  }

  depends_on = [google_project_service.storage]
}

resource "google_storage_bucket" "nonprod" {
  for_each = toset(["dev", "staging"])

  project  = var.project_id
  name     = "${var.project_id}-tfstate-${each.key}"
  location = var.location

  force_destroy               = false
  uniform_bucket_level_access = true
  public_access_prevention    = "enforced"

  versioning {
    enabled = true
  }

  depends_on = [google_project_service.storage]
}
