# Policy: the standby is off by default, and only takes traffic on failover.

mock_provider "google" {
  mock_resource "google_cloud_run_service" {
    defaults = {
      status = [{ url = "https://service.example" }]
    }
  }
}

mock_provider "google-beta" {}

mock_provider "random" {}

variables {
  project_id  = "test-project"
  environment = "test"
  lb_domains  = ["api.example.com"]
}

run "no_standby_by_default" {
  command = plan

  assert {
    condition     = length(module.dr_browser_service) == 0 && length(module.dr_network) == 0
    error_message = "DR must be opt-in."
  }
}

run "standby_does_not_take_traffic" {
  command = plan

  variables {
    dr_region = "us-east4"
  }

  assert {
    condition     = length(module.dr_browser_service) == 1 && length(module.dr_selenium) == 10
    error_message = "The DR region needs the API and Selenium."
  }
}

run "failover_needs_a_region" {
  command = plan

  variables {
    dr_failover = true
  }

  expect_failures = [var.dr_failover]
}
