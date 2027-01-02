<!-- Generated from CommandCatalog by WsReferenceTest. Do not edit by hand. -->

# WebSocket API reference

Regenerate this page from the repository root after changing an operation:

```bash
./mvnw -B test -pl api -am -Dtest=WsReferenceTest -Dsurefire.failIfNoSpecifiedTests=false -Dwsdocs.update=true
```

## Connecting

Connect to `/v1/ws/sessions` with the subprotocols `bearer, <jwt>`. Send each command as a
text frame. `id` is yours to choose and is echoed in the answer. `params` holds the request
fields listed below.

```json
{"type":"command","id":"1","op":"navigation.navigate","params":{"url":"https://example.com"}}
```

A successful command is answered by a text frame. `result` is left out when the operation
returns nothing.

```json
{"type":"response","id":"1","ok":true,"result":{"status":"LOADED"}}
```

A failed command has `ok` set to `false` and an `error`:

```json
{"type":"response","id":"1","ok":false,"error":{"code":"session_not_bound","message":"...","request_id":"..."}}
```

The codes are listed in the [error reference](errors.md).

A screenshot is not sent as a `response` frame. It arrives as a `binary-header` text frame
followed at once by one binary frame holding the raw PNG bytes (not base64). `length` and
`sha256` describe those bytes. A PNG over the server's frame limit is answered with a
`screenshot_too_large` error instead.

```json
{"type":"binary-header","id":"2","mime":"image/png","length":48213,"sha256":"..."}
```

- A connection is bound to at most one session, by `session.create` or `session.attach`. Both
  answer `already_bound` on a bound connection. Operations that need a session act on the
  bound one and answer `session_not_bound` without it.
- When the bound session ends any other way (a time limit, REST, another connection), the
  connection is unbound without notice, and `session.create` and `session.attach` work again.
  If a time limit ended it, commands that need a session answer `session_expired` until then.
- Each caller may send a limited number of commands per minute. When the limit is enforced, a
  command over it answers `rate_limited` without running, and `details.retry_after_seconds`
  says when to retry. The connection stays open and bound.
- Using another caller's session closes the connection with code 4403 and no response frame.
- The server also sends unsolicited frames of type `event`.
- Fields whose value is `null` are left out of responses. Unknown `params` fields are ignored.
- Enum values in requests ignore case. Responses spell them as listed under
  [Response types](#response-types).
- In a `validation_failed` error, `details.fields` names fields in camelCase (for example
  `elementHandle`), except `session_id` and `capture_id`.

## Operations

| Operation | Needs a session | Response |
|---|---|---|
| [`session.create`](#sessioncreate) | no | [SessionResponse](#sessionresponse) |
| [`session.attach`](#sessionattach) | no | [SessionStateResponse](#sessionstateresponse) |
| [`session.describe`](#sessiondescribe) | yes | [SessionStateResponse](#sessionstateresponse) |
| [`session.close`](#sessionclose) | yes | empty (no `result`) |
| [`navigation.navigate`](#navigationnavigate) | yes | [NavigateResponse](#navigateresponse) |
| [`navigation.source`](#navigationsource) | yes | [PageSourceResponse](#pagesourceresponse) |
| [`navigation.status`](#navigationstatus) | yes | [PageStatusResponse](#pagestatusresponse) |
| [`screenshot.page`](#screenshotpage) | yes | binary `image/png` (`binary-header` frame, then a binary frame) |
| [`screenshot.element`](#screenshotelement) | yes | binary `image/png` (`binary-header` frame, then a binary frame) |
| [`capture.run`](#capturerun) | no | [CaptureResponse](#captureresponse) |
| [`capture.fetchScreenshot`](#capturefetchscreenshot) | no | binary `image/png` (`binary-header` frame, then a binary frame) |
| [`alert.state`](#alertstate) | yes | [AlertStateResponse](#alertstateresponse) |
| [`alert.respond`](#alertrespond) | yes | empty (no `result`) |
| [`script.execute`](#scriptexecute) | yes | [ExecuteResponse](#executeresponse) |
| [`mouse.move`](#mousemove) | yes | empty (no `result`) |
| [`element.find`](#elementfind) | yes | [ElementStateResponse](#elementstateresponse) |
| [`element.action`](#elementaction) | yes | empty (no `result`) |
| [`touch.tap`](#touchtap) | yes | empty (no `result`) |
| [`scroll.to`](#scrollto) | yes | [ScrollOffset](#scrolloffset) |
| [`viewport.state`](#viewportstate) | yes | [ViewportStateResponse](#viewportstateresponse) |
| [`dom.remove`](#domremove) | yes | empty (no `result`) |

## session.create

**Needs a session:** no. The connection must not be bound yet, and is bound on success.

**Response:** [SessionResponse](#sessionresponse)

| Request field | Type | Required | Description |
|---|---|---|---|
| `browser_type` | string: `chrome`, `firefox`, `safari`, `ie`, `android`, `ios` | yes | Browser type |
| `idle_ttl_seconds` | integer, at least 1 | no | Optional idle TTL override (seconds). Falls back to service default when omitted. |

## session.attach

**Needs a session:** no. The connection must not be bound yet, and is bound on success.

**Response:** [SessionStateResponse](#sessionstateresponse)

| Request field | Type | Required | Description |
|---|---|---|---|
| `session_id` | string (UUID) | yes | Session to bind the connection to |

## session.describe

**Needs a session:** yes.

**Response:** [SessionStateResponse](#sessionstateresponse)

**Request fields:** none. `params` is ignored.

## session.close

**Needs a session:** yes.

**Response:** empty (no `result`)

**Request fields:** none. `params` is ignored.

## navigation.navigate

**Needs a session:** yes.

**Response:** [NavigateResponse](#navigateresponse)

| Request field | Type | Required | Description |
|---|---|---|---|
| `url` | string | yes | Target URL |
| `timeout_ms` | integer, at least 1 | no | Navigation timeout (ms) |

## navigation.source

**Needs a session:** yes.

**Response:** [PageSourceResponse](#pagesourceresponse)

**Request fields:** none. `params` is ignored.

## navigation.status

**Needs a session:** yes.

**Response:** [PageStatusResponse](#pagestatusresponse)

**Request fields:** none. `params` is ignored.

## screenshot.page

**Needs a session:** yes.

**Response:** binary `image/png` (`binary-header` frame, then a binary frame)

| Request field | Type | Required | Description |
|---|---|---|---|
| `strategy` | string: `VIEWPORT`, `FULL_PAGE_SHUTTERBUG`, `FULL_PAGE_ASHOT`, `FULL_PAGE_SHUTTERBUG_PAUSED` | yes | Capture strategy |
| `encoding` | string: `BINARY`, `BASE64` | no | Ignored: the screenshot is always sent as a binary frame |

## screenshot.element

**Needs a session:** yes.

**Response:** binary `image/png` (`binary-header` frame, then a binary frame)

| Request field | Type | Required | Description |
|---|---|---|---|
| `element_handle` | string | yes | Opaque handle previously returned by `element.find` |
| `encoding` | string: `BINARY`, `BASE64` | no | Ignored: the screenshot is always sent as a binary frame |

## capture.run

**Needs a session:** no.

**Response:** [CaptureResponse](#captureresponse)

| Request field | Type | Required | Description |
|---|---|---|---|
| `url` | string | yes | Target URL |
| `browser_type` | string: `chrome`, `firefox`, `safari`, `ie`, `android`, `ios` | yes | Browser type |
| `strategy` | string: `VIEWPORT`, `FULL_PAGE_SHUTTERBUG`, `FULL_PAGE_ASHOT`, `FULL_PAGE_SHUTTERBUG_PAUSED` | no | Screenshot strategy (defaults to VIEWPORT) |
| `encoding` | string: `BINARY`, `BASE64` | no | Response encoding (BINARY emits an href, BASE64 inlines the bytes). |
| `xpath` | string | no | Optional XPath to locate and describe a single element |
| `include_source` | boolean | no | Include the page HTML source in the response |

## capture.fetchScreenshot

**Needs a session:** no.

**Response:** binary `image/png` (`binary-header` frame, then a binary frame)

| Request field | Type | Required | Description |
|---|---|---|---|
| `capture_id` | string (UUID) | yes | `capture_id` returned by `capture.run` |

## alert.state

**Needs a session:** yes.

**Response:** [AlertStateResponse](#alertstateresponse)

**Request fields:** none. `params` is ignored.

## alert.respond

**Needs a session:** yes.

**Response:** empty (no `result`)

| Request field | Type | Required | Description |
|---|---|---|---|
| `choice` | string: `dismiss`, `accept` | yes | Alert choice |
| `input` | string | no | Optional input for prompt alerts |

## script.execute

**Needs a session:** yes.

**Response:** [ExecuteResponse](#executeresponse)

| Request field | Type | Required | Description |
|---|---|---|---|
| `script` | string | yes | JavaScript source to run |
| `args` | array | no | Optional positional arguments passed to the script |

## mouse.move

**Needs a session:** yes. Desktop sessions only (`desktop_session_required`).

**Response:** empty (no `result`)

| Request field | Type | Required | Description |
|---|---|---|---|
| `mode` | string: `OUT_OF_FRAME`, `TO_NON_INTERACTIVE` | yes | Mouse move mode |
| `x` | integer | no | Target x (required when mode == TO_NON_INTERACTIVE) |
| `y` | integer | no | Target y (required when mode == TO_NON_INTERACTIVE) |

## element.find

**Needs a session:** yes.

**Response:** [ElementStateResponse](#elementstateresponse)

| Request field | Type | Required | Description |
|---|---|---|---|
| `xpath` | string | yes | XPath expression to resolve |

## element.action

**Needs a session:** yes. Desktop sessions only (`desktop_session_required`).

**Response:** empty (no `result`)

| Request field | Type | Required | Description |
|---|---|---|---|
| `element_handle` | string | yes | Element handle to act on |
| `action` | string: `click`, `doubleClick`, `hover`, `clickAndHold`, `contextClick`, `release`, `sendKeys`, `mouseover` | yes | Desktop action to perform |
| `input` | string | no | Text to type. Required for `sendKeys` |

## touch.tap

**Needs a session:** yes. Mobile sessions only (`mobile_session_required`).

**Response:** empty (no `result`)

| Request field | Type | Required | Description |
|---|---|---|---|
| `element_handle` | string | yes | Element handle to act on |
| `action` | string: `tap`, `doubleTap`, `longPress`, `swipeUp`, `swipeDown`, `swipeLeft`, `swipeRight`, `scrollUp`, `scrollDown`, `pinch`, `zoom`, `sendKeys` | yes | Mobile action to perform |
| `input` | string | no | Text to type. Required for `sendKeys` |

## scroll.to

**Needs a session:** yes.

**Response:** [ScrollOffset](#scrolloffset)

| Request field | Type | Required | Description |
|---|---|---|---|
| `mode` | string: `TO_TOP`, `TO_BOTTOM`, `TO_ELEMENT`, `TO_ELEMENT_CENTERED`, `DOWN_PERCENT`, `DOWN_FULL` | yes | Scroll mode |
| `element_handle` | string | no | Element handle (required for TO_ELEMENT and TO_ELEMENT_CENTERED) |
| `percent` | number | no | Percent (0-1) of viewport to scroll down (required for DOWN_PERCENT) |

## viewport.state

**Needs a session:** yes.

**Response:** [ViewportStateResponse](#viewportstateresponse)

**Request fields:** none. `params` is ignored.

## dom.remove

**Needs a session:** yes. Desktop sessions only (`desktop_session_required`).

**Response:** empty (no `result`)

| Request field | Type | Required | Description |
|---|---|---|---|
| `preset` | string: `DRIFT_CHAT`, `GDPR_MODAL`, `GDPR`, `BY_CLASS` | yes | Preset identifier |
| `value` | string | no | Class name (required when preset == BY_CLASS) |

## Response types

### SessionResponse

| Field | Type | Description |
|---|---|---|
| `session_id` | string (UUID) | Session identifier |
| `owner_id` | string | Caller that owns the session — canonical `tenant_id:sub` derived from the creator's OIDC bearer token |
| `browser_type` | string: `CHROME`, `FIREFOX`, `SAFARI`, `IE`, `ANDROID`, `IOS` | Browser type |
| `created_at` | string (ISO-8601 instant) | Instant the session was created |
| `expires_at` | string (ISO-8601 instant) | Instant at which the session will be reaped |

### SessionStateResponse

| Field | Type | Description |
|---|---|---|
| `session_id` | string (UUID) | Session identifier |
| `owner_id` | string | Caller that owns the session — canonical `tenant_id:sub` derived from the creator's OIDC bearer token |
| `browser_type` | string: `CHROME`, `FIREFOX`, `SAFARI`, `IE`, `ANDROID`, `IOS` | Browser type |
| `created_at` | string (ISO-8601 instant) | Instant the session was created |
| `last_used_at` | string (ISO-8601 instant) | Instant of the most recent operation that refreshed the idle clock — read-only endpoints (this one included) do not advance it |
| `idle_ttl_seconds` | integer | Idle TTL in seconds |
| `absolute_ttl_seconds` | integer | Absolute TTL in seconds |
| `expires_at` | string (ISO-8601 instant) | Instant at which the session will be reaped |
| `current_url` | string | Current URL as reported by the driver |
| `viewport` | [Viewport](#viewport) | Current viewport size |
| `scroll_offset` | [ScrollOffset](#scrolloffset) | Current scroll offset |

### NavigateResponse

| Field | Type | Description |
|---|---|---|
| `current_url` | string | Current URL after navigation |
| `status` | string: `LOADED`, `TIMEOUT`, `ERROR` | Outcome of the navigation attempt |

### PageSourceResponse

| Field | Type | Description |
|---|---|---|
| `current_url` | string | Current URL |
| `source` | string | HTML source of the current page |

### PageStatusResponse

| Field | Type | Description |
|---|---|---|
| `current_url` | string | Current URL |
| `is503` | boolean | Whether the page appears to be a 503 error page |

### CaptureResponse

| Field | Type | Description |
|---|---|---|
| `capture_id` | string (UUID) | Capture identifier usable to fetch the bytes later. A BASE64 capture is not stored, so its id cannot be fetched. |
| `current_url` | string | URL after the load completed |
| `screenshot` | [CaptureScreenshotRef](#capturescreenshotref) | Screenshot reference |
| `source` | string | Page HTML source (when include_source=true) |
| `element` | [CapturedElement](#capturedelement) | Resolved element state (when xpath is set) |

### AlertStateResponse

| Field | Type | Description |
|---|---|---|
| `present` | boolean | Whether an alert is currently visible |
| `text` | string | Alert text when present |

### ExecuteResponse

| Field | Type | Description |
|---|---|---|
| `result` | any JSON value | JSON-serialized result of the script |

### ElementStateResponse

| Field | Type | Description |
|---|---|---|
| `element_handle` | string | Opaque handle for subsequent calls |
| `found` | boolean | Whether the element exists in the DOM |
| `displayed` | boolean | Whether the element is displayed to the user |
| `attributes` | object | Attributes by name. Each value is the attribute split on spaces and written as a bracketed, comma-separated list, such as [btn, primary]. An empty attribute is []. |
| `rect` | [Rect](#rect) | Element bounding rect |

### ScrollOffset

| Field | Type | Description |
|---|---|---|
| `x` | integer | Horizontal scroll offset |
| `y` | integer | Vertical scroll offset |

### ViewportStateResponse

| Field | Type | Description |
|---|---|---|
| `viewport` | [Viewport](#viewport) | Viewport size |
| `scroll_offset` | [ScrollOffset](#scrolloffset) | Scroll offset |

### Viewport

| Field | Type | Description |
|---|---|---|
| `width` | integer | Viewport width (px) |
| `height` | integer | Viewport height (px) |

### CaptureScreenshotRef

| Field | Type | Description |
|---|---|---|
| `image_base64` | string | Base64-encoded PNG (present when encoding=BASE64) |
| `href` | string | GET href to fetch the PNG bytes (present when encoding=BINARY) |
| `width` | integer | Width in px |
| `height` | integer | Height in px |

### CapturedElement

| Field | Type | Description |
|---|---|---|
| `found` | boolean | Whether the element exists in the DOM |
| `displayed` | boolean | Whether the element is displayed to the user |
| `attributes` | object | Attributes by name. Each value is the attribute split on spaces and written as a bracketed, comma-separated list, such as [btn, primary]. An empty attribute is []. |
| `rect` | [Rect](#rect) | Element bounding rect |

### Rect

| Field | Type | Description |
|---|---|---|
| `x` | integer | Left offset |
| `y` | integer | Top offset |
| `width` | integer | Rect width |
| `height` | integer | Rect height |
