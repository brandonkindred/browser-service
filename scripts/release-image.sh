#!/usr/bin/env bash
# Release an image: verify its keyless signature and SLSA provenance, then, if
# GCP_IMAGE_REPOSITORY is set, copy all of it to Artifact Registry and create the
# Binary Authorization attestation. Nothing is copied or attested unless both
# checks pass.
#
# Usage: release-image.sh IMAGE@sha256:DIGEST
# Needs GITHUB_REPOSITORY; to release also GCP_ATTESTOR and GCP_ATTESTOR_KEY_VERSION.
set -euo pipefail

image=${1:?usage: release-image.sh IMAGE@sha256:DIGEST}
: "${GITHUB_REPOSITORY:?}"
[[ $image == *@sha256:* ]] || { echo "not a digest reference: $image" >&2; exit 2; }
digest=${image#*@}

issuer=https://token.actions.githubusercontent.com
generator='^https://github\.com/slsa-framework/slsa-github-generator/\.github/workflows/generator_container_slsa3\.yml@refs/tags/v[0-9]+\.[0-9]+\.[0-9]+$'

cosign verify \
  --certificate-oidc-issuer "$issuer" \
  --certificate-identity "https://github.com/$GITHUB_REPOSITORY/.github/workflows/ci.yml@refs/heads/main" \
  "$image" > /dev/null

cosign verify-attestation --type slsaprovenance \
  --certificate-oidc-issuer "$issuer" \
  --certificate-identity-regexp "$generator" \
  --certificate-github-workflow-repository "$GITHUB_REPOSITORY" \
  --certificate-github-workflow-ref refs/heads/main \
  "$image" > /dev/null

if [[ -z ${GCP_IMAGE_REPOSITORY:-} ]]; then
  echo "verified $image; GCP_IMAGE_REPOSITORY is unset, so nothing to release"
  exit 0
fi
: "${GCP_ATTESTOR:?}" "${GCP_ATTESTOR_KEY_VERSION:?}"

cosign copy --force "$image" "$GCP_IMAGE_REPOSITORY@$digest"

released="$GCP_IMAGE_REPOSITORY@$digest"
# sign-and-create fails on a digest that is already attested, e.g. on a re-run.
project=${GCP_ATTESTOR#projects/}
project=${project%%/*}
# Its own statement, so that a failed lookup stops the script.
existing=$(gcloud container binauthz attestations list --project "$project" \
  --attestor "$GCP_ATTESTOR" --artifact-url "$released" --format 'value(name)')
if [[ -n $existing ]]; then
  echo "already attested $released"
  exit 0
fi
gcloud beta container binauthz attestations sign-and-create \
  --project "$project" \
  --artifact-url "$released" \
  --attestor "$GCP_ATTESTOR" \
  --keyversion "$GCP_ATTESTOR_KEY_VERSION"
echo "released $released"
