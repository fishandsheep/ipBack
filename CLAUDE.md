# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

ipBack is a Spring Boot service that returns the client's real IP address, designed to validate IP transparency through a multi-layer proxy chain (HAProxy + Nginx).

## Build & Run Commands

```bash
# Package (skip tests)
mvn clean package -DskipTests

# Run tests
mvn test

# Run locally
mvn spring-boot:run

# Start all containers (HAProxy, Nginx x2, App x2)
sudo docker-compose up -d

# Stop all containers
sudo docker-compose down

# Test the endpoint through the full proxy chain
curl http://localhost:9000/api/ip
```

## Architecture

```
Client → HAProxy(:9000) TCP L4 (PROXY Protocol)
              ├→ Nginx1(:18080) L7 reverse proxy
              │     ├→ App1(:18081)
              │     └→ App2(:18082)
              └→ Nginx2(:28080) L7 reverse proxy
                    ├→ App1(:18081)
                    └→ App2(:18082)
```

All containers use `network_mode: host` to preserve the client's real IP across the entire chain — Docker bridge NAT would lose it.

**IP propagation chain:**
1. Client → HAProxy: original TCP source address
2. HAProxy → Nginx: PROXY Protocol (`send-proxy` injects real IP into TCP header)
3. Nginx → Spring Boot: HTTP headers (`X-Real-IP`, `X-Forwarded-For`)

## Key Source Files

- `src/main/java/com/ipback/IpController.java` — single endpoint `GET /api/ip` returning all IP-related headers
- `src/main/resources/application.properties` — port configured via `SERVER_PORT` env var (defaults to 8081)
- `docker/haproxy/haproxy.cfg` — TCP frontend on :9000, PROXY Protocol to backends
- `docker/nginx/nginx1.conf`, `nginx2.conf` — parse PROXY Protocol, set X-Real-IP/X-Forwarded-For headers
- `docker-compose.yml` — 5 services: haproxy, nginx1, nginx2, app1 (port 18081), app2 (port 18082)

## Tech Stack

- Java 17, Spring Boot 3.2.5, Maven
- HAProxy 2.8, Nginx (Alpine), Docker Compose
- No database — stateless service
