# Cloud Armor and redirect policy. Providers are mocked: no GCP credentials.

mock_provider "google" {}

variables {
  project_id             = "test-project"
  region                 = "us-central1"
  name                   = "bs-test"
  cloud_run_service_name = "browser-service-api-test"
  domains                = ["api.example.com"]
  blocked_region_codes   = ["KP"]
}

run "rules_and_redirect" {
  command = plan

  assert {
    condition     = toset([for r in google_compute_security_policy.this.rule : r.priority]) == toset([1000, 1500, 2000, 2001, 2002, 2003, 2004, 3000, 3100, 2147483647])
    error_message = "Unexpected Cloud Armor rule set."
  }

  assert {
    condition     = alltrue([for r in google_compute_security_policy.this.rule : r.priority < 3000 if r.action == "deny(403)"])
    error_message = "Every deny rule must be evaluated before the throttle rules."
  }

  assert {
    condition     = { for r in google_compute_security_policy.this.rule : r.priority => r.rate_limit_options[0].rate_limit_threshold[0].count if r.action == "throttle" } == { 3000 = 1000, 3100 = 100 }
    error_message = "Rate limits must be 1000 rpm authenticated and 100 rpm anonymous."
  }

  # The Cloud Armor API rejects capturing groups, which a mocked plan can't see.
  assert {
    condition = alltrue(flatten([
      for r in google_compute_security_policy.this.rule : [
        for m in r.match : [for e in m.expr : !can(regex("matches\\('[^']*\\([^?]", e.expression))]
      ]
    ]))
    error_message = "Cloud Armor regexes must use non-capturing groups."
  }

  assert {
    condition     = google_compute_url_map.http_redirect.default_url_redirect[0].https_redirect
    error_message = "HTTP must redirect to HTTPS."
  }
}

run "waf_starts_in_preview" {
  command = plan

  assert {
    condition     = { for r in google_compute_security_policy.this.rule : r.priority => r.preview if r.action == "deny(403)" } == { 1000 = false, 1500 = true, 2000 = true, 2001 = true, 2002 = true, 2003 = true, 2004 = true }
    error_message = "ZAP and OWASP rules must default to preview; the geo block stays enforced."
  }
}

run "internal_scanner_may_use_zap" {
  command = plan

  variables {
    internal_scanner_ip_ranges = ["203.0.113.7/32"]
  }

  assert {
    condition = one([
      for r in google_compute_security_policy.this.rule : r.match[0].expr[0].expression if r.priority == 1500
    ]) == "has(request.headers['user-agent']) && request.headers['user-agent'].contains('ZAP/') && !inIpRange(origin.ip, '203.0.113.7/32')"
    error_message = "The ZAP rule must skip the internal scanner range."
  }
}

run "too_many_scanner_ranges" {
  command = plan

  variables {
    internal_scanner_ip_ranges = ["10.0.0.1/32", "10.0.0.2/32", "10.0.0.3/32", "10.0.0.4/32"]
  }

  expect_failures = [var.internal_scanner_ip_ranges]
}

run "dashboard_splits_blocks_by_rule" {
  command = apply

  assert {
    condition     = strcontains(google_logging_metric.waf["blocked"].filter, "enforcedSecurityPolicy.outcome=\"DENY\"") && strcontains(google_logging_metric.waf["preview"].filter, "previewSecurityPolicy.outcome=\"DENY\"")
    error_message = "Enforced and preview denials must be counted separately."
  }

  assert {
    condition     = strcontains(google_monitoring_dashboard.waf.dashboard_json, "metric.label.rule")
    error_message = "The dashboard must break requests out by rule."
  }
}
