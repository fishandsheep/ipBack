# ipBack

**自托管的「我的 IP」服务，附带完整代理链路取证。**

```bash
docker compose up -d --build     # 不需要本地装 Java/Maven —— 构建在容器内完成
curl http://localhost:8080/ip    # 172.18.0.1
```

与 icanhazip / ifconfig.me / ipify 这类「只报一个 IP」的服务不同，ipBack 回答的是排障时真正的问题：

> **我的 IP 是什么？它经过了哪些跳？这个结果可信吗？**

- `GET /ip` —— 纯文本一行 IP，脚本即取即用（icanhazip 风格）
- `GET /api/ip` —— JSON 完整报告：**逐跳链路**、**判定依据**、**伪造检测**
- `GET /` —— 浏览器打开是双语页面（跟随 Accept-Language），curl 打开自动变纯文本

同时，本仓库用 6 个循序渐进的 Docker Compose 实验，把「多层代理架构下客户端真实 IP 如何透传到后端」拆开讲清楚 —— 这是它作为教学项目的另一半身份。

## 30 秒看懂核心价值

```bash
$ curl -s -H "X-Forwarded-For: 6.6.6.6" http://localhost:8080/api/ip | python3 -m json.tool
{
    "ip": "172.18.0.1",                        # 伪造被忽略，真实来源
    "ipSource": "RemoteAddr (peer ... is not a trusted proxy; its X-Forwarded-For was ignored)",
    "clientSuppliedForwardedFor": true,         # ← 有人试图伪造 XFF，已被识别并丢弃
    "notes": ["X-Forwarded-For has 1 entry not vouched for by a trusted proxy..."],
    ...
}
```

客户端可伪造 `X-Forwarded-For` 是所有 IP 服务的经典陷阱。ipBack 用**可信代理链回溯**算法：从 RemoteAddr 出发、沿 XFF 从右往左走，只采信「你声明信任的代理」追加的条目，遇到第一个不可信地址即客户端。伪造值永远不会被采信，且会被明确标记出来。

## API

| 端点 | 内容协商 | 用途 |
|------|----------|------|
| `GET /ip` | 恒为纯文本 | 脚本：`myip=$(curl -s host/ip)` |
| `GET /` | 浏览器→HTML 页面；curl→纯文本；JSON 客户端→JSON | 人类与脚本共用入口 |
| `GET /api/ip` | 恒为 JSON | 排障与链路取证 |

`GET /api/ip` 报告字段：

```json
{
  "ip": "203.0.113.7",
  "ipSource": "X-Forwarded-For (via 1 trusted proxy)",
  "servedBy": "app1",
  "remoteAddr": "172.22.0.100",
  "clientSuppliedForwardedFor": false,
  "hops": [
    { "ip": "172.22.0.100", "trusted": true,  "via": "RemoteAddr" },
    { "ip": "203.0.113.7",  "trusted": false, "via": "X-Forwarded-For" }
  ],
  "notes": [],
  "trustedProxies": "172.22.0.100,172.22.0.101",
  "headers": { "X-Forwarded-For": "...", "X-Real-IP": "...", "X-Forwarded-Proto": "..." }
}
```

| 字段 | 含义 |
|------|------|
| `ip` | 解析出的客户端真实 IP（**判定结论**） |
| `ipSource` | 判定依据：这个 IP 是怎么得出来的 |
| `hops` | 从服务向外的逐跳链路：hop0 = TCP 对端，之后逐条回溯 XFF；`trusted` = 是否在你声明的信任网段内 |
| `clientSuppliedForwardedFor` | XFF 中存在客户端注入、未被可信代理背书的条目（**伪造尝试的信号**） |
| `servedBy` | 实际响应的实例（`APP_NAME`），观察负载均衡轮询 |
| `remoteAddr` | TCP 层对端地址（上一跳代理） |
| `headers` | 常见代理头原始回显（教学对比用） |

## 配置

| 环境变量 | 默认 | 说明 |
|----------|------|------|
| `APP_NAME` | `unknown` | 实例名，负载均衡观察用 |
| `TRUSTED_PROXIES` | `none` | 信任的代理网段，三种写法见下 |
| `RATE_LIMIT_PER_MINUTE` | `120` | 每客户端 IP 每分钟上限（超限返回 429 + `Retry-After`），`0` 关闭 |

`TRUSTED_PROXIES` 取值：

- **`none`**（默认，最安全）—— 不信任任何代理，RemoteAddr 即客户端；XFF 一律忽略。直接部署、没有前置代理时的正确选择。
- **CIDR 列表**（生产推荐）—— 如 `TRUSTED_PROXIES=172.18.0.5` 或 `10.0.0.8,172.16.0.0/12`。精确列出**写 XFF 头的那一跳**（通常是你的 Nginx/LB）。客户端伪造的 XFF 会被正确丢弃。
- **`private`** —— 信任全部私网/回环地址。内网与实验快速起步的便利值；注意其弱点见下。

### 安全模型（必读）

`private` 模式的已知弱点：**如果真实客户端本身也在私网里**（Docker 网关、公司内网直连），客户端伪造的 XFF 会与真实地址一起被回溯越过，导致采信伪造值。步骤 2 的 README 有可复现实验。生产环境请始终用显式 CIDR 列出你的代理。

一个诚实的边界说明：若 XFF 中途出现无法解析的条目（链路背书在此截断），`ip` 会报告**最后一个可验证跳**（通常是你的代理）并在 `notes` 里说明——不会编造一个无法验证的地址；纯文本 `/ip` 不携带诊断信息，排障请用 `/api/ip`。

其他安全设计：所有插值经严格 HTML 转义（CSP `default-src 'none'`，无内联脚本/样式）、`X-Content-Type-Options: nosniff`、`X-Frame-Options: DENY`、`Referrer-Policy: no-referrer`、容器以非 root 运行、错误响应不泄露内部细节、IP 解析不触发 DNS（无 SSRF 面）。

## 学习路径（6 步实验）

每步一个目录、一套 compose，端口互不冲突，可**同时运行对比**。网络网段固定（172.20–172.25.0.0/16），示例输出可复现。

| 步骤 | 目录 | 链路 | 端口 | 新增概念 |
|------|------|------|------|----------|
| 1 | [steps/step1-direct](steps/step1-direct/README.md) | 浏览器 → App | 8081 / 8082 | 基线：无代理时 IP 长什么样 |
| 2 | [steps/step2-nginx](steps/step2-nginx/README.md) | 浏览器 → Nginx → App | 9002 | 七层反代、`X-Real-IP` / `X-Forwarded-For`、**XFF 伪造实验** |
| 3 | [steps/step3-haproxy-nginx](steps/step3-haproxy-nginx/README.md) | 浏览器 → HAProxy → Nginx → App | 9003 | 四层负载均衡、PROXY Protocol |
| 4 | [steps/step4-firewall](steps/step4-firewall/README.md) | 浏览器 → 防火墙 → HAProxy → Nginx → App | 9004 | iptables NAT、SNAT 丢源 IP 的坑、自愈防火墙 |
| 5 | [steps/step5-https-nginx](steps/step5-https-nginx/README.md) | 浏览器 ═HTTPS══► Nginx → App | 9443 | TLS 终止 |
| 6 | [steps/step6-https-haproxy-nginx](steps/step6-https-haproxy-nginx/README.md) | 浏览器 ═HTTPS══► HAProxy ═► Nginx → App | 9444 | 四层透传 TLS + PROXY Protocol |

```bash
cd steps/step2-nginx
docker compose up -d --build    # 首次即可，无需 mvn 预打包
curl http://localhost:9002/api/ip
```

HTTPS 步骤（5、6）需先生成自签名证书：

```bash
./steps/tls/gen-cert.sh
```

## 一图总览

```
Step 1  浏览器 ──────────────────────────────────► App            基线：RemoteAddr 即客户端
Step 2  浏览器 ──► Nginx ────────────────────────► App            HTTP 头传 IP（追加 XFF）
Step 3  浏览器 ──► HAProxy ──► Nginx ────────────► App            PROXY Protocol（覆写 XFF）
Step 4  浏览器 ──► 防火墙 ──► HAProxy ──► Nginx ─► App            NAT 丢源 IP 的坑
Step 5  浏览器 ══HTTPS══► Nginx ─────────────────► App            TLS 终止
Step 6  浏览器 ══HTTPS══► HAProxy ═► Nginx ─────► App            四层透传 + TLS + PROXY
```

## IP 透传三种手段（核心知识）

| 手段 | 谁写入 | 谁能读到 | 失效条件 |
|------|--------|----------|----------|
| TCP 源地址 | 内核 | 下一跳 | 遇到任何 NAT / 代理即被改写 |
| PROXY Protocol | 四层代理（HAProxy 等） | 下一跳 | 写入方上游已被 SNAT（见 Step 4） |
| `X-Forwarded-For` | 七层代理（Nginx） | 后端应用 | **客户端可伪造** —— 只有可信链路上的值才能信 |

XFF 两种写法的安全性差异（Step 2 vs Step 3 的可复现对比）：

- **追加式**（`$proxy_add_x_forwarded_for`）：客户端伪造值保留在 XFF 里向后传递，由 App 的信任模型负责识别（`clientSuppliedForwardedFor` 标记）
- **覆写式**（`X-Forwarded-For $proxy_protocol_addr`）：代理直接丢弃客户端自报的 XFF，写入自己验证过的真实地址 —— 伪造在代理层就被消灭

## 对比同类

| 能力 | icanhazip / ipify | httpbin `/ip` | 自托管 echoip | **ipBack** |
|------|-------------------|---------------|---------------|-----------|
| 返回客户端 IP | ✓ | ✓ | ✓ | ✓ |
| 可自托管 | ✗ | ✗ | ✓ | ✓ |
| 逐跳链路取证 | ✗ | ✗ | ✗ | ✓ `hops` |
| 伪造检测 | ✗ | ✗ | ✗ | ✓ `clientSuppliedForwardedFor` |
| 判定依据透明 | ✗ | ✗ | ✗ | ✓ `ipSource` |
| 可信代理模型 | ✗ | ✗ | ✗ | ✓ 3 档 |
| 双语 Web 页面 | 单语 | ✗ | 单语 | ✓ zh/en |
| 限流 / 安全头 | CF 代理侧 | 网关侧 | 部分 | ✓ 内置 |
| 代理链教学实验 | ✗ | ✗ | ✗ | ✓ 6 步 |

## 技术栈

- **Java 17** + **Spring Boot 3.5**（无数据库、无状态、优雅停机、响应压缩）
- **ipaddress 库**（IPv4/IPv6/CIDR 严格解析：拒绝 3 段 IPv4、前导零、区间、zone）
- **HAProxy 2.8**（TCP 四层，`send-proxy`）、**Nginx**（七层/TLS，PROXY Protocol 还原真实 IP）
- **iptables**（Alpine 容器，DNAT + MASQUERADE + 自愈规则守护）
- **Docker 多阶段构建**：无需本地预打包 jar，运行层非 root、无 curl（busybox wget 探活）
- **102 个测试**：解析器全场景（伪造/IPv6/畸形输入）、限流、过滤器、MockMvc、真实 Tomcat 端到端

## 开发

```bash
mvn test          # 全量测试
mvn spring-boot:run   # 本地运行（:8081）
```

English documentation: [README.en.md](README.en.md)
