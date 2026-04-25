# ipBack

基于 Spring Boot 的客户端真实 IP 获取服务，通过 HAProxy + Nginx 多层代理架构验证 IP 透传。

## 架构

```
客户端 → HAProxy(:9000) TCP L4 负载均衡 (PROXY Protocol)
              ├→ Nginx1(:18080) L7 反向代理
              │     ├→ App1(:18081) Spring Boot
              │     └→ App2(:18082) Spring Boot
              └→ Nginx2(:28080) L7 反向代理
                    ├→ App1(:18081)
                    └→ App2(:18082)
```

所有容器使用 `network_mode: host`，确保客户端真实 IP 在全链路透传，避免 Docker 网桥 NAT 导致 IP 丢失。

## 技术栈

- **Java 17** + **Spring Boot 3.2.5**
- **HAProxy 2.8** — TCP 四层负载均衡，通过 PROXY Protocol 传递客户端真实 IP
- **Nginx** — 七层反向代理，解析 PROXY Protocol 后通过 HTTP Header 转发真实 IP
- **Docker Compose** — 5 个容器的编排管理

## API

```
GET /api/ip
```

返回示例：

```json
{
  "X-Forwarded-For": "192.168.1.49",
  "X-Real-IP": "192.168.1.49",
  "Proxy-Client-IP": "",
  "WL-Proxy-Client-IP": "",
  "RemoteAddr": "127.0.0.1"
}
```

## 快速启动

### 前置条件

- JDK 17
- Maven
- Docker & Docker Compose

### 启动

```bash
# 打包
mvn clean package -DskipTests

# 启动所有容器
sudo docker-compose up -d

# 访问
curl http://localhost:9000/api/ip
```

### 停止

```bash
sudo docker-compose down
```

## IP 透传链路说明

| 层级 | 协议/方式 | 传递的 IP 信息 |
|------|----------|--------------|
| 客户端 → HAProxy | TCP | 原始 TCP 源地址（真实 IP） |
| HAProxy → Nginx | PROXY Protocol | `send-proxy` 在 TCP 连接头注入真实 IP |
| Nginx | `$proxy_protocol_addr` | 解析 PROXY Protocol 还原真实 IP |
| Nginx → Spring Boot | HTTP Header | `X-Real-IP` / `X-Forwarded-For` |
