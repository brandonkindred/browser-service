# RB-012: Secret rotation

Covers the Cloud SQL password and the JWT signing keys.

## Database password

Terraform replaces the password on the first `terraform apply` after it is 90 days old
(`time_rotating`). **Nothing runs that apply for you**: schedule one at least every 90 days.

```mermaid
sequenceDiagram
    participant TF as terraform apply
    participant SQL as Cloud SQL
    participant SM as Secret Manager
    participant API as API instances
    TF->>SQL: set the new password
    TF->>SM: add a secret version
    API->>SM: read "latest" when opening a connection
    API->>SQL: connect with the new password
```

No revision is deployed, so browser sessions, which live in API memory, are untouched. Open database
connections stay open. A **new** connection fails in the few seconds between the two Terraform
steps; the pool retries on the next request. Connections are recycled after 30 minutes, so every
instance uses the new password within that time.

### Rotate now

```sh
terraform apply -replace=module.postgres.random_password.db
```

### Check it worked

Each new connection is logged by Cloud SQL (`log_connections`):

```sh
gcloud logging read 'resource.type="cloudsql_database" AND textPayload:"connection authorized" AND textPayload:"user=browser_service"' \
  --freshness=1h --limit=5
gcloud logging read 'resource.type="cloudsql_database" AND textPayload:"password authentication failed"' \
  --freshness=1h --limit=5
```

The first should show connections after the rotation. The second should show nothing after the first
minute.

### If the API cannot connect

1. See whether the latest secret version matches the database. Set the database to what the secret
   holds; this prints no password:

   ```sh
   gcloud sql users set-password browser_service --instance=browser-service-pg-prod \
     --password="$(gcloud secrets versions access latest --secret=browser-service-pg-prod-db-password)"
   ```

2. To go back to an earlier password, publish it as the newest version, then run step 1:

   ```sh
   gcloud secrets versions access <N> --secret=browser-service-pg-prod-db-password |
     gcloud secrets versions add browser-service-pg-prod-db-password --data-file=-
   ```

   Run `terraform apply` afterwards and read the plan: it may rotate again.

Earlier secret versions are kept. Disable them once you no longer need to roll back.

### First apply of this feature

The plan should say the existing secret version `will no longer be managed by Terraform`, **not**
destroyed. It stays enabled, so you can roll back to it.

It rotates the password once and deploys a new API revision in the same run. The old revision cannot
open new database connections until the new one takes over, and the rollout ends its browser
sessions, as any deploy does. Apply it in a quiet window, with an API image that includes
`DatabaseCredentials`; an older image only reads the password when an instance starts.

## JWT signing keys

The service issues no tokens, so there is no key of ours to rotate. The identity provider rotates its
own, and the service refetches its JWKS when a token names an unknown key:

| Path | Library | Refetches |
|---|---|---|
| REST | `quarkus-oidc` | on an unknown key id, at most every 10 minutes |
| WebSocket | `smallrye-jwt` | on an unknown key id, at most every 10 minutes; also every 60 minutes unless the JWKS response sets its own lifetime |

If new tokens are rejected for longer than that, restart the API (deploy a new revision).
