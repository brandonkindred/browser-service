variable "project_id" {
  description = "GCP project ID."
  type        = string
}

variable "region" {
  description = "Region of the Cloud Run service behind the load balancer."
  type        = string
}

variable "name" {
  description = "Prefix for load balancer resource names."
  type        = string
}

variable "cloud_run_service_name" {
  description = "Cloud Run service that receives the traffic."
  type        = string
}

variable "domains" {
  description = "Domain names served over HTTPS. Point their A records at the load balancer IP."
  type        = list(string)
}

variable "blocked_region_codes" {
  description = "ISO 3166-1 alpha-2 codes to reject with 403. Empty adds no geo rule."
  type        = list(string)

  validation {
    condition     = alltrue([for code in var.blocked_region_codes : can(regex("^[A-Z]{2}$", code))])
    error_message = "blocked_region_codes entries must be two uppercase letters, e.g. \"KP\"."
  }
}

variable "waf_preview" {
  description = "If true, OWASP rule matches are logged but not blocked."
  type        = bool
  default     = false
}

variable "anonymous_rpm" {
  description = "Requests per minute per IP without an Authorization header."
  type        = number
  default     = 100
}

variable "authenticated_rpm" {
  description = "Requests per minute per IP with an Authorization header."
  type        = number
  default     = 1000
}

variable "dr_region" {
  description = "Standby region. Empty means none."
  type        = string
  default     = ""
}

variable "dr_service_name" {
  description = "Cloud Run service in the standby region."
  type        = string
  default     = null
}

variable "serve_from_dr" {
  description = "Send traffic to the standby region instead of the primary."
  type        = bool
  default     = false
}
