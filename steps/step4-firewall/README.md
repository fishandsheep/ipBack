# Step 4：HAProxy + Nginx 前面有防火墙

在 HAProxy 前面插入一台**防火墙**（Alpine + iptables 容器）。
它做两件事：**DNAT**（把 9000 端口的流量转给 HAProxy）和 **SNAT/MASQUERADE**（把源地址改写成自己）。

SNAT 正是绝大多数防火墙/NAT 设备的默认行为，也正是它，让整条 IP 透传链路"断"在了防火墙这一跳。

## 架构

```
                        ┌─► Nginx1 :8080 ─┐
浏览器 ──► 防火墙 ──► HAProxy ─┤                 ├─► app1 / app2
          :9000     :9000      └─► Nginx2 :8080 ─┘
            │         │
            │         └─ send-proxy（PROXY Protocol 注入"HAProxy 看到的源 IP"）
            └─ DNAT + MASQUERADE（源 IP 被改写成防火墙自己！）
```

## 启动

```bash
cd steps/step4-firewall
docker compose up -d --build
```

> 防火墙容器需要 `NET_ADMIN` 权限和 `ip_forward`（已在 compose 里声明）。
> 级联等待约需 30~40 秒。

## 测试

```bash
curl http://localhost:9004/api/ip
```

## 预期结果（与 Step 3 对比！）

```json
{
  "Served-By": "app1",
  "X-Forwarded-For": "172.23.0.7",
  "X-Real-IP": "172.23.0.7",
  "Proxy-Client-IP": "",
  "WL-Proxy-Client-IP": "",
  "RemoteAddr": "172.23.0.4"
}
```

> IP 为实测示例值（本例中防火墙容器恰好是 172.23.0.7）；
> 重点看 `X-Real-IP`——它不再是网桥网关，而是**防火墙容器的 IP**。

## 观察点

| 字段 | Step 3（无防火墙） | Step 4（有防火墙） | 说明 |
|------|------|------|------|
| `X-Real-IP` | `172.22.0.1`（网桥网关） | `172.23.0.7`（**防火墙容器**） | PROXY Protocol 依然在传，但传的已经是防火墙的 IP |
| `RemoteAddr` | Nginx 容器 IP | Nginx 容器 IP | 不受影响，本来就是代理地址 |

**关键结论：PROXY Protocol 只能传递"HAProxy 自己看到的源 IP"。**
防火墙 SNAT 改写源地址发生在 HAProxy 之前，所以真实客户端 IP 在进入 HAProxy 时就已经丢了——
四层的 PROXY Protocol、七层的 X-Forwarded-For 都救不回来。

## 查看防火墙规则

```bash
docker compose exec firewall iptables -t nat -nL --line-numbers
docker compose exec firewall iptables -nL FORWARD
```

能看到 `DNAT to:172.x.x.x:9000` 和 `MASQUERADE` 两条规则，以及默认 DROP 的 FORWARD 策略。

## 破坏性实验（强烈推荐）

体验防火墙的过滤作用——清空放行规则（默认策略仍为 DROP，所有转发被丢弃）：

```bash
docker compose exec firewall iptables -F FORWARD
# 再 curl http://localhost:9004/api/ip → 超时/无响应
# 恢复：docker compose restart firewall（init.sh 会重新配置全部规则）
```

## 生产中怎么办？

真实世界里"防火墙/NAT 设备丢源 IP"是经典问题，常见解法：

| 方案 | 说明 |
|------|------|
| 防火墙只做 DNAT、不做 SNAT | 配合回程路由（让回包也经过防火墙），源 IP 可保留 |
| 中间设备支持 PROXY Protocol | 防火墙/LB 在转发时也注入 PROXY 头（HAProxy、AWS NLB、Cloudflare 均支持） |
| 应用层传递 | 最前面的可信代理把真实 IP 写入 HTTP 头（如 Cloudflare 的 `CF-Connecting-IP`） |

## 下一步

→ [Step 5：HTTPS —— Nginx 终止 TLS](../step5-https-nginx/README.md)
