# Egress policy. Providers are mocked: no GCP credentials.

mock_provider "google" {
  mock_resource "google_compute_address" {
    defaults = { address = "10.10.0.50" }
  }
}

variables {
  project_id                    = "test-project"
  region                        = "us-central1"
  environment                   = "test"
  name                          = "bs-proxy-test"
  network_id                    = "projects/test-project/global/networks/test"
  subnet_id                     = "projects/test-project/regions/us-central1/subnetworks/test"
  client_cidrs                  = ["10.8.0.0/28"]
  browser_service_account_email = "selenium@test-project.iam.gserviceaccount.com"
  allowed_domains               = []
}

run "chrome_cannot_bypass_the_proxy" {
  command = apply

  assert {
    condition     = jsondecode(local.chrome_policy).ProxySettings.ProxyBypassList == "<-loopback>"
    error_message = "Without <-loopback>, Chrome reaches the metadata server directly."
  }

  assert {
    condition     = jsondecode(local.chrome_policy).ProxySettings.ProxyServer == "http://10.10.0.50:3128"
    error_message = "Chrome must point at the internal proxy address."
  }

  assert {
    condition     = !strcontains(local.allowlist_conf, "http_access")
    error_message = "An empty allowlist must add no rule."
  }
}

run "non_prod_metric_and_log_are_namespaced" {
  command = apply

  assert {
    condition     = google_logging_metric.denials.name == "squid_denial_total_test" && strcontains(google_logging_metric.denials.filter, "logs/squid_access_test")
    error_message = "Environments sharing a project must not share a metric or log."
  }
}

run "prod_keeps_the_metric_name" {
  command = apply

  variables {
    environment = "prod"
  }

  assert {
    condition     = google_logging_metric.denials.name == "squid_denial_total" && strcontains(google_logging_metric.denials.filter, "logs/squid_access_prod")
    error_message = "Prod must export squid_denial_total from its own log."
  }
}

run "allowlist_adds_a_deny_rule" {
  command = apply

  variables {
    allowed_domains = [".example.com"]
  }

  assert {
    condition     = strcontains(local.allowlist_conf, "http_access deny !allowed_domains tag_allowlist")
    error_message = "A non-empty allowlist must deny everything else."
  }
}
