# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

ipBack is a **self-hosted "what is my IP" service with full proxy-chain forensics** — think icanhazip, but it tells you *how* your request traveled and whether the result is trustworthy. It doubles as a teaching project: six progressive Docker Compose steps under `steps/` demonstrate how the client's real IP survives (or gets lost) across increasingly deep proxy chains — plain HTTP, Nginx L7, HAProxy L4 + PROXY Protocol, an iptables NAT firewall, and HTTPS.

The core value is the trusted-proxy resolver (`src/main/java/com/ipback/core/IpResolver.java`): it walks X-Forwarded-For right-to-left, consuming entries only while the current hop is a trusted proxy, and stops at the first untrusted address — that's the client. Client-injected (spoofed) XFF entries land in the unconsumed left side and are flagged via `clientSuppliedForwardedFor`.

## Build & Run Commands

```bash
# Run tests (102 tests: resolver scenarios, rate limiter, filters, MockMvc, real-Tomcat e2e)
mvn test

# Package locally
mvn clean package

# Run locally (port 8081)
mvn spring-boot:run

# Product mode (single self-hosted instance on port 8080) — NO local mvn needed,
# the Dockerfile is multi-stage and builds with Maven inside Docker
docker compose up -d --build
curl http://localhost:8080/ip

# Start any teaching step (from its own directory) — same, no pre-built jar required
cd steps/step1-direct && docker compose up -d --build

# Stop
docker compose down

# Endpoints (ports: product 8080; steps 8081/8082, 9002, 9003, 9004, 9443, 9444)
curl http://localhost:8080/ip          # plain text
curl http://localhost:8080/api/ip      # JSON chain report
curl -H "Accept: text/html" http://localhost:8080/   # bilingual HTML page

# Generate self-signed certs for the HTTPS steps (required before step5/step6)
./steps/tls/gen-cert.sh
```

## Structure

```
src/main/java/com/ipback/
  core/    IpResolver (the heart: trusted-proxy XFF walk), ChainResult, SourceKind,
           Hop, TrustedProxies (private/none/CIDR list), Inet (strict IP parse, no DNS)
  web/     IpController (/, /ip, /api/ip + content negotiation), IpReport,
           RequestChainResolver (servlet→resolver seam shared by controller & filter),
           HtmlPage (server-rendered, placeholder template + strict escaping),
           SecurityHeadersFilter (CSP/nosniff/no-store), RateLimitFilter (429 + Retry-After),
           ApiErrorController (custom text/JSON errors)
  ratelimit/RateLimiter (fixed window per client IP, injectable Clock)
  config/  AppProperties (record: name, trustedProxies, rateLimitPerMinute), AppConfig
src/main/resources/
  templates/home.html     HTML template with {{PLACEHOLDER}} tokens (values escaped in Java)
  static/assets/          app.css, app.js (CSP forbids inline style/script)
steps/
  step1-direct/           browser → app (baseline; TRUSTED_PROXIES=none)
  step2-nginx/            browser → Nginx (L7; appends XFF) → app
  step3-haproxy-nginx/    browser → HAProxy (L4, send-proxy) → Nginx (proxy_protocol, overwrites XFF) → app
  step4-firewall/         browser → iptables firewall (DNAT+MASQUERADE) → HAProxy → Nginx → app
                          (firewall/ builds the Alpine+iptables image; needs NET_ADMIN;
                           init.sh has a watchdog that rebuilds rules when haproxy's IP changes)
  step5-https-nginx/      browser =TLS=> Nginx (terminates) → app (TLS 1.2/1.3 only, no HSTS on localhost)
  step6-https-haproxy-nginx/ browser =TLS=> HAProxy (passthrough) → Nginx (TLS + proxy_protocol) → app
  tls/                    gen-cert.sh + generated certs (gitignored)
```

Each step directory is self-contained: compose file + proxy configs + README. App services in every step use `build: context: ../..` (root multi-stage Dockerfile) with a shared `image: ipback-app:latest` tag.

**Every step pins its compose network to a fixed subnet** (step1=172.20.0.0/16 … step6=172.25.0.0/16) so the gateway is always `172.2N.0.1` and example outputs in READMEs are reproducible. Proxy containers get fixed IPs (`.100`/`.101`) and apps set `TRUSTED_PROXIES` to exactly those IPs — the labs are secure-by-default, and each step README includes an XFF-spoofing experiment with a deterministic outcome.

## Architecture per step (see each step's README for details)

```
Step 1  browser ───────────────────────────────────► app
Step 2  browser ──► Nginx ─────────────────────────► app
Step 3  browser ──► HAProxy ──► Nginx ──────────────► app
Step 4  browser ──► firewall ──► HAProxy ──► Nginx ─► app
Step 5  browser ══TLS══► Nginx ────────────────────► app
Step 6  browser ══TLS══► HAProxy ═► Nginx ─────────► app
```

All steps use Docker Bridge networks with per-step host ports so multiple steps can run simultaneously for comparison.

## IP propagation chain (step 3, the reference architecture)

1. Client → HAProxy: original TCP source address
2. HAProxy → Nginx: PROXY Protocol (`send-proxy` injects the real IP into the TCP header, before any TLS bytes in step 6)
3. Nginx → Spring Boot: HTTP headers (`X-Real-IP`, `X-Forwarded-For`) set from `$proxy_protocol_addr` (nginx **overwrites** XFF here; step 2/5 nginx **appends** with `$proxy_add_x_forwarded_for` — the security difference is a documented lesson)
4. Spring Boot `IpResolver`: RemoteAddr = nginx (trusted) → consume nginx's XFF entry → first untrusted address = client

## Key decisions / gotchas

- **`TRUSTED_PROXIES=private` has a documented weakness** (it's an explicit opt-in convenience mode, NOT the default — the binary default is `none`): if the real client is itself on a private network (docker gateway, LAN), a spoofed XFF can be consumed as if real. Production and all labs use explicit IPs/`none`. `IpResolverTest.spoofSucceedsFromTrustedNetwork_documentedWeakness` pins this behavior.
- **`Inet` never triggers DNS** (no `InetAddress.getByName`): request headers are attacker-controlled; parsing is pure string work via the ipaddress library with extra strictness (rejects 3-segment IPv4 like `192.168.1`, leading zeros `01.2.3.4`, ranges, prefixes, zones — the library accepts all of those by default).
- **JSON diagnostics (`ipSource`, `notes`) are English by design** (ops output convention); HTML page chrome is bilingual zh/en via Accept-Language + `?lang=`. `SourceKind` is the machine-readable enum behind `ipSource`.
- **No template engine** (Thymeleaf etc.): one static template with `{{PLACEHOLDER}}` tokens + a strict `HtmlPage.escape()`. CSP is `default-src 'none'; style-src/script-src 'self'` — assets live in `static/assets/`.
- **Rate limiting is a fixed window per resolved client IP** (not RemoteAddr) with injectable `Clock`; `RateLimiter.Decision(true, remaining≥0)` = allowed, `allowed=false` = reject. Static assets and `/error` are exempt so the page can't exhaust its own quota.
- **Docker image**: multi-stage (maven:3.9-eclipse-temurin-17-alpine → eclipse-temurin:17-jre-alpine), non-root user `app`, busybox `wget` healthcheck (no curl), `-XX:MaxRAMPercentage=75`. Tests run in CI (`.github/workflows/ci.yml`), not during image build (`-Dmaven.test.skip=true` also skips test-dependency downloads).
- **HAProxy 2.8 quirk**: `http-request return` with `lf-string` requires `content-type` (step4's 8999 self-check frontend).
- Compose reuses an existing `image:` tag without rebuilding — when changing code, use `docker compose up -d --build`.

## Tech Stack

- Java 17, Spring Boot 3.5.x, Maven (multi-stage Docker build; no local toolchain required to run)
- inet.ipaddr (seancfoley/ipaddress 5.5.1) for strict IPv4/IPv6/CIDR
- HAProxy 2.8, Nginx (Alpine), Alpine iptables, Docker Compose v2
- No database — stateless
