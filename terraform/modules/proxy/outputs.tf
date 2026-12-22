output "proxy_url" {
  description = "Internal URL of the egress proxy."
  value       = "http://${google_compute_address.proxy.address}:${local.port}"
}

output "chrome_policy_secret_name" {
  description = "Secret holding the Chrome managed policy that forces the proxy."
  value       = google_secret_manager_secret.chrome_policy.secret_id
}

output "chrome_policy_secret_version" {
  description = "Pinned version of the Chrome policy secret."
  value       = google_secret_manager_secret_version.chrome_policy.version
}
