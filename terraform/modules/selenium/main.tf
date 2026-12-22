# Cloud Run service for a single Selenium standalone-chrome instance.
# Modeled directly on LookseeIaC/GCP/modules/selenium/main.tf so the deploy
# pattern (one Cloud Run service per Selenium replica, fronted by HTTPS) stays
# consistent across projects.
# Only the API holds this token. nginx, the sole ingress container, rejects
# every request without it, so VPC neighbours can't drive the browser.
resource "random_password" "auth_token" {
  length  = 48
  special = false
}

locals {
  authorization = "Basic ${base64encode("selenium:${random_password.auth_token.result}")}"
}

resource "google_secret_manager_secret" "proxy_config" {
  secret_id = "${var.service_name}-proxy-config"
  project   = var.project_id

  replication {
    auto {}
  }

  labels = var.labels
}

resource "google_secret_manager_secret_version" "proxy_config" {
  secret = google_secret_manager_secret.proxy_config.id
  secret_data = templatefile("${path.module}/nginx.conf.tftpl", {
    port = var.proxy_port
    # Matched as a regex because nginx compares plain map strings without
    # case. Base64 of an alphanumeric token has no regex metacharacters.
    authorization_pattern = local.authorization
    selenium_port         = var.port
    timeout_seconds       = var.request_timeout_seconds
  })
}

resource "google_secret_manager_secret_iam_member" "proxy_config" {
  project   = var.project_id
  secret_id = google_secret_manager_secret.proxy_config.id
  role      = "roles/secretmanager.secretAccessor"
  member    = "serviceAccount:${var.service_account_email}"
}

resource "google_cloud_run_service" "selenium_standalone_chrome" {
  name     = var.service_name
  location = var.region
  project  = var.project_id

  metadata {
    annotations = {
      "run.googleapis.com/ingress"     = var.ingress
      "run.googleapis.com/client-name" = "terraform"
    }
    labels = var.labels
  }

  template {
    metadata {
      annotations = {
        "run.googleapis.com/vpc-access-connector" = var.vpc_connector_name
        "run.googleapis.com/vpc-access-egress"    = "private-ranges-only"
        # Second generation is a microVM with a full Linux kernel, which
        # Chrome's own sandbox needs. (gVisor is the first generation.)
        "run.googleapis.com/execution-environment" = "gen2"
        "autoscaling.knative.dev/minScale"         = tostring(var.min_instances)
        "autoscaling.knative.dev/maxScale"         = tostring(var.max_instances)
        # Start nginx only once Selenium is listening.
        "run.googleapis.com/container-dependencies" = jsonencode({ "auth-proxy" = ["selenium"] })
      }
    }

    spec {
      service_account_name  = var.service_account_email
      timeout_seconds       = var.request_timeout_seconds
      container_concurrency = var.container_concurrency

      containers {
        name  = "auth-proxy"
        image = var.proxy_image

        ports {
          container_port = var.proxy_port
        }

        resources {
          limits = {
            memory = "256Mi"
            cpu    = "500m"
          }
        }

        volume_mounts {
          name       = "proxy-config"
          mount_path = "/etc/nginx/conf.d"
        }
      }

      containers {
        name  = "selenium"
        image = var.image

        startup_probe {
          tcp_socket {
            port = var.port
          }
          period_seconds    = 5
          failure_threshold = 48
          timeout_seconds   = 3
        }

        resources {
          limits = {
            memory = var.memory_allocation
            cpu    = var.cpu_allocation
          }
        }

        # Chrome managed policy that forces all browser traffic through the
        # egress proxy.
        dynamic "volume_mounts" {
          for_each = var.chrome_policy_secret_name != "" ? [1] : []
          content {
            name       = "chrome-policy"
            mount_path = "/etc/opt/chrome/policies/managed"
          }
        }

        dynamic "env" {
          # One session per replica, whatever the caller passes in.
          for_each = merge(var.environment_variables, { SE_NODE_MAX_SESSIONS = "1" })
          content {
            name  = env.key
            value = env.value
          }
        }
      }

      volumes {
        name = "proxy-config"
        secret {
          secret_name = google_secret_manager_secret.proxy_config.secret_id
          items {
            key  = google_secret_manager_secret_version.proxy_config.version
            path = "default.conf"
          }
        }
      }

      dynamic "volumes" {
        for_each = var.chrome_policy_secret_name != "" ? [1] : []
        content {
          name = "chrome-policy"
          secret {
            secret_name = var.chrome_policy_secret_name
            items {
              key  = var.chrome_policy_secret_version
              path = "proxy.json"
            }
          }
        }
      }
    }
  }

  traffic {
    percent         = 100
    latest_revision = true
  }

  # The grant must exist before a revision mounts the secret.
  depends_on = [google_secret_manager_secret_iam_member.proxy_config]

  lifecycle {
    ignore_changes = [
      # Cloud Run mutates these on its own (revisions, generated names);
      # skipping them avoids spurious diffs on every plan.
      metadata[0].annotations["run.googleapis.com/operation-id"],
      template[0].metadata[0].annotations["run.googleapis.com/operation-id"],
    ]
  }
}

# When ingress=internal we still need an IAM binding for the runtime SA to
# invoke peer Selenium services. Granting `allUsers` in combination with
# internal ingress means "anyone reachable on the VPC network", which is the
# pragmatic Selenium-grid pattern (Selenium speaks plain HTTP, not GCP auth).
resource "google_cloud_run_service_iam_member" "invoker" {
  for_each = toset(var.invoker_members)

  location = google_cloud_run_service.selenium_standalone_chrome.location
  project  = google_cloud_run_service.selenium_standalone_chrome.project
  service  = google_cloud_run_service.selenium_standalone_chrome.name
  role     = "roles/run.invoker"
  member   = each.value
}
