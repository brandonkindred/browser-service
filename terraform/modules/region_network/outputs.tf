output "subnet_id" {
  description = "Subnet for regional VMs."
  value       = google_compute_subnetwork.subnet.id
}

output "vpc_connector_name" {
  description = "Serverless VPC Access connector in this region."
  value       = google_vpc_access_connector.connector.name
}

output "nat_ip_addresses" {
  description = "Static egress IPs of this region."
  value       = [for k in var.nat_ip_keys : google_compute_address.nat[k].address]
}
