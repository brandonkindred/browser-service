# Policy: Selenium is only reachable through the authenticating proxy.

mock_provider "google" {
  mock_resource "google_cloud_run_service" {
    defaults = {
      status = [{ url = "https://selenium.example" }]
    }
  }
}

variables {
  project_id            = "test-project"
  region                = "us-central1"
  environment           = "test"
  service_name          = "selenium-chrome-test-00"
  service_account_email = "selenium@test-project.iam.gserviceaccount.com"
  vpc_connector_name    = "bs-conn-test"
  memory_allocation     = "2Gi"
  cpu_allocation        = "2"
}

run "only_the_proxy_takes_ingress" {
  command = apply

  assert {
    condition = [
      for c in google_cloud_run_service.selenium_standalone_chrome.template[0].spec[0].containers :
      c.name if length(c.ports) > 0
    ] == ["auth-proxy"]
    error_message = "Selenium must not be exposed directly."
  }

  assert {
    condition     = strcontains(google_secret_manager_secret_version.proxy_config.secret_data, "return 401;")
    error_message = "The proxy must reject requests without the credential."
  }

  assert {
    condition     = length(random_password.auth_token.result) >= 32
    error_message = "The token must be long."
  }
}

run "one_session_in_a_microvm" {
  command = apply

  variables {
    environment_variables = { SE_NODE_MAX_SESSIONS = "4" }
  }

  assert {
    condition     = google_cloud_run_service.selenium_standalone_chrome.template[0].metadata[0].annotations["run.googleapis.com/execution-environment"] == "gen2"
    error_message = "Selenium must run in the second generation execution environment."
  }

  assert {
    condition = flatten([
      for c in google_cloud_run_service.selenium_standalone_chrome.template[0].spec[0].containers :
      [for e in c.env : e.value if e.name == "SE_NODE_MAX_SESSIONS"]
    ]) == ["1"]
    error_message = "A replica must take one session at a time."
  }
}
