# Step 5：HTTPS —— 浏览器通过 HTTPS + Nginx 调用后端服务

前面所有步骤都是 HTTP。本步引入 **TLS/HTTPS**：浏览器与 Nginx 之间加密，
Nginx **终止 TLS** 后向后端转发明文 HTTP（后端集群通常在内网，这是最常见的架构）。

## 架构

```
                               ┌─► app1 :8081 (HTTP 明文)
浏览器 ──HTTPS──► Nginx :443 ─┤
            (TLS)              └─► app2 :8081 (HTTP 明文)
                  │
                  └─ TLS 终止：加解密都在这里
```

## 前置：生成自签名证书

```bash
./steps/tls/gen-cert.sh
```

（需要本机安装了 openssl；证书已加入 .gitignore，仅本地使用。）

## 启动

```bash
cd steps/step5-https-nginx
docker compose up -d --build
```

> 无需本地 Java/Maven；首次构建下载依赖较慢，之后命中缓存。healthcheck 约需 20~30 秒。

## 测试

```bash
# -k 跳过自签名证书校验
curl -k https://localhost:9443/api/ip

# 强制握手 TLS 1.1（若本机工具链还支持协商）→ 握手被服务端拒绝
curl -k --tlsv1.1 --tls-max 1.1 https://localhost:9443/ip
```

浏览器访问 `https://localhost:9443/`：会提示证书不受信任，点「高级 → 继续访问」即可
（自签名证书的正常表现）。

## 预期结果

网络固定 172.24.0.0/16、Nginx 固定 IP `172.24.0.100`（信任配置同 Step 2）：

```json
{
  "ip": "172.24.0.1",
  "ipSource": "X-Forwarded-For (via 1 trusted proxy)",
  "servedBy": "app1",
  "remoteAddr": "172.24.0.100",
  "clientSuppliedForwardedFor": false,
  "hops": [
    { "ip": "172.24.0.100", "trusted": true,  "via": "RemoteAddr" },
    { "ip": "172.24.0.1",   "trusted": false, "via": "X-Forwarded-For" }
  ],
  "notes": [],
  "trustedProxies": "172.24.0.100",
  "headers": {
    "X-Forwarded-For": "172.24.0.1",
    "X-Real-IP": "172.24.0.1",
    "X-Forwarded-Proto": "https"
  }
}
```

## 观察点

| 字段 | 值 | 含义 |
|------|------|------|
| `ip` / `hops` | 与 Step 2 完全相同 | **加不加密不影响 IP 透传**：`$remote_addr` / XFF 逻辑照旧 |
| `headers.X-Forwarded-Proto` | `"https"` | Nginx 明确告知后端：客户端原始请求是 HTTPS |
| `remoteAddr` | `172.24.0.100` | 依然是代理地址 |

## 试试伪造 XFF

```bash
curl -k -H "X-Forwarded-For: 6.6.6.6" https://localhost:9443/api/ip
```

关注字段（其余与正常请求一致）：

```json
{
  "ip": "172.24.0.1",
  "clientSuppliedForwardedFor": true,
  "notes": [
    "X-Forwarded-For has 1 entry not vouched for by a trusted proxy (client-injectable), ignored"
  ],
  "headers": { "X-Forwarded-For": "6.6.6.6, 172.24.0.1" }
}
```

与 Step 2 一致（追加式 XFF）：伪造值被带到 App（`headers` 回显可见）但不被采信
（`ip` 不变、`clientSuppliedForwardedFor` 标记）。注意：**TLS 对头伪造毫无防御作用**——
伪造发生在 TLS 加密信道的内部，Nginx 解密后看到的就是带伪造头的明文请求；
防御靠的依然是信任模型，不是加密。

## 本步要点

1. **TLS 终止（termination）**：加解密集中在 Nginx，后端保持明文 HTTP，证书管理只需一处。
2. **协议基线**：`ssl_protocols TLSv1.2 TLSv1.3`——TLS 1.1 及更早一律拒绝（实测握手失败）；
   `ssl_session_cache` 降低重复握手成本。
3. **故意不设 HSTS**：本实验是 localhost 自签名证书，HSTS 会把浏览器对 localhost 的后续
   访问强制为 HTTPS，破坏你其他的本地开发服务（`nginx-ssl.conf` 里有注释说明）。
   生产环境的正确做法见根 README。
4. `X-Forwarded-Proto: https` 让后端能区分原始协议（生成绝对 URL、Cookie 的 Secure 位等场景）。

## 思考

到目前为止 TLS 终止点都在最前端的 Nginx。如果像 Step 3 那样，Nginx 前面还有一层 HAProxy
四层负载均衡，HTTPS 该怎么组？→ 下一步：HAProxy 对 TLS 流量**纯透传**（不解密），
TLS 依然在 Nginx 终止。

## 下一步

→ [Step 6：HTTPS 完整链路 —— HAProxy(四层透传) + Nginx(TLS 终止)](../step6-https-haproxy-nginx/README.md)
