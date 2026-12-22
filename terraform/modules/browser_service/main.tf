resource "google_cloud_run_service" "api" {
  name     = var.service_name
  location = var.region
  project  = var.project_id

  metadata {
    annotations = merge(
      {
        "run.googleapis.com/ingress"     = var.ingress
        "run.googleapis.com/client-name" = "terraform"
      },
      var.disable_invoker_check ? { "run.googleapis.com/invoker-iam-disabled" = "true" } : {},
      var.binary_authorization ? { "run.googleapis.com/binary-authorization" = "default" } : {},
    )
    labels = var.labels
  }

  template {
    metadata {
      annotations = {
        "run.googleapis.com/vpc-access-connector" = var.vpc_connector_name
        # all-traffic so calls to internal-ingress Selenium services traverse
        # the VPC (otherwise the public *.run.app URL is reached over the
        # internet and rejected by ingress=internal).
        "run.googleapis.com/vpc-access-egress" = "all-traffic"
        # Both pinned to 1 by root-level validations on browser_service_{min,max}_instances —
        # SessionRegistry holds session state per-JVM, so neither horizontal scale (> 1) nor
        # scale-to-zero (< 1) is safe. See issue #119 / docs/capacity.md.
        "autoscaling.knative.dev/minScale" = tostring(var.min_instances)
        "autoscaling.knative.dev/maxScale" = tostring(var.max_instances)
      }
    }

    spec {
      service_account_name  = var.service_account_email
      timeout_seconds       = var.request_timeout_seconds
      container_concurrency = var.container_concurrency

      containers {
        image = var.image

        ports {
          container_port = var.port
        }

        # /healthz has no dependency checks, so a database outage does not
        # restart the instance and drop its in-memory sessions.
        liveness_probe {
          http_get {
            path = "/healthz"
          }
          initial_delay_seconds = 60
          period_seconds        = 30
          failure_threshold     = 3
        }

        resources {
          limits = {
            memory = var.memory
            cpu    = var.cpu
          }
        }

        env {
          name  = "DATABASE_URL"
          value = var.database_url
        }

        env {
          name  = "DATABASE_USERNAME"
          value = var.database_username
        }

        env {
          name = "DATABASE_PASSWORD"
          value_from {
            secret_key_ref {
              name = var.database_password_secret_name
              key  = "latest"
            }
          }
        }

        # Read for every new connection, so a rotated password needs no restart.
        env {
          name  = "DATABASE_PASSWORD_FILE"
          value = "/secrets/database/password"
        }

        volume_mounts {
          name       = "database-password"
          mount_path = "/secrets/database"
        }

        env {
          name  = "SELENIUM_GRID_URLS"
          value = join(",", var.selenium_grid_urls)
        }

        env {
          name = "SELENIUM_GRID_TOKENS"
          value_from {
            secret_key_ref {
              name = var.selenium_tokens_secret_name
              key  = var.selenium_tokens_secret_version
            }
          }
        }

        env {
          name  = "REDIS_HOSTS"
          value = var.redis_url
        }

        env {
          name = "REDIS_PASSWORD"
          value_from {
            secret_key_ref {
              name = var.redis_password_secret_name
              key  = var.redis_password_secret_version
            }
          }
        }

        dynamic "env" {
          for_each = var.webdriver_api_keys_secret_name != "" ? [1] : []
          content {
            name = "WEBDRIVER_API_KEYS"
            value_from {
              secret_key_ref {
                name = var.webdriver_api_keys_secret_name
                key  = var.webdriver_api_keys_secret_version
              }
            }
          }
        }

        dynamic "env" {
          for_each = var.extra_env
          content {
            name  = env.key
            value = env.value
          }
        }
      }

      volumes {
        name = "database-password"
        secret {
          secret_name = var.database_password_secret_name
          items {
            key  = "latest"
            path = "password"
          }
        }
      }
    }
  }

  traffic {
    percent         = 100
    latest_revision = true
  }

  lifecycle {
    ignore_changes = [
      metadata[0].annotations["run.googleapis.com/operation-id"],
      template[0].metadata[0].annotations["run.googleapis.com/operation-id"],
    ]
  }
}

resource "google_cloud_run_service_iam_member" "public" {
  count = var.allow_public ? 1 : 0

  location = google_cloud_run_service.api.location
  project  = google_cloud_run_service.api.project
  service  = google_cloud_run_service.api.name
  role     = "roles/run.invoker"
  member   = "allUsers"
}

resource "google_cloud_run_service_iam_member" "invoker" {
  # Filter out allUsers when allow_public is true — it's already bound by
  # the resource above, and binding the same member/role twice causes a
  # plan-time IAM conflict.
  for_each = toset([for m in var.invoker_members : m if !(var.allow_public && m == "allUsers")])

  location = google_cloud_run_service.api.location
  project  = google_cloud_run_service.api.project
  service  = google_cloud_run_service.api.name
  role     = "roles/run.invoker"
  member   = each.value
}
