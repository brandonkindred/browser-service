# Remote state in GCS. Each Terraform workspace gets its own state object,
# `browser-service/<workspace>.tfstate`, and its own lock object
# (`<workspace>.tflock`), which the backend creates with a GCS generation
# precondition so only one writer can hold it.
#
# The bucket is deliberately not set here: backend blocks can't use variables,
# and each environment has its own bucket. Pass it at init time:
#
#   terraform init -backend-config="bucket=<project_id>-tfstate-<env>"
#
# Buckets are created by ./bootstrap. See README.md, "Remote state".
terraform {
  backend "gcs" {
    prefix = "browser-service"
  }
}
