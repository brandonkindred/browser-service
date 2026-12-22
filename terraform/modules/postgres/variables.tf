variable "project_id" {
  description = "GCP project ID."
  type        = string
}

variable "region" {
  description = "GCP region for the Cloud SQL instance."
  type        = string
}

variable "environment" {
  description = "Environment label, used in resource naming."
  type        = string
}

variable "instance_name" {
  description = "Base name for the Cloud SQL instance (environment is appended)."
  type        = string
  default     = "browser-service-pg"
}

variable "database_version" {
  description = "Cloud SQL Postgres engine version (e.g. POSTGRES_17)."
  type        = string
  default     = "POSTGRES_17"
}

variable "tier" {
  description = "Cloud SQL machine tier."
  type        = string
}

variable "disk_size_gb" {
  description = "Initial disk size in GB."
  type        = number
  default     = 20
}

variable "availability_type" {
  description = "REGIONAL for a standby in a second zone with automatic failover, or ZONAL for single-zone (cheaper)."
  type        = string
  default     = "REGIONAL"

  validation {
    condition     = contains(["REGIONAL", "ZONAL"], var.availability_type)
    error_message = "availability_type must be REGIONAL or ZONAL."
  }
}

variable "network_id" {
  description = "VPC network self-link / id used for private IP."
  type        = string
}

variable "database_name" {
  description = "Application database name."
  type        = string
}

variable "database_user" {
  description = "Application database user."
  type        = string
}

variable "service_account_email" {
  description = "Email of the runtime service account that needs read access to the generated password secret."
  type        = string
}

variable "deletion_protection" {
  description = "Whether Cloud SQL deletion protection is enabled."
  type        = bool
  default     = true
}

variable "labels" {
  description = "Labels to apply to the Cloud SQL instance and secrets."
  type        = map(string)
  default     = {}
}

variable "replica_region" {
  description = "Region for a cross-region read replica. Empty creates none."
  type        = string
  default     = ""
}

variable "replica_promoted" {
  description = "The replica has been promoted to a standalone primary."
  type        = bool
  default     = false
}

variable "password_rotation_days" {
  description = "Age at which the next apply replaces the database password."
  type        = number
  default     = 90
}
