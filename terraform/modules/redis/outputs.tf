output "redis_url" {
  description = "Connection URL without credentials."
  value       = "redis://${google_redis_instance.this.host}:${google_redis_instance.this.port}"
}

output "auth_secret_name" {
  description = "Secret Manager secret holding the AUTH string."
  value       = google_secret_manager_secret.auth.secret_id
}

output "auth_secret_version" {
  description = "Version number of the AUTH secret."
  value       = google_secret_manager_secret_version.auth.version
}
