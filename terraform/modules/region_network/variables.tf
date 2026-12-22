variable "project_id" {
  description = "GCP project ID."
  type        = string
}

variable "region" {
  description = "Region to add to the VPC."
  type        = string
}

variable "network_id" {
  description = "Existing VPC network id."
  type        = string
}

variable "name" {
  description = "Prefix for resource names."
  type        = string
}

variable "connector_name" {
  description = "Serverless VPC Access connector name (25 characters at most)."
  type        = string
}

variable "subnet_cidr" {
  description = "Primary subnet range in this region."
  type        = string
}

variable "connector_cidr" {
  description = "/28 range for the VPC connector."
  type        = string
}

variable "nat_ip_keys" {
  description = "Suffixes of the static NAT IPs."
  type        = list(string)
  default     = ["a", "b"]
}
