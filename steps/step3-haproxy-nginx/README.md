# Step 3：浏览器通过 HAProxy + Nginx 调用后端服务

在 Nginx 前加入 **HAProxy 四层（TCP）负载均衡**。四层代理只搬运 TCP 字节流、不看 HTTP 内容——
于是出现了新问题：Nginx 看到的 TCP 源地址是 HAProxy 的 IP，真实客户端 IP 在四层就丢了。
解法是 **PROXY Protocol**。

## 架构

```
                        ┌─► Nginx1 :8080 ─┐
浏览器 ──TCP──► HAProxy ─┤                 ├─► app1 / app2 (轮询)
            :9000        └─► Nginx2 :8080 ─┘
              │
              └─ send-proxy：在 TCP 连接头里注入客户端真实 IP（PROXY Protocol）
```

## 启动

```bash
cd steps/step3-haproxy-nginx
docker compose up -d --build
```

> 级联等待（App healthy → Nginx 启动并 healthy → HAProxy 启动）约需 30~40 秒。

## 测试

```bash
curl http://localhost:9003/api/ip
# 多执行几次：HAProxy 轮询 Nginx1/Nginx2，Nginx 再轮询 app1/app2
```

## 预期结果

```json
{
  "Served-By": "app1",
  "X-Forwarded-For": "172.22.0.1",
  "X-Real-IP": "172.22.0.1",
  "Proxy-Client-IP": "",
  "WL-Proxy-Client-IP": "",
  "RemoteAddr": "172.22.0.4"
}
```

> IP 为实测示例值，网段随 compose 项目不同而不同；连续请求时
> `RemoteAddr` 会在两个 Nginx 容器 IP 之间交替、`Served-By` 在两个 App 之间交替。

## 观察点

| 字段 | 值 | 含义 |
|------|------|------|
| `X-Real-IP` | `172.18.0.1` | **正确**：Nginx 从 PROXY Protocol 头还原的真实客户端 IP |
| `RemoteAddr` | `172.18.0.4` | Nginx 容器的 IP —— 依然是代理地址，验证四层确实丢源 IP |
| `Served-By` + `RemoteAddr` 组合 | 2×2 = 4 种 | 双层轮询：HAProxy 选一个 Nginx，Nginx 再选一个 App |

## IP 透传链路（本步核心）

```
浏览器 ──TCP(源=客户端真实IP)──► HAProxy
HAProxy ──TCP(源=HAProxy) + PROXY头(真实IP)──► Nginx   ← send-proxy
Nginx  ──HTTP + X-Real-IP/X-Forwarded-For(真实IP)──► App
```

| 环节 | 传递方式 |
|------|----------|
| 浏览器 → HAProxy | TCP 源地址即真实 IP |
| HAProxy → Nginx | PROXY Protocol（`send-proxy`）注入真实 IP |
| Nginx → App | HTTP 头 `X-Real-IP` / `X-Forwarded-For`（取自 `$proxy_protocol_addr`） |

## 破坏性实验（强烈推荐）

去掉 `haproxy.cfg` 中两行 `send-proxy` 再 `docker compose restart haproxy`：

```
server nginx1 nginx1:8080
server nginx2 nginx2:8080
```

再 curl 会得到 **502 / 连接被拒**：Nginx 声明了 `listen proxy_protocol`，它把 HTTP 请求的第一个字节
当成 PROXY 头去解析，解析失败直接断开。这说明**收发两端必须协商一致**。

（改回 `send-proxy` 并 restart 即可恢复。）

## 下一步

→ [Step 4：HAProxy 前面有防火墙（NAT）](../step4-firewall/README.md)
