# Data handling

## Session audit trail

Every session lifecycle event is recorded in BigQuery, table `audit_logs.session_events` in prod
(`audit_logs_<environment>.session_events` elsewhere). Rows are kept for 7 years.

```mermaid
flowchart LR
    API[API on Cloud Run] -- JSON line on stdout --> Logging[Cloud Logging]
    Logging -- log sink --> Topic[Pub/Sub topic]
    Topic -- message transform --> BQ[(BigQuery session_events)]
    Topic -. rejected 20 times .-> DLQ[Dead letter]
```

Terraform: `terraform/modules/audit`. Delivery is at least once, so deduplicate on `insert_id`.

### What is recorded

| Event type | Written for |
|---|---|
| `CREATE` | A session starts, including the short-lived one behind `/v1/capture`. Also failed attempts. |
| `NAVIGATE` | Navigation, including a capture's. URLs stopped by the SSRF guard appear with outcome `BLOCKED`. |
| `DOM_ACTION` | Element actions, touch, scroll, mouse move, DOM removal, script execution, alert response. |
| `SCREENSHOT` | Page and element screenshots, and captures. |
| `CLOSE` | The client closes the session, or it expires. |

REST, WebSocket and `/wd/hub` are all covered. Reads (page source, status, viewport, element find,
alert state) are not events. Script bodies, typed input and page content are never recorded.

### Schema

The table is partitioned by day on `timestamp` and clustered by `caller_id`.

| Column | Type | PII | Meaning |
|---|---|---|---|
| `timestamp` | TIMESTAMP | | When the event happened (UTC). |
| `event_type` | STRING | | See above. |
| `action` | STRING | | Operation, e.g. `element.action` or `wd.url`. |
| `outcome` | STRING | | `SUCCESS`, `FAILURE`, `BLOCKED` (SSRF guard) or `DENIED` (not the session's owner). |
| `reason` | STRING | | SSRF block reason, navigation status, exception class, or for a `/wd/hub` expiry `idle` or `absolute`. |
| `caller_id` | STRING | yes | `tenant_id:sub`. |
| `tenant_id` | STRING | | Tenant. |
| `session_id` | STRING | | Browser session. Empty on the `NAVIGATE` and `SCREENSHOT` rows of a capture: join on `request_id`. |
| `jti` | STRING | | Access token id. Empty for `/wd/hub` (API keys) and expiry. |
| `client_ip` | STRING | yes | See [client address](#client-address). |
| `forwarded_for` | STRING | yes | Raw `X-Forwarded-For`. |
| `target_url` | STRING | yes | URL navigated to. Later events of the session repeat the last one. |
| `request_id` | STRING | | `X-Request-Id`, or one per WebSocket command. Empty for expiry. |
| `insert_id` | STRING | | Cloud Logging entry id. |

On a `NAVIGATE` row, `target_url` is the URL the client asked for. Later rows repeat the last URL the
session's owner navigated to successfully. If a click or script then moves the page, they still carry
that URL. User info and known secret query parameters (`token`, `api_key` and so
on) and JWTs are masked. **Other personal data in a URL is kept**, so treat the column as PII.

`/v1` and `/wd/hub` record the same failure with the same `outcome` and `reason`. Rows written for
`/wd/hub` before this was so give an ownership refusal the `reason` `SessionForbidden`; newer rows
say `SessionForbiddenException`. To find every refusal, match both.

### Client address

Clients can put anything at the start of `X-Forwarded-For`. The API takes the entry
`browserservice.audit.trusted-proxy-hops` from the end: `1` for Cloud Run alone, `2` behind the load
balancer. Terraform sets this from `lb_domains`. Outside prod the `run.app` URL stays reachable
beside the load balancer, and requests sent there can forge `client_ip`.

### Querying

```sql
SELECT * FROM `audit_logs.session_events`
WHERE caller_id = 'tenant:subject' AND DATE(timestamp) = CURRENT_DATE()
ORDER BY timestamp;
```

### Access and copies

- Column descriptions and the `contains_pii` table label mark personal data. They do not restrict
  access: that is whoever has BigQuery read access on the dataset.
- The same lines are also kept in Cloud Logging's `_Default` bucket for its retention period
  (30 days unless changed). Restrict log access accordingly.
- Deleting one person's rows before they expire needs a manual `DELETE` statement.

## Session records

The `browser_sessions` table in Postgres has one row for every browser the service opens. It holds
no page content, URL or caller.

| `session_kind` | Opened by |
|---|---|
| `V1` | `session.create` over REST or WebSocket. |
| `WD_HUB` | `/wd/hub`. |
| `CAPTURE` | `/v1/capture` or `capture.run`, for the length of that one request. |

A row records the browser type, whether it is mobile, its times and time limits, which instance
holds it, and how it ended. A capture that ends, whether or not it succeeded, is `CLOSED` with
reason `CLIENT`. Capturing does not depend on the database: if the row cannot be written, the
capture runs without one.

## Screenshots

A screenshot can show anything on the page, so treat every one as personal data.

| Screenshot | Kept on the server |
|---|---|
| Session page and element screenshots | Only while the request runs. |
| `/v1/capture` with `encoding: BASE64` | Only while the request runs. |
| `/v1/capture` with `encoding: BINARY` (the default) | Up to 30 minutes, for the deferred fetch. |

Rules for a deferred capture:

- Only the caller (tenant and subject) who made it can fetch it.
- It is refused after `browserservice.session.absolute-ttl-seconds` (30 minutes by default).
- Today it is held in the memory of the instance that made it, up to
  `browserservice.capture.cache-max-bytes`, and is lost on restart.
- If it is moved to object storage (#272), the bucket must be private, use Google-managed keys and
  delete objects by lifecycle rule. Lifecycle ages are counted in days, so the bytes can outlive the
  30 minutes by about a day. They must not be served in that time. No versioning or backups.

Screenshot bytes are never written to local disk, a database, logs or the audit trail. The build
fails on file-writing APIs in production code (`config/checkstyle/no-file-writes.xml`). In transit to
the client they are protected by TLS, which Cloud Run terminates.

Security and legal review of this policy is deferred.

## Browser isolation between tenants

A Selenium replica runs one session at a time (`SE_NODE_MAX_SESSIONS=1`), but serves one tenant after
another. What keeps them apart:

| Data | Protection |
|---|---|
| Cookies, localStorage, cache | ChromeDriver creates a new profile under `/tmp` for each session and deletes it when the session ends. No code sets `--user-data-dir`. |
| Profile chosen by a client | `/wd/hub` accepts only listed browser options and switches, so a client cannot point Chrome at a shared directory or run commands on the replica. |
| Replica filesystem, including downloads | The Chrome managed policy blocks `file://`. It is mounted with the egress proxy (`enable_egress_proxy`, on by default). |
| The replica itself | Cloud Run second generation execution environment (a microVM). |

A session that is not closed cleanly (the browser or replica crashes) can leave its profile in `/tmp`
until the replica restarts. No later session is pointed at it.

### Chrome's sandbox

The stock `selenium/standalone-chrome` image starts Chrome with `--no-sandbox`, so a compromised page
that escapes the renderer gets the whole container, including what a later session will use.
`docker/selenium-sandboxed` builds the same image without the flag. It is opt-in, because Chrome does
not start where the host refuses user namespaces and that has not been verified on Cloud Run:

1. Build the image, push it to Artifact Registry, and set `selenium_image` to it in a non-production
   environment.
2. Open a session. If it starts, `ps` in the container shows no `--no-sandbox`.
