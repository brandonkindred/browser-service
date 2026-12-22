output "ip_address" {
  description = "Public IP of the load balancer."
  value       = google_compute_global_address.this.address
}

output "security_policy_name" {
  description = "Cloud Armor security policy name."
  value       = google_compute_security_policy.this.name
}
