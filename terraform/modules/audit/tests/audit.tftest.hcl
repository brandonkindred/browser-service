# Retention and layout policy. Providers are mocked: no GCP credentials.

mock_provider "google" {
  mock_resource "google_logging_project_sink" {
    defaults = {
      writer_identity = "serviceAccount:sink@example.iam.gserviceaccount.com"
    }
  }
  mock_data "google_project" {
    defaults = {
      number = "123456789"
    }
  }
}

mock_provider "google-beta" {}

variables {
  project_id    = "test-project"
  name          = "bs-test"
  location      = "us-central1"
  dataset_id    = "audit_logs"
  service_names = ["api", "api-dr"]
}

run "table_layout_and_retention" {
  command = apply

  assert {
    condition     = google_bigquery_table.session_events.table_id == "session_events" && tolist(google_bigquery_table.session_events.clustering) == tolist(["caller_id"])
    error_message = "session_events must be clustered by caller_id."
  }

  assert {
    condition     = google_bigquery_table.session_events.time_partitioning[0].type == "DAY" && google_bigquery_table.session_events.time_partitioning[0].field == "timestamp"
    error_message = "The table must be partitioned by date."
  }

  assert {
    condition     = google_bigquery_table.session_events.time_partitioning[0].expiration_ms == 220924800000
    error_message = "Rows must expire after 7 years."
  }

  assert {
    condition     = google_bigquery_table.session_events.deletion_protection
    error_message = "The audit table must be protected from deletion."
  }

  assert {
    condition     = toset([for c in jsondecode(google_bigquery_table.session_events.schema) : c.name]) == toset(["timestamp", "event_type", "action", "outcome", "reason", "caller_id", "tenant_id", "session_id", "jti", "client_ip", "forwarded_for", "target_url", "request_id", "insert_id"])
    error_message = "Unexpected audit columns."
  }

  assert {
    condition     = strcontains(google_logging_project_sink.events.filter, "service_name=(\"api\" OR \"api-dr\")") && strcontains(google_logging_project_sink.events.filter, "jsonPayload.log_type=\"session_audit\"")
    error_message = "The sink must take only the audit lines of the API services."
  }
}
