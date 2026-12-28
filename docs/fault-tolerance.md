# Fault tolerance for WebDriver work

All limits below are per replica. Browser, element, alert and capture operations and `/wd/hub` commands are guarded; other paths are listed under [Not covered](#not-covered).

## Layers

```mermaid
flowchart LR
    R[Request] --> P[Retry and timeout policy<br/>selected operations only]
    P --> O[Owner check]
    O --> L[Session lock]
    L --> B[Circuit breaker]
    B --> K[Bulkhead]
    K --> W[WebDriver call]
```

`SessionExecutor` defines the order from the owner check onwards for `/v1`. A `/wd/hub` command has no retry, policy timeout or session lock: it goes from the owner check to its breaker and bulkhead. The policy wraps the whole service method, so every retry attempt repeats the owner check, the lock, the breaker and the bulkhead.

A command waiting behind another command on the same session holds no bulkhead slot, so a caller who floods one session only slows that session down.

The trade-off is with an open breaker. A command on a busy session waits for the lock before it learns that the breaker is open: it gets `selenium_circuit_open` only after the wait, or `session_busy` if the lock is not acquired in time. Because the lock comes first, a command rejected by the breaker or the bulkhead also refreshes the session's idle timeout.

## Per operation

| Operation | Guard | Retry | Timeout |
| --- | --- | --- | --- |
| Page source, page status, viewport state | `execute` | yes | 7s |
| Page screenshot | `execute` | yes | none |
| Find element | `execute` | yes | 7s |
| Element screenshot | `execute` | yes | none |
| Navigate, scroll, execute script, mouse move, DOM removal | `execute` | no | none |
| Element action, element touch | `execute` | no | none |
| Alert state, alert response | `execute` | no | none |
| Session describe | `execute` | no | none |
| Capture | `executeCapture` | no | none |

Loading a page has its own limit: `navigate` and capture set the driver's page-load timeout to 30s. A page that takes longer gives `TIMEOUT` from `navigate` and `408 upstream_timeout` from capture. The limit stays on the session, so it also covers page loads started by later commands.

Operations without a timeout are still bounded by the driver's HTTP read timeout. That is a limit per Selenium command, not per operation, and it also applies to session creation. Connecting is limited by a separate connect timeout. Both are set per driver type, under `browserservice.`:

| Drivers | Connect timeout (default) | Read timeout (default) |
|---|---|---|
| Chrome and Firefox | `selenium.connect-timeout-ms` (15s) | `selenium.read-timeout-ms` (60s) |
| Appium | `appium.connect-timeout-ms` (60s) | `appium.read-timeout-ms` (5 min) |
| BrowserStack, desktop and mobile | `browserstack.connect-timeout-ms` (30s) | `browserstack.read-timeout-ms` (3 min) |

The Appium and BrowserStack read timeouts are longer because creating a session includes starting a device. A hung command on those drivers holds its session lock and bulkhead slot for that long.

## Circuit breakers and bulkheads

| | `execute` | `executeCapture` | `executeProxy` |
| --- | --- | --- | --- |
| Used by | `/v1` browser, element, alert, describe | capture | `/wd/hub` commands |
| Breaker name | `selenium` | `selenium-capture` | `selenium-proxy` |
| Bulkhead slots | 10 by default | 4 by default | 10 by default |
| Opens when | at least half of the last 20 calls fail | same | same |
| Stays open for | 30s, then 2 successes close it | same | same |

For `execute` and `executeCapture`, only `UnreachableBrowserException`, `NoSuchSessionException` and `UpstreamUnavailableException` count as breaker failures. Page-state and user errors do not. A bulkhead rejection is not a breaker failure either.

For `/wd/hub`, only a failure to reach the grid counts, including a read timeout. An error response from WebDriver is passed to the client and does not count. The one breaker covers every replica, so a single bad replica can open it if enough of the traffic goes there.

`DELETE /wd/hub/session/{id}` and idle or absolute expiry bypass the breaker and bulkhead, so a browser can still be given back.

Creating the browser session for a capture happens outside the guard. A rejected capture still creates a session, then closes it.

### Sizing the bulkheads

| Setting | Environment variable | Default |
| --- | --- | --- |
| `browserservice.bulkhead.interactive-limit` | `BROWSERSERVICE_BULKHEAD_INTERACTIVE_LIMIT` | 10 |
| `browserservice.bulkhead.capture-limit` | `BROWSERSERVICE_BULKHEAD_CAPTURE_LIMIT` | 4 |
| `browserservice.bulkhead.proxy-limit` | `BROWSERSERVICE_BULKHEAD_PROXY_LIMIT` | 10 |

All are read at startup. A value that is not a positive integer stops the service from starting. The interactive default matches the default number of Selenium replicas (`selenium_instance_count`); raise it with the grid. Captures stay lower because full-page screenshots are slow and memory-hungry.

## Retry

The two policies are defined in `WebDriverRetryPolicies`: at most 2 retries, 250ms delay with 100ms jitter, and no new retry after 22s. Only `UnreachableBrowserException` is retried. A timeout, an open breaker and a full bulkhead are not.

## Timeout limitation

The timeout is synchronous: it interrupts the request's own thread and reports the failure when the call returns. Selenium's HTTP client ignores interrupts, so a hung call is **not** cut short at 7s. The caller waits until Selenium returns or its read timeout fires, and only then gets the timeout error. The bulkhead slot and session lock stay held for that whole time, and enough of them fill a bulkhead.

## Responses

| Condition | Status | Error code |
| --- | --- | --- |
| Breaker open | 503 (with `Retry-After`) | `selenium_circuit_open` |
| Bulkhead full | 503 | `concurrency_exceeded` |
| Policy timeout | 504 | `selenium_call_timeout` |
| Browser unreachable | 502 | `upstream_unavailable` |
| Session lock not acquired | 409 | `session_busy` |

## Not covered

These paths have no breaker, bulkhead, retry or policy timeout:

- **Session create and close**, on both surfaces, call the grid without a breaker or bulkhead.
- **WS watchers** (alerts, console, navigation) use `tryDoWithLock`: they skip a poll rather than wait, and do not refresh the idle timeout. A slow poll still holds the lock while it runs. Polls run on their own pool, `browserservice.web-socket.watcher-pool-size` (`BROWSERSERVICE_WEB_SOCKET_WATCHER_POOL_SIZE`, default 20), apart from the threads that time them and the idle-connection watchdog. A hung browser holds one worker until its call returns. When every worker is busy, other sessions' events are delayed, not queued up: each session waits in line at most once. A value that is not a positive integer stops the service from starting.
- **`/wd/hub/status`** is forwarded as is.
