# Which layer controls browser navigation

Two layers limit where a browser can go. **Only the egress proxy is a security boundary.**

| Layer | What it is | What it sees |
|---|---|---|
| Application | `NavigationPolicy` in the API | The URL a client names in a navigate or capture request |
| Network | Squid egress proxy, forced on Chrome by a managed policy | Every HTTP and HTTPS request Chrome makes |

The application check gives a client a clear `400 ssrf_blocked` and an audit record. It checks one
URL, once. It does not follow redirects, watch the page, or control the address the browser resolves
later, so a client that wants to get around it can. The proxy is what stops that client.

```mermaid
flowchart TD
  C[Client] -->|"navigate, capture, /wd/hub url"| P{NavigationPolicy}
  P -->|refused| E([400 ssrf_blocked])
  P -->|allowed| B[Chrome]
  C -->|"scripts, clicks, CDP and other commands"| B
  B --> S{Squid egress proxy}
  S -->|private, loopback, metadata| D([403])
  S -->|public| I([Internet])
```

## Ways a browser can navigate

| How | Application policy | Egress proxy |
|---|---|---|
| `POST /v1/sessions/{id}/navigate` | Yes | Yes |
| WebSocket `navigation.navigate` | Yes | Yes |
| `POST /v1/capture` and the WebSocket equivalent | Yes, the requested URL | Yes |
| `POST /wd/hub/session/{id}/url` | Yes | Yes |
| Redirects from an allowed URL | No | Yes |
| DNS answering differently when the browser looks the name up | No | Yes |
| Page scripts, meta refresh, links and form posts | No | Yes |
| `/v1` `execute` and `element/action`, `/wd/hub` `execute` and element commands | No | Yes |
| `/wd/hub` `back`, `forward` and `refresh` | No | Yes |
| `/wd/hub` vendor DevTools commands, such as `goog/cdp/execute` with `Page.navigate` | No | Yes |
| Startup pages set through browser preferences in `/wd/hub` capabilities | No | Yes |
| Frames, images, `fetch` and other subresources | No | Yes |

"Yes" for the egress proxy assumes the Terraform deployment with `enable_egress_proxy = true` and a
Chrome-based Selenium image. See [Where there is no egress proxy](#where-there-is-no-egress-proxy).

## What each layer refuses

The application policy refuses:

- schemes other than `http` and `https`, so `about:blank` and `data:` URLs are refused too;
- hosts that do not resolve, and numeric hosts that browsers and Java read differently;
- loopback, link-local, site-local, multicast, IPv6 unique-local and cloud metadata addresses;
- addresses in `browserservice.security.ssrf-denylist-cidrs`.

The egress proxy refuses private (RFC 1918 and `100.64.0.0/10`), loopback, link-local, IPv6
unique-local and metadata destinations. With `egress_allowed_domains` set, it also refuses every
other domain. The managed policy that forces Chrome onto the proxy also blocks `file://`.

The two lists are configured separately. **A range you add to `ssrf-denylist-cidrs` is not added to
the proxy**, so it only stops the requests marked "Yes" under "Application policy" above.

Only the application policy writes `BLOCKED` audit events. Proxy denials are in the Squid logs; see
[the Terraform README](../terraform/README.md#browser-egress-proxy).

## Turning off the egress proxy

`enable_egress_proxy` is on by default. Setting it to `false` removes the security boundary:

- Every row above marked "No" for the application policy is unchecked. A page or script can reach
  internal services and the cloud metadata server.
- An allowed URL can redirect to a refused one.
- `egress_allowed_domains` has no effect.
- The Chrome managed policy is not mounted, so `file://` is no longer blocked and a session can read
  the replica's filesystem, which earlier sessions may have written to.
- Browser traffic no longer leaves from the [static egress IPs](egress-ips.md).

Only do this in a throwaway environment.

## Where there is no egress proxy

The proxy is part of the Terraform deployment. These browsers are **not** behind it, whatever the
setting:

- **Docker Compose.** `docker-compose.yml` runs no Squid and mounts no Chrome policy.
- **An external Selenium Grid**, unless you give it the same controls.
- **Firefox**, which does not read Chrome's managed policy.
- **BrowserStack and Appium** sessions, which run outside the Selenium replicas.

Even behind it, the policy controls Chrome only. Other processes in a Selenium container still have
direct internet egress.
