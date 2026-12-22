# Policy: Redis is highly available, private, authenticated and sized to load.

mock_provider "google" {}

variables {
  project_id            = "test-project"
  region                = "us-central1"
  environment           = "test"
  network_id            = "projects/test-project/global/networks/test-vpc"
  service_account_email = "api@test-project.iam.gserviceaccount.com"
}

run "ha_private_authenticated" {
  command = plan

  assert {
    condition     = google_redis_instance.this.tier == "STANDARD_HA"
    error_message = "Redis must be STANDARD_HA."
  }

  assert {
    condition     = google_redis_instance.this.connect_mode == "PRIVATE_SERVICE_ACCESS"
    error_message = "Redis must be private."
  }

  assert {
    condition     = google_redis_instance.this.auth_enabled
    error_message = "AUTH must be enabled."
  }

  assert {
    condition     = google_redis_instance.this.memory_size_gb == 1
    error_message = "Default load fits in 1 GB."
  }
}

run "memory_grows_with_load" {
  command = plan

  variables {
    max_active_sessions     = 100000
    rate_limit_bucket_count = 4000000
  }

  assert {
    condition     = google_redis_instance.this.memory_size_gb == 5
    error_message = "Memory must follow session and bucket counts."
  }
}
