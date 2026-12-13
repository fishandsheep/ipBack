# Step 2：浏览器通过 Nginx 调用后端服务

Nginx 作为**七层（HTTP）反向代理**加入：它终止 HTTP 请求，再以自己的身份新建到后端的连接。
从这一步起 `remoteAddr` 彻底失真，真实 IP 只能靠 HTTP 头传递——而头客户端自己也能写，
于是引出全系列的核心问题：**头里的值到底可不可信？**

## 架构

```
                               ┌─► app1 :8081
浏览器 ──HTTP──► Nginx :8080 ─┤    (upstream 轮询)
                               └─► app2 :8081
```

关键配置（`nginx.conf`，**追加式** XFF）：

```nginx
proxy_set_header X-Real-IP $remote_addr;                       # 写入 Nginx 看到的 TCP 源地址
proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;   # 在客户端自报值后面追加
```

## 启动

```bash
cd steps/step2-nginx
docker compose up -d --build
```

> 无需本地 Java/Maven；首次构建下载依赖较慢，之后命中缓存。
> healthcheck 级联等待约 20~30 秒，`docker compose ps` 全部 `healthy` 即就绪。

## 测试

```bash
curl http://localhost:9002/api/ip
# 多执行几次，观察 servedBy 在 app1/app2 间严格交替
```

## 预期结果

网络固定 172.21.0.0/16、Nginx 固定 IP `172.21.0.100`（App 信任的唯一代理）：

```json
{
  "ip": "172.21.0.1",
  "ipSource": "X-Forwarded-For (via 1 trusted proxy)",
  "servedBy": "app1",
  "remoteAddr": "172.21.0.100",
  "clientSuppliedForwardedFor": false,
  "hops": [
    { "ip": "172.21.0.100", "trusted": true,  "via": "RemoteAddr" },
    { "ip": "172.21.0.1",   "trusted": false, "via": "X-Forwarded-For" }
  ],
  "notes": [],
  "trustedProxies": "172.21.0.100",
  "headers": {
    "X-Forwarded-For": "172.21.0.1",
    "X-Real-IP": "172.21.0.1"
  }
}
```

> `headers` 完整回显六个常见代理头，未列出的（X-Forwarded-Proto / Forwarded /
> Proxy-Client-IP / WL-Proxy-Client-IP）均为空串。
> 真实公网客户端（如 203.0.113.7）访问时：`ip = 203.0.113.7`，
> `hops = [{172.21.0.100, true}, {203.0.113.7, false}]`。

## 观察点

| 字段 | 值 | 含义 |
|------|------|------|
| `remoteAddr` | `172.21.0.100` | **已失真**：TCP 对端是 Nginx 容器，不是浏览器 |
| `ip` | `172.21.0.1` | Nginx 写入 XFF 的"它看到的客户端" = 网桥网关 |
| `hops` | 2 跳 | hop0 = Nginx（可信），hop1 不可信 → 就是客户端 |
| `servedBy` | `app1` / `app2` 交替 | Nginx upstream 轮询 |

## 试试伪造 XFF

```bash
curl -H "X-Forwarded-For: 6.6.6.6" http://localhost:9002/api/ip
```

关注字段（其余与正常请求一致）：

```json
{
  "ip": "172.21.0.1",
  "ipSource": "X-Forwarded-For (via 1 trusted proxy)",
  "clientSuppliedForwardedFor": true,
  "notes": [
    "X-Forwarded-For has 1 entry not vouched for by a trusted proxy (client-injectable), ignored"
  ],
  "headers": { "X-Forwarded-For": "6.6.6.6, 172.21.0.1" }
}
```

- **伪造没有得逞**：`ip` 依然是 `172.21.0.1`。App 只采信可信代理（172.21.0.100）追加的
  条目；客户端自报的 `6.6.6.6` 位于 XFF 左侧，回溯时永远不会被走到。
- **但伪造被保留了下来**：追加式写法把客户端自报值原样留在 XFF 里
  （`"6.6.6.6, 172.21.0.1"`），由 App 的信任模型识别并标记。这是**标记式**防御——
  证据保全、判定不受影响。对照 Step 3 的**覆写式**：伪造在代理层就被消灭，App 根本看不到。

**对照实验（根 README「安全模型」的复现）**：把 compose 里两处
`TRUSTED_PROXIES=172.21.0.100` 临时改成 `private` 并 `docker compose up -d`，再发同样的
伪造请求——这次 `ip` 会变成 `6.6.6.6`，且 `clientSuppliedForwardedFor` 为 `false`：
客户端（网关 172.21.0.1）本身在私网里，被当作可信代理回溯越过了，伪造值被整条采信。
这就是生产环境要用显式 CIDR 列出代理、而应用默认 `none` 的原因。（改回后 recreate 即恢复。）

## 两个真实的坑：为什么 compose 里有 healthcheck、nginx.conf 里有 zone？（进阶）

**坑 1：冷启动陷阱（healthcheck 级联）。** Nginx 秒级就绪，Spring Boot 需要数秒。若不加以
约束，Nginx 启动后立刻把请求转发给尚未就绪的 App：用户看到 502，且 `connection refused`
会触发 Nginx 的隐式失败惩罚（upstream 默认 `max_fails=1, fail_timeout=10s`，被判定失败的
实例会被降权一段时间）。compose 里的防护（App 镜像里没有 curl，探活用 busybox 自带 wget）：

```yaml
healthcheck:            # App 就绪的判定标准
  test: ["CMD", "wget", "-q", "-O", "/dev/null", "http://127.0.0.1:8081/healthz"]
depends_on:
  app1:
    condition: service_healthy   # 等 App 健康后才启动 Nginx
```

**坑 2：多 worker 的轮询状态分裂。** Nginx 默认 `worker_processes auto`，本机可能起十几个
worker，**每个 worker 各持一份独立的轮询计数**。顺序的短序列请求恰好都由"从未选过 app2
的 worker"处理，表现为：curl 十几二十次全部落在 app1，轮询"失效"。（实测：加了
healthcheck 之后依然全打 app1——坑 1 和坑 2 是两个独立问题。）防护：

```nginx
upstream backend {
    zone backend-zone 64k;   # 轮询状态放进共享内存，所有 worker 共用一份
    server app1:8081;
    server app2:8081;
}
```

加上 `zone` 之后，从第一个请求起就是严格的 app1/app2 交替。这两个坑在生产环境同样成立，
是负载均衡的标准配置项。另：`log_format upstreamlog` 把每个请求实际选中的 upstream 打进
日志，`docker compose logs nginx` 即可看到 Nginx 的转发决策。

## 下一步

→ [Step 3：浏览器通过 HAProxy + Nginx 调用后端服务](../step3-haproxy-nginx/README.md)
