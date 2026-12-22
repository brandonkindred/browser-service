# Policy: the database password rotates, and old versions stay usable.

mock_provider "google" {}
mock_provider "random" {}
mock_provider "time" {}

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

run "rotates_every_90_days" {
  command = apply

  assert {
    condition     = time_rotating.db_password.rotation_days == 90
    error_message = "The password must rotate every 90 days."
  }

  assert {
    condition     = random_password.db.keepers.rotation == time_rotating.db_password.id
    error_message = "A new rotation period must produce a new password."
  }

  assert {
    condition     = google_secret_manager_secret_version.db_password_current.deletion_policy == "ABANDON"
    error_message = "Old versions must stay readable for rollback."
  }

  assert {
    condition     = contains([for f in google_sql_database_instance.this.settings[0].database_flags : "${f.name}=${f.value}"], "log_connections=on")
    error_message = "Reconnects must be logged."
  }
}
