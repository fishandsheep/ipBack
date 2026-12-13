# ipBack

基于 Spring Boot 的客户端真实 IP 获取服务。
本项目用 6 个循序渐进的 Docker Compose 步骤，把「多层代理架构下客户端真实 IP 如何一路透传到后端」这个问题拆开、逐层讲清楚。

## 学习路径（由浅入深）

| 步骤 | 目录 | 链路 | 端口 | 新增概念 |
|------|------|------|------|----------|
| 1 | [steps/step1-direct](steps/step1-direct/README.md) | 浏览器 → App | 8081 / 8082 | 基线：无代理时 IP 长什么样 |
| 2 | [steps/step2-nginx](steps/step2-nginx/README.md) | 浏览器 → Nginx → App | 9002 | 七层反向代理、`X-Real-IP` / `X-Forwarded-For` |
| 3 | [steps/step3-haproxy-nginx](steps/step3-haproxy-nginx/README.md) | 浏览器 → HAProxy → Nginx → App | 9003 | 四层负载均衡、PROXY Protocol |
| 4 | [steps/step4-firewall](steps/step4-firewall/README.md) | 浏览器 → 防火墙 → HAProxy → Nginx → App | 9004 | iptables NAT、SNAT 丢源 IP 的坑 |
| 5 | [steps/step5-https-nginx](steps/step5-https-nginx/README.md) | 浏览器 ═HTTPS═► Nginx → App | 9443 | TLS 终止 |
| 6 | [steps/step6-https-haproxy-nginx](steps/step6-https-haproxy-nginx/README.md) | 浏览器 ═HTTPS═► HAProxy → Nginx → App | 9444 | 四层透传 TLS + PROXY Protocol |

端口互不冲突，可以把多个步骤**同时跑起来对比**。

## 快速开始

```bash
# 1. 打包（只需一次，所有步骤共用 ipback-app 镜像）
mvn clean package -DskipTests

# 2. 进入任意一步并启动，例如第 1 步
cd steps/step1-direct
docker compose up -d --build

# 3. 验证
curl http://localhost:8081/api/ip

# 4. 停止
docker compose down
```

HTTPS 步骤（5、6）需先生成自签名证书：

```bash
./steps/tls/gen-cert.sh
```

## API

```
GET /api/ip
```

返回示例：

```json
{
  "Served-By": "app1",
  "X-Forwarded-For": "192.168.1.49",
  "X-Real-IP": "192.168.1.49",
  "Proxy-Client-IP": "",
  "WL-Proxy-Client-IP": "",
  "RemoteAddr": "172.18.0.4"
}
```

| 字段 | 含义 |
|------|------|
| `Served-By` | 实际响应的实例（环境变量 `APP_NAME`），用于观察负载均衡 |
| `X-Real-IP` / `X-Forwarded-For` | 代理链写入的客户端真实 IP |
| `Proxy-Client-IP` / `WL-Proxy-Client-IP` | 其他常见代理头（本链路未使用） |
| `RemoteAddr` | TCP 层连接来源（有代理时 = 上一跳代理的地址） |

## 一图总览

```
Step 1  浏览器 ──────────────────────────────────► App            基线：RemoteAddr 即客户端
Step 2  浏览器 ──► Nginx ────────────────────────► App            HTTP 头传 IP
Step 3  浏览器 ──► HAProxy ──► Nginx ────────────► App            PROXY Protocol
Step 4  浏览器 ──► 防火墙 ──► HAProxy ──► Nginx ─► App            NAT 丢源 IP 的坑
Step 5  浏览器 ══HTTPS══► Nginx ─────────────────► App            TLS 终止
Step 6  浏览器 ══HTTPS══► HAProxy ═► Nginx ──────► App            四层透传 + TLS + PROXY
```

## IP 透传三种手段（核心知识）

| 手段 | 谁写入 | 谁能读到 | 失效条件 |
|------|--------|----------|----------|
| TCP 源地址 | 内核 | 下一跳 | 遇到任何 NAT / 代理即被改写 |
| PROXY Protocol | 四层代理（HAProxy、部分 LB / 防火墙） | 下一跳 | 写入方上游已被 SNAT（见 Step 4） |
| `X-Real-IP` / `X-Forwarded-For` | 七层代理（Nginx） | 后端应用 | 客户端可伪造，只有可信链路上的值才能信 |

## 技术栈

- **Java 17** + **Spring Boot 3.2.5**（无数据库，纯无状态服务）
- **HAProxy 2.8** — TCP 四层负载均衡，`send-proxy` 传递真实 IP
- **Nginx** — 七层反向代理 / TLS 终止，`$proxy_protocol_addr` 还原真实 IP
- **iptables**（Alpine 容器）— 防火墙 NAT 与包过滤演示
- **Docker Compose** — Bridge 网络，按步骤编排
