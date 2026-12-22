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
    condition     = toset([for r in google_compute_security_policy.this.rule : r.priority]) == toset([1000, 2000, 2001, 2002, 2003, 2004, 3000, 3100, 2147483647])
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
