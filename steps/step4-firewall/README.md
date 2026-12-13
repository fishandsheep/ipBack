# Step 4：HAProxy + Nginx 前面有防火墙

在 HAProxy 前面插入一台**防火墙**（Alpine + iptables 容器）。它做三件事：
**DNAT**（把 9000 端口的流量转给 HAProxy）、**SNAT/MASQUERADE**（把源地址改写成自己）、
**FORWARD 过滤**（默认 DROP，只放行 9000 相关与已建立的连接）。

SNAT 正是绝大多数防火墙/NAT 设备的默认行为，也正是它，让整条 IP 透传链路"断"在了防火墙这一跳。

## 架构

```
                         ┌─► Nginx1 :8080 ─┐
浏览器 ──► 防火墙 ──► HAProxy ─┤                 ├─► app1 / app2
           :9000     :9000      └─► Nginx2 :8080 ─┘
             │         │
             │         └─ send-proxy（注入"HAProxy 看到的源 IP"）
             └─ DNAT + MASQUERADE（源 IP 被改写成防火墙自己！）
```

## 启动

```bash
cd steps/step4-firewall
docker compose up -d --build
```

> 无需本地 Java/Maven；首次构建下载依赖较慢，之后命中缓存。防火墙容器需要 `NET_ADMIN`
> 权限和 `ip_forward`（已在 compose 里声明）。级联等待约需 30~40 秒。

## 可靠性设计（compose 里的三处机关）

1. **HAProxy 自检端口 8999**：`haproxy.cfg` 里第二个 frontend
   `bind 127.0.0.1:8999` 直接返回 `200 ok`。容器 healthcheck 走它——防火墙需要
   health-gated 启动（`depends_on: condition: service_healthy`），独立端口探活
   避免穿透全链路的探活流量干扰教学观察。
2. **防火墙自身的 healthcheck**：grep nat 表 PREROUTING 里有没有 9000 规则——
   证明 `init.sh` 已跑完、规则真的在表里，而不是"容器活着但规则还没建好"。
3. **守护循环（自愈）**：`init.sh` 用幂等函数应用规则后，进入每 3 秒一轮的守护循环，
   重新解析 haproxy 的容器 IP，发现变化就重建 DNAT/FORWARD 规则。haproxy 容器重启后
   Docker 常会分配新 IP，旧规则还指向旧 IP，流量直接黑洞——守护循环出现之前，
   重启 haproxy 就意味着必须手动 `docker compose restart firewall`。

自愈效果（实测日志）：

```
[firewall] 检测到 haproxy IP 变化：172.23.0.6 -> 172.23.0.5，重建规则
[firewall] 规则就绪：9000 -> 172.23.0.5:9000 (DNAT + MASQUERADE)
```

想亲手验证：`docker compose restart haproxy`，随后 `docker compose logs -f firewall`
能看到上面两行，期间流量不中断。（firewall/haproxy 的 IP 由 DHCP 分配，实例值以实际为准。）

## 测试

```bash
curl http://localhost:9004/api/ip
```

## 预期结果

网络固定 172.23.0.0/16，两台 Nginx 固定 IP `.100` / `.101`；防火墙 IP 由 DHCP 分配
（实测一例为 `172.23.0.5`，实例值以实际为准）：

```json
{
  "ip": "172.23.0.5",
  "ipSource": "X-Forwarded-For (via 1 trusted proxy)",
  "servedBy": "app1",
  "remoteAddr": "172.23.0.100",
  "clientSuppliedForwardedFor": false,
  "hops": [
    { "ip": "172.23.0.100", "trusted": true,  "via": "RemoteAddr" },
    { "ip": "172.23.0.5",   "trusted": false, "via": "X-Forwarded-For" }
  ],
  "notes": [],
  "trustedProxies": "172.23.0.100,172.23.0.101",
  "headers": {
    "X-Forwarded-For": "172.23.0.5",
    "X-Real-IP": "172.23.0.5"
  }
}
```

> 注意：`ip` **不是**真实客户端（网桥网关 `172.23.0.1`）——它已经找不回来了（见下）。

## 观察点（与 Step 3 对比！）

| 字段 | Step 3（无防火墙） | Step 4（有防火墙） | 说明 |
|------|------|------|------|
| `ip` / `headers.X-Real-IP` | `172.22.0.1`（网关） | **防火墙容器 IP** | PROXY Protocol 依然在工作，但传的已是防火墙的 IP |
| `remoteAddr` | Nginx 容器 IP | Nginx 容器 IP | 不受影响，本来就是代理地址 |

进一步取证——Nginx 的诊断日志里 `$proxy_protocol_addr` 同样是防火墙 IP：

```
docker compose logs nginx1
172.23.0.5 -> 172.23.0.2:8081 [..] "GET /api/ip HTTP/1.1" 200
```

**关键结论：PROXY Protocol 只能传递"HAProxy 自己看到的源 IP"。**
防火墙 SNAT 改写源地址发生在 HAProxy 之前，所以真实客户端 IP 在进入 HAProxy 时就已经丢了——
四层的 PROXY Protocol、七层的 X-Forwarded-For 都救不回来。

## 试试伪造 XFF

```bash
curl -H "X-Forwarded-For: 6.6.6.6" http://localhost:9004/api/ip
```

结果与正常请求**完全一致**（`ip` 仍是防火墙 IP、`clientSuppliedForwardedFor: false`、
`headers.X-Forwarded-For` 只剩防火墙 IP）。客户端自报的 XFF 穿过了防火墙和 HAProxy
（四层设备不动 HTTP 内容），最终被 Nginx 的**覆写**消灭——同 Step 3 的防御语义。

## 查看防火墙规则与破坏性实验

```bash
docker compose exec firewall iptables -t nat -nL --line-numbers   # DNAT to:...:9000 + MASQUERADE
docker compose exec firewall iptables -nL FORWARD                 # 默认 DROP，仅放行 9000 相关

# 体验过滤作用：清空放行规则 → 再 curl http://localhost:9004/api/ip 超时/无响应
docker compose exec firewall iptables -F FORWARD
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
