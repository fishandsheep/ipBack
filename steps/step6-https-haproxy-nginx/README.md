# Step 6：HTTPS 完整链路 —— HAProxy(四层透传) + Nginx(TLS 终止)

Step 3 的四层负载均衡 + Step 5 的 TLS 组合到一起。HAProxy 对 HTTPS 流量**纯透传**
（不解密、不持有证书），TLS 依然在 Nginx 终止，PROXY Protocol 依然负责把真实 IP
送到 Nginx。这也是生产环境最常见的入口架构（云厂商 L4 负载均衡 + 自建 Nginx TLS 网关）。

## 架构

```
                             ┌─► Nginx1 :443 (TLS 终止) ─┐
浏览器 ──HTTPS──► HAProxy ──┤                           ├─► app1 / app2 (HTTP 明文)
             :443  (纯透传)   └─► Nginx2 :443 (TLS 终止) ─┘
               │
               └─ TLS 字节流原样搬运，仅在流前注入 PROXY Protocol 头
```

`listen 443 ssl proxy_protocol` 的处理顺序（本步精髓）：

1. 先解析 TCP 连接开头的 **PROXY Protocol 头**（拿到真实客户端 IP）；
2. 再进行 **TLS 握手**（此时才看到加密字节）。

—— 真实 IP 在解密之前就已经还原。

## 前置：生成自签名证书

```bash
./steps/tls/gen-cert.sh   # 若在 Step 5 已生成则跳过
```

## 启动

```bash
cd steps/step6-https-haproxy-nginx
docker compose up -d --build
```

> 无需本地 Java/Maven；首次构建下载依赖较慢，之后命中缓存。
> 级联等待（App healthy → Nginx healthy → HAProxy 启动）约需 30~40 秒。

## 测试

```bash
curl -k https://localhost:9444/api/ip
# 多执行几次：remoteAddr 在 Nginx1/Nginx2 间交替，servedBy 在 app1/app2 间交替
```

## 预期结果

网络固定 172.25.0.0/16，两台 Nginx 固定 IP `.100` / `.101`（信任配置同 Step 3/4）：

```json
{
  "ip": "172.25.0.1",
  "ipSource": "X-Forwarded-For (via 1 trusted proxy)",
  "servedBy": "app1",
  "remoteAddr": "172.25.0.100",
  "clientSuppliedForwardedFor": false,
  "hops": [
    { "ip": "172.25.0.100", "trusted": true,  "via": "RemoteAddr" },
    { "ip": "172.25.0.1",   "trusted": false, "via": "X-Forwarded-For" }
  ],
  "notes": [],
  "trustedProxies": "172.25.0.100,172.25.0.101",
  "headers": {
    "X-Forwarded-For": "172.25.0.1",
    "X-Real-IP": "172.25.0.1",
    "X-Forwarded-Proto": "https"
  }
}
```

> 连续请求时 `remoteAddr` 在 `.100` / `.101` 间交替、`servedBy` 在 `app1` / `app2`
> 间交替；`headers` 未列出的回显头均为空串。

## 观察点

| 字段 | 值 | 含义 |
|------|------|------|
| `ip` | `172.25.0.1` | PROXY Protocol 穿过 HAProxy 正确送达（与 Step 3 相同） |
| `headers.X-Forwarded-Proto` | `"https"` | Nginx 终止 TLS 后告知后端原始协议 |
| `remoteAddr` | `.100` / `.101` 交替 | HAProxy 轮询 Nginx |
| TLS 握手 | `curl -k` 成功 | 证书只在 Nginx，HAProxy 全程未解密 |

## 试试伪造 XFF

```bash
curl -k -H "X-Forwarded-For: 6.6.6.6" https://localhost:9444/api/ip
```

关注字段（**其余与正常请求完全一致**）：

```json
{
  "ip": "172.25.0.1",
  "clientSuppliedForwardedFor": false,
  "headers": { "X-Forwarded-For": "172.25.0.1" }
}
```

与 Step 3 相同：Nginx 用 `$proxy_protocol_addr` **覆写** XFF，客户端自报的 `6.6.6.6`
在代理层就被消灭，根本到不了 App。对照 Step 5：那边是追加式，伪造值会留在回显里被标记。

## 本步要点

1. **四层 + TLS 天然兼容**：HAProxy `mode tcp` 只搬运字节，不关心里面是不是 TLS；
   证书只在 Nginx 管理，换证书不用动 HAProxy。
2. **PROXY Protocol 在 TLS 之前**（见上文处理顺序）——加密不影响 IP 透传。
3. TLS 基线同 Step 5：仅 TLS 1.2/1.3；同样**故意不设 HSTS**（localhost 自签名证书，
   避免把你的 localhost 钉死成 HTTPS，见 `nginx-ssl.conf` 注释与根 README）。
4. 三个"正交"的问题在本架构中各归其位：加密 → TLS 终止在 Nginx；四层负载均衡 → HAProxy
   透传；IP 透传 → PROXY Protocol（HAProxy→Nginx）+ HTTP 头（Nginx→App）。

## 变体：TLS 终止在 HAProxy

HAProxy 也可以自己做 TLS 终止（此时它需要持有证书）：

```
bind *:443 ssl crt /etc/haproxy/certs/server.pem   # pem = 证书 + 私钥拼接
server nginx1 nginx1:8080 send-proxy                # 之后到 Nginx 是明文
```

适用场景：HAProxy 需要做七层（HTTP）调度、或后端不便于暴露证书。
此时 Nginx 侧不再需要 `ssl`，但 `proxy_protocol` 保持不变。

## 回顾：六步走完的完整图景

```
Step 1  浏览器 ──────────────────────────────────► App            基线：RemoteAddr 即客户端
Step 2  浏览器 ──► Nginx ────────────────────────► App            HTTP 头传 IP
Step 3  浏览器 ──► HAProxy ──► Nginx ────────────► App            PROXY Protocol
Step 4  浏览器 ──► 防火墙 ──► HAProxy ──► Nginx ─► App            NAT 丢源 IP 的坑
Step 5  浏览器 ══HTTPS══► Nginx ─────────────────► App            TLS 终止
Step 6  浏览器 ══HTTPS══► HAProxy ═► Nginx ─────► App            四层透传 + TLS + PROXY
```

三种传递客户端 IP 的手段，按"中间盒距离客户端多远"选用：

| 手段 | 谁写入 | 谁能读到 |
|------|--------|----------|
| TCP 源地址 | 内核 | 下一跳（遇 NAT/代理即失效，见 Step 4） |
| PROXY Protocol | 四层代理（HAProxy、部分 LB/防火墙） | 下一跳 |
| `X-Real-IP` / `X-Forwarded-For` | 七层代理（Nginx） | 后端应用（可信前提：写头的那一跳可信） |
