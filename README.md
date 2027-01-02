<div align="center">

# browser-service

### Browsers as a service — live, dedicated browser instances on demand.

*Drive a real browser from any language, over the wire, without embedding a WebDriver library.*

[![CI](https://github.com/brandonkindred/browser-service/actions/workflows/ci.yml/badge.svg)](https://github.com/brandonkindred/browser-service/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)
[![Java 21](https://img.shields.io/badge/Java-21-007396?logo=openjdk&logoColor=white)](https://openjdk.org/projects/jdk/21/)
[![Quarkus 3.15](https://img.shields.io/badge/Quarkus-3.15-4695EB?logo=quarkus&logoColor=white)](https://quarkus.io/)
[![Selenium 4](https://img.shields.io/badge/Selenium-4-43B02A?logo=selenium&logoColor=white)](https://www.selenium.dev/)
[![Appium 8](https://img.shields.io/badge/Appium-8-662D91?logo=appium&logoColor=white)](https://appium.io/)
[![OpenAPI 3.0](https://img.shields.io/badge/OpenAPI-3.0-6BA539?logo=openapiinitiative&logoColor=white)](openapi/generated.yaml)
[![Status: Alpha](https://img.shields.io/badge/status-alpha-orange.svg)](#-extraction-program-full-context)
[![PRs welcome](https://img.shields.io/badge/PRs-welcome-brightgreen.svg)](#-contributing)

[**Quick start**](#-quick-start) ·
[**API**](#-session-model) ·
[**Caller identity**](#-caller-identity) ·
[**MVP scope**](#-mvp-scope) ·
[**Roadmap**](#-extraction-program-full-context)

</div>

---

## Why browser-service?

Browser interactions are inherently **stateful** — checking email, filling out a form, completing a checkout flow all rely on the browser remembering what just happened. A caller can't drive that across stateless, ephemeral sessions; the browser needs continuity from one step to the next.

**browser-service hands out a real, dedicated browser** and holds the connection open for the duration of a session. Every navigate, click, extract, and screenshot runs against the *same* browser the connection was opened against.

| | |
|---|---|
| **Sticky sessions** | Each `session_id` is pinned to one browser instance. Same browser, every step. |
| **Real-time socket** | Primary channel is a per-session socket — drive the browser and stream results back live. |
| **HTTP fallback** | Full async REST API (OpenAPI 3.0) for callers that prefer request/response. |
| **Web + mobile** | Selenium 4 for desktop, Appium 8 for Android & iOS. Same session API for both. |
| **Polyglot** | Java client for JVM consumers; anything else talks plain HTTP/JSON. |
| **Self-healing** | 5-min idle TTL + 30-min absolute TTL. Sessions are reaped automatically. |
| **Per-caller isolation** | OIDC JWT bearer token scopes ownership by `tenant_id` + `sub` claims; 10 concurrent sessions per caller. |
| **Docker-ready** | Multi-stage image (`eclipse-temurin:21-jre`). Cloud Run-friendly. |

---

## Quick start

```bash
# Build and run locally (brings up Postgres, Selenium, and the API together)
./mvnw clean verify
docker compose up
```

Compose publishes the API on host port **9999** — browse <http://localhost:9999/swagger-ui.html>. The bundled Selenium standalone Chrome is published on **4444** (WebDriver hub) and **7900** (noVNC, password `secret`), so you can watch sessions drive themselves while you test.

To point at an **external** Selenium Grid instead of the bundled one, override `SELENIUM_GRID_URLS` on the `api` service in `docker-compose.yml` (the app reads `browserservice.selenium.urls` from that variable) — e.g. `SELENIUM_GRID_URLS=http://your-grid:4444/wd/hub`. For deployments without Compose, the app needs at minimum a reachable `DATABASE_URL` and `SELENIUM_GRID_URLS` — see `api/src/main/resources/application.yaml` for the full env-var surface.

---

## Session model

The shape is: **open → interact → close**. Every operation in a session runs against the same dedicated browser the connection was opened against.

```mermaid
sequenceDiagram
    autonumber
    participant Caller
    participant browser-service
    participant Browser as 🧭 Browser instance

    Caller->>browser-service: POST /v1/sessions { browser }
    browser-service->>Browser: allocate & pin
    browser-service-->>Caller: { session_id, owner_id, expires_at }

    rect rgb(245, 245, 250)
    note right of Caller: connection held open for the session
    Caller->>browser-service: POST /v1/sessions/{id}/navigate
    browser-service->>Browser: drive
    Browser-->>browser-service: result
    browser-service-->>Caller: 200 OK
    Caller->>browser-service: POST /v1/sessions/{id}/element/find
    browser-service-->>Caller: { element_handle }
    Caller->>browser-service: POST /v1/sessions/{id}/screenshot
    browser-service-->>Caller: image/png bytes
    end

    Caller->>browser-service: DELETE /v1/sessions/{id}
    browser-service->>Browser: release
    browser-service-->>Caller: 204 No Content
```

The HTTP surface below is the asynchronous side of the API. The real-time socket connection (the primary interaction channel) is layered on top of the same `session_id` and is documented in the [WebSocket API reference](docs/websocket-api.md), since OpenAPI does not cover it.

```bash
# 1. Open a session.
curl -X POST http://browser-service/v1/sessions \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"browser_type": "chrome"}'
# -> {"session_id": "abc123", "owner_id": "alice", "expires_at": "2026-04-22T18:35:00Z", ...}

# 2. Navigate.
curl -X POST http://browser-service/v1/sessions/abc123/navigate \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"url": "https://example.com"}'

# 3. Find an element.
curl -X POST http://browser-service/v1/sessions/abc123/element/find \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"xpath": "//button[@id=\"submit\"]"}'
# -> {"element_handle": "el_42", "found": true, "displayed": true, ...}

# 4. Click it.
curl -X POST http://browser-service/v1/sessions/abc123/element/action \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"element_handle": "el_42", "action": "click"}'

# 5. Screenshot (bytes).
curl -X POST http://browser-service/v1/sessions/abc123/screenshot \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"strategy": "full_page_shutterbug"}' \
  --output page.png

# 6. Close. Frees the browser and counts against the caller's 10-session cap.
curl -X DELETE http://browser-service/v1/sessions/abc123 \
  -H "Authorization: Bearer $TOKEN"
```

Idle sessions expire after 5 minutes; all sessions expire after 30 minutes, no matter what. The registry reaps them automatically. For an hour, its owner's operations against a reaped `session_id` return a `session_expired` error so the caller can react instead of silently retrying on a fresh browser.

> **Shortcut:** for the trivial *open → navigate → screenshot → close* path, `POST /v1/capture` collapses all of the above into one request.

---

## 🪪 Caller identity

Every request under `/v1/` must carry an OIDC-signed JWT in the `Authorization: Bearer <jwt>` header. WebSocket clients pass the same token via the `Sec-WebSocket-Protocol` subprotocol (`bearer, <jwt>`) since browsers cannot set arbitrary headers on a WS upgrade. The caller identity is derived from two token claims:

- `sub` — the subject (per-tenant user / service-account identifier)
- `tenant_id` — the tenant the caller belongs to

The canonical `owner_id` returned in `SessionResponse` / `SessionStateResponse` is `"<tenant_id>:<sub>"`.

Failure modes (all map to HTTP 401):

- **Missing / malformed token** → `unauthenticated`
- **Expired / wrong issuer / wrong audience / bad signature** → `unauthenticated`
- **Token missing the `tenant_id` claim** → `missing_tenant_claim`
- **Wrong owner** for an existing session → `403 session_forbidden` (caller is authenticated but does not own that session)

Other behaviour:

- `GET /v1/sessions` returns only the caller's sessions; one caller cannot see, describe, drive, or close another's.
- The 10-concurrent-session cap is keyed off the composite identity, as is the `owner_id` field.
- Public ops (`/healthz`, `/readyz`, `/metrics`) require no token.

Configure the issuer and audience via env vars `OIDC_ISSUER_URI` (e.g. `https://securetoken.google.com/<project>`) and `OIDC_AUDIENCE`. If your issuer does not publish JWKS at `${issuer}/.well-known/jwks.json` (Firebase, Keycloak, and others use different paths), set `OIDC_JWKS_URI` explicitly — REST auth auto-discovers via OIDC metadata, but the WebSocket pipeline needs the JWKS URI directly. For local development, run `./mvnw -pl api quarkus:dev` with `quarkus.oidc.devservices.enabled=true` to spin up a Keycloak dev-service that mints tokens you can paste into `$TOKEN`.

---

## MVP scope

| Area | Decision |
|---|---|
| Transport | Real-time socket connection per session (primary), plus HTTP / JSON endpoints (OpenAPI 3.1 in `openapi.yaml`) for async operations |
| Screenshots | Default returns `image/png` bytes. `?encoding=base64` returns JSON for MCP / non-binary callers |
| Screenshot storage | **Caller uploads.** Service holds bytes only long enough to return them |
| Session model | Stateful sessions pinned to a specific browser instance, opaque `session_id`, 5-minute idle TTL + 30-minute absolute TTL, explicit `session_expired` error after reap |
| Mobile | Appium (Android / iOS) included. Same session API; mobile gestures use `/element/touch` |
| Engine | Selenium 4 + Appium Java Client 8 (upgraded from today's Selenium 3 / Appium 7) |
| Upstream | Existing Selenium Grid (in `LookseeIaC`) + optional BrowserStack — unchanged |
| Clients | Java client (for LookseeCore's shim). Khala uses the API directly |
| Concurrency | **10 concurrent sessions per caller**; further `POST /sessions` requests get a 429 until one is closed. Horizontal scale via replicas |
| Licence | MIT (inherited from Look-see) |

### Explicitly out of MVP

Listed here so nothing gets forgotten:

- **Per-tenant quota overrides.** See [Rate limiting](#rate-limiting) for what exists today.
- **Push events on the socket beyond operation results.** The real-time socket carries operation results in this phase. Page-load progress, console logs, network events, DOM mutations come later if a caller asks.
- **MCP server.** The REST endpoints are named so each maps 1:1 to a future MCP tool (`browser.navigate`, `browser.screenshot`, etc.) but no MCP wrapper ships in MVP.
- **Live-view UI.** Vendors like Browserbase ship a debug panel (VNC/CDP stream). Possible later.
- **Cloud-storage backends.** Service never uploads to GCS/S3; callers handle storage.
- **Chrome extension loading.** `LookseeChromeExtension` is a user-facing product unrelated to this service and is not bundled.

---

## Errors

Every error code, with its HTTP status and meaning, is listed in [docs/errors.md](docs/errors.md).

---

## Fault tolerance

Circuit breakers, bulkheads, retries and timeouts around WebDriver calls are documented in [docs/fault-tolerance.md](docs/fault-tolerance.md).

## Rate limiting

Each caller (JWT `tenant_id` + `sub`) may make 100 requests per minute to `/v1/*`, with a burst of 20. Beyond that the API answers `429` with `Retry-After` and counts `bs_rate_limit_exceeded_total{caller}`. Tune with `browserservice.rate-limit.{enabled,requests-per-minute,burst}`.

Commands on `/v1/ws/sessions` have their own bucket per caller, set with `browserservice.rate-limit.web-socket.{requests-per-minute,burst}` (100 and 20). Commands over it are counted in `bs_ws_rate_limit_exceeded_total{caller}` and, by default, still run. Set `browserservice.rate-limit.web-socket.enforced=true` to refuse them with a `rate_limited` error frame whose `details.retry_after_seconds` says when to retry; the connection stays open.

- With `REDIS_HOSTS` set (Terraform does this), buckets live in Redis under `bucket:*` and the limit holds across pods. Changing the limits starts fresh buckets. Without it, or while Redis is unreachable, each pod limits independently, so a caller can reach up to N times the limit across N instances.
- `/wd/hub` is not limited, because a single `RemoteWebDriver` script sends far more than 100 commands a minute.
- WebSocket frames are not limited.

## Navigation controls

The API refuses navigation to internal addresses, but that check is not the security boundary: the egress proxy is. Docker Compose runs without one. See [which layer controls browser navigation](docs/navigation-policy.md).

## Supply chain

- Dependabot watches Maven, GitHub Actions and Docker daily.
- `mvn package` writes a CycloneDX SBOM to `api/target/bom.json`; CI uploads it.
- The CI `supply-chain` job scans the built jars and the image with Trivy and fails on any finding at CVSS 7.0 or higher (`scripts/cvss-gate.sh`).
- On `main`, an image that passed is pushed to `ghcr.io` with the SBOM attached by Cosign. The attachment is not signed (#96).

## Repo layout

```mermaid
graph LR
    A[browser-service] --> B[engine/]
    A --> C[api/]
    A --> D[openapi/]
    A --> E[Dockerfile]
    A --> F[terraform/]
    B -->|framework-free jar| B1[Selenium 4 + Appium 8]
    C -->|Quarkus 3| C1[V1 endpoints]
    C -->|wraps| B
    C -.SpecExportTest.-> D
```

- `pom.xml` — parent aggregator.
- `engine/` — framework-free Selenium/Appium engine (artifactId `browser-service-engine`). Consumable as a plain jar by downstream callers that want the engine in-process.
- `api/` — Quarkus 3 REST layer (artifactId `browser-service-api`). Wraps the engine with `/v1/...` endpoints, session registry, screenshot caching, and ops probes.
- `openapi/generated.yaml` — **source of truth for consumers.** Generated by smallrye-openapi from the controllers + DTOs; `SpecExportTest` fails the build when it is out of date. Regenerate with `./mvnw -B test -pl api -am -Dtest=SpecExportTest -Dsurefire.failIfNoSpecifiedTests=false -Dopenapi.update=true`.
- [`docs/websocket-api.md`](docs/websocket-api.md) — every WebSocket operation. Generated from the command definitions; `WsReferenceTest` fails the build when it is out of date. Regenerate with `./mvnw -B test -pl api -am -Dtest=WsReferenceTest -Dsurefire.failIfNoSpecifiedTests=false -Dwsdocs.update=true`.
- `docs/design/openapi-draft-v1.yaml` — archived pre-implementation design draft.
- `Dockerfile` — multi-stage image (maven → Quarkus fast-jar → eclipse-temurin:21-jre).

---

## How to review

1. **Build everything.** `mvn clean verify` from the repo root — both modules build, tests pass, and `SpecExportTest` enforces that `openapi/generated.yaml` matches the current controller annotations.
2. **Render the spec.** Open `openapi/generated.yaml` in <https://editor.swagger.io>, or run `npx @redocly/cli preview-docs openapi/generated.yaml` for a browsable view. During development, `/swagger-ui.html` on a running instance offers the same view.
3. **Lint.** `npx @redocly/cli lint openapi/generated.yaml` — should be clean.
4. **Coverage walk.** Open `engine/src/main/java/com/looksee/browser/Browser.java` and `MobileDevice.java`. Every `public` method should map to an endpoint — or be intentionally collapsed (e.g., the four screenshot variants live under one endpoint with a `strategy` field).

### Engine → endpoint map (for the coverage walk)

| Engine method (`Browser.java` / `MobileDevice.java`) | Endpoint |
|---|---|
| `navigateTo` + `waitForPageToLoad` | `POST /sessions/{id}/navigate` |
| `close` | `DELETE /sessions/{id}` |
| `getViewportScreenshot` | `POST /sessions/{id}/screenshot` with `strategy=viewport` |
| `getFullPageScreenshot` | `POST /sessions/{id}/screenshot` with `strategy=full_page_shutterbug` |
| `getFullPageScreenshotAshot` | `POST /sessions/{id}/screenshot` with `strategy=full_page_ashot` |
| `getFullPageScreenshotShutterbug` | `POST /sessions/{id}/screenshot` with `strategy=full_page_shutterbug_paused` |
| `getElementScreenshot` | `POST /sessions/{id}/element/screenshot` |
| `findElement` / `findWebElementByXpath` / `isDisplayed` / `extractAttributes` | `POST /sessions/{id}/element/find` (combined) |
| `ActionFactory.execAction` | `POST /sessions/{id}/element/action` |
| `MobileActionFactory` (touch) | `POST /sessions/{id}/element/touch` |
| `removeElement` / `removeDriftChat` / `removeGDPRmodals` / `removeGDPR` | `POST /sessions/{id}/dom/remove` (preset + optional value) |
| `scrollToTopOfPage` / `scrollToBottomOfPage` / `scrollToElement` / `scrollDownPercent` / `scrollDownFull` | `POST /sessions/{id}/scroll` (mode) |
| `getViewportScrollOffset` + `getViewportSize` | `GET /sessions/{id}/viewport` |
| `moveMouseOutOfFrame` / `moveMouseToNonInteractive` | `POST /sessions/{id}/mouse/move` |
| `isAlertPresent` | `GET /sessions/{id}/alert` |
| `AlertChoice.ACCEPT` / `DISMISS` | `POST /sessions/{id}/alert/respond` |
| `getSource` | `GET /sessions/{id}/source` |
| `is503Error` + `driver.getCurrentUrl()` | `GET /sessions/{id}/status` |
| getters (`browserName`, `viewportSize`, scroll offsets) | `GET /sessions/{id}` and `GET /sessions/{id}/viewport` |
| — (escape hatch, no engine method) | `POST /sessions/{id}/execute` |

Engine methods that are intentionally **not** exposed:
- `getDriver()` — returning a live WebDriver over HTTP doesn't make sense.
- `waitForPageToLoad()` standalone — always called after `navigate`, so merged.
- Private helpers (`extractYOffset`, `extractViewportWidth`, etc.) — internal.

---

## 🔌 RemoteWebDriver direct connection

browser-service exposes a W3C WebDriver proxy at `/wd/hub`. You can point any standard `RemoteWebDriver` at it and drive a real browser without touching the REST API at all.

### How it works

```
Your code  ──RemoteWebDriver──▶  browser-service /wd/hub  ──▶  Selenium Grid  ──▶  Chrome / Firefox
```

The proxy authenticates your request, enforces the per-caller session cap, then forwards every W3C WebDriver command to the underlying Selenium Grid. Session ownership is tracked so one caller cannot interfere with another's sessions.

Each session takes a slot on one replica in `SELENIUM_GRID_URLS` until the replica confirms that the browser is gone. A replica holds `browserservice.selenium.replica-capacity` sessions (default 1); so desktop sessions are limited to the replicas' total capacity, and a session over the limit fails with `429 session_cap_exceeded`. See [docs/capacity.md](docs/capacity.md#session-limits).

A session is closed after `browserservice.session.idle-ttl-seconds` without a command (default 5 minutes), and in any case `browserservice.session.absolute-ttl-seconds` after it was created (default 30 minutes).

### Authentication

The `/wd/hub` endpoint uses **API keys** instead of OIDC JWTs (Selenium clients can't set arbitrary headers on a WebDriver session). Two mechanisms are supported:

| Mechanism | How to use |
|---|---|
| **Basic Auth** (recommended) | Embed credentials in the hub URL: `http://user:YOUR_API_KEY@host:9999/wd/hub` |
| **X-API-Key header** | Pass `X-API-Key: YOUR_API_KEY` on every request |

API keys are provisioned via the `WEBDRIVER_API_KEYS` environment variable as a comma-separated list of `key:tenant_id:subject` triples:

```bash
WEBDRIVER_API_KEYS=sk_live_abc123:acme:alice,sk_live_def456:acme:bob
```

Each triple maps a key to a caller identity (`tenant_id:subject`). The same 10-concurrent-session cap applies per identity.

> `/wd/hub/status` is unauthenticated — useful for health checks.

> Grid browsers are shared between tenants, one session at a time, so a new session accepts only
> common `goog:chromeOptions` and switches. Anything that could reach beyond the session
> (`--user-data-dir`, `binary`, extensions, remote debugging) gets a `400`. The list is in
> [`CapabilityGuard`](api/src/main/java/io/browserservice/api/webdriver/CapabilityGuard.java).

### Java (Selenium 4)

**Basic Auth in the URL** — the most Selenium-native approach:

```java
ChromeOptions options = new ChromeOptions();

RemoteWebDriver driver = new RemoteWebDriver(
    new URL("http://myuser:sk_live_abc123@localhost:9999/wd/hub"),
    options
);

driver.get("https://example.com");
System.out.println(driver.getTitle());
driver.quit();
```

**Selenium 4 `ClientConfig`** — keeps credentials out of the URL:

```java
import org.openqa.selenium.remote.http.ClientConfig;
import org.openqa.selenium.remote.RemoteWebDriver;

ClientConfig config = ClientConfig.defaultConfig()
    .baseUrl(new URL("http://localhost:9999/wd/hub"))
    .authenticateAs(new UsernameAndPassword("myuser", "sk_live_abc123"));

RemoteWebDriver driver = RemoteWebDriver.builder()
    .config(config)
    .oneOf(new ChromeOptions())
    .build();

driver.get("https://example.com");
driver.quit();
```

### Python

```python
from selenium import webdriver
from selenium.webdriver.chrome.options import Options

options = Options()

driver = webdriver.Remote(
    command_executor="http://myuser:sk_live_abc123@localhost:9999/wd/hub",
    options=options,
)

driver.get("https://example.com")
print(driver.title)
driver.quit()
```

### Node.js

```js
const { Builder } = require("selenium-webdriver");
const chrome = require("selenium-webdriver/chrome");

const driver = await new Builder()
  .forBrowser("chrome")
  .setChromeOptions(new chrome.Options())
  .usingServer("http://myuser:sk_live_abc123@localhost:9999/wd/hub")
  .build();

await driver.get("https://example.com");
console.log(await driver.getTitle());
await driver.quit();
```

### Docker Compose setup

The bundled Compose file wires everything up. To enable the WebDriver proxy, add `WEBDRIVER_API_KEYS` to the `api` service:

```yaml
api:
  environment:
    DATABASE_URL: jdbc:postgresql://postgres:5432/browser_service
    DATABASE_USERNAME: browser_service
    DATABASE_PASSWORD: browser_service
    SELENIUM_GRID_URLS: http://selenium:4444/wd/hub
    WEBDRIVER_API_KEYS: sk_live_abc123:acme:alice
```

Then connect on port **9999** (the API port), not 4444:

```
http://alice:sk_live_abc123@localhost:9999/wd/hub
```

Port 4444 is the raw Selenium Grid — no auth, no session tracking. Port 9999 is browser-service — auth enforced, quotas applied, sessions owned.

### Supported browsers

| `browserName` capability | Notes |
|---|---|
| `chrome` | Headless, 1920×1080, `user-agent=LookseeBot` |
| `firefox` | Maximized window |

Mobile (Android / iOS) is not available via the WebDriver proxy — use `POST /v1/sessions` with `browserType: ANDROID` or `IOS` for Appium-backed mobile sessions.

---

## Extraction program (full context)

This spec is **phase 0**. The whole program, for reviewers who want it:

| Phase | Work | Status |
|---|---|---|
| 0 | Lock the API contract (this directory) | 🟡 in progress |
| 1 | Stand up `brandonkindred/browser-service` repo; subtree-move `looksee-browser`; upgrade Selenium 3→4 / Appium 7→8; build the REST layer | ⛔ blocked on phase 0 |
| 2 | Deploy to staging (Cloud Run via LookseeIaC pattern); load test | ⚪ |
| 3 | LookseeCore shim: `BrowsingClient` HTTP client + `mode=local\|remote` flag on `BrowserService`. One `looksee-core` minor-version bump | ⚪ |
| 4 | Per-consumer cutover (qa-testbed → element-enrichment → PageBuilder → audits → journeyExecutor/Expander). Each bumps `LOOKSEE_CORE_VERSION`, sets `mode=remote`, canaries | ⚪ |
| 5 | Remove `mode=local` path; delete `looksee-browser` module from LookseeCore; major-version bump | ⚪ |

Each phase ends in a shippable, revertible state.

---

## Contributing

Issues and PRs are welcome. Before opening a PR:

- `./mvnw clean verify` is green.
- If you touched a controller or DTO, regenerate the spec: `./mvnw -B test -pl api -am -Dtest=SpecExportTest -Dsurefire.failIfNoSpecifiedTests=false -Dopenapi.update=true`.
- See [`API_TESTING.md`](API_TESTING.md) and [`TESTING.md`](TESTING.md) for the testing playbook.

## Licence

[MIT](LICENSE) — inherited from Look-see. Use it, fork it, ship it.
