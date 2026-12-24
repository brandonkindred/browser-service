# Fault tolerance for WebDriver work

All limits below are per replica. Browser, element, alert and capture operations are guarded; other paths are listed under [Not covered](#not-covered).

## Layers

```mermaid
flowchart LR
    R[Request] --> P[Retry and timeout policy<br/>selected operations only]
    P --> O[Owner check]
    O --> B[Circuit breaker]
    B --> K[Bulkhead]
    K --> L[Session lock]
    L --> W[WebDriver call]
```

The policy wraps the whole service method, so every retry attempt repeats the owner check, the breaker, the bulkhead and the lock.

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
| Capture | `executeCapture` | no | none |

Operations without a timeout are still bounded by the Selenium HTTP read timeout, `browserservice.selenium.read-timeout-ms` (60s by default). That is a limit per Selenium command, not per operation, and it also applies to session creation. Connecting to the hub is limited by `browserservice.selenium.connect-timeout-ms` (15s by default).

Both settings apply to Chrome and Firefox drivers. Appium and BrowserStack drivers ignore them and keep the client library's own defaults.

## Circuit breakers and bulkheads

| | `execute` | `executeCapture` |
| --- | --- | --- |
| Breaker name | `selenium` | `selenium-capture` |
| Bulkhead slots | 4 | 4 |
| Opens when | at least half of the last 20 calls fail | same |
| Stays open for | 30s, then 2 successes close it | same |

Only `UnreachableBrowserException`, `NoSuchSessionException` and `UpstreamUnavailableException` count as breaker failures. Page-state and user errors do not. A bulkhead rejection is not a breaker failure either.

## Session executor

`SessionExecutor` runs a command with the lock ahead of the guard. It replaces the layout above as operations move onto it.

```mermaid
flowchart LR
    R[Command] --> O[Owner check]
    O --> L[Session lock]
    L --> B[Circuit breaker]
    B --> K[Bulkhead]
    K --> W[WebDriver call]
```

A command waiting behind another command on the same session holds no bulkhead slot, so a caller who floods one session only slows that session down.

The trade-off is with an open breaker. A command on a busy session waits for the lock before it learns that the breaker is open: it gets `selenium_circuit_open` only after the wait, or `session_busy` if the lock is not acquired in time. Because the lock comes first, a command rejected by the breaker or the bulkhead also refreshes the session's idle timeout.

## Limitation of the current layout

A request holds its bulkhead slot while it waits for the session lock (up to `browserservice.session.lock-acquire-timeout-ms`, 5s by default). Several requests queued on one busy session can therefore fill the `execute` bulkhead.

Creating the browser session for a capture happens outside the guard. A rejected capture still creates a session, then closes it.

## Retry

The two policies are defined in `WebDriverRetryPolicies`: at most 2 retries, 250ms delay with 100ms jitter, and no new retry after 22s. Only `UnreachableBrowserException` is retried. A timeout, an open breaker and a full bulkhead are not.

## Timeout limitation

The timeout is synchronous: it interrupts the request's own thread and reports the failure when the call returns. Selenium's HTTP client ignores interrupts, so a hung call is **not** cut short at 7s. The caller waits until Selenium returns or its read timeout fires, and only then gets the timeout error. The bulkhead slot and session lock stay held for that whole time, and four such calls fill a bulkhead.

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

- **Session describe** takes the session lock and calls WebDriver.
- **Session create and close** call WebDriver without the session lock.
- **WS watchers** (alerts, console, navigation) use `tryDoWithLock`: they skip a poll rather than wait, and do not refresh the idle timeout. A slow poll still holds the lock while it runs.
- **WebDriver proxy** forwards HTTP straight to Selenium, bounded by the read timeout.
