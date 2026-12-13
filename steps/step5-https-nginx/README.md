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

（需要本机安装了 openssl；证书已加入 .gitignore，仅本地使用）

## 启动

```bash
cd steps/step5-https-nginx
docker compose up -d --build
```

> healthcheck 等待约需 20~30 秒。

## 测试

```bash
# -k 跳过自签名证书校验
curl -k https://localhost:9443/api/ip
```

浏览器访问 `https://localhost:9443/api/ip`：会提示证书不受信任，
点「高级 → 继续访问」即可（自签名证书的正常表现）。

## 预期结果

```json
{
  "Served-By": "app1",
  "X-Forwarded-For": "172.24.0.1",
  "X-Real-IP": "172.24.0.1",
  "Proxy-Client-IP": "",
  "WL-Proxy-Client-IP": "",
  "RemoteAddr": "172.24.0.4"
}
```

> IP 为实测示例值，网段随 compose 项目不同而不同。

## 观察点

| 字段 | 值 | 含义 |
|------|------|------|
| `X-Real-IP` / `X-Forwarded-For` | `172.18.0.1` | 与 Step 2 相同——**加不加密不影响 IP 透传** |
| `X-Forwarded-Proto` | 未显示（如需可加） | 惯例上后端靠它区分原始协议是 http 还是 https |
| `RemoteAddr` | Nginx 容器 IP | 依然是代理地址 |

## 本步要点

1. **TLS 终止（termination）**：加解密集中在 Nginx，后端保持明文 HTTP，证书管理只需要一处。
2. IP 透传与加密是**两个正交的问题**：TLS 加的是浏览器 ↔ Nginx 这一段，
   `$remote_addr` / `X-Real-IP` 的逻辑与 Step 2 完全一样。
3. 自签证书会告警；生产环境使用 CA 签发的证书（如 Let's Encrypt）即可。

## 思考

到目前为止 TLS 终止点都在最前端的 Nginx。
如果像 Step 3 那样，Nginx 前面还有一层 HAProxy 四层负载均衡，HTTPS 该怎么组？
→ 下一步：HAProxy 对 TLS 流量**纯透传**（不解密），TLS 依然在 Nginx 终止。

## 下一步

→ [Step 6：HTTPS 完整链路 —— HAProxy(四层透传) + Nginx(TLS 终止)](../step6-https-haproxy-nginx/README.md)
