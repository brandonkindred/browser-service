variable "project_id" {
  description = "GCP project ID."
  type        = string
}

variable "region" {
  description = "Region for the proxy instances and internal load balancer."
  type        = string
}

variable "environment" {
  description = "Environment label, used in the service account name."
  type        = string
}

variable "name" {
  description = "Prefix for proxy resource names and the instance network tag."
  type        = string
}

variable "network_id" {
  description = "VPC network id."
  type        = string
}

variable "subnet_id" {
  description = "Subnet the proxy instances and internal IP live in."
  type        = string
}

variable "client_cidrs" {
  description = "Source ranges allowed to use the proxy (the VPC connector subnet)."
  type        = list(string)
}

variable "browser_service_account_email" {
  description = "Selenium runtime service account, which reads the Chrome policy."
  type        = string
}

variable "allowed_domains" {
  description = "If non-empty, browsers may only reach these domains. A leading dot includes subdomains."
  type        = list(string)

  validation {
    condition     = alltrue([for d in var.allowed_domains : can(regex("^\\.?[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+$", d))])
    error_message = "allowed_domains entries must be plain domain names, e.g. \"example.com\" or \".example.com\"."
  }
}

variable "instance_count" {
  description = "Proxy instances behind the internal load balancer."
  type        = number
  default     = 2
}

variable "machine_type" {
  description = "Proxy machine type."
  type        = string
  default     = "e2-small"
}

variable "labels" {
  description = "Labels for the instances and secret."
  type        = map(string)
  default     = {}
}
