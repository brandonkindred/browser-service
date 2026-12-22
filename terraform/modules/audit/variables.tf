variable "project_id" {
  description = "GCP project ID."
  type        = string
}

variable "name" {
  description = "Prefix for the sink and Pub/Sub resource names."
  type        = string
}

variable "location" {
  description = "BigQuery dataset location."
  type        = string
}

variable "dataset_id" {
  description = "BigQuery dataset that holds session_events."
  type        = string

  validation {
    condition     = can(regex("^[A-Za-z0-9_]+$", var.dataset_id))
    error_message = "dataset_id may contain only letters, digits and underscores."
  }
}

variable "service_names" {
  description = "Cloud Run services whose audit lines are collected."
  type        = list(string)
}

variable "labels" {
  description = "Labels for the resources."
  type        = map(string)
  default     = {}
}
