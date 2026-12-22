# Session audit trail: Cloud Logging sink -> Pub/Sub -> BigQuery.
#
# A sink can write to BigQuery directly, but then Google names the table after the
# log and picks its schema, with no clustering. Going through a Pub/Sub BigQuery
# subscription lets the table be defined here, and still lands rows in seconds.

terraform {
  required_providers {
    google = {
      source = "hashicorp/google"
      # message_transforms
      version = ">= 6.30.0, < 7.0.0"
    }
    google-beta = {
      source  = "hashicorp/google-beta"
      version = ">= 6.30.0, < 7.0.0"
    }
  }
}

locals {
  # 7 years, including two leap days.
  retention_ms = 2557 * 24 * 60 * 60 * 1000

  columns = {
    timestamp     = { type = "TIMESTAMP", mode = "REQUIRED", description = "When the event happened (app clock, UTC)." }
    event_type    = { type = "STRING", mode = "NULLABLE", description = "CREATE, NAVIGATE, CLOSE, DOM_ACTION or SCREENSHOT." }
    action        = { type = "STRING", mode = "NULLABLE", description = "Operation, e.g. element.action." }
    outcome       = { type = "STRING", mode = "NULLABLE", description = "SUCCESS, FAILURE, BLOCKED or DENIED." }
    reason        = { type = "STRING", mode = "NULLABLE", description = "Why the outcome was not SUCCESS." }
    caller_id     = { type = "STRING", mode = "NULLABLE", description = "PII: tenant_id:sub of the caller." }
    tenant_id     = { type = "STRING", mode = "NULLABLE", description = "Tenant of the caller." }
    session_id    = { type = "STRING", mode = "NULLABLE", description = "Browser session." }
    jti           = { type = "STRING", mode = "NULLABLE", description = "Id of the access token." }
    client_ip     = { type = "STRING", mode = "NULLABLE", description = "PII: client address." }
    forwarded_for = { type = "STRING", mode = "NULLABLE", description = "PII: raw X-Forwarded-For. Entries before client_ip are client-supplied." }
    target_url    = { type = "STRING", mode = "NULLABLE", description = "PII: URL navigated to, credentials removed." }
    request_id    = { type = "STRING", mode = "NULLABLE", description = "Correlation id (X-Request-Id)." }
    insert_id     = { type = "STRING", mode = "NULLABLE", description = "Log entry id. Delivery is at least once: deduplicate on it." }
  }

  pubsub_agent = "serviceAccount:service-${data.google_project.this.number}@gcp-sa-pubsub.iam.gserviceaccount.com"
}

data "google_project" "this" {
  project_id = var.project_id
}

# Google creates the Pub/Sub service agent on first use, and roles cannot be
# granted to one that does not exist yet. Ask for it before the grants below.
resource "google_project_service_identity" "pubsub" {
  provider = google-beta
  project  = var.project_id
  service  = "pubsub.googleapis.com"
}

resource "google_bigquery_dataset" "audit" {
  project    = var.project_id
  dataset_id = var.dataset_id
  location   = var.location
  labels     = var.labels

  delete_contents_on_destroy = false
}

resource "google_bigquery_table" "session_events" {
  project    = var.project_id
  dataset_id = google_bigquery_dataset.audit.dataset_id
  table_id   = "session_events"
  labels     = merge(var.labels, { contains_pii = "true" })

  deletion_protection = true
  clustering          = ["caller_id"]

  # Expires rows, one day-partition at a time. Not expiration_time, which would
  # drop the whole table on a date.
  time_partitioning {
    type          = "DAY"
    field         = "timestamp"
    expiration_ms = local.retention_ms
  }

  schema = jsonencode([for name, column in local.columns : merge({ name = name }, column)])
}

resource "google_pubsub_topic" "events" {
  project = var.project_id
  name    = "${var.name}-audit"
  labels  = var.labels
}

# Messages BigQuery rejects are kept here instead of expiring unseen.
resource "google_pubsub_topic" "dead_letter" {
  project = var.project_id
  name    = "${var.name}-audit-dead-letter"
  labels  = var.labels
}

resource "google_pubsub_subscription" "dead_letter" {
  project                    = var.project_id
  name                       = "${var.name}-audit-dead-letter"
  topic                      = google_pubsub_topic.dead_letter.id
  message_retention_duration = "604800s"
  labels                     = var.labels

  expiration_policy {
    ttl = ""
  }
}

resource "google_logging_project_sink" "events" {
  project                = var.project_id
  name                   = "${var.name}-audit"
  destination            = "pubsub.googleapis.com/${google_pubsub_topic.events.id}"
  filter                 = "resource.type=\"cloud_run_revision\" AND resource.labels.service_name=(\"${join("\" OR \"", var.service_names)}\") AND jsonPayload.log_type=\"session_audit\""
  unique_writer_identity = true
}

resource "google_pubsub_topic_iam_member" "sink" {
  project = var.project_id
  topic   = google_pubsub_topic.events.name
  role    = "roles/pubsub.publisher"
  member  = google_logging_project_sink.events.writer_identity
}

resource "google_pubsub_topic_iam_member" "dead_letter" {
  project = var.project_id
  topic   = google_pubsub_topic.dead_letter.name
  role    = "roles/pubsub.publisher"
  member  = local.pubsub_agent

  depends_on = [google_project_service_identity.pubsub]
}

resource "google_bigquery_table_iam_member" "writer" {
  project    = var.project_id
  dataset_id = google_bigquery_dataset.audit.dataset_id
  table_id   = google_bigquery_table.session_events.table_id
  role       = "roles/bigquery.dataEditor"
  member     = local.pubsub_agent

  depends_on = [google_project_service_identity.pubsub]
}

resource "google_pubsub_subscription" "bigquery" {
  project                    = var.project_id
  name                       = "${var.name}-audit-bigquery"
  topic                      = google_pubsub_topic.events.id
  message_retention_duration = "604800s"
  labels                     = var.labels

  expiration_policy {
    ttl = ""
  }

  message_transforms {
    javascript_udf {
      function_name = "toRow"
      code          = file("${path.module}/transform.js")
    }
  }

  bigquery_config {
    table               = "${var.project_id}.${google_bigquery_dataset.audit.dataset_id}.${google_bigquery_table.session_events.table_id}"
    use_table_schema    = true
    drop_unknown_fields = true
  }

  dead_letter_policy {
    dead_letter_topic     = google_pubsub_topic.dead_letter.id
    max_delivery_attempts = 20
  }

  depends_on = [google_bigquery_table_iam_member.writer]
}

# Lets Pub/Sub acknowledge a message it has moved to the dead letter.
resource "google_pubsub_subscription_iam_member" "dead_letter_source" {
  project      = var.project_id
  subscription = google_pubsub_subscription.bigquery.name
  role         = "roles/pubsub.subscriber"
  member       = local.pubsub_agent

  depends_on = [google_project_service_identity.pubsub]
}
