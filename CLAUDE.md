# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

ipBack is a **self-hosted "what is my IP" service with full proxy-chain forensics** — think icanhazip/echoip, but zero-dependency, stateless, and built to tell you *how* your request traveled, its IP version/scope, verified scheme, and whether anyone tried to spoof proxy headers. It doubles as a teaching project: six progressive Docker Compose steps under `steps/` demonstrate how the client's real IP survives (or gets lost) across plain HTTP, Nginx L7, HAProxy L4 + PROXY Protocol, an iptables NAT firewall, and HTTPS.

The core value is the trusted-proxy resolver (`src/main/java/com/ipback/core/IpResolver.java`): it walks `X-Forwarded-For` or RFC 7239 `Forwarded` right-to-left, consuming entries only while the current hop is a trusted proxy, and stops at the first untrusted address — that's the client. Client-injected (spoofed) entries land in the unconsumed left side and are flagged via `clientSuppliedForwardedFor` and `ignoredEntries`.

## Build & Run Commands

```bash
# Run all 202 tests (resolver, RFC 7239, GCRA rate limiter, CORS, filters, MockMvc, real-Tomcat E2E)
mvn test

# Full build + verify + jar
mvn clean verify

# Run locally (port 8081)
mvn spring-boot:run

# Product mode (single hardened self-hosted instance on port 8080) — NO local mvn needed,
# the Dockerfile is multi-stage and builds with Maven inside Docker
docker compose up -d --build
curl http://localhost:8080/ip

# Start any teaching step (from its own directory)
cd steps/step1-direct && docker compose up -d --build

# Stop
docker compose down

# Endpoints (ports: product 8080; steps 8081/8082, 9002, 9003, 9004, 9443, 9444)
curl http://localhost:8080/ip          # plain text
curl http://localhost:8080/api/ip      # JSON chain forensics report
curl http://localhost:8080/healthz     # healthcheck (exempt from rate limiting)
curl -H "Accept: text/html" http://localhost:8080/   # bilingual HTML console (?format=json|text|html, ?lang=zh|en)

# Generate self-signed certs for the HTTPS steps (required before step5/step6)
./steps/tls/gen-cert.sh
```

## Structure

```
src/main/java/com/ipback/
  core/    IpResolver (trusted-proxy walk for XFF & RFC 7239 Forwarded, smuggling defense,
                       discrepancy detection, verified scheme, bounded ignoredEntries),
           ForwardedParser (RFC 7239 parser: quoted strings, IPv6 brackets, obfuscated/unknown nodes),
           ForwardingHeaderMode (auto / xff / forwarded),
           ChainResult, SourceKind, Hop,
           TrustedProxies (fail-closed none / private / strict CIDR list with toPrefixBlock()),
           Inet (strict IP parse, no DNS, strict port stripping, zero-DB IPv4/6 version & scope classifier)
  web/     IpController (/, /ip, /api/ip, /healthz + RFC 9110 Accept & RFC 4647 Accept-Language negotiation),
           IpReport, RequestChainResolver (servlet→resolver bridge with per-request attribute caching),
           HtmlPage (single-pass regex placeholder renderer + strict HTML escaping),
           SecurityHeadersFilter (CSP/Permissions-Policy/nosniff/no-store),
           CorsFilter (opt-in CORS, default off, handles preflight before rate-limit),
           RateLimitFilter (GCRA per resolved client IP, /healthz exempt, JSON 429 on /api/*),
           ApiErrorController (custom text/JSON errors)
  ratelimit/RateLimiter (lock-free GCRA per client IP, injectable Clock, single-flight eviction, overflow bucket)
  config/  AppProperties (record: name, trustedProxies, forwardingHeader, rateLimitPerMinute, corsAllowedOrigins),
           AppConfig
src/main/resources/
  templates/home.html     HTML template with {{PLACEHOLDER}} tokens (single-pass rendered, values escaped in Java)
  static/assets/          app.css, app.js (strict CSP forbids inline style/script)
steps/
  step1-direct/           browser → app (baseline; TRUSTED_PROXIES=none)
  step2-nginx/            browser → Nginx (L7; appends XFF) → app
  step3-haproxy-nginx/    browser → HAProxy (L4, send-proxy) → Nginx (proxy_protocol, overwrites XFF) → app
  step4-firewall/         browser → iptables firewall (DNAT+MASQUERADE) → HAProxy → Nginx → app
                          (init.sh has idempotent rules, watchdog on haproxy IP change, and SIGTERM trap)
  step5-https-nginx/      browser =TLS=> Nginx (terminates) → app (TLS 1.2/1.3 only, no HSTS on localhost)
  step6-https-haproxy-nginx/ browser =TLS=> HAProxy (passthrough) → Nginx (TLS + proxy_protocol) → app
  tls/                    gen-cert.sh (SAN includes localhost, 127.0.0.1, ::1) + generated certs (gitignored)
```

Each step directory is self-contained: compose file + proxy configs + README. App services in every step use `build: context: ../..` (root multi-stage Dockerfile) with a shared `image: ipback-app:latest` tag and `/healthz` healthchecks.

**Every step pins its compose network to a fixed subnet** (step1=172.20.0.0/16 … step6=172.25.0.0/16) so the gateway is always `172.2N.0.1` and example outputs in READMEs are reproducible. Proxy containers get fixed IPs (`.100`/`.101`) and apps set `TRUSTED_PROXIES` to exactly those IPs.

## Key decisions / gotchas

- **`TRUSTED_PROXIES` fails closed to `none`**: `null`, blank, or `"none"` all produce `NONE`. `private` is an explicit opt-in convenience mode (excludes CGNAT `100.64.0.0/10`) with a documented weakness when clients are also on private networks (`IpResolverTest.spoofSucceedsFromTrustedNetwork_documentedWeakness`). CIDRs with non-zero host bits (e.g. `10.0.0.5/24`) are normalized via `toPrefixBlock()`; ranges, wildcards, zones, and malformed prefixes fail fast at startup.
- **Header-smuggling defense (`FORWARDING_HEADER=auto`)**: when both `X-Forwarded-For` and RFC 7239 `Forwarded` are present, `X-Forwarded-For` wins by default and a warning is added to `notes` so traditional Nginx/HAProxy proxies that don't strip `Forwarded` cannot be bypassed. Pure RFC 7239 deployments (Envoy/Caddy) can set `FORWARDING_HEADER=forwarded`.
- **`Inet` never triggers DNS**: pure string parsing via `ipaddress` with extra strictness (rejects 3-part IPv4, leading zeros including embedded `::ffff:01.2.3.4`, ranges, wildcards, prefixes, zones, and invalid ports). Zero-DB pure-math `Inet.scope()` classifies `public`, `private`, `loopback`, `link-local`, `cgnat`, `documentation`, `multicast`, `reserved`.
- **Single-pass HTML rendering**: `HtmlPage` uses a single regex pass over `{{PLACEHOLDER}}` tokens (never chained `.replace()`), preventing user-controlled header values like `{{HEADER_ROWS}}` from expanding placeholders. CSP is `default-src 'none'; style-src/script-src 'self'`.
- **Lock-free GCRA rate limiting**: per resolved client IP (cached in request attribute by `RequestChainResolver` so the chain is resolved once per request). Zero minute-boundary 2× burst, exact `Retry-After` and `X-RateLimit-Reset`, JSON 429 on `/api/*`, single-flight lossless eviction (`tat <= now`), dedicated overflow bucket for IP floods. `/healthz`, `/assets/*`, `/favicon.svg`, `/error` are exempt.
- **CORS is opt-in (default off)**: `CORS_ALLOWED_ORIGINS` defaults to empty to protect intranet deployments from cross-origin topology leaks. `CorsFilter` runs at `@Order(150)` (before `RateLimitFilter` @200) so preflights don't consume quota and 429 responses remain readable cross-origin.
- **Hardened Docker image**: multi-stage build, non-root user `app`, `/healthz` healthcheck honoring `${SERVER_PORT:-8081}`, root compose sets `read_only: true`, `tmpfs: [/tmp]`, `cap_drop: [ALL]`, `no-new-privileges:true`. CI runs `mvn verify` + `docker build` + hardened container smoke test.
- Compose reuses an existing `image:` tag without rebuilding — when changing code, use `docker compose up -d --build`.

## Tech Stack

- Java 17, Spring Boot 3.5.x, Maven (multi-stage Docker build; no local toolchain required to run)
- inet.ipaddr (seancfoley/ipaddress 5.5.1) for strict IPv4/IPv6/CIDR & scope classification
- HAProxy 2.8, Nginx (Alpine), Alpine iptables, Docker Compose v2
- No database — stateless
