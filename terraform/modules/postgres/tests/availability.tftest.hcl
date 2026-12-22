# Policy: Cloud SQL defaults to HA with point-in-time recovery.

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

run "ha_and_pitr_by_default" {
  command = plan

  assert {
    condition     = google_sql_database_instance.this.settings[0].availability_type == "REGIONAL"
    error_message = "Cloud SQL must default to REGIONAL availability."
  }

  assert {
    condition     = google_sql_database_instance.this.settings[0].backup_configuration[0].point_in_time_recovery_enabled
    error_message = "Point-in-time recovery must be enabled."
  }

  assert {
    condition     = google_sql_database_instance.this.settings[0].backup_configuration[0].backup_retention_settings[0].retained_backups == 7
    error_message = "7 backups must be retained."
  }

  assert {
    condition     = google_sql_database_instance.this.settings[0].maintenance_window[0].day == 7
    error_message = "A maintenance window must be set."
  }
}
