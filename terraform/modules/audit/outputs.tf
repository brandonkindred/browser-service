output "table" {
  description = "Fully qualified audit table."
  value       = "${var.project_id}.${google_bigquery_dataset.audit.dataset_id}.${google_bigquery_table.session_events.table_id}"
}
