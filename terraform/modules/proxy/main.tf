# Forward proxy that all Selenium browser traffic leaves through.
#
# Runs on Compute Engine behind an internal passthrough load balancer. Cloud Run
# can't host it: it only serves HTTP requests addressed to its own hostname and
# does not accept forward-proxy CONNECT tunnels.

locals {
  port = 3128

  # Log-based metrics and log names are project-wide, so environments sharing a
  # project need their own. Prod keeps the unsuffixed metric name that
  # dashboards and alerts use.
  log_name    = "squid_access_${var.environment}"
  metric_name = var.environment == "prod" ? "squid_denial_total" : "squid_denial_total_${var.environment}"

  allowlist_conf = length(var.allowed_domains) == 0 ? "# no domain allowlist\n" : join("\n", [
    "acl allowed_domains dstdomain ${join(" ", var.allowed_domains)}",
    "http_access deny !allowed_domains tag_allowlist",
    "",
  ])

  # Chrome reads managed policy above command-line flags, client capabilities
  # and extensions, so a session can't opt out.
  chrome_policy = jsonencode({
    ProxySettings = {
      ProxyMode   = "fixed_servers"
      ProxyServer = "http://${google_compute_address.proxy.address}:${local.port}"
      # Without this, Chrome connects to localhost and link-local addresses
      # (including the metadata server) directly, skipping the proxy.
      ProxyBypassList = "<-loopback>"
    }
    # Neither WebRTC's UDP nor QUIC goes through an HTTP proxy.
    WebRtcIPHandling = "disable_non_proxied_udp"
    QuicAllowed      = false
    # A replica serves one tenant after another: pages and sessions must not
    # read its filesystem.
    URLBlocklist = ["file://*"]
  })
}

resource "google_service_account" "proxy" {
  project      = var.project_id
  account_id   = "bs-proxy-${var.environment}"
  display_name = "Browser egress proxy (${var.environment})"
}

resource "google_project_iam_member" "proxy_telemetry" {
  for_each = toset(["roles/logging.logWriter", "roles/monitoring.metricWriter"])

  project = var.project_id
  role    = each.value
  member  = "serviceAccount:${google_service_account.proxy.email}"
}

resource "google_compute_address" "proxy" {
  project      = var.project_id
  name         = "${var.name}-ip"
  region       = var.region
  subnetwork   = var.subnet_id
  address_type = "INTERNAL"
}

resource "google_compute_instance_template" "proxy" {
  project      = var.project_id
  name_prefix  = "${var.name}-"
  region       = var.region
  machine_type = var.machine_type
  tags         = [var.name, "iap-ssh"]
  labels       = var.labels

  disk {
    source_image = "debian-cloud/debian-12"
    boot         = true
    auto_delete  = true
    disk_size_gb = 20
  }

  # No access_config: no public IP. Outbound traffic goes through Cloud NAT.
  network_interface {
    subnetwork = var.subnet_id
  }

  metadata_startup_script = templatefile("${path.module}/startup.sh.tftpl", {
    squid_conf     = file("${path.module}/squid.conf")
    client_cidrs   = join("\n", var.client_cidrs)
    allowlist_conf = local.allowlist_conf
    log_name       = local.log_name
  })

  service_account {
    email  = google_service_account.proxy.email
    scopes = ["cloud-platform"]
  }

  shielded_instance_config {
    enable_secure_boot = true
  }

  lifecycle {
    create_before_destroy = true
  }
}

resource "google_compute_health_check" "proxy" {
  project             = var.project_id
  name                = "${var.name}-hc"
  check_interval_sec  = 10
  timeout_sec         = 5
  healthy_threshold   = 2
  unhealthy_threshold = 3

  tcp_health_check {
    port = local.port
  }
}

resource "google_compute_region_instance_group_manager" "proxy" {
  project            = var.project_id
  name               = "${var.name}-mig"
  region             = var.region
  base_instance_name = var.name
  target_size        = var.instance_count

  version {
    instance_template = google_compute_instance_template.proxy.id
  }

  auto_healing_policies {
    health_check      = google_compute_health_check.proxy.id
    initial_delay_sec = 300
  }

  update_policy {
    type                  = "PROACTIVE"
    minimal_action        = "REPLACE"
    max_surge_fixed       = 3
    max_unavailable_fixed = 0
  }
}

resource "google_compute_region_backend_service" "proxy" {
  project               = var.project_id
  name                  = "${var.name}-backend"
  region                = var.region
  load_balancing_scheme = "INTERNAL"
  protocol              = "TCP"
  health_checks         = [google_compute_health_check.proxy.id]

  backend {
    group          = google_compute_region_instance_group_manager.proxy.instance_group
    balancing_mode = "CONNECTION"
  }
}

resource "google_compute_forwarding_rule" "proxy" {
  project               = var.project_id
  name                  = var.name
  region                = var.region
  load_balancing_scheme = "INTERNAL"
  backend_service       = google_compute_region_backend_service.proxy.id
  ip_address            = google_compute_address.proxy.address
  ip_protocol           = "TCP"
  ports                 = [tostring(local.port)]
  network               = var.network_id
  subnetwork            = var.subnet_id
}

resource "google_compute_firewall" "clients" {
  project       = var.project_id
  name          = "${var.name}-allow-clients"
  network       = var.network_id
  source_ranges = var.client_cidrs
  target_tags   = [var.name]

  allow {
    protocol = "tcp"
    ports    = [tostring(local.port)]
  }
}

resource "google_compute_firewall" "health_checks" {
  project       = var.project_id
  name          = "${var.name}-allow-health-checks"
  network       = var.network_id
  source_ranges = ["35.191.0.0/16", "130.211.0.0/22"]
  target_tags   = [var.name]

  allow {
    protocol = "tcp"
    ports    = [tostring(local.port)]
  }
}

# Counts denied requests by rule, for the dashboard and alert.
resource "google_logging_metric" "denials" {
  project = var.project_id
  name    = local.metric_name
  filter  = "resource.type=\"gce_instance\" AND logName=\"projects/${var.project_id}/logs/${local.log_name}\" AND jsonPayload.squid_status:\"DENIED\""

  metric_descriptor {
    metric_kind = "DELTA"
    value_type  = "INT64"

    labels {
      key        = "rule"
      value_type = "STRING"
    }
  }

  label_extractors = {
    rule = "EXTRACT(jsonPayload.rule)"
  }
}

# The Chrome policy isn't secret. Secret Manager is how Cloud Run mounts a file.
resource "google_secret_manager_secret" "chrome_policy" {
  project   = var.project_id
  secret_id = "${var.name}-chrome-policy"
  labels    = var.labels

  replication {
    auto {}
  }
}

resource "google_secret_manager_secret_version" "chrome_policy" {
  secret      = google_secret_manager_secret.chrome_policy.id
  secret_data = local.chrome_policy
}

resource "google_secret_manager_secret_iam_member" "browser_reads_policy" {
  project   = var.project_id
  secret_id = google_secret_manager_secret.chrome_policy.secret_id
  role      = "roles/secretmanager.secretAccessor"
  member    = "serviceAccount:${var.browser_service_account_email}"
}
