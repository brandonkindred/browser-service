<!-- Generated from ErrorCode by ErrorDocsTest. Do not edit by hand. -->

# Error reference

Regenerate this page from the repository root after changing an error:

```bash
./mvnw -B test -pl api -am -Dtest=ErrorDocsTest -Dsurefire.failIfNoSpecifiedTests=false -Derrordocs.update=true
```

A failed `/v1` request answers with the status below and this body:

```json
{"error":{"code":"session_not_found","message":"...","request_id":"..."}}
```

A failed WebSocket command carries the same `error` object. It has no HTTP status.

| Code | Status | Meaning |
|---|---|---|
| `session_not_bound` | 400 | The WebSocket connection is not bound to a session. |
| `ssrf_blocked` | 400 | The navigation policy blocks the URL. |
| `unknown_frame_type` | 400 | The WebSocket frame has a type the server does not know. |
| `unknown_op` | 400 | The WebSocket command names an operation the server does not know. |
| `validation_failed` | 400 | The request is malformed, or a field is missing or invalid. |
| `invalid_claims` | 401 | The tenant or subject claim of the token is not usable. |
| `missing_subject_claim` | 401 | The token has no `sub` claim. |
| `missing_tenant_claim` | 401 | The token has no `tenant_id` claim. |
| `unauthenticated` | 401 | There is no bearer token, or it is not valid. |
| `forbidden` | 403 | The caller is not allowed to do this. |
| `session_forbidden` | 403 | Another caller owns the session. |
| `capture_not_found` | 404 | The caller has no capture with this id. |
| `element_handle_not_found` | 404 | The session has no element with this handle. |
| `element_not_found` | 404 | The page has no such element. |
| `route_not_found` | 404 | No operation has this path. |
| `session_not_found` | 404 | There is no open session with this id. |
| `method_not_allowed` | 405 | The path does not accept this HTTP method. |
| `not_acceptable` | 406 | The operation cannot answer in the requested media type. |
| `upstream_timeout` | 408 | The browser timed out. |
| `already_bound` | 409 | The WebSocket connection is already bound to a session. |
| `desktop_session_required` | 409 | The operation needs a desktop session. |
| `mobile_session_required` | 409 | The operation needs a mobile session. |
| `session_busy` | 409 | Another command is still running on the session. |
| `session_held_elsewhere` | 409 | Another instance of the service holds the session. |
| `stale_element` | 409 | The element is no longer part of the page. |
| `unhandled_alert` | 409 | An open browser alert blocks the command. |
| `capture_evicted` | 410 | The capture was dropped to free memory. |
| `capture_expired` | 410 | The capture is too old to fetch. |
| `session_expired` | 410 | A time limit ended the session. Only its owner is told. |
| `screenshot_too_large` | 413 | The screenshot does not fit in a WebSocket frame. |
| `unsupported_media_type` | 415 | The operation cannot read the request media type. |
| `rate_limited` | 429 | The caller has used up its request budget. |
| `session_cap_exceeded` | 429 | The limit on open sessions is reached. |
| `internal_error` | 500 | An unexpected error. The message gives no detail. |
| `screenshot_encoding_failed` | 500 | The service could not encode the screenshot. |
| `upstream_unavailable` | 502 | The Selenium grid or the browser cannot be reached. |
| `webdriver_error` | 502 | The browser failed the command. |
| `command_queue_full` | 503 | The WebSocket connection has too many commands waiting. |
| `concurrency_exceeded` | 503 | Too many browser operations are running at once. |
| `grid_exhausted` | 503 | No Selenium replica has room for a new browser. |
| `selenium_circuit_open` | 503 | Selenium is failing, so calls to it are paused. |
| `selenium_call_timeout` | 504 | A browser call ran past the service time limit. |
