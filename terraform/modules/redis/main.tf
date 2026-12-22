# Shared state for the session registry and rate-limit buckets.

locals {
  # Doubled for fragmentation and replication buffers. 1 GB is the smallest
  # STANDARD_HA size.
  data_bytes     = var.max_active_sessions * 2048 + var.rate_limit_bucket_count * 512
  memory_size_gb = max(1, ceil(local.data_bytes * 2 / 1073741824))
}

resource "google_redis_instance" "this" {
  name           = "browser-service-redis-${var.environment}"
  project        = var.project_id
  region         = var.region
  tier           = "STANDARD_HA"
  memory_size_gb = local.memory_size_gb
  redis_version  = "REDIS_7_2"

  # Private address from the VPC's private services range; no public endpoint.
  authorized_network = var.network_id
  connect_mode       = "PRIVATE_SERVICE_ACCESS"
  auth_enabled       = true

  # Never drop a live session to make room. Writes fail instead.
  redis_configs = {
    maxmemory-policy = "noeviction"
  }

  maintenance_policy {
    weekly_maintenance_window {
      day = "SUNDAY"
      start_time {
        hours = 8
      }
    }
  }

  labels = var.labels
}

resource "google_secret_manager_secret" "auth" {
  secret_id = "browser-service-redis-${var.environment}-auth"
  project   = var.project_id

  replication {
    auto {}
  }

  labels = var.labels
}

resource "google_secret_manager_secret_version" "auth" {
  secret      = google_secret_manager_secret.auth.id
  secret_data = google_redis_instance.this.auth_string
}

resource "google_secret_manager_secret_iam_member" "accessor" {
  project   = var.project_id
  secret_id = google_secret_manager_secret.auth.id
  role      = "roles/secretmanager.secretAccessor"
  member    = "serviceAccount:${var.service_account_email}"
}
