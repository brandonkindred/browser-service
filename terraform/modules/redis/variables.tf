variable "project_id" {
  description = "GCP project ID."
  type        = string
}

variable "region" {
  description = "GCP region for the Redis instance."
  type        = string
}

variable "environment" {
  description = "Environment label, used in resource naming."
  type        = string
}

variable "network_id" {
  description = "VPC network with private services access already established."
  type        = string
}

variable "service_account_email" {
  description = "Service account allowed to read the AUTH secret."
  type        = string
}

variable "max_active_sessions" {
  description = "Peak concurrent sessions, at about 2 KB of metadata each."
  type        = number
  default     = 1000
}

variable "rate_limit_bucket_count" {
  description = "Peak live rate-limit buckets, at about 512 bytes each."
  type        = number
  default     = 100000
}

variable "labels" {
  description = "Labels to apply."
  type        = map(string)
  default     = {}
}
