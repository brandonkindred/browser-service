# Policy: the DR replica follows the primary until promoted.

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
  replica_region        = "us-east4"
}

run "replica_follows_primary" {
  command = plan

  assert {
    condition     = google_sql_database_instance.replica[0].region == "us-east4"
    error_message = "The replica must be in the DR region."
  }

  assert {
    condition     = google_sql_database_instance.replica[0].instance_type == "READ_REPLICA_INSTANCE"
    error_message = "Before failover it is a read replica."
  }

  assert {
    condition     = !google_sql_database_instance.replica[0].settings[0].ip_configuration[0].ipv4_enabled
    error_message = "The replica must have no public IP."
  }
}

run "promoted_replica_is_backed_up" {
  command = plan

  variables {
    replica_promoted = true
  }

  assert {
    condition     = google_sql_database_instance.replica[0].settings[0].backup_configuration[0].point_in_time_recovery_enabled
    error_message = "A promoted replica needs PITR."
  }

  assert {
    condition     = length(google_sql_user.replica) == 1
    error_message = "Password changes must reach the promoted database."
  }
}
