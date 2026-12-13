English documentation. 中文文档：[README.md](README.md)

# ipBack

**A self-hosted "what's my IP" service with full proxy-chain forensics.**

```bash
docker compose up -d --build     # no local Java/Maven needed — the build happens inside Docker
curl http://localhost:8080/ip    # 172.18.0.1
```

Unlike "report one IP and stop" services such as icanhazip / ifconfig.me / ipify, ipBack answers the questions that actually matter when debugging:

> **What is my IP? Which hops did it pass through? Can this result be trusted?**

- `GET /ip` — plain text, a single line with the IP (icanhazip style, script-friendly)
- `GET /api/ip` — full JSON report: **hop-by-hop chain**, **verdict rationale**, **spoofing detection**
- `GET /` — opens as a bilingual page in the browser (follows Accept-Language); with curl it automatically becomes plain text

This repo also has a second identity as a teaching project: six progressive Docker Compose labs take "how the client's real IP reaches the backend across an ever-deeper proxy chain" apart, piece by piece.

## The core value in 30 seconds

```bash
$ curl -s -H "X-Forwarded-For: 6.6.6.6" http://localhost:8080/api/ip | python3 -m json.tool
{
    "ip": "172.18.0.1",                        # spoof ignored, real source
    "ipSource": "RemoteAddr (peer ... is not a trusted proxy; its X-Forwarded-For was ignored)",
    "clientSuppliedForwardedFor": true,         # ← someone tried to forge XFF; detected and dropped
    "notes": ["X-Forwarded-For has 1 entry not vouched for by a trusted proxy..."],
    ...
}
```

A client-spoofable `X-Forwarded-For` is the classic trap of every IP service. ipBack uses a **trusted-proxy chain walk-back** algorithm: starting from RemoteAddr, it walks the XFF from right to left, only accepting entries appended by proxies you explicitly declared as trusted; the first untrusted address it hits is the client. Forged values are never accepted — and they are explicitly flagged.

## API

| Endpoint | Content negotiation | Use case |
|----------|----------------------|----------|
| `GET /ip` | always plain text | scripts: `myip=$(curl -s host/ip)` |
| `GET /` | browser → HTML page; curl → plain text; JSON client → JSON | one entry point for humans and scripts |
| `GET /api/ip` | always JSON | debugging and chain forensics |

`GET /api/ip` report fields:

```json
{
  "ip": "203.0.113.7",
  "ipSource": "X-Forwarded-For (via 1 trusted proxy)",
  "servedBy": "app1",
  "remoteAddr": "172.22.0.100",
  "clientSuppliedForwardedFor": false,
  "hops": [
    { "ip": "172.22.0.100", "trusted": true,  "via": "RemoteAddr" },
    { "ip": "203.0.113.7",  "trusted": false, "via": "X-Forwarded-For" }
  ],
  "notes": [],
  "trustedProxies": "172.22.0.100,172.22.0.101",
  "headers": { "X-Forwarded-For": "...", "X-Real-IP": "...", "X-Forwarded-Proto": "..." }
}
```

| Field | Meaning |
|-------|---------|
| `ip` | the resolved client IP (**the verdict**) |
| `ipSource` | the rationale: how this IP was determined |
| `hops` | the chain from the service outward: hop0 = the TCP peer, then one entry per XFF step walked back; `trusted` = whether the address is inside your declared trust ranges |
| `clientSuppliedForwardedFor` | the XFF contains client-injected entries not vouched for by a trusted proxy (**the signal of a spoofing attempt**) |
| `servedBy` | the instance that actually served the request (`APP_NAME`), for observing load-balancer rotation |
| `remoteAddr` | the TCP-layer peer address (the previous proxy hop) |
| `headers` | raw echo of common proxy headers (for side-by-side teaching comparisons) |

## Configuration

| Environment variable | Default | Description |
|----------------------|---------|-------------|
| `APP_NAME` | `unknown` | instance name, for observing load balancing |
| `TRUSTED_PROXIES` | `none` | which proxies to trust: `none` (safest — trust no proxy, RemoteAddr is the client); CIDR list (recommended in production, enumerate the proxies that write XFF); `private` (trusts all private/loopback — a convenience value for intranet labs, weakness in the security model) |
| `RATE_LIMIT_PER_MINUTE` | `120` | per-client-IP per-minute limit (exceeding returns 429 + `Retry-After`), `0` disables |

`TRUSTED_PROXIES` values:

- **`none`** (the default, safest) — trust no proxy; RemoteAddr is the client; XFF is always ignored. Safest when directly connected or left unconfigured.
- **CIDR list** (recommended in production) — e.g. `TRUSTED_PROXIES=172.18.0.5` or `10.0.0.8,172.16.0.0/12`. Precisely enumerate **the hop that writes the XFF header** (usually your Nginx/LB). Client-forged XFF is then correctly discarded.
- **`private`** (explicit opt-in) — trust all private/loopback addresses. A convenience value for intranets and labs; its weakness is described below.

### Security model (read this first)

The code default is `none` — the safest posture when directly connected or left unconfigured. `private` is an explicitly opt-in loose mode, and its known weakness is: **if the real client itself is on a private network** (the Docker gateway, a direct connection from a corporate LAN), a client-forged XFF entry is walked past together with the real address, and the forged value gets trusted. Step 2's README has a reproducible experiment. In production, always enumerate your proxies explicitly with CIDRs.

Other security design: every interpolated value is strictly HTML-escaped (CSP `default-src 'none'`, no inline scripts/styles), `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Referrer-Policy: no-referrer`, the container runs as non-root, error responses leak no internals, and IP resolution never triggers DNS (no SSRF surface).

## Learning path (six labs)

Each step is one directory with its own compose file; ports never clash, so you can **run several steps side by side and compare**. Networks are pinned (172.20–172.25.0.0/16), so the example outputs are reproducible.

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
Step 1  浏览器 ──────────────────────────────────► App            基线：RemoteAddr 即客户端
Step 2  浏览器 ──► Nginx ────────────────────────► App            HTTP 头传 IP（追加 XFF）
Step 3  浏览器 ──► HAProxy ──► Nginx ────────────► App            PROXY Protocol（覆写 XFF）
Step 4  浏览器 ──► 防火墙 ──► HAProxy ──► Nginx ─► App            NAT 丢源 IP 的坑
Step 5  浏览器 ══HTTPS══► Nginx ─────────────────► App            TLS 终止
Step 6  浏览器 ══HTTPS══► HAProxy ═► Nginx ─────► App            四层透传 + TLS + PROXY
```

## Three ways to propagate the client IP (core knowledge)

| Mechanism | Written by | Read by | When it fails |
|-----------|------------|---------|---------------|
| TCP source address | the kernel | the next hop | rewritten by any NAT or proxy in the path |
| PROXY Protocol | an L4 proxy (HAProxy etc.) | the next hop | the writer's upstream was already SNAT'd (see Step 4) |
| `X-Forwarded-For` | an L7 proxy (Nginx) | the backend app | **client-spoofable** — only values from a trusted chain can be believed |

The security difference between the two XFF styles (a reproducible Step 2 vs Step 3 comparison):

- **Append** (`$proxy_add_x_forwarded_for`): the client's forged value stays in the XFF and travels onward; the app's trust model is responsible for flagging it (`clientSuppliedForwardedFor`)
- **Overwrite** (`X-Forwarded-For $proxy_protocol_addr`): the proxy discards the client's self-declared XFF and writes the address it verified itself — the forgery is eliminated at the proxy layer

## How it compares

| Capability | icanhazip / ipify | httpbin `/ip` | self-hosted echoip | **ipBack** |
|------------|-------------------|---------------|--------------------|------------|
| Returns the client IP | ✓ | ✓ | ✓ | ✓ |
| Self-hostable | ✗ | ✗ | ✓ | ✓ |
| Hop-by-hop chain forensics | ✗ | ✗ | ✗ | ✓ `hops` |
| Spoofing detection | ✗ | ✗ | ✗ | ✓ `clientSuppliedForwardedFor` |
| Transparent rationale | ✗ | ✗ | ✗ | ✓ `ipSource` |
| Trusted-proxy model | ✗ | ✗ | ✗ | ✓ three tiers |
| Bilingual web page | monolingual | ✗ | monolingual | ✓ zh/en |
| Rate limiting / security headers | at the CF edge | at the gateway | partial | ✓ built in |
| Proxy-chain teaching labs | ✗ | ✗ | ✗ | ✓ six steps |

## Tech stack

- **Java 17** + **Spring Boot 3.5** (no database, stateless, graceful shutdown, response compression)
- **ipaddress library** (strict IPv4/IPv6/CIDR parsing: rejects 3-part IPv4, leading zeros, ranges, zones)
- **HAProxy 2.8** (TCP L4, `send-proxy`), **Nginx** (L7/TLS, PROXY Protocol restores the real IP)
- **iptables** (Alpine container, DNAT + MASQUERADE + a self-healing rule watchdog)
- **Docker multi-stage build**: no locally pre-built jar needed; the runtime layer is non-root and curl-free (busybox wget for health checks)
- **102 tests**: full resolver coverage (spoofing/IPv6/malformed input), rate limiting, filters, MockMvc, real-Tomcat end-to-end

## Development

```bash
mvn test          # 全量测试
mvn spring-boot:run   # 本地运行（:8081）
```
