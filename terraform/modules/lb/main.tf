# Global external HTTPS load balancer in front of the Cloud Run API, with a
# Cloud Armor policy.
#
# Cloud Armor evaluates rules from the lowest priority number up and stops at
# the first match. A request within its rate limit counts as a match and is
# allowed, so every deny rule must come before the throttle rules.

locals {
  # WebDriver script execution carries arbitrary JavaScript in the body, which
  # the injection rule sets would reject by design.
  script_paths = "^(?:/v1/sessions/[^/]+|/wd/hub/session/[^/]+)/execute(?:/sync|/async)?$"

  injection_rules = {
    "sqli-stable" = 2000
    "xss-stable"  = 2001
    "rce-stable"  = 2002
    "lfi-stable"  = 2003
  }

  # Cloud Armor allows 5 subexpressions per rule: two go to the header match,
  # which leaves three for scanner ranges.
  zap_expression = join(" && ", concat(
    ["has(request.headers['user-agent'])", "request.headers['user-agent'].contains('ZAP/')"],
    [for range in var.internal_scanner_ip_ranges : "!inIpRange(origin.ip, '${range}')"],
  ))
}

resource "google_compute_security_policy" "this" {
  project = var.project_id
  name    = "${var.name}-armor"

  dynamic "rule" {
    for_each = length(var.blocked_region_codes) > 0 ? [1] : []
    content {
      description = "Geo block"
      priority    = 1000
      action      = "deny(403)"
      preview     = false
      match {
        expr {
          expression = "origin.region_code.matches('^(?:${join("|", var.blocked_region_codes)})$')"
        }
      }
    }
  }

  # Only the listed ranges may scan with ZAP. They still face every rule below.
  rule {
    description = "Block ZAP scanner user agent"
    priority    = 1500
    action      = "deny(403)"
    preview     = var.waf_preview
    match {
      expr {
        expression = local.zap_expression
      }
    }
  }

  dynamic "rule" {
    for_each = local.injection_rules
    content {
      description = "OWASP ${rule.key}"
      priority    = rule.value
      action      = "deny(403)"
      preview     = var.waf_preview
      match {
        expr {
          expression = "!request.path.matches('${local.script_paths}') && evaluatePreconfiguredWaf('${rule.key}', {'sensitivity': 1})"
        }
      }
    }
  }

  # The rule set only allows GET, HEAD, POST and OPTIONS. The API also needs
  # DELETE to close sessions.
  rule {
    description = "OWASP methodenforcement-stable"
    priority    = 2004
    action      = "deny(403)"
    preview     = var.waf_preview
    match {
      expr {
        expression = "request.method != 'DELETE' && evaluatePreconfiguredWaf('methodenforcement-stable', {'sensitivity': 1})"
      }
    }
  }

  # Cloud Armor can't validate tokens, so "authenticated" means "sent an
  # Authorization header". The API still rejects bad credentials.
  rule {
    description = "Rate limit per IP, with Authorization header"
    priority    = 3000
    action      = "throttle"
    match {
      expr {
        expression = "has(request.headers['authorization'])"
      }
    }
    rate_limit_options {
      conform_action = "allow"
      exceed_action  = "deny(429)"
      enforce_on_key = "IP"
      rate_limit_threshold {
        count        = var.authenticated_rpm
        interval_sec = 60
      }
    }
  }

  rule {
    description = "Rate limit per IP, anonymous"
    priority    = 3100
    action      = "throttle"
    match {
      versioned_expr = "SRC_IPS_V1"
      config {
        src_ip_ranges = ["*"]
      }
    }
    rate_limit_options {
      conform_action = "allow"
      exceed_action  = "deny(429)"
      enforce_on_key = "IP"
      rate_limit_threshold {
        count        = var.anonymous_rpm
        interval_sec = 60
      }
    }
  }

  # Cloud Armor requires a default rule at the lowest priority.
  rule {
    description = "Default allow"
    priority    = 2147483647
    action      = "allow"
    match {
      versioned_expr = "SRC_IPS_V1"
      config {
        src_ip_ranges = ["*"]
      }
    }
  }
}

resource "google_compute_region_network_endpoint_group" "api" {
  project               = var.project_id
  name                  = "${var.name}-neg"
  region                = var.region
  network_endpoint_type = "SERVERLESS"

  cloud_run {
    service = var.cloud_run_service_name
  }
}

# Standby region. Always registered, attached to the backend only on failover.
resource "google_compute_region_network_endpoint_group" "dr" {
  count = var.dr_region != "" ? 1 : 0

  project               = var.project_id
  name                  = "${var.name}-neg-dr"
  region                = var.dr_region
  network_endpoint_type = "SERVERLESS"

  cloud_run {
    service = var.dr_service_name
  }
}

# Exactly one region at a time: with two serverless backends the load balancer
# would send each user to the nearest, including to a read-only standby.
#
# No health_checks or timeout_sec: serverless NEG backends support neither.
# Instance health is covered by the Cloud Run liveness probe on /healthz.
resource "google_compute_backend_service" "api" {
  project               = var.project_id
  name                  = "${var.name}-backend"
  load_balancing_scheme = "EXTERNAL_MANAGED"
  security_policy       = google_compute_security_policy.this.id

  backend {
    group = var.serve_from_dr ? google_compute_region_network_endpoint_group.dr[0].id : google_compute_region_network_endpoint_group.api.id
  }

  log_config {
    enable = true
  }
}

resource "google_compute_global_address" "this" {
  project = var.project_id
  name    = "${var.name}-ip"
}

# A managed certificate's domains are immutable, so the name carries a hash of
# them and the replacement is created before the old one is destroyed.
resource "google_compute_managed_ssl_certificate" "this" {
  project = var.project_id
  name    = "${var.name}-cert-${substr(md5(join(",", var.domains)), 0, 8)}"

  managed {
    domains = var.domains
  }

  lifecycle {
    create_before_destroy = true
  }
}

resource "google_compute_url_map" "https" {
  project         = var.project_id
  name            = "${var.name}-https"
  default_service = google_compute_backend_service.api.id
}

resource "google_compute_target_https_proxy" "this" {
  project          = var.project_id
  name             = "${var.name}-https-proxy"
  url_map          = google_compute_url_map.https.id
  ssl_certificates = [google_compute_managed_ssl_certificate.this.id]
}

resource "google_compute_global_forwarding_rule" "https" {
  project               = var.project_id
  name                  = "${var.name}-https"
  load_balancing_scheme = "EXTERNAL_MANAGED"
  ip_address            = google_compute_global_address.this.id
  port_range            = "443"
  target                = google_compute_target_https_proxy.this.id
}

resource "google_compute_url_map" "http_redirect" {
  project = var.project_id
  name    = "${var.name}-http-redirect"

  default_url_redirect {
    https_redirect         = true
    redirect_response_code = "MOVED_PERMANENTLY_DEFAULT"
    strip_query            = false
  }
}

resource "google_compute_target_http_proxy" "redirect" {
  project = var.project_id
  name    = "${var.name}-http-proxy"
  url_map = google_compute_url_map.http_redirect.id
}

resource "google_compute_global_forwarding_rule" "http" {
  project               = var.project_id
  name                  = "${var.name}-http"
  load_balancing_scheme = "EXTERNAL_MANAGED"
  ip_address            = google_compute_global_address.this.id
  port_range            = "80"
  target                = google_compute_target_http_proxy.redirect.id
}
