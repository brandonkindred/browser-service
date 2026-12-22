# Policy: Cloud SQL is reachable over private IP only. Providers are mocked, so
# this needs no GCP credentials.

mock_provider "google" {}
mock_provider "random" {}

variables {
  project_id            = "test-project"
  region                = "us-central1"
  environment           = "test"
  tier                  = "db-custom-1-3840"
  network_id            = "projects/test-project/global/networks/test-vpc"
  database_name         = "browser_service"
  database_user         = "browser_service"
  service_account_email = "api@test-project.iam.gserviceaccount.com"
}

run "cloud_sql_has_no_public_ip" {
  command = plan

  assert {
    condition     = google_sql_database_instance.this.settings[0].ip_configuration[0].ipv4_enabled == false
    error_message = "Cloud SQL must not have a public IPv4 address."
  }

  assert {
    condition     = google_sql_database_instance.this.settings[0].ip_configuration[0].private_network == var.network_id
    error_message = "Cloud SQL must be attached to the VPC over private IP."
  }

  assert {
    condition     = length(google_sql_database_instance.this.settings[0].ip_configuration[0].authorized_networks) == 0
    error_message = "Cloud SQL must have no authorized networks."
  }
}
