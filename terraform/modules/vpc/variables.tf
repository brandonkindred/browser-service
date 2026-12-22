variable "project_id" {
  description = "GCP project ID."
  type        = string
}

variable "region" {
  description = "GCP region for the subnet and VPC connector."
  type        = string
}

variable "vpc_name" {
  description = "Name of the VPC network."
  type        = string
}

variable "subnet_name" {
  description = "Name of the primary subnet."
  type        = string
  default     = "browser-service-subnet"
}

variable "subnet_cidr" {
  description = "CIDR range for the primary subnet."
  type        = string
}

variable "connector_name" {
  description = "Name of the Serverless VPC Access connector. GCP caps this at 25 chars."
  type        = string
  default     = "bs-vpc-conn"

  validation {
    condition     = length(var.connector_name) <= 25
    error_message = "connector_name must be <= 25 characters (GCP Serverless VPC Access limit)."
  }
}

variable "connector_cidr" {
  description = "CIDR range for the Serverless VPC Access connector (must be a /28)."
  type        = string
  default     = "10.8.0.0/28"

  validation {
    # Must be a valid CIDR AND specifically /28 (Serverless VPC Access requirement).
    condition     = can(cidrnetmask(var.connector_cidr)) && endswith(var.connector_cidr, "/28")
    error_message = "connector_cidr must be a valid /28 CIDR block (e.g. 10.8.0.0/28). Serverless VPC Access connectors require exactly /28."
  }
}

variable "nat_ip_keys" {
  description = "Suffixes of the static NAT IPs in service, one address each."
  type        = list(string)
  default     = ["a", "b"]

  validation {
    condition     = length(distinct(var.nat_ip_keys)) >= 2
    error_message = "Keep at least 2 NAT IPs in service for redundancy."
  }
}

variable "nat_draining_ip_keys" {
  description = "Suffixes being retired: no new connections, existing ones finish."
  type        = list(string)
  default     = []

  validation {
    condition     = length(setintersection(var.nat_draining_ip_keys, var.nat_ip_keys)) == 0
    error_message = "A NAT IP can't be both in service and draining."
  }
}
