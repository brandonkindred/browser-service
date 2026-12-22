variable "project_id" {
  type = string
}

variable "region" {
  description = "Location of the image repository and the KMS key."
  type        = string
}

variable "name" {
  description = "Name shared by the repository, key ring, attestor, identity pool and service account (6-30 characters)."
  type        = string
}

variable "github_repository" {
  description = "owner/name of the only GitHub repository allowed to release images."
  type        = string

  validation {
    condition     = can(regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$", var.github_repository))
    error_message = "github_repository must be owner/name."
  }
}

variable "enforce" {
  description = "Block images without an attestation. When false, only log them."
  type        = bool
  default     = false
}
