# Step 6：HTTPS 完整链路 —— HAProxy(四层透传) + Nginx(TLS 终止)

Step 3 的四层负载均衡 + Step 5 的 TLS 组合到一起。
HAProxy 对 HTTPS 流量**纯透传**（不解密、不持有证书），
TLS 依然在 Nginx 终止，PROXY Protocol 依然负责把真实 IP 送到 Nginx。

这也是生产环境最常见的入口架构（云厂商 L4 负载均衡 + 自建 Nginx TLS 网关）。

## 架构

```
                            ┌─► Nginx1 :443 (TLS 终止) ─┐
浏览器 ──HTTPS──► HAProxy ──┤                           ├─► app1 / app2 (HTTP 明文)
            :443  (纯透传)   └─► Nginx2 :443 (TLS 终止) ─┘
              │
              └─ TLS 字节流原样搬运，仅在流前注入 PROXY Protocol 头
```

## 前置：生成自签名证书

```bash
./steps/tls/gen-cert.sh   # 若在 Step 5 已生成则跳过
```

## 启动

```bash
cd steps/step6-https-haproxy-nginx
docker compose up -d --build
```

> 级联等待（App healthy → Nginx healthy → HAProxy 启动）约需 30~40 秒。

## 测试

```bash
curl -k https://localhost:9444/api/ip
# 多执行几次，观察 Served-By 轮询（2 个 Nginx × 2 个 App）
```

## 预期结果

```json
{
  "Served-By": "app2",
  "X-Forwarded-For": "172.25.0.1",
  "X-Real-IP": "172.25.0.1",
  "Proxy-Client-IP": "",
  "WL-Proxy-Client-IP": "",
  "RemoteAddr": "172.25.0.4"
}
```

> IP 为实测示例值，网段随 compose 项目不同而不同；
> 连续请求时 `RemoteAddr` 在两个 Nginx 容器 IP 之间交替、`Served-By` 在两个 App 之间交替。

## 观察点

| 字段 | 值 | 含义 |
|------|------|------|
| `X-Real-IP` | `172.18.0.1` | PROXY Protocol 穿过 HAProxy 正确送达（与 Step 3 相同） |
| `RemoteAddr` | Nginx 容器 IP | 依然是代理地址 |
| 协议 | `curl` 显示 TLS 握手成功 | 证书在 Nginx，HAProxy 全程未解密 |

## 本步要点

1. **四层 + TLS 天然兼容**：HAProxy `mode tcp` 只搬运字节，不关心里面是不是 TLS；
   证书只在 Nginx 管理，换证书不用动 HAProxy。
2. **PROXY Protocol 在 TLS 之前**：连接建立后，HAProxy 先注入明文的 PROXY 头，
   Nginx 先解析它、再开始 TLS 握手——所以真实 IP 在解密之前就已经还原。
3. 三个"正交"的问题在本架构中各归其位：
   - 加密 → TLS，终止在 Nginx；
   - 四层负载均衡 → HAProxy，透传；
   - IP 透传 → PROXY Protocol（HAProxy→Nginx）+ HTTP 头（Nginx→App）。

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
Step 6  浏览器 ══HTTPS══► HAProxy ═► Nginx ──────► App            四层透传 + TLS + PROXY
```

三种传递客户端 IP 的手段，按"中间盒距离客户端多远"选用：

| 手段 | 谁写入 | 谁能读到 |
|------|--------|----------|
| TCP 源地址 | 内核 | 下一跳（遇 NAT/代理即失效） |
| PROXY Protocol | 四层代理（HAProxy、部分 LB/防火墙） | 下一跳 |
| `X-Real-IP` / `X-Forwarded-For` | 七层代理（Nginx） | 后端应用（可信前提：前面没有不可信跳） |
