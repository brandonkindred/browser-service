# Set these as GitHub Actions repository variables to turn on the release job.
output "ci_variables" {
  value = {
    GCP_WORKLOAD_IDENTITY_PROVIDER = google_iam_workload_identity_pool_provider.github.name
    GCP_SERVICE_ACCOUNT            = google_service_account.release.email
    GCP_IMAGE_REPOSITORY           = "${var.region}-docker.pkg.dev/${var.project_id}/${google_artifact_registry_repository.images.repository_id}/api"
    GCP_ATTESTOR                   = google_binary_authorization_attestor.ci.id
    GCP_ATTESTOR_KEY_VERSION       = trimprefix(data.google_kms_crypto_key_version.attestor.id, "//cloudkms.googleapis.com/v1/")
  }
}
