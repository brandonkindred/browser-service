variable "project_id" {
  description = "GCP project that owns the Terraform state buckets."
  type        = string
}

variable "location" {
  description = "Location of the state buckets. A multi-region keeps state readable during a single-region outage."
  type        = string
  default     = "US"
}
