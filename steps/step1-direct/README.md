# Step 1：浏览器直接调用后端服务

没有任何代理，浏览器直连 Spring Boot 应用。这是所有后续步骤的**基线（baseline）**。

## 架构

```
浏览器 ──HTTP──► app1 :8081 ─┐
                              ├─ 返回客户端看到的 IP 信息
浏览器 ──HTTP──► app2 :8082 ─┘
```

## 启动

```bash
# 仓库根目录先打包（只需一次，后续步骤复用镜像）
mvn clean package -DskipTests

cd steps/step1-direct
docker compose up -d --build
```

> Spring Boot 启动约需 10 秒；`docker compose ps` 显示 `healthy` 即就绪。

## 测试

```bash
curl http://localhost:8081/api/ip
curl http://localhost:8082/api/ip
```

## 预期结果

```json
{
  "Served-By": "app1",
  "X-Forwarded-For": "",
  "X-Real-IP": "",
  "Proxy-Client-IP": "",
  "WL-Proxy-Client-IP": "",
  "RemoteAddr": "172.20.0.1"
}
```

> 各 step 是独立的 compose 项目，Docker 会分配不同的网段（172.20~172.25.0.x），
> **关注字段的相对关系**而非具体 IP。

## 观察点

| 字段 | 值 | 含义 |
|------|------|------|
| `Served-By` | `app1` / `app2` | 响应该请求的实例，两个端口各自固定 |
| `X-Forwarded-For` / `X-Real-IP` | 空 | **没有代理时这些头根本不存在**，应用无法从头里拿到 IP |
| `RemoteAddr` | `172.18.0.1` | TCP 层连接来源 = Docker 网桥的网关地址 |

### 为什么 `RemoteAddr` 是 `172.18.0.1` 而不是 `127.0.0.1`？

在本机 `curl localhost:8081` 时，Docker 端口映射（userland-proxy / DNAT）代替你连进了容器，
容器看到的 TCP 源地址是网桥网关 `172.x.0.1`——这本身就是"中间盒改写源地址"的第一个例子。

**实验：拿另一台设备（如手机，同一局域网）访问 `http://<你的电脑IP>:8081/api/ip`**，
此时 Docker 只做 DNAT 不改源地址，`RemoteAddr` 会显示那台设备的真实 IP。

## 核心结论

- 没有代理时，应用只能靠 TCP 层的 `RemoteAddr` 判断客户端 IP；
- 一旦中间出现任何代理/NAT（连 Docker 端口映射都算），`RemoteAddr` 就不再是真实客户端；
- 后续步骤将一层层加代理，观察 `RemoteAddr` 如何失真、又如何靠 HTTP 头与 PROXY Protocol 找回真实 IP。

## 下一步

→ [Step 2：浏览器通过 Nginx 调用后端服务](../step2-nginx/README.md)
