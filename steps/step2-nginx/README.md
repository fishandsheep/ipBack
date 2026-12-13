# Step 2：浏览器通过 Nginx 调用后端服务

Nginx 作为**七层（HTTP）反向代理**加入。它终止 HTTP 请求，再以自己的身份新建到后端的连接。

## 架构

```
                              ┌─► app1 :8081
浏览器 ──HTTP──► Nginx :8080 ─┤    (upstream 轮询)
                              └─► app2 :8081
```

## 启动

```bash
cd steps/step2-nginx
docker compose up -d --build
```

> 由于 healthcheck 级联等待（见下方「冷启动陷阱」），完全就绪约需 20~30 秒。
> `docker compose ps` 中所有服务显示 `healthy` 即就绪。

## 测试

```bash
curl http://localhost:9002/api/ip
# 多执行几次，观察 Served-By 轮询
```

## 预期结果

```json
{
  "Served-By": "app1",
  "X-Forwarded-For": "172.21.0.1",
  "X-Real-IP": "172.21.0.1",
  "Proxy-Client-IP": "",
  "WL-Proxy-Client-IP": "",
  "RemoteAddr": "172.21.0.4"
}
```

> IP 为实测示例值；每个 step 是独立的 compose 项目，网段各不相同，
> **关注字段的相对关系**而非具体 IP。

## 观察点

| 字段 | 值 | 含义 |
|------|------|------|
| `Served-By` | `app1` / `app2` 交替 | Nginx upstream 轮询，请求被分发 |
| `X-Real-IP` | `172.18.0.1` | Nginx 把**它看到的客户端**（= 网桥网关）写进了头 |
| `X-Forwarded-For` | `172.18.0.1` | 同上；标准做法用 `$proxy_add_x_forwarded_for` 追加 |
| `RemoteAddr` | `172.18.0.3` | **已失真**：TCP 层源地址变成了 Nginx 容器的 IP |

## 本步要点

1. **`RemoteAddr` 彻底不可用了**——后端 TCP 连接的对端是 Nginx 容器，不是浏览器。
2. 真实客户端 IP 从此只能靠 HTTP 头传递：
   - `X-Real-IP`：Nginx 主动写入它看到的客户端地址；
   - `X-Forwarded-For`：标准代理链头，`$proxy_add_x_forwarded_for` 会在已有值后追加，形成 `客户端, 代理1, 代理2...` 链。
3. **实验**：伪造头试试——`curl -H "X-Real-IP: 1.2.3.4" http://localhost:9002/api/ip`，
   后端会显示 `1.2.3.4`。这说明**头是可以被客户端伪造的**，只有可信代理写入的头才能信。

4. **排障工具**：`nginx.conf` 里的 `log_format upstreamlog` 会把每个请求实际选中的
   upstream 地址打进日志——`docker compose logs nginx` 即可看到 Nginx 的转发决策。

## 两个真实的坑：为什么 compose 里有 healthcheck、nginx.conf 里有 zone？（进阶）

**坑 1：启动顺序。** Nginx 秒级就绪，Spring Boot 需要数秒。若不加以约束，Nginx 启动后立刻把
请求转发给尚未就绪的 App：用户看到 502，且 `connection refused` 会触发 Nginx 的隐式失败
惩罚（upstream 默认 `max_fails=1, fail_timeout=10s`，被判定失败的实例会被降权一段时间）。
compose 里的防护：

```yaml
healthcheck:            # App 就绪的判定标准
  test: ["CMD", "curl", "-fs", "http://localhost:8081/api/ip"]
depends_on:
  app1:
    condition: service_healthy   # 等 App 健康后才启动 Nginx
```

**坑 2：多 worker 的轮询状态分裂（本步实测主因）。** Nginx 默认 `worker_processes auto`，
本机起了 15 个 worker；**每个 worker 各持一份独立的轮询计数**。顺序的短序列请求恰好都由
"从未选过 app2 的 worker"处理，表现为：curl 十几二十次全部落在 app1，轮询"失效"。
（实测：加了 healthcheck 之后依然全打 app1——坑 1 和坑 2 是两个独立问题。）
nginx.conf 里的防护：

```nginx
upstream backend {
    zone backend-zone 64k;   # 轮询状态放进共享内存，所有 worker 共用一份
    server app1:8081;
    server app2:8081;
}
```

加上 `zone` 之后，从第一个请求起就是严格的 app1/app2 交替。
这两个坑在生产环境同样成立，是负载均衡的标准配置项。

## 思考

Nginx 能拿到正确的客户端 IP，是因为它就是距离客户端最近的一跳。
下一步在 Nginx 前面再加一层 HAProxy（四层），看 TCP 源地址如何再次被改写。

## 下一步

→ [Step 3：浏览器通过 HAProxy + Nginx 调用后端服务](../step3-haproxy-nginx/README.md)
