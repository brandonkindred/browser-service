# RB-013: Image signing and Binary Authorization

Only images that CI built from `main`, signed and verified should run on Cloud Run.

```mermaid
flowchart LR
    B[CI: build and scan] --> G[Push to GHCR]
    G --> S[Cosign keyless signature]
    S --> P[SLSA provenance]
    P --> V{Both verify?}
    V -- no --> X[Stop]
    V -- yes --> C[Copy to Artifact Registry]
    C --> A[KMS attestation]
    A --> R[Cloud Run admits the image]
```

Cloud Run can't check Sigstore signatures. Binary Authorization there only checks
attestations from an attestor, so CI verifies the keyless signature and provenance,
then signs an attestation with a Cloud KMS key. That key can't be exported.

## Turn it on

1. Apply with `enable_binary_authorization = true`. Leave `binary_authorization_enforce = false`.
   The policy is one per project, so enable it in one stack only.
2. Copy each entry of `terraform output release_ci_variables` into a GitHub Actions
   repository variable of the same name.
3. Merge to `main` (or re-run CI there). The `release-image` job must log `released ...@sha256:...`.
4. Set `browser_service_image` to that reference, by digest, and apply.
5. Check for dry-run violations. None should name the API image:

   ```bash
   gcloud logging read 'resource.type="cloud_run_revision" AND protoPayload.response.status.conditions.message:"Binary Authorization"' --freshness=7d
   ```

6. Set `binary_authorization_enforce = true` and apply.

With `dr_region` set, the standby uses the same image and policy.

## Verify an image

```bash
IMAGE=REGION-docker.pkg.dev/PROJECT/REPOSITORY/api@sha256:DIGEST
GITHUB_REPOSITORY=brandonkindred/browser-service scripts/release-image.sh "$IMAGE"
```

With `GCP_IMAGE_REPOSITORY` unset, this only verifies. It needs `cosign` 2.x and a
registry login. A failure means the image is not the one CI signed.

Then check that enforcement works: deploy an image you pushed by hand to a test
service with `--binary-authorization=default`. Cloud Run must reject it.

## Troubleshooting

| Symptom | Cause |
| --- | --- |
| Deploy rejected for a CI image | `browser_service_image` isn't the Artifact Registry digest, or `release-image` didn't run with the variables set. |
| `release-image` can't authenticate | The run isn't on `main`, or `github_repository` doesn't match. |
| `release-image` only verified | `GCP_IMAGE_REPOSITORY` isn't set. |

## Roll back

Set `binary_authorization_enforce = false` and apply. For one urgent deploy,
`gcloud run services update SERVICE --region REGION --image IMAGE --breakglass="reason"`;
the use is recorded in the audit log.
