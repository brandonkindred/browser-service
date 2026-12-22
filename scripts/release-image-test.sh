#!/usr/bin/env bash
# release-image.sh must not copy or attest an image that fails verification.
# cosign and gcloud are stubs that record their calls.
set -euo pipefail
dir=$(mktemp -d)
trap 'rm -rf "$dir"' EXIT
cat > "$dir/cosign" <<'STUB'
#!/usr/bin/env bash
echo "cosign $1" >> "$CALLS"
[[ $1 != "${FAIL:-}" ]]
STUB
cat > "$dir/gcloud" <<'STUB'
#!/usr/bin/env bash
echo "gcloud $*" >> "$CALLS"
[[ $* != *" list "* ]] || { [[ -z ${LIST_FAILS:-} ]] || exit 1; echo "${ATTESTED:-}"; }
STUB
chmod +x "$dir/cosign" "$dir/gcloud"
export PATH="$dir:$PATH" CALLS="$dir/calls" GITHUB_REPOSITORY=o/r \
  GCP_IMAGE_REPOSITORY=r-docker.pkg.dev/p/repo/api GCP_ATTESTOR=projects/p/attestors/a \
  GCP_ATTESTOR_KEY_VERSION=projects/p/locations/l/keyRings/r/cryptoKeys/k/cryptoKeyVersions/1
script="$(dirname "$0")/release-image.sh"
image="ghcr.io/o/r@sha256:$(printf 'a%.0s' {1..64})"
fail() { echo "FAIL: $1" >&2; cat "$CALLS" >&2; exit 1; }

for step in verify verify-attestation; do
  : > "$CALLS"
  if FAIL=$step "$script" "$image" > /dev/null; then fail "passed although $step failed"; fi
  ! grep -qE 'cosign copy|gcloud' "$CALLS" || fail "released although $step failed"
done

: > "$CALLS"
"$script" "$image" > /dev/null
grep -q 'sign-and-create .*--artifact-url r-docker.pkg.dev/p/repo/api@sha256:' "$CALLS" || fail "not attested"

: > "$CALLS"
ATTESTED=occurrence "$script" "$image" > /dev/null
! grep -q sign-and-create "$CALLS" || fail "attested twice"

: > "$CALLS"
if LIST_FAILS=1 "$script" "$image" > /dev/null; then fail "passed although the lookup failed"; fi
! grep -q sign-and-create "$CALLS" || fail "attested although the lookup failed"

if "$script" ghcr.io/o/r:latest 2> /dev/null; then fail "accepted a tag"; fi
echo ok
