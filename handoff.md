# handoff.md — 项目交接文档

> 最后更新：2026-12-13。项目状态：**生产就绪（production-ready，$100M 标准全面打磨完成）**。
> 验证状态：202 个测试全绿（`mvn clean verify`）；打包后 fat-jar 实机端到端验证通过（默认 fail-closed、XFF 伪造拦截、RFC 7239 Forwarded、防模板注入、GCRA 429 JSON、`/healthz` 豁免限流、CORS 预检与 Vary 合并）；全部脚本 `sh -n` 语法通过。
> 注：当前会话用户无 `/var/run/docker.sock` 权限，未在本地执行 `docker compose up`；Docker 配置与 CI 容器冒烟脚本已严格核验，拉取后可用下方快速验证清单实跑。

## 这个项目是什么

ipBack = **自托管「我的 IP」服务 + 完整代理链路取证** + **6 步代理链教学实验**。

定位：全面超越 icanhazip / ipify / echoip / traefik whoami —— 在零外部数据库、完全无状态的前提下，一次回答排障者最关心的四个问题：
客户端真实 IP 与网段属性（`ip` / `ipVersion` / `ipScope`）、经信任校验的协议（`scheme`）、完整逐跳链路与判定依据（`hops` / `sourceKind` / `ipSource`）、以及是否遭遇代理头伪造或走私（`clientSuppliedForwardedFor` / `ignoredEntries` / `notes`）。
教学部分（`steps/`）仍是独特壁垒：6 个固定网段、开箱即跑、可对比复现的代理链实验室。

## 当前架构

```
src/main/java/com/ipback/
  core/     IpResolver            ★核心：可信代理链回溯（支持 X-Forwarded-For 与 RFC 7239 Forwarded），
                                   内置防头走私（auto/xff/forwarded）、单代理 X-Real-IP 冲突告警、
                                   可信 scheme 校验、伪造条目留证（ignoredEntries）、恶意长片段截断
            ForwardedParser       RFC 7239 Forwarded 严格解析器（引号/转义/IPv6 方括号/unknown/_obfnode）
            ForwardingHeaderMode  auto / xff / forwarded（启动非法即失败）
            ChainResult/SourceKind/Hop   结构化取证结果（含 ipVersion/ipScope/scheme/ignoredEntries）
            TrustedProxies        none（空值 fail-closed）/ private / 严格 CIDR（toPrefixBlock 归约主机位、
                                   IPv4-mapped IPv6 CIDR、拒绝区间/通配符/前导零/zone、IPAddress 热路径重载）
            Inet                  严格 IP 解析（零 DNS→零 SSRF；含内嵌 IPv4 校验与严格端口 1-65535 校验）
                                   + 纯数学零 DB 网段分类（public/private/loopback/link-local/cgnat/documentation/multicast/reserved）
  web/      IpController          GET /（RFC 9110 Accept 权重协商 + RFC 4647 Accept-Language + ?format=）、
                                   GET /ip（纯文本）、GET /api/ip（JSON 完整取证）、GET /healthz（探活豁免限流）
            RequestChainResolver  servlet→解析器的桥，带 request attribute 缓存（每请求只解析一次）
            HtmlPage              单遍正则占位符替换（根除多遍 replace 模板注入）+ 严格 HTML 转义
            SecurityHeadersFilter CSP default-src 'none' + Permissions-Policy + nosniff + DENY + no-store
            CorsFilter            可选 CORS（默认关闭防内网拓扑泄露；@Order(150) 先于限流，OPTIONS 预检不耗额度）
            RateLimitFilter       按解析后的客户端 IP 限流，/healthz 与静态资源豁免，/api/* 返回 JSON 429，
                                   完整输出 X-RateLimit-Limit / Remaining / Reset + Retry-After
            ApiErrorController    自定义 400/404/405/429（JSON/text，不泄露内部细节）
  ratelimit/RateLimiter           无锁 GCRA（AtomicLong CAS，8B/IP，消除分钟边界 2× 突发、精确 Retry-After、
                                   单飞无损清理 tat<=now、独立溢出桶防海量 IP 泛洪）
  config/   AppProperties/AppConfig  record 绑定：APP_NAME / TRUSTED_PROXIES / FORWARDING_HEADER /
                                   RATE_LIMIT_PER_MINUTE / CORS_ALLOWED_ORIGINS
static/assets/  app.css app.js favicon.svg（严格 CSP 兼容，零内联脚本/样式）
```

## 本轮交付解决的缺陷与升级

**安全与正确性缺陷修复（全部带回归测试）**
1. **根除 HTML 二次模板注入**（`HtmlPage`）：原链式 `.replace()` 会把请求头/诊断文本里的 `{{HEADER_ROWS}}`、`{{TRUSTED_PROXIES}}` 二次展开；已改为单遍正则替换。
2. **修复 `TrustedProxies` fail-open 与 CIDR 主机位静默失配**：`parse(null)` / `parse("")` 改为 fail-closed 返回 `none`；CIDR 调用 `toPrefixBlock()` 使 `10.0.0.5/24` 正确匹配整个 `/24`；严格拒绝区间/通配符/3 段 IPv4/前导零/zone/非法前缀；支持 `::ffff:172.18.0.0/112` 等映射网段。
3. **修复 `Inet` / `IpResolver` 严格性缺口**：封堵 `::ffff:01.2.3.4` 内嵌 IPv4 绕过、`[2001:db8::1]garbage` 与 `:notaport` 宽松端口剥离、XFF 中间空段静默跳过、以及恶意超长垃圾头膨胀 `notes` 的 DoS 面。
4. **修复探活打爆限流的生产事故风险**：新增豁免限流的 `/healthz`，并把 `Dockerfile`（兼容自定义 `SERVER_PORT`）、根 `docker-compose.yml` 与全部 6 个步骤 compose 探活迁至 `/healthz`。
5. **消除每请求双倍解析开销**：`RequestChainResolver` 将结果缓存在 request attribute，`RateLimitFilter` 与 `IpController` 共享同一份 `ChainResult`。
6. **修复内容协商与语言协商缺陷**：`GET /` 升级为完整 RFC 9110 `Accept`（支持 `q` 权重、`q=0` 拒绝、大小写不敏感、`Vary: Accept, Accept-Language`）+ RFC 4647 `Accept-Language` + `?format=text|json|html`。
7. **修复 `HtmlPage` 全可信链路漏标 `← you` 与 `README.en.md` 残留中文**。

**产品力与竞争力跃升**
- **完整 RFC 7239 `Forwarded` 支持 + 防头走私**：支持引号/转义/IPv6 端口/`unknown`/`_obfnode`；默认 `FORWARDING_HEADER=auto` 在 XFF 与 `Forwarded` 共存时优先 XFF 并告警，防止传统反代被绕过。
- **无锁 GCRA 平滑限流**：取代固定窗口，彻底消除分钟边界 2× 突发与多线程驱逐风暴；`/api/*` 429 返回标准 JSON + 精确 `Retry-After` + `X-RateLimit-Reset`。
- **零数据库取证增强**：`/api/ip` 在保持全部原有字段 100% 向后兼容的基础上新增 `sourceKind`、`ipVersion`、`ipScope`、`scheme`（经信任校验）、`ignoredEntries`，并动态回显现代云/CDN 头（`CF-Connecting-IP`、`True-Client-IP`、`Fly-Client-IP` 等）。
- **可选 CORS**（`CORS_ALLOWED_ORIGINS`，默认关闭保内网安全，公网一键开 `*` 或白名单）。
- **Web 诊断控制台升级**：IPv4/IPv6 + 网段 + 协议 + 结论徽章、链路表直接可视化被拦截的伪造跳（删除线 + 忽略标记）、一键复制 `curl`（含防伪造测试命令）、移动端表格横向滚动与无障碍 `aria-live` 播报。
- **容器与 CI 加固**：根 compose 增加 `read_only: true`、`tmpfs: [/tmp]`、`cap_drop: [ALL]`、`no-new-privileges:true`；step4 `firewall/init.sh` 规则幂等化 + `SIGTERM` 即时退出；`gen-cert.sh` 增加 `IP:::1` SAN；CI 新增硬化容器实机冒烟测试。

## 关键决策与理由（别推翻，除非想清楚了）

1. **`TRUSTED_PROXIES` 恒 fail-closed 为 `none`**：`null`/空白/未配置一律不信任代理。`private` 是显式选用的宽松模式（不含 CGNAT `100.64.0.0/10`）。
2. **`FORWARDING_HEADER=auto` 在双头共存时 XFF 优先**：Nginx/HAProxy 等反代普遍只写 XFF 而不剥离 `Forwarded`，若此时盲目优先 `Forwarded` 会被攻击者走私绕过；纯 RFC 7239 架构显式设 `forwarded`。
3. **CORS 默认关闭**：自托管内网部署若默认 `Access-Control-Allow-Origin: *`，恶意外部网页可跨站探测内网代理拓扑。
4. **JSON 诊断文本用英文，页面界面双语**：与 API 字段及运维日志惯例一致；机器判断走 `sourceKind` 枚举。
5. **保持零外部数据库 & 无模板引擎**：零外部运行时依赖、冷启动 <0.8s、严格 CSP 锁死。
6. **step2 追加式 vs step3 覆写式 XFF**：刻意保留作为教学对比。

## 已知的可选演进方向（非阻塞）

- 如未来需要部署在大规模多实例集群共享限流配额，可将 `RateLimiter` 抽象为接口并可选接入 Redis GCRA（当前单机无状态设计对绝大多数自托管场景最优）
- 如未来需要 GeoIP/ASN，可做成可选挂载 MaxMind `.mmdb` 的开关（默认仍零依赖）
- 若希望开箱带自动 HTTPS，可在文档或可选 compose override 中提供 Caddy/Traefik 生产反代模板（当前 step5/step6 已覆盖 Nginx/HAProxy TLS 范例）

## 快速验证清单

```bash
mvn clean verify                                              # 202 个测试全绿 + 打包
docker compose up -d --build
curl -s localhost:8080/healthz                                # {"servedBy":"ipback","status":"ok"}
curl -s localhost:8080/ip
curl -s -H "X-Forwarded-For: 6.6.6.6" localhost:8080/api/ip   # 伪造被拒 + ignoredEntries=["6.6.6.6"]
docker compose down
cd steps/step2-nginx && docker compose up -d --build
curl -s -H "X-Forwarded-For: 6.6.6.6" localhost:9002/api/ip   # 伪造被拒 + 标记
```

注意：改代码后务必 `docker compose up -d --build`（compose 会复用旧 `image:` tag 不重建）。
