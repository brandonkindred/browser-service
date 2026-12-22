variable "project_id" {
  description = "GCP project ID."
  type        = string
}

variable "region" {
  description = "GCP region for the Cloud Run service."
  type        = string
}

variable "service_name" {
  description = "Cloud Run service name."
  type        = string
}

variable "image" {
  description = "Container image for the browser-service Spring Boot API."
  type        = string
}

variable "port" {
  description = "Container port the Spring Boot app listens on (matches application.yaml server.port)."
  type        = number
  default     = 8080
}

variable "service_account_email" {
  description = "Runtime service account email."
  type        = string
}

variable "vpc_connector_name" {
  description = "Serverless VPC Access connector name (so Cloud Run can reach Cloud SQL private IP and internal Selenium services)."
  type        = string
}

variable "min_instances" {
  description = "Minimum warm Cloud Run instances. Root-level callers must pin this to 1 until R10 Phase 1 (issue #119) lands — SessionRegistry holds session state per-JVM, so scale-to-zero evicts live sessions between requests."
  type        = number
  default     = 1
}

variable "max_instances" {
  description = "Maximum Cloud Run instances. Root-level callers must pin this to 1 until R10 Phase 1 (issue #119) lands — SessionRegistry holds session state per-JVM, so >1 causes silent session loss across pods."
  type        = number
  default     = 10
}

variable "container_concurrency" {
  description = "Max concurrent requests per container."
  type        = number
  default     = 80
}

variable "request_timeout_seconds" {
  description = "Cloud Run per-request timeout. Browser sessions may take a while to set up."
  type        = number
  default     = 600
}

variable "memory" {
  description = "Memory limit for the container (e.g. 1Gi, 2Gi)."
  type        = string
  default     = "2Gi"
}

variable "cpu" {
  description = "CPU limit for the container."
  type        = string
  default     = "2"
}

variable "ingress" {
  description = "Cloud Run ingress: 'all', 'internal', or 'internal-and-cloud-load-balancing'."
  type        = string
  default     = "all"
}

variable "allow_public" {
  description = "If true, grants roles/run.invoker to allUsers (public API). MVP runs without auth, so this is the default."
  type        = bool
  default     = true
}

variable "disable_invoker_check" {
  description = "Skip Cloud Run's run.invoker IAM check. Only for services whose ingress already excludes direct internet traffic."
  type        = bool
  default     = false
}

variable "invoker_members" {
  description = "Additional IAM principals granted roles/run.invoker on the API. Useful when `allow_public = false` to grant specific service accounts / groups."
  type        = list(string)
  default     = []
}

variable "database_url" {
  description = "JDBC URL for the application database (e.g. jdbc:postgresql://10.x.x.x:5432/browser_service)."
  type        = string
}

variable "database_username" {
  description = "Database username."
  type        = string
}

variable "database_password_secret_name" {
  description = "Short name of the Secret Manager secret that holds the DB password."
  type        = string
}

variable "database_password_secret_version" {
  description = "Specific Secret Manager version (e.g. \"1\") of the DB password secret. Pinning to a version (not 'latest') keeps Cloud Run's mounted credential in lock-step with the password Terraform created — a stray manual `secret-version add` won't silently break the API's auth."
  type        = string
}

variable "redis_url" {
  description = "Redis connection URL (redis://host:port), without credentials."
  type        = string
}

variable "redis_password_secret_name" {
  description = "Short name of the Secret Manager secret holding the Redis AUTH string."
  type        = string
}

variable "redis_password_secret_version" {
  description = "Pinned Secret Manager version of the Redis AUTH secret."
  type        = string
}

variable "selenium_grid_urls" {
  description = "List of fully qualified Selenium URLs (scheme + host + /wd/hub) joined with commas into SELENIUM_GRID_URLS. The engine's BrowserConnectionHelper consumes each entry verbatim — no scheme rewriting and no path appending."
  type        = list(string)
}

variable "selenium_tokens_secret_name" {
  description = "Secret holding one Selenium proxy token per grid URL, comma-separated."
  type        = string
}

variable "selenium_tokens_secret_version" {
  description = "Pinned version of the Selenium tokens secret."
  type        = string
}

variable "webdriver_api_keys_secret_name" {
  description = "Short name of the Secret Manager secret holding WEBDRIVER_API_KEYS (`key:tenant_id:subject` triples for /wd/hub). Empty leaves the variable unset."
  type        = string
  default     = ""
}

variable "webdriver_api_keys_secret_version" {
  description = "Pinned Secret Manager version of the WEBDRIVER_API_KEYS secret, so a new key set rolls out with a new revision rather than silently on restart."
  type        = string
  default     = ""
}

variable "extra_env" {
  description = "Additional plain (non-secret) environment variables to inject into the container."
  type        = map(string)
  default     = {}
}

variable "labels" {
  description = "Labels to apply to the Cloud Run service."
  type        = map(string)
  default     = {}
}
