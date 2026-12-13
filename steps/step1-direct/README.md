# Step 1：浏览器直接调用后端服务

没有任何代理，浏览器直连 Spring Boot 应用——这是所有后续步骤的**基线（baseline）**。
本步 compose 显式设置 `TRUSTED_PROXIES=none`：不信任任何代理，判定只认 TCP 层来源，
XFF 一律忽略（应用默认值也是 `none`，最安全）。

## 架构

```
浏览器 ──HTTP──► app1 :8081 ─┐
                              ├─ 返回客户端 IP 判定报告
浏览器 ──HTTP──► app2 :8082 ─┘
```

## 启动

```bash
cd steps/step1-direct
docker compose up -d --build
```

> 无需本地安装 Java/Maven——多阶段 Dockerfile 在容器内完成构建。
> 首次构建要下载依赖（约几分钟），之后命中缓存、秒级完成，后续步骤复用同一镜像。
> Spring Boot 启动约 10 秒，`docker compose ps` 全部 `healthy` 即就绪。

## 测试

```bash
curl http://localhost:8081/api/ip
curl http://localhost:8082/api/ip
```

## 预期结果

网络固定 172.20.0.0/16，网关恒为 `172.20.0.1`，以下输出可复现：

```json
{
  "ip": "172.20.0.1",
  "ipSource": "RemoteAddr (direct connection)",
  "servedBy": "app1",
  "remoteAddr": "172.20.0.1",
  "clientSuppliedForwardedFor": false,
  "hops": [
    { "ip": "172.20.0.1", "trusted": false, "via": "RemoteAddr" }
  ],
  "notes": [],
  "trustedProxies": "none",
  "headers": {
    "X-Forwarded-For": "",
    "X-Real-IP": "",
    "X-Forwarded-Proto": ""
  }
}
```

> `headers` 完整回显六个常见代理头，未列出的 Forwarded / Proxy-Client-IP /
> WL-Proxy-Client-IP 也均为空串。换 8082 端口请求：`servedBy` 变为 `app2`
> （两个端口各自固定映射一个实例，不是负载均衡），其余字段不变。

## 观察点

| 字段 | 值 | 含义 |
|------|------|------|
| `ip` / `remoteAddr` | `172.20.0.1` | 没有代理时两者相等：TCP 对端就是"客户端" |
| `hops` | 仅 1 跳，`trusted: false` | 链路只有一跳，且不在任何信任网段内 |
| `ipSource` | `RemoteAddr (direct connection)` | 判定依据：直连，直接采信 TCP 来源 |
| `headers` 里的代理头 | 全部空串 | **没有代理时这些头根本不存在**，应用无法从头里拿到 IP |

### 为什么 `ip` 是 `172.20.0.1` 而不是 `127.0.0.1`？

在本机 `curl localhost:8081` 时，Docker 端口映射（userland-proxy / DNAT）代替你连进容器，
容器看到的 TCP 源地址是网桥网关 `172.20.0.1`——这本身就是"中间盒改写源地址"的第一个例子。

**实验：拿另一台设备（如手机，同一局域网）访问 `http://<你的电脑IP>:8081/api/ip`**。
此时 Docker 只做 DNAT 不改源地址，`ip` 与 `remoteAddr` 会显示那台设备的真实地址（如 `192.168.x.x`）。

## 试试伪造 XFF

```bash
curl -H "X-Forwarded-For: 6.6.6.6" http://localhost:8081/api/ip
```

关注字段（其余与正常请求一致）：

```json
{
  "ip": "172.20.0.1",
  "ipSource": "RemoteAddr (peer 172.20.0.1 is not a trusted proxy; its X-Forwarded-For was ignored)",
  "clientSuppliedForwardedFor": true,
  "notes": [
    "X-Forwarded-For has 1 entry not vouched for by a trusted proxy (client-injectable), ignored"
  ],
  "headers": { "X-Forwarded-For": "6.6.6.6" }
}
```

`TRUSTED_PROXIES=none` 下，对端不可能是可信代理，XFF 写什么都会**整体忽略**：
伪造值留在 `headers` 回显里作证据，但绝不影响 `ip` 判定。
换成公网客户端（如 203.0.113.7）伪造同样的头，结果一样：`ip` 仍是 `203.0.113.7`，伪造被标记。

## 本步结论

- 没有代理时，应用只能靠 TCP 层的 `remoteAddr` 判断客户端 IP；
- 一旦中间出现任何代理/NAT（连 Docker 端口映射都算），`remoteAddr` 就不再是真实客户端；
- XFF 是客户端自己声明、想写什么写什么的头——只有可信代理写入的才可信；
- 后续步骤将一层层加代理，观察 `remoteAddr` 如何失真、又如何靠 HTTP 头与 PROXY Protocol 找回真实 IP。

## 下一步

→ [Step 2：浏览器通过 Nginx 调用后端服务](../step2-nginx/README.md)
