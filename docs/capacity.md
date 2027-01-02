# Capacity model

> **Stub.** This document is a placeholder owned by issue **#141 (OPS3 — Capacity
> model documentation)**, which will expand it into the full sizing model
> (replicas per concurrent session, vCPU/memory budgets, Postgres connection
> arithmetic, cost projections at 100 / 500 / 1000 concurrent sessions, and
> autoscaling thresholds).
>
> Until then, only the sections below are authoritative.

## Single-pod constraint for `SessionRegistry`

The browser-service API is currently constrained to **exactly one Cloud Run
instance** (`min_instances = max_instances = 1`). Both bounds are pinned —
scale-out and scale-to-zero are both unsafe.

### Why

`SessionRegistry`
(`api/src/main/java/io/browserservice/api/session/SessionRegistry.java`) keeps
all live session state on the heap of the API JVM:

- A `ConcurrentHashMap` of driver bindings, one per open session.
- A `Semaphore` enforcing the per-pod concurrent-session cap.

Each `SessionHandle` holds a live Selenium `WebDriver` reference and a
`ReentrantLock`. None of this is serializable or shareable between pods.

The metadata of sessions, `/v1` and `/wd/hub` alike, is read and written only through the
`SessionStore` interface. Its one implementation, `InMemorySessionStore`, is
also on the heap, so the constraint stands until a shared one replaces it.

### Failure mode if relaxed prematurely

Two ways this breaks:

1. **`max_instances > 1`** — the load balancer can route a follow-up request
   (`POST /v1/sessions/{id}/navigate`, screenshot, `DELETE`, …) to a
   different pod from the one that created the session. That pod will not
   find the id in its in-memory map and will return
   `SessionNotFoundException` (HTTP 404). The original pod will keep the
   `WebDriver` open until the reaper TTL fires, leaking a Selenium worker
   in the interim. Customers see intermittent 404s under any kind of
   multi-pod deployment (canary, rolling, autoscaling burst).
2. **`min_instances = 0`** — Cloud Run is allowed to scale the sole API
   instance to zero between requests. The JVM is shut down and its heap
   (including `SessionRegistry`) is discarded. A follow-up
   `navigate` / `screenshot` / `DELETE` cold-starts a fresh instance with
   an empty registry → same 404, plus the WebDriver on the discarded
   instance has been hard-killed rather than gracefully closed.

### Enforcement

The constraint is enforced at the infrastructure layer:

- `terraform/variables.tf` — both `browser_service_min_instances` and
  `browser_service_max_instances` default to `1` and each carries a
  `validation` block that rejects any other value at `terraform plan`
  time with a pointer to this document and to issue #119.
- `terraform/modules/browser_service/main.tf` — inline comment above the
  `autoscaling.knative.dev/minScale` / `maxScale` annotations explaining
  the pin.
- `SessionRegistry.java` — class-level Javadoc explaining the constraint to
  anyone editing the registry.

### Known limitation: deploy windows

The `autoscaling.knative.dev/{min,max}Scale` annotations Terraform sets are
**revision-scoped**, not service-scoped. During a rolling deploy (or any
future canary traffic split, see issue #123), Cloud Run briefly runs two
revisions in parallel — the outgoing one and the incoming one — each with
its own JVM and its own `SessionRegistry`. Sessions created against the
outgoing revision will return 404 once traffic shifts to the new revision;
the reaper TTL eventually reclaims the abandoned `WebDriver`.

This window is bounded by deploy duration (typically seconds to a couple of
minutes) and is **accepted as a Phase 0 limitation**. The same R10 Phase 1
work (Redis-backed registry, issue #119) closes it. Until then:

- Deploy during low-traffic windows when possible (see also #145).
- Do not enable canary traffic splits (#123) until Phase 1 lands, or accept
  that 10% of in-flight sessions will 404 during the canary window.

### Lift path

Tracked by **issue #119 (R10 — Externalize `SessionRegistry` to Redis)**,
Phase 1 (P1, Effort L). Lifting requires either:

1. **Redis-backed registry** plus LB session affinity by `X-Session-Id`, so
   any pod can serve any request for an existing session (WebDriver
   references stay co-located with the owning pod, but the routing table is
   shared); or
2. **Redis-backed registry** plus Selenium Grid broker, so any pod can
   resolve and reattach to the WebDriver via the Grid (true horizontal
   scale, more invasive change).

When Phase 1 lands, the two `== 1` validations in `terraform/variables.tf`
and the inline comments in the module / `SessionRegistry` Javadoc should be
removed or rewritten.

## Session limits

Each API instance has two limits. A request over either one gets `429 session_cap_exceeded`, with
the limit that applied in `details.max_concurrent`.

| Limit | Counts | Size |
|---|---|---|
| Grid | `/wd/hub` sessions, and `/v1` desktop sessions and captures when BrowserStack is not in use | The pool's capacity, or `browserservice.session.max-concurrent` if that is lower |
| Remote | Mobile sessions, and `/v1` desktop sessions and captures on BrowserStack | `browserservice.session.max-concurrent-remote` (default 20) |

The pool's capacity is:

```
distinct URLs in SELENIUM_GRID_URLS x browserservice.selenium.replica-capacity
```

For example, Terraform's 10 replicas with the default replica capacity of 1 give a grid limit of 10,
and the single Selenium container of `docker-compose.yml` gives 1.

Leave `max-concurrent` unset to follow the grid. Set it (`BROWSERSERVICE_SESSION_MAX_CONCURRENT`)
only to allow fewer sessions than the replicas can hold. A higher value is ignored, and startup logs
a warning. To run more sessions, add replicas.

## Command concurrency

Each replica limits how many WebDriver commands run at once: `browserservice.bulkhead.interactive-limit` (default 10) for browser, element, alert and describe commands, `browserservice.bulkhead.capture-limit` (default 4) for captures, and `browserservice.bulkhead.proxy-limit` (default 10) for `/wd/hub` commands. Size the interactive and proxy limits to at least the number of Selenium replicas; a session runs one command at a time, so a limit above the number of [open sessions allowed](#session-limits) (both limits together) adds nothing to it. See [fault-tolerance.md](fault-tolerance.md#sizing-the-bulkheads).
