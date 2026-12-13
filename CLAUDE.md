# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

ipBack is a Spring Boot service that returns the client's real IP address. It is a teaching/demo project: six progressive Docker Compose "steps" under `steps/` demonstrate how the client's real IP survives (or gets lost) across increasingly deep proxy chains — plain HTTP, Nginx L7, HAProxy L4 + PROXY Protocol, an iptables firewall doing NAT, and HTTPS.

## Build & Run Commands

```bash
# Package (skip tests) — required once before any compose up; all steps share the ipback-app image
mvn clean package -DskipTests

# Run tests
mvn test

# Run locally
mvn spring-boot:run

# Start any step (from its own directory)
cd steps/step1-direct && docker compose up -d --build

# Stop a step
docker compose down

# Test the endpoint (port depends on the step: 8081/8082, 9002, 9003, 9004, 9443, 9444)
curl http://localhost:8081/api/ip

# Generate self-signed certs for the HTTPS steps (required before step5/step6)
./steps/tls/gen-cert.sh
```

## Structure

```
steps/
  step1-direct/          browser → app (no proxy; baseline)
  step2-nginx/           browser → Nginx (L7) → app; X-Real-IP/X-Forwarded-For
  step3-haproxy-nginx/   browser → HAProxy (L4, send-proxy) → Nginx (proxy_protocol) → app
  step4-firewall/        browser → iptables firewall (DNAT+MASQUERADE) → HAProxy → Nginx → app
                         (firewall/ subdirectory builds the Alpine+iptables image; needs NET_ADMIN)
  step5-https-nginx/     browser =TLS=> Nginx (terminates) → app
  step6-https-haproxy-nginx/ browser =TLS=> HAProxy (passthrough) → Nginx (TLS+proxy_protocol) → app
  tls/                   gen-cert.sh + generated certs (gitignored)
```

Each step directory is self-contained: `docker-compose.yml` + proxy configs + a README explaining what to observe. App services in every compose use `build: context: ..` (root Dockerfile) with a shared `image: ipback-app:latest` tag.

## Architecture per step (see each step's README for details)

```
Step 1  browser ───────────────────────────────────► app
Step 2  browser ──► Nginx ─────────────────────────► app
Step 3  browser ──► HAProxy ──► Nginx ──────────────► app
Step 4  browser ──► firewall ──► HAProxy ──► Nginx ─► app
Step 5  browser ══TLS══► Nginx ────────────────────► app
Step 6  browser ══TLS══► HAProxy ═► Nginx ─────────► app
```

All steps use Docker Bridge networks with per-step host ports (8081/8082, 9002, 9003, 9004, 9443, 9444) so multiple steps can run simultaneously for comparison.

## IP propagation chain (step 3, the reference architecture)

1. Client → HAProxy: original TCP source address
2. HAProxy → Nginx: PROXY Protocol (`send-proxy` injects the real IP into the TCP header, before any TLS bytes in step 6)
3. Nginx → Spring Boot: HTTP headers (`X-Real-IP`, `X-Forwarded-For`) set from `$proxy_protocol_addr`

## Key Source Files

- `src/main/java/com/ipback/IpController.java` — single endpoint `GET /api/ip`; returns `Served-By` (env `APP_NAME`, makes load-balancing visible), all common IP headers and `RemoteAddr`
- `src/main/resources/application.properties` — port via `SERVER_PORT` env var (default 8081)
- `steps/*/docker-compose.yml` — one compose file per architecture
- `steps/step3-haproxy-nginx/haproxy.cfg` — TCP frontend, `send-proxy` to Nginx backends (reference for steps 4/6)
- `steps/step3-haproxy-nginx/nginx.conf` — `listen proxy_protocol`, `set_real_ip_from haproxy`, forwards `$proxy_protocol_addr` as headers
- `steps/step4-firewall/firewall/` — Alpine + iptables image: DNAT + MASQUERADE + FORWARD filter; the MASQUERADE deliberately demonstrates losing the source IP
- `steps/tls/gen-cert.sh` — self-signed cert generator shared by steps 5/6

## Tech Stack

- Java 17, Spring Boot 3.2.5, Maven
- HAProxy 2.8, Nginx (Alpine), Alpine iptables, Docker Compose v2
- No database — stateless service
