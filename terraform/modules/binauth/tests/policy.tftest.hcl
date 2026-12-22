# Who may release, and what the policy rejects. Provider is mocked.

mock_provider "google" {
  mock_resource "google_service_account" {
    defaults = {
      name  = "projects/test-project/serviceAccounts/release@test-project.iam.gserviceaccount.com"
      email = "release@test-project.iam.gserviceaccount.com"
    }
  }
  mock_data "google_kms_crypto_key_version" {
    defaults = {
      id         = "//cloudkms.googleapis.com/v1/projects/p/locations/l/keyRings/r/cryptoKeys/k/cryptoKeyVersions/1"
      public_key = [{ pem = "pem", algorithm = "EC_SIGN_P256_SHA256" }]
    }
  }
}

variables {
  project_id        = "test-project"
  region            = "us-central1"
  name              = "bs-release-test"
  github_repository = "owner/repo"
}

run "logs_only_by_default" {
  command = apply

  assert {
    condition     = google_binary_authorization_policy.policy.default_admission_rule[0].enforcement_mode == "DRYRUN_AUDIT_LOG_ONLY"
    error_message = "The policy must not block until enforce is set."
  }
}

run "enforced_policy_requires_the_ci_attestor" {
  command = apply

  variables {
    enforce = true
  }

  assert {
    condition = (
      google_binary_authorization_policy.policy.default_admission_rule[0].evaluation_mode == "REQUIRE_ATTESTATION" &&
      google_binary_authorization_policy.policy.default_admission_rule[0].enforcement_mode == "ENFORCED_BLOCK_AND_AUDIT_LOG" &&
      length(google_binary_authorization_policy.policy.default_admission_rule[0].require_attestations_by) == 1
    )
    error_message = "Enforcement must block images the CI attestor has not attested."
  }

  assert {
    condition     = google_iam_workload_identity_pool_provider.github.attribute_condition == "assertion.repository == 'owner/repo' && assertion.ref == 'refs/heads/main'"
    error_message = "Only this repository's main branch may release."
  }
}
