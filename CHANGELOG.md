# Release notes

Changes that clients or operators can notice.

## Unreleased

- A `/wd/hub` ownership refusal is audited with the reason `SessionForbiddenException`, as on
  `/v1`, where it was `SessionForbidden`. Queries over older rows need both values.
- WebSocket commands are now counted against a per-caller limit
  (`browserservice.rate-limit.web-socket.requests-per-minute` and `burst`, 100 and 20). Nothing is
  refused by default: commands over the limit run and are counted in
  `bs_ws_rate_limit_exceeded_total`. With `browserservice.rate-limit.web-socket.enforced=true` they
  answer a `rate_limited` error frame with `details.retry_after_seconds` instead.
- The OpenAPI spec now documents `406 not_acceptable` and `415 unsupported_media_type` on the `/v1`
  operations that answer them. The API itself is unchanged.
- A `/wd/hub` session whose idle and absolute deadlines fall at the same instant is now reported as
  reaped for `idle`, as a `/v1` session is. It was reported as `absolute`.
- Every error code, with its HTTP status and meaning, is listed in
  [`docs/errors.md`](docs/errors.md).
- The `element` of a capture response (`POST /v1/capture` and `capture.run`) no longer has an
  `element_handle`. The capture's session is closed before the response is sent, so the handle could
  not be used. Its schema is now `CapturedElement`.
- A call by its owner to a `/v1` session that expired now answers `410 session_expired`, with the
  session id and reason, where it answered `404 session_not_found`. Expired sessions are remembered
  for an hour, up to 10,000 of them; after that the answer is 404 again. On the WebSocket, commands
  answer `session_expired` until the connection creates or attaches to another session.
- The OpenAPI spec documents the errors that each `/v1` operation can return, and each error response
  names its error codes.
- `Browser.scrollToElementCentered` is removed from the engine JAR. Call `scrollToElement(element)`,
  which centers the element the same way. The `TO_ELEMENT` and `TO_ELEMENT_CENTERED` scroll modes
  are unchanged.
- One reaper now expires `/v1` and `/wd/hub` sessions. A session is no longer closed as idle while
  one of its commands is running, though its absolute limit still applies. `/wd/hub` sessions are
  swept every 10s (was 30s), count in `browserservice.sessions.reaped`, and log the same
  `reaped session id=...` line as `/v1`.
- The engine has no static grid settings left, which changes its API:
  - `BrowserFactory.setClientTimeouts` and `MobileFactory.setClientTimeouts` are removed. Set
    timeouts in `GridConnector.Settings`. The static factory methods use the Selenium and Appium
    client defaults.
  - `SeleniumCredentials` is an object, `new SeleniumCredentials(urls, tokens)`, instead of the
    static `configure` method. `GridConnector.Settings` takes it as a new last component. The static
    factory methods send no hub credentials.
- `/wd/hub` commands run under their own circuit breaker and bulkhead. While the grid is
  unreachable they fail with `503 selenium_circuit_open`, and more than
  `browserservice.bulkhead.proxy-limit` (default 10) at once get `503 concurrency_exceeded`. A
  session quit is always sent. Raise the limit if your grid has more than 10 browser slots.
- These settings had no effect and are removed. A deployment that still sets one starts as before;
  delete it when convenient.
  - `browserservice.selenium.max-retries`, `implicit-wait-enabled` and `implicit-wait-seconds`
  - `browserservice.appium.max-retries`, `platform` and `device-name`
  - `browserservice.web-socket.path` (the path is always `/v1/ws/sessions`) and
    `watcher-lock-timeout-ms`
- The engine JAR no longer has `com.looksee.browser.config.SeleniumProperties` or
  `AppiumProperties`. Nothing in the engine read them.
- Deferred capture screenshots are limited to `browserservice.capture.cache-max-bytes` (default
  128 MiB). The oldest are evicted first, and fetching one returns `410 capture_evicted`. New metrics:
  `browserservice.capture.cache.bytes` and `browserservice.capture.cache.evictions`.
- A capture with `encoding: BASE64` is no longer stored, so fetching its id returns
  `404 capture_not_found`.
- Desktop sessions are now limited to what the Selenium replicas can run: their number times
  `browserservice.selenium.replica-capacity`. `browserservice.session.max-concurrent` no longer
  defaults to 20; unset, it is that capacity, and a higher value is ignored with a startup warning.
  A request over the limit gets `429 session_cap_exceeded` where a full pool used to answer
  `503 grid_exhausted`. Mobile and BrowserStack sessions have their own limit,
  `browserservice.session.max-concurrent-remote` (default 20), and no longer count against
  `max-concurrent`. If you lowered `max-concurrent` to cap those, set the new setting.
- `/wd/hub` navigate commands (`POST /session/{id}/url`) follow the same URL rules as `/v1`. A
  blocked URL returns `400 ssrf_blocked` and is not sent to the grid. A navigate body without a
  single string `url` returns `400 validation_failed`, as does any `/wd/hub` command path that
  contains `?`, `#`, `%`, `;` or a backslash.
  A blocked navigation is audited with outcome `BLOCKED` and the block reason, as on `/v1`.
- `/wd/hub` sessions now have a `browser_sessions` row, marked by the new `session_kind` column
  (`V1` or `WD_HUB`), and are counted by `browserservice.sessions.active`. That gauge now has a
  `kind` tag (`v1` or `wd_hub`): queries that expect one series must sum over it.
- A capture screenshot can be fetched only by the caller (tenant and subject) who made the capture.
  Anyone else gets the same `404 capture_not_found` as for an unknown id, over REST and WebSocket.
- A `/wd/hub` session is now closed once it is `absolute-ttl-seconds` old (default 30 minutes),
  even if it is still sending commands. Commands after that get the usual session-not-found
  response. Clients that keep one session open for longer must open a new one. The
  `wd.session.expire` audit event now has a `reason` of `idle` or `absolute`.
- A `/wd/hub` session now has exactly one successful `CLOSE` audit event, `wd.session.close` or
  `wd.session.expire`. Overlapping deletes, or a delete overlapping idle expiry, used to record
  two. A delete that the grid answers with 404 is recorded as `SUCCESS` with reason `http_404`,
  not as `FAILURE`. A client's delete now frees the session's permit even while idle expiry is
  deleting the same browser.
- A WebSocket command frame with no `op` is answered with `unknown_op` (with an empty
  `details.op`). It used to be answered with `internal_error`.
- `GET /v1/capture/{captureId}/screenshot` with a `captureId` that is not a UUID returns
  `400 validation_failed` with `details.fields.capture_id`, as the WebSocket API does. It used to
  return `404 route_not_found`.
- A REST request body that is empty, `null` or of the wrong JSON shape (an array where an object
  belongs) returns `400 validation_failed` in the standard error envelope.
- REST names a nested field in `details.fields` by its full path, as the WebSocket API does. No
  current request has a nested field with a constraint.
- A deploy no longer marks live sessions as failed. Instead of expiring every `ACTIVE`
  `browser_sessions` row at startup, the service now expires only rows whose lease has lapsed, at
  startup and every minute. Rows written without a lease are expired two minutes after their
  `expires_at`.
- A page that does not finish loading now takes one 30-second wait. `navigate` returns `TIMEOUT` for
  it, and capture returns `408 upstream_timeout`. With default settings on Chrome and Firefox,
  `navigate` used to fail with a driver read timeout after 60s. The 30-second limit is set on the
  browser session, so it also applies to later page loads there, such as one started by a click.
- `/metrics` has `bs_grid_leases_in_use{replica}`, and
  `browserservice.selenium.replica-capacity` (default 1) sets how many sessions a replica may hold.
  `/v1` desktop sessions and captures and `/wd/hub` sessions lease from the same pool. Mobile and BrowserStack sessions take no lease.
- A new session goes to the replica with the fewest leases, and `/wd/hub` no longer waits in a
  replica's queue. A `/wd/hub` replica is freed once it confirms the delete (a 2xx or 404).
- WebSocket watcher polls run on their own pool, sized by
  `browserservice.web-socket.watcher-pool-size` (default 20), so hung browsers no longer delay
  idle-connection closes.
- The engine JAR no longer has `com.looksee.browser.helpers.BrowserConnectionHelper`. In-process
  users create a `com.looksee.browser.GridConnector` and pass it the server URL to use; choosing
  between several servers is up to the caller.
- A failed session or capture allocation returns only the first line of the driver error in the
  `502 upstream_unavailable` message. The full error is logged.
- A mouse move that fails is now reported instead of returning `204`. A move whose target is outside
  the viewport returns `400 validation_failed`; other driver failures return `502`. Moves are
  relative to the current pointer position, so `OUT_OF_FRAME`, which moves up and left, fails on a
  session whose pointer has not been moved yet. It did nothing there before.
- Element attribute values containing `::` are returned in full, and attributes with empty values
  are now included, as `[]`.
- Input checks in the engine now run in production; they used to be `assert` statements, which the
  service never enabled.
- A `SEND_KEYS` element action or touch with no `input` (missing or empty) returns
  `400 validation_failed`. A missing `input` used to return `500 internal_error`.
