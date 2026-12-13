English documentation. 中文文档：[README.md](README.md)

# ipBack

**A self-hosted "what's my IP" service with full proxy-chain forensics.**

```bash
docker compose up -d --build     # no local Java/Maven needed — the build happens inside Docker
curl http://localhost:8080/ip    # 172.18.0.1
```

Unlike "report one IP and stop" services such as icanhazip / ifconfig.me / ipify, ipBack answers the questions that actually matter when debugging:

> **What is my IP? Which hops did it pass through? Are the protocol and network scope real? Did someone try to spoof proxy headers?**

- `GET /ip` — plain text, a single line with the IP (icanhazip style, script-friendly)
- `GET /api/ip` — full JSON forensic report: **hop-by-hop chain**, **verdict rationale (plus machine-readable `sourceKind`)**, **zero-DB IP version/scope**, **verified protocol**, **blocked spoofed entries**
- `GET /` — RFC 9110 content negotiation (browser → bilingual console, curl → plain text, JSON client → JSON; supports `?format=text|json|html` and `?lang=zh|en`)
- `GET /healthz` — lightweight healthcheck endpoint (exempt from rate limiting so probes never compete with client quota)

This repo also has a second identity as a teaching project: six progressive Docker Compose labs take "how the client's real IP reaches the backend across an ever-deeper proxy chain" apart, piece by piece.

## The core value in 30 seconds

```bash
$ curl -s -H "X-Forwarded-For: 6.6.6.6" http://localhost:8080/api/ip | python3 -m json.tool
{
    "ip": "172.18.0.1",                        # spoof ignored, real source
    "ipVersion": 4,                            # pure-math address family (4/6)
    "ipScope": "private",                      # zero-DB scope classification (spots SNAT/LAN immediately)
    "scheme": "http",                          # trust-verified scheme (untrusted X-Forwarded-Proto rejected)
    "sourceKind": "PEER_UNTRUSTED",            # machine-readable verdict enum
    "ipSource": "RemoteAddr (peer 172.18.0.1 is not a trusted proxy; forwarding headers were ignored)",
    "clientSuppliedForwardedFor": true,         # ← someone tried to forge forwarding headers; detected & dropped
    "ignoredEntries": ["6.6.6.6"],             # ← exact blocked spoofed entries
    "notes": ["X-Forwarded-For has 1 entry not vouched for by a trusted proxy (client-injectable), ignored"],
    ...
}
```

Client-spoofable `X-Forwarded-For` and RFC 7239 `Forwarded` headers are the classic trap of every IP service. ipBack uses a **trusted-proxy chain walk-back** algorithm: starting from `RemoteAddr`, it walks forwarding headers right-to-left, consuming entries only while the current hop is inside your declared trusted proxies; the first untrusted address it hits is the client. Forged values are never accepted — and they are explicitly flagged with forensic evidence.

## API

| Endpoint | Content negotiation | Use case |
|----------|----------------------|----------|
| `GET /ip` | always plain text | scripts: `myip=$(curl -s host/ip)` |
| `GET /` | RFC 9110 `Accept` (browser → HTML; JSON → JSON; curl → plain text); supports `?format=text\|json\|html` | one entry point for humans and scripts |
| `GET /api/ip` | always JSON | debugging, monitoring, and chain forensics |
| `GET /healthz` | JSON (`Accept: text/plain` returns `ok`); exempt from rate limits | Docker / Kubernetes probes |

`GET /api/ip` report fields:

```json
{
  "ip": "203.0.113.7",
  "ipVersion": 4,
  "ipScope": "documentation",
  "scheme": "https",
  "sourceKind": "XFF",
  "ipSource": "X-Forwarded-For (via 1 trusted proxy)",
  "servedBy": "app1",
  "remoteAddr": "172.22.0.100",
  "clientSuppliedForwardedFor": false,
  "ignoredEntries": [],
  "hops": [
    { "ip": "172.22.0.100", "trusted": true,  "via": "RemoteAddr" },
    { "ip": "203.0.113.7",  "trusted": false, "via": "X-Forwarded-For" }
  ],
  "notes": [],
  "trustedProxies": "172.22.0.100,172.22.0.101",
  "headers": { "X-Forwarded-For": "203.0.113.7", "X-Real-IP": "203.0.113.7", "X-Forwarded-Proto": "https", "Forwarded": "", "Proxy-Client-IP": "", "WL-Proxy-Client-IP": "" }
}
```

| Field | Meaning |
|-------|---------|
| `ip` | resolved client IP (**the verdict**) |
| `ipVersion` | IP family: `4` or `6` (`null` if unknown) |
| `ipScope` | zero-DB network classification: `public` / `private` / `loopback` / `link-local` / `cgnat` / `documentation` / `multicast` / `reserved` |
| `scheme` | trust-verified request scheme (`http` / `https`): only trusts `Forwarded: proto=` or `X-Forwarded-Proto` when the TCP peer is trusted |
| `sourceKind` | machine-readable verdict enum: `REMOTE_ADDR`, `PEER_UNTRUSTED`, `XFF`, `XFF_ALL_TRUSTED`, `XFF_TRUNCATED`, `XFF_REAL_IP`, `FORWARDED`, `FORWARDED_ALL_TRUSTED`, `FORWARDED_TRUNCATED` |
| `ipSource` | human-readable rationale explaining how the IP was determined |
| `hops` | chain from the service outward: hop0 = TCP peer, followed by each hop walked back; `trusted` = inside your declared trust ranges |
| `clientSuppliedForwardedFor` | forwarding headers contained client-injected entries not vouched for by a trusted proxy (**spoofing attempt signal**) |
| `ignoredEntries` | exact unconsumed / spoofed / malformed entries that were ignored (safely bounded) |
| `servedBy` | instance name (`APP_NAME`), for observing load-balancer rotation |
| `remoteAddr` | TCP-layer peer address (immediate upstream hop) |
| `headers` | raw proxy headers (6 core headers always shown + `CF-Connecting-IP`, `True-Client-IP`, `Fly-Client-IP`, `X-Forwarded-Host`, `X-Forwarded-Port` dynamically included when present) |

## Configuration

| Environment variable | Default | Description |
|----------------------|---------|-------------|
| `APP_NAME` | `unknown` | instance name, for observing load balancing |
| `TRUSTED_PROXIES` | `none` | trusted proxy ranges: `none`, explicit CIDR list, or `private` (blank also fails closed to `none`) |
| `FORWARDING_HEADER` | `auto` | header policy: `auto` (prefers XFF when present to prevent header smuggling; uses RFC 7239 `Forwarded` automatically when XFF is absent), `xff`, or `forwarded` (for pure Envoy/Caddy RFC 7239 stacks) |
| `RATE_LIMIT_PER_MINUTE` | `120` | per-client-IP limit (lock-free GCRA smoothing; 429 + `Retry-After` + `X-RateLimit-Reset`; JSON on `/api/*`), `0` disables |
| `CORS_ALLOWED_ORIGINS` | *(empty, off)* | CORS allowlist: empty = same-origin only (prevents intranet topology leaks); set `*` or comma-separated exact origins for public cross-origin APIs |

`TRUSTED_PROXIES` values:

- **`none`** (default, safest) — trust no proxy; `RemoteAddr` is the client; forwarding headers are ignored. Safest when directly exposed or unconfigured.
- **CIDR list** (recommended in production) — e.g. `TRUSTED_PROXIES=172.18.0.5` or `10.0.0.8,172.16.0.0/12` (CIDR host bits are normalized automatically, so `10.0.0.5/24` matches the entire `/24`). Precisely list **the hop that writes forwarding headers** (usually your Nginx/LB).
- **`private`** (explicit opt-in) — trust RFC 1918, loopback, link-local, and IPv6 ULA ranges (excludes CGNAT `100.64.0.0/10`). Convenient for intranets and labs; see its weakness below.

### Security model (read this first)

- **Known weakness of `private` mode**: if the real client itself is on a private network (Docker gateway, corporate LAN), a client-forged XFF entry is walked past together with the real address and accepted. Step 2's README has a reproducible experiment. In production, always list your proxies explicitly with CIDRs.
- **Header-smuggling defense**: when both `X-Forwarded-For` and RFC 7239 `Forwarded` are present, `auto` mode prioritizes `X-Forwarded-For` and logs a warning in `notes` — stopping attackers from bypassing Nginx/HAProxy proxies that don't strip `Forwarded`. Pure RFC 7239 stacks (Envoy/Caddy) can set `FORWARDING_HEADER=forwarded`.
- **Honest truncation on malformed chains**: if a walk hits an unparseable entry, empty segment, or RFC 7239 `unknown`/`_obfuscated` node, `ip` reports the **last verifiable hop** and explains why in `notes`.
- **Defense in depth**: single-pass HTML placeholder rendering + strict escaping (immune to `{{...}}` template injection and XSS), CSP `default-src 'none'` (zero inline scripts/styles), `Permissions-Policy`, `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Referrer-Policy: no-referrer`, CORS off by default, lock-free GCRA rate limiting (no 2× minute-boundary spike + dedicated overflow bucket against IP-flood memory exhaustion), non-root `read_only` + `cap_drop: ALL` container, and pure-string IP parsing (zero DNS / zero SSRF).

## Learning path (six labs)

Each step is one directory with its own compose file; ports never clash, so you can **run several steps side by side and compare**. Networks are pinned (172.20–172.25.0.0/16), so example outputs are reproducible.

| Step | Directory | Chain | Port | New concept |
|------|-----------|-------|------|-------------|
| 1 | [steps/step1-direct](steps/step1-direct/README.md) | browser → App | 8081 / 8082 | baseline: what the IP looks like with no proxy |
| 2 | [steps/step2-nginx](steps/step2-nginx/README.md) | browser → Nginx → App | 9002 | L7 reverse proxy, `X-Real-IP` / `X-Forwarded-For`, **the XFF spoofing experiment** |
| 3 | [steps/step3-haproxy-nginx](steps/step3-haproxy-nginx/README.md) | browser → HAProxy → Nginx → App | 9003 | L4 load balancing, PROXY Protocol |
| 4 | [steps/step4-firewall](steps/step4-firewall/README.md) | browser → firewall → HAProxy → Nginx → App | 9004 | iptables NAT, the SNAT source-IP trap, a self-healing firewall |
| 5 | [steps/step5-https-nginx](steps/step5-https-nginx/README.md) | browser ═HTTPS══► Nginx → App | 9443 | TLS termination |
| 6 | [steps/step6-https-haproxy-nginx](steps/step6-https-haproxy-nginx/README.md) | browser ═HTTPS══► HAProxy ═► Nginx → App | 9444 | L4 TLS passthrough + PROXY Protocol |

```bash
cd steps/step2-nginx
docker compose up -d --build    # works on a fresh clone, no pre-built jar needed
curl http://localhost:9002/api/ip
```

The HTTPS steps (5, 6) need a self-signed certificate generated first:

```bash
./steps/tls/gen-cert.sh
```

## The whole picture in one diagram

```
Step 1  browser ──────────────────────────────────► App            baseline: RemoteAddr is the client
Step 2  browser ──► Nginx ────────────────────────► App            HTTP headers carry IP (append XFF)
Step 3  browser ──► HAProxy ──► Nginx ────────────► App            PROXY Protocol (overwrite XFF)
Step 4  browser ──► firewall ──► HAProxy ──► Nginx ► App           NAT SNAT source-IP trap
Step 5  browser ══HTTPS══► Nginx ─────────────────► App            TLS termination
Step 6  browser ══HTTPS══► HAProxy ═► Nginx ──────► App            L4 TLS passthrough + PROXY Protocol
```

## Three ways to propagate the client IP (core knowledge)

| Mechanism | Written by | Read by | When it fails |
|-----------|------------|---------|---------------|
| TCP source address | the kernel | the next hop | rewritten by any NAT or proxy in the path |
| PROXY Protocol | an L4 proxy (HAProxy etc.) | the next hop | the writer's upstream was already SNAT'd (see Step 4) |
| `X-Forwarded-For` / `Forwarded` | an L7 proxy (Nginx / Envoy) | the backend app | **client-spoofable** — only values from a trusted chain can be believed |

The security difference between the two XFF styles (a reproducible Step 2 vs Step 3 comparison):

- **Append** (`$proxy_add_x_forwarded_for`): the client's forged value stays in the XFF and travels onward; the app's trust model flags and records it (`clientSuppliedForwardedFor` + `ignoredEntries`)
- **Overwrite** (`X-Forwarded-For $proxy_protocol_addr`): the proxy discards the client's self-declared XFF and writes the address it verified itself — forgery is eliminated at the proxy layer

## How it compares

| Capability | icanhazip / ipify | httpbin / whoami | self-hosted echoip | **ipBack** |
|------------|-------------------|------------------|--------------------|------------|
| Returns client IP (text / JSON) | ✓ | ✓ | ✓ | ✓ (with `?format=`) |
| Self-hostable with zero external DB | partial | ✓ | needs GeoIP DB | ✓ zero-dep stateless |
| Hop-by-hop chain forensics | ✗ | ✗ | ✗ | ✓ `hops` |
| Spoofing detection & blocked-entry log | ✗ | ✗ | ✗ | ✓ `clientSuppliedForwardedFor` + `ignoredEntries` |
| RFC 7239 `Forwarded` + smuggling guard | ✗ | raw echo | ✗ | ✓ full parser + conflict notes |
| IPv4/IPv6 & network scope classification | ✗ | ✗ | external DB | ✓ pure-math zero-DB |
| Transparent verdict (machine + human) | ✗ | ✗ | ✗ | ✓ `sourceKind` + `ipSource` |
| Bilingual web diagnostic console | monolingual | ✗ | monolingual | ✓ zh/en + copyable CLI |
| Rate limiting / CORS / security / `/healthz` | edge proxy | gateway | partial | ✓ lock-free GCRA + opt-in CORS + hardened headers |
| Proxy-chain teaching labs | ✗ | ✗ | ✗ | ✓ six reproducible labs |

## Tech stack

- **Java 17** + **Spring Boot 3.5** (no database, stateless, graceful shutdown, response compression)
- **ipaddress library** (strict IPv4/IPv6/CIDR parsing + pure-math scope classification: rejects 3-part IPv4, leading zeros, malformed embedded IPv4, ranges, wildcards, zones, invalid ports)
- **HAProxy 2.8** (TCP L4, `send-proxy`), **Nginx** (L7/TLS, PROXY Protocol restores the real IP)
- **iptables** (Alpine container, DNAT + MASQUERADE + idempotent self-healing watchdog + instant SIGTERM exit)
- **Docker multi-stage build**: no locally pre-built jar needed; non-root, `read_only`, `cap_drop: ALL`, `/healthz` probe
- **202 tests**: full resolver coverage (XFF / RFC 7239 / smuggling / spoofing / IPv6 / malformed inputs), concurrent lock-free GCRA rate limiting, CORS, template-injection immunity, RFC 9110/4647 negotiation, MockMvc, and real-Tomcat E2E

## Development

```bash
mvn test              # run all 202 tests
mvn spring-boot:run   # run locally (:8081)
```
