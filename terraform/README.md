# Terraform — GCP deployment for browser-service

This module provisions a complete browser-service environment on Google Cloud:

- **VPC** with a primary subnet, Serverless VPC Access connector, and private services access for Cloud SQL.
- **Cloud SQL Postgres** (private IP only) plus a Secret Manager secret holding the generated password.
- **Cloud Run × N** Selenium standalone-chrome replicas, modeled on [`LookseeIaC/GCP/modules/selenium`](https://github.com/brandonkindred/LookseeIaC/tree/main/GCP/modules/selenium).
- **Cloud Run** browser-service Spring Boot API, wired to Postgres and to all Selenium replicas via `SELENIUM_GRID_URLS`.

A single `terraform apply` brings the whole stack up: Postgres, the API, and 10 Selenium browser containers (configurable via `selenium_instance_count`).

## Layout

- `main.tf` — wires the modules, enables APIs, creates the runtime service accounts.
- `variables.tf` / `outputs.tf` — top-level inputs; API URL, grid URLs, DB info.
- `backend.tf` — GCS remote state (see [Remote state](#remote-state)).
- `bootstrap/` — creates the state buckets; run once per project.
- `modules/vpc/` — network, subnet, VPC connector, private services access.
- `modules/postgres/` — Cloud SQL Postgres (private IP) and the DB password in Secret Manager.
- `modules/selenium/` — one Cloud Run service per Selenium replica (LookseeIaC-shaped).
- `modules/browser_service/` — Cloud Run service for the API.
- `modules/lb/` — global HTTPS load balancer and Cloud Armor policy.
- `modules/audit/` — session audit trail into BigQuery (see [data handling](../docs/data-handling.md)).
- `modules/proxy/` — Squid egress proxy for browser traffic.
- `modules/redis/` — Memorystore Redis and its AUTH string in Secret Manager.
- `modules/region_network/` — subnets, connector and NAT for a second region.
- `dr.tf` — the warm standby (see [Disaster recovery](#disaster-recovery)).

## Prerequisites

1. A GCP project with billing enabled.
2. `gcloud auth application-default login` (or set `credentials_file` to a service account JSON).
3. The principal running `terraform apply` needs at minimum: `roles/owner`, or a tighter combo of:
   - `roles/serviceusage.serviceUsageAdmin`
   - `roles/compute.networkAdmin`
   - `roles/vpcaccess.admin`
   - `roles/cloudsql.admin`
   - `roles/secretmanager.admin`
   - `roles/run.admin`
   - `roles/iam.serviceAccountAdmin`
   - `roles/iam.serviceAccountUser` (needed to attach the runtime service account to Cloud Run revisions — `iam.serviceAccounts.actAs`)
   - `roles/iam.securityAdmin`
   - `roles/logging.configWriter`, `roles/pubsub.admin` and `roles/bigquery.admin` (audit trail; skip with `enable_session_audit = false`)
4. A published browser-service container image — Artifact Registry, GHCR, or Docker Hub all work. Set `browser_service_image` to its pullable reference.

## Usage

```bash
cd terraform
cp terraform.tfvars.example terraform.tfvars
$EDITOR terraform.tfvars         # set project_id, image, etc.

terraform init -backend-config="bucket=<project_id>-tfstate-dev"   # buckets: see "Remote state"
terraform workspace select -or-create dev
terraform plan
terraform apply
```

When `apply` finishes:

```bash
terraform output browser_service_url
# https://browser-service-api-dev-xxxxx-uc.a.run.app

curl -X POST "$(terraform output -raw browser_service_url)/v1/sessions" \
  -H 'Content-Type: application/json' \
  -H "Authorization: Bearer $TOKEN" \
  -d '{"browser_type": "CHROME"}'
```

Notes on the smoke-test request:
- A bearer token is required: every `/v1/*` request carries an OIDC-signed JWT in `Authorization: Bearer <jwt>`. The `OIDC_ISSUER_URI` and `OIDC_AUDIENCE` env vars must be set on the Cloud Run service so quarkus-oidc knows which issuer to validate against; the token's `sub` + `tenant_id` claims become the caller identity. Issuers whose JWKS does **not** live at `${OIDC_ISSUER_URI}/.well-known/jwks.json` (Firebase / GCP Identity Platform publish keys under the `securetoken@system.gserviceaccount.com` JWKS endpoint; Keycloak uses `${issuer}/protocol/openid-connect/certs`) also need `OIDC_JWKS_URI` set explicitly — the WebSocket pipeline uses smallrye-jwt, which has no OIDC discovery and would otherwise reject WS upgrades for tokens that REST accepts.
- Field names are snake-case on the wire (`browser_type`, not `browser`) because the API serializes with `SNAKE_CASE`.
- Enum values are uppercase: `BrowserType` ∈ {`CHROME`, `FIREFOX`, `SAFARI`, `IE`, `ANDROID`, `IOS`}.

## Remote state

State lives in GCS, one versioned bucket per environment: `<project_id>-tfstate-dev`, `-staging` and `-prod`. Within a bucket, each workspace has its own object, `browser-service/<workspace>.tfstate`.

Create the buckets once per project:

```bash
terraform -chdir=bootstrap init
terraform -chdir=bootstrap apply -var="project_id=<project_id>"
```

The bootstrap config keeps its state in a local file (`bootstrap/terraform.tfstate`, git-ignored). Keep that file: without it you have to `terraform import` the buckets before changing them.

Then pick an environment. Use the same name for the bucket suffix, the workspace and the `environment` variable:

```bash
terraform init -reconfigure -backend-config="bucket=<project_id>-tfstate-prod"
terraform workspace select -or-create prod
terraform apply -var="environment=prod"
```

`-reconfigure` switches buckets without copying state from one into the other. If you have local state from before this backend existed and want to keep it, run `terraform init -migrate-state` instead, from the workspace that state belongs to.

**Locking.** The backend takes a lock for every operation that can write state. By default a second concurrent `apply` fails immediately with `Error acquiring the state lock`. To make it wait for the first one to finish, pass a timeout:

```bash
terraform apply -lock-timeout=20m
```

Only use `terraform force-unlock <lock_id>` after confirming that no run is still active.

**Destroy protection.** The prod bucket has `prevent_destroy = true`, so `terraform destroy` in `bootstrap/` fails while that resource block is in the config. No bucket sets `force_destroy`, so a bucket holding state can't be deleted through Terraform.

## Load balancer and Cloud Armor

Set `lb_domains` to create a global HTTPS load balancer in front of the API, then point each domain's A record at `terraform output lb_ip_address`. The managed certificate becomes active only after DNS resolves to that IP, which can take up to an hour. Port 80 redirects to HTTPS with a 301.

Cloud Armor applies, in order:

1. Geo block for `lb_blocked_region_codes` (empty by default).
2. Block for a `ZAP/` user agent, except from `lb_internal_scanner_ip_ranges`.
3. OWASP `sqli`, `xss`, `rce`, `lfi` and `methodenforcement` rule sets at sensitivity 1.
4. Rate limits per client IP: 1000 requests/min with an `Authorization` header, 100 without. The header's value is not checked here.

Two deliberate exceptions keep the API working:

- The script execution endpoints (`/v1/sessions/{id}/execute` and `/wd/hub/session/{id}/execute[/sync|/async]`) skip the `sqli`, `xss`, `rce` and `lfi` rules, because their bodies are arbitrary JavaScript.
- `DELETE` skips `methodenforcement`, which would otherwise block closing sessions.

### Preview, then enforce

`lb_waf_preview` defaults to `true`: the ZAP and OWASP rules **log but do not block**. Geo blocking and rate limits are always enforced.

1. Apply and leave it in preview for one week.
2. Watch the `bs-<environment> WAF` dashboard under Monitoring > Dashboards. "Would block" counts preview matches by rule priority.
3. Check the matching requests for false positives. Request bodies other than scripts can trip a rule. In Logs Explorer:

   ```
   resource.type="http_load_balancer" AND jsonPayload.previewSecurityPolicy.outcome="DENY"
   ```

4. The target is under 0.01% of legitimate requests matching. Then set `lb_waf_preview = false` and apply.
5. Run a ZAP baseline scan from outside the scanner ranges: SQLi, XSS, RCE and LFI payloads must return 403.

The backend has no load balancer health check, which serverless backends don't support. Cloud Run restarts an instance that fails its `/healthz` liveness probe.

## API ingress

The stack is treated as prod when the workspace or `environment` is `prod`:

| | prod | other |
|---|---|---|
| Ingress | `internal-and-cloud-load-balancing` | `all` |
| `browser_service_allow_public` default | `false` | `true` |

Prod needs `lb_domains`; the plan fails without it. Internet clients, including Look-see's WebDriver client, must use `https://<lb domain>`, not the `*.run.app` URL.

With no `allUsers` binding and no `browser_service_invoker_members`, prod also disables Cloud Run's invoker IAM check, because the load balancer cannot present an identity token. The boundary is then ingress (only the load balancer and VPC-internal callers) plus the API's own authentication. Naming invoker members keeps the check on, and callers must then send a Google identity token in addition to passing app authentication.

## Browser egress proxy

Every Selenium browser sends its traffic through Squid, which returns 403 for private (RFC1918, `100.64.0.0/10`, `fc00::/7`), loopback, link-local and metadata destinations. This also covers requests made by JavaScript run through `/sessions/{id}/execute`.

```mermaid
flowchart LR
  B[Chrome on Selenium] -->|internal LB :3128| S[Squid]
  S -->|Cloud NAT| I([Public sites])
  S -.403.-> P[Private, loopback, metadata]
```

Chrome is pinned to the proxy by a managed policy mounted into each Selenium service, which client capabilities and command-line flags can't override.

- **Allowlist:** set `egress_allowed_domains` to limit browsers to those domains. It applies to the whole stack, not per session.
- **Logs:** Cloud Logging, log name `squid_access_<environment>`. Denials are counted per rule in `logging.googleapis.com/user/squid_denial_total` in prod, and `squid_denial_total_<environment>` elsewhere, so environments can share a project.
- **Boundary:** the policy controls Chrome. It doesn't stop other processes in a Selenium container, which still have direct internet egress. Use a Chrome-based `selenium_image` that reads `/etc/opt/chrome/policies`.

After the first apply, check from a session: `http://metadata.google.internal/computeMetadata/v1/`, `http://10.0.0.1/` and a `fetch` of `http://169.254.169.254/` must all fail, and a public site must load.

## Static egress IPs

Browser traffic leaves through Squid and then Cloud NAT, from the addresses in `terraform output egress_ip_addresses` (two by default). Customers allowlist them; publish them in [`docs/egress-ips.md`](../docs/egress-ips.md). With `enable_egress_proxy = false`, browsers don't use these IPs.

Switching an existing stack from automatic to static NAT IPs drops open outbound connections, so apply it in a quiet period.

**Changing IPs.** Never just rename or remove a key: that releases an address customers still allow.

1. Add new keys alongside the old ones, e.g. `nat_ip_keys = ["a", "b", "c", "d"]`, apply, and publish the new addresses.
2. Give customers time to add them. Traffic may use the new addresses as soon as step 1 applies, so announce first if they can't tolerate failures.
3. Move the old keys: `nat_ip_keys = ["c", "d"]`, `nat_draining_ip_keys = ["a", "b"]`, and apply. New connections use only the new addresses.
4. Once old connections have ended, set `nat_draining_ip_keys = []` and apply to release the old addresses.

To announce addresses before any traffic uses them, first reserve only the addresses, with the new keys added to `nat_ip_keys`: `terraform apply -target='module.vpc.google_compute_address.nat'`. The NAT is unchanged until the next full apply.

## Selenium authentication

Each replica runs an nginx sidecar, the only container that receives traffic. It requires HTTP Basic auth (user `selenium`) with a token unique to that replica and returns 401 otherwise. Traffic from the API is HTTPS to the replica's `run.app` URL.

- Terraform generates the tokens, puts each replica's nginx config in Secret Manager, and gives the API all of them as `SELENIUM_GRID_TOKENS`, in the same order as `SELENIUM_GRID_URLS`. The API refuses to start if the counts differ.
- The replicas share one service account, so a compromised replica's identity could read the other replicas' configs.
- The first apply that adds the sidecar replaces Selenium revisions before the API revision. Expect failed sessions until both finish.
- To rotate a token, `terraform apply -replace='module.selenium[0].random_password.auth_token'`, with the same brief mismatch.
- Each replica needs an extra 0.5 CPU and 256 MiB for the sidecar.

To check a deployment from inside the VPC, `curl -i <replica url>/status` should return 401.

## Disaster recovery

Set `dr_region = "us-east4"` to run a warm standby. Failover is manual: follow [RB-010](../docs/runbooks/RB-010-regional-failover.md).

```mermaid
flowchart LR
    LB["Global load balancer"] -->|serving| P
    LB -.->|after failover| D
    subgraph P["us-central1"]
        PA[API + Selenium + proxy] --> PDB[("Cloud SQL primary")]
        PA --> PR[("Redis")]
    end
    subgraph D["us-east4"]
        DA[API + Selenium + proxy] --> DDB[("Read replica")]
        DA --> DR[("Redis")]
    end
    PDB -->|async replication| DDB
```

- Same Terraform state and VPC as the primary. The region gets its own subnets, connector, NAT IPs, egress proxy, Selenium replicas, API and an empty Redis.
- The load balancer serves one region at a time. With serverless backends in two regions it would send each user to the nearest one, and it cannot health-check them, so there is no automatic traffic shift.
- While standing by, the DR API runs against the read-only replica with `BROWSERSERVICE_STANDBY=true`, and with Flyway migration and Hibernate schema validation off.
- The DR region has its own static egress IPs. They appear in `egress_ip_addresses`; publish them before you need them.
- Cost is close to a second stack. `dr_selenium_min_instances` defaults to 0 to limit it.

## Redis

A `STANDARD_HA` Memorystore instance holds state the API will share across instances: the session registry and rate-limit buckets. Nothing reads or writes it yet; the API only pings it at startup and logs `Connected to Redis` or the failure.

- Private IP only, reached through the VPC connector. AUTH is on; the API reads the string from Secret Manager as `REDIS_PASSWORD`.
- Traffic is not TLS-encrypted. Enabling `transit_encryption_mode` later recreates the instance, which is cheap only while it holds no data worth keeping.
- Memory follows `redis_max_active_sessions` (2 KB each) and `redis_rate_limit_bucket_count` (512 bytes each), doubled for overhead, with a 1 GB minimum.
- The eviction policy is `noeviction`, so give rate-limit keys a TTL.

To check a deployment from a host inside the VPC, using the AUTH secret: `INFO replication` shows a connected replica, and `KEYS bucket:*` lists rate-limit buckets once they exist.

## How the pieces connect

```mermaid
flowchart TD
    Client([External caller])
    API["browser-service API<br/>Spring Boot · Cloud Run<br/>ingress = all"]
    PG[("Cloud SQL Postgres<br/>private IP")]
    Secret[["Secret Manager<br/>DB password, Redis AUTH"]]
    Redis[("Memorystore Redis<br/>private IP")]
    S0["selenium-chrome-dev-00<br/>Cloud Run · ingress = internal"]
    S1["selenium-chrome-dev-01<br/>Cloud Run · ingress = internal"]
    SN["selenium-chrome-dev-09<br/>Cloud Run · ingress = internal"]

    Client -->|HTTPS| API

    subgraph VPC["VPC (Serverless VPC Access connector, egress = all-traffic)"]
        API -->|JDBC| PG
        API -->|RESP| Redis
        API -->|HTTPS + token| S0
        API -->|HTTPS + token| S1
        API -->|HTTPS + token| SN
    end

    API -.reads passwords.-> Secret
    S1 -.- SN
```

- The database password rotates every 90 days, on the next apply ([RB-012](../docs/runbooks/RB-012-secret-rotation.md)).
- With `enable_binary_authorization`, Cloud Run checks that CI attested the API image ([RB-013](../docs/runbooks/RB-013-image-signing.md)).
- The API reads `DATABASE_PASSWORD`, `REDIS_PASSWORD` and `SELENIUM_GRID_TOKENS` from Secret Manager; everything else (`DATABASE_URL`, `DATABASE_USERNAME`, `SELENIUM_GRID_URLS`, `REDIS_HOSTS`) is plain env injected by Terraform.
- Selenium services run with `ingress = "internal"` so they're only reachable from the VPC (the browser-service runs through the VPC connector, so it can hit them).
- Outside prod the API runs with `ingress = "all"` and an `allUsers` invoker binding. See [API ingress](#api-ingress) for prod.

## Variables you'll most likely change

| Variable | Default | Notes |
|---|---|---|
| `project_id` | — | Required. |
| `region` | `us-central1` | Cloud Run + Cloud SQL region. |
| `environment` | `dev` | Suffixed onto resource names. |
| `browser_service_image` | `ghcr.io/brandonkindred/browser-service:latest` | Pull spec for the API container. |
| `selenium_instance_count` | `10` | Number of Selenium Cloud Run replicas. |
| `selenium_image` | `selenium/standalone-chrome:4.27.0` | Override to match LookseeIaC's pinned `3.141.59` if you need legacy parity. |
| `postgres_tier` | `db-custom-1-3840` | Bump for prod. |
| `postgres_availability_type` | `REGIONAL` | HA with zonal failover. Set `ZONAL` in dev to save cost. |
| `postgres_deletion_protection` | `true` | Set `false` in dev so `terraform destroy` works. |

See `variables.tf` for the full list (autoscaling bounds, CPU/memory allocations, ingress, etc.).

## Cost guardrails

The default footprint isn't free:

- 1 Cloud SQL Postgres `db-custom-1-3840` instance, `REGIONAL` by default (~$100/mo idle; ~$50/mo with `postgres_availability_type = "ZONAL"`).
- 10 Cloud Run Selenium services with `min_instances = 1` (each holds one warm Chrome container).
- 1 Cloud Run browser-service API with `min_instances = 1`.
- 1 Serverless VPC Access connector (2× e2-micro).
- 2 `e2-small` Squid instances plus an internal load balancer (`egress_proxy_instance_count`).
- 1 `STANDARD_HA` Memorystore Redis instance, 1 GB by default.

For dev / smoke testing, drop `selenium_instance_count` to `1` and set both API and Selenium `min_instances` to `0` (override in `terraform.tfvars` via the relevant variables).

## Out of scope (for now)

These are intentional gaps that match the MVP scope of the service itself:

- No auth on the API (`browser_service_allow_public = true`). The README of the parent project covers this in the "Explicitly out of MVP" section.
- Outside prod, the default Cloud Run URL stays publicly reachable and bypasses Cloud Armor.
- CI publishes the API image to GHCR and, once configured, to Artifact Registry ([RB-013](../docs/runbooks/RB-013-image-signing.md)). It doesn't deploy it: set `browser_service_image` and apply.

## Cloud SQL network exposure

Cloud SQL has a private IP only. `modules/postgres/tests/private_ip.tftest.hcl` fails CI if the module gains a public IPv4 address or an authorized network:

```bash
terraform -chdir=modules/postgres init -backend=false
terraform -chdir=modules/postgres test
```

That test covers this config, not instances changed or created outside it. To audit a live project, this command must print nothing:

```bash
gcloud sql instances list --project=<project_id> \
  --filter='settings.ipConfiguration.ipv4Enabled=true' --format='value(name)'
```

## Cloud SQL availability and recovery

- `REGIONAL` availability: a standby in a second zone takes over if the primary zone fails. This is not cross-region DR.
- Point-in-time recovery is on, with 7 daily backups retained.
- Maintenance window: Sunday 08:00 UTC, `stable` track.

Changing availability on an existing instance restarts it, so apply that change in a quiet period.

## Secrets in Terraform state

Terraform manages the DB user, the generated password, and the Secret Manager version, so the password ends up in state in three places (`random_password.db.result`, `google_sql_user.app.password`, `google_secret_manager_secret_version.db_password.secret_data`). This is inherent to provisioning credentials with Terraform; the only way to avoid it is to externalize secret generation entirely (e.g. let an out-of-band tool create the SQL user + secret and then `terraform import` them).

For any non-throwaway environment:

- **Restrict the state bucket with IAM** (read access limited to the same principals who can run `terraform apply`). State is stored in GCS; see [Remote state](#remote-state).
- **Enable bucket-level CMEK** so the state object is encrypted with a key whose access is auditable.
- **Don't commit `terraform.tfstate*` to the repo** — `.gitignore` already excludes it.
- **Switch to Cloud SQL IAM auth** if you want to drop the password from state entirely. That requires app-side changes (Cloud SQL JDBC connector with IAM authentication) and is out of scope for this terraform PR.
