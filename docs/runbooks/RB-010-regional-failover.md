# RB-010: Fail over to the DR region

Move `browser-service` from the primary region (`us-central1`) to the warm standby (`us-east4`). Failover is manual. Targets: RTO 60 minutes, RPO 5 minutes.

```mermaid
flowchart TD
    A{"Primary region down, and not<br/>coming back within the RTO?"} -->|no| W[Wait and keep watching]
    A -->|yes| B[1. Check replica lag]
    B --> C[2. Promote the database replica]
    C --> D[3. Let the DR API write]
    D --> E[4. Point the load balancer at DR]
    E --> F[5. Verify]
    F --> G[6. Reconcile Terraform]
```

**Promotion is one-way.** The old primary does not become a replica again. Decide before step 2.

The commands below assume environment `prod` and do not depend on the primary region being up.

## Prerequisites

- The stack was applied with `dr_region = "us-east4"` and `lb_domains` set.
- You can run `gcloud` against the project.
- `dr_region` IPs are in [egress-ips.md](../egress-ips.md) and customers have allowlisted them.

## 1. Check replica lag

In Cloud Monitoring, chart `cloudsql.googleapis.com/database/replication/replica_lag` for `browser-service-pg-prod-dr`. The last value before the outage is roughly the data you will lose. Record it and the time.

## 2. Promote the replica

```sh
gcloud sql instances promote-replica browser-service-pg-prod-dr
gcloud sql instances patch browser-service-pg-prod-dr \
  --backup-start-time=03:00 --enable-point-in-time-recovery
```

## 3. Let the DR API write

```sh
gcloud run services update browser-service-api-prod --region=us-east4 \
  --update-env-vars=BROWSERSERVICE_STANDBY=false,QUARKUS_FLYWAY_MIGRATE_AT_START=true
```

Standby Selenium replicas scale from zero unless `dr_selenium_min_instances` is above 0, so the first sessions are slow. To warm them:

```sh
for s in $(gcloud run services list --region=us-east4 \
    --filter='metadata.name~^selenium-chrome-prod-dr-' --format='value(metadata.name)'); do
  gcloud run services update "$s" --region=us-east4 --min-instances=1
done
```

## 4. Point the load balancer at DR

Add the DR backend, then remove the primary one:

```sh
gcloud compute backend-services add-backend bs-prod-backend --global \
  --network-endpoint-group=bs-prod-neg-dr --network-endpoint-group-region=us-east4
gcloud compute backend-services remove-backend bs-prod-backend --global \
  --network-endpoint-group=bs-prod-neg --network-endpoint-group-region=us-central1
```

DNS does not change: the load balancer IP is global.

## 5. Verify

- `GET https://<lb domain>/readyz` reports `ready`.
- Create a session, navigate, and close it.
- Sessions that were open in the primary region are gone. Clients create new ones.
- Record the time: that is the measured RTO.

If the primary region is partly alive, make sure nothing still writes to the old database, for example by setting the old API's ingress to `internal`.

## 6. Reconcile Terraform

Set `dr_failover = true` in the environment's tfvars and run `terraform plan`. It must not replace either database. It imports the database user that replication copied to the DR instance, so that password rotation reaches it. State lives in a multi-region bucket, but the plan also reads primary-region resources, so it may fail until that region recovers. Do not apply without `dr_failover = true`: that would move traffic back to the old database.

Until then, do not rotate the database password. If the old primary is gone for good, remove its resources from state (`terraform state rm module.postgres.google_sql_user.app`) so that a rotation is not blocked by it.

## Game day

In a non-production environment with its own load balancer, `terraform apply -var dr_failover=true` performs steps 2 to 4 in one go. Afterwards the replica is a standalone database: delete it and apply with `dr_failover = false` to create a new one. `deletion_protection` must be off for that environment.

## Failing back

Not automated, and not modelled in Terraform. Treat it as a planned migration with its own change window: copy the data from the DR database to a new primary-region instance, then repeat the cutover in the other direction.
