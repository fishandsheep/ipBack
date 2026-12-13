# Step 3：浏览器通过 HAProxy + Nginx 调用后端服务

在 Nginx 前加入 **HAProxy 四层（TCP）负载均衡**。四层代理只搬运 TCP 字节流、不看 HTTP
内容——新问题：Nginx 看到的 TCP 源地址是 HAProxy 的 IP，真实客户端 IP 在四层就丢了。
解法是 **PROXY Protocol**。

## 架构

```
                         ┌─► Nginx1 :8080 ─┐
浏览器 ──TCP──► HAProxy ─┤                 ├─► app1 / app2 (轮询)
             :9000        └─► Nginx2 :8080 ─┘
               │
               └─ send-proxy：在 TCP 连接头里注入客户端真实 IP（PROXY Protocol）
```

## IP 透传链路（本步核心）

| 环节 | 传递方式 |
|------|----------|
| 浏览器 → HAProxy | TCP 源地址即真实 IP |
| HAProxy → Nginx | PROXY Protocol（`send-proxy`）注入真实 IP |
| Nginx → App | HTTP 头 `X-Real-IP` / `X-Forwarded-For`，取自 `$proxy_protocol_addr`，**覆写式** |

`nginx.conf` 关键行：

```nginx
listen 8080 proxy_protocol;                              # 声明上游会发来 PROXY 头
proxy_set_header X-Forwarded-For $proxy_protocol_addr;   # 覆写：丢弃客户端自报值
```

## 启动

```bash
cd steps/step3-haproxy-nginx
docker compose up -d --build
```

> 无需本地 Java/Maven；首次构建下载依赖较慢，之后命中缓存。
> 级联等待（App healthy → Nginx healthy → HAProxy 启动）约需 30~40 秒。

## 测试

```bash
curl http://localhost:9003/api/ip
# 多执行几次：remoteAddr 在 Nginx1/Nginx2 间交替，servedBy 在 app1/app2 间交替
```

## 预期结果

网络固定 172.22.0.0/16，两台 Nginx 固定 IP `.100` / `.101`（App 信任这两个地址）：

```json
{
  "ip": "172.22.0.1",
  "ipSource": "X-Forwarded-For (via 1 trusted proxy)",
  "servedBy": "app1",
  "remoteAddr": "172.22.0.100",
  "clientSuppliedForwardedFor": false,
  "hops": [
    { "ip": "172.22.0.100", "trusted": true,  "via": "RemoteAddr" },
    { "ip": "172.22.0.1",   "trusted": false, "via": "X-Forwarded-For" }
  ],
  "notes": [],
  "trustedProxies": "172.22.0.100,172.22.0.101",
  "headers": {
    "X-Forwarded-For": "172.22.0.1",
    "X-Real-IP": "172.22.0.1"
  }
}
```

> 连续请求时 `remoteAddr` 在 `.100` / `.101` 间交替（HAProxy 轮询），`servedBy` 在
> `app1` / `app2` 间交替（Nginx 轮询），两层组合共 2×2 种可能。
> `headers` 未列出的四个回显头均为空串。真实公网客户端（如 203.0.113.7）访问时
> `ip = 203.0.113.7`。

## 观察点

| 字段 | 值 | 含义 |
|------|------|------|
| `ip` | `172.22.0.1` | **正确**：PROXY Protocol 送到 Nginx 的真实客户端（网桥网关） |
| `remoteAddr` | `.100` / `.101` 交替 | App 的 TCP 对端是 Nginx 容器，验证四层确实丢源 IP |
| `hops` | 2 跳 | hop0 = Nginx（可信），hop1 = 真实客户端（不可信） |

## 试试伪造 XFF（与 Step 2 对照）

```bash
curl -H "X-Forwarded-For: 6.6.6.6" http://localhost:9003/api/ip
```

关注字段（**其余与正常请求完全一致**）：

```json
{
  "ip": "172.22.0.1",
  "clientSuppliedForwardedFor": false,
  "headers": { "X-Forwarded-For": "172.22.0.1" }
}
```

**伪造被彻底消灭了**：HAProxy 在四层终结客户端连接，Nginx 收到的是 HAProxy 新建的连接；
`$proxy_protocol_addr` 是 HAProxy 亲手注入、验证过的地址，Nginx 用它**覆写** XFF——
客户端自报的 `6.6.6.6` 根本到不了 App，`clientSuppliedForwardedFor` 恒为 `false`。

对照 Step 2（同为安全架构，防御位置不同）：

| | Step 2（追加式） | Step 3（覆写式） |
|---|---|---|
| 伪造值去向 | 留在 XFF 里向后传递 | 在代理层被丢弃 |
| App 能否看到 | 能（`headers` 回显 `"6.6.6.6, ..."`） | 不能（只剩真实值） |
| 判定结果 | 不采信，`clientSuppliedForwardedFor: true` 标记 | 无从伪造，无需标记 |
| 安全语义 | 证据保全，App 侧信任模型兜底 | 前置消灭，App 无需自卫 |

## 破坏性实验（强烈推荐）

去掉 `haproxy.cfg` 中两行 `send-proxy` 再 `docker compose restart haproxy`：

```
server nginx1 nginx1:8080
server nginx2 nginx2:8080
```

再 curl 会得到 **502 / 连接被拒**：Nginx 声明了 `listen proxy_protocol`，它把 HTTP 请求的
第一个字节当成 PROXY 头去解析，解析失败直接断开。这说明**收发两端必须协商一致**。
（改回 `send-proxy` 并 restart 即可恢复。）

## 下一步

→ [Step 4：HAProxy 前面有防火墙（NAT）](../step4-firewall/README.md)
