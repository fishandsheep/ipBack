# handoff.md — 项目交接文档

> 最后更新：2026-12-13。项目状态：**生产就绪（production-ready）**。
> 验证状态：102 个测试全绿；产品模式 + 全部 6 个实验步骤在真实 Docker 环境端到端验证通过。

## 这个项目是什么

ipBack = **自托管「我的 IP」服务 + 代理链路取证** + **6 步代理链教学实验**。

定位：比 icanhazip / ifconfig.me / ipify（只报一个 IP）多回答三个问题——
IP 经过了哪些跳（`hops`）、怎么判定出来的（`ipSource`）、有没有人伪造 XFF（`clientSuppliedForwardedFor`）。
教学部分（steps/）是独特壁垒：没有任何同类产品附带可复现的代理链实验室。

## 当前架构

```
src/main/java/com/ipback/
  core/     IpResolver          ★核心：可信代理链回溯算法（XFF 从右往左走，
                                 当前跳可信才采信它左边一条；首个不可信地址 = 客户端）
            ChainResult/SourceKind/Hop   结构化结果（机器可读 kind + 英文诊断文本 describe()）
            TrustedProxies     private / none / CIDR 列表（解析失败启动即失败）
            Inet               严格 IP 解析（无 DNS→无 SSRF；拒绝 3 段 IPv4、前导零、
                                 区间、前缀、zone —— ipaddress 库默认比这宽松）
  web/      IpController        GET /（内容协商 html/json/text）、GET /ip（纯文本）、
                                 GET /api/ip（JSON 报告）
            RequestChainResolver servlet→解析器的桥（控制器与限流过滤器共用）
            HtmlPage            占位符模板 + 严格 HTML 转义（无模板引擎，零依赖）
            SecurityHeadersFilter  CSP default-src 'none' + nosniff + DENY + no-store
            RateLimitFilter     按解析后的客户端 IP 限流，429 + Retry-After
            ApiErrorController  自定义 404/405（text/JSON，不泄露内部细节）
  ratelimit/RateLimiter         固定窗口限流（Clock 可注入，Decision record 返回）
  config/   AppProperties       record 绑定：APP_NAME / TRUSTED_PROXIES / RATE_LIMIT_PER_MINUTE
static/assets/  app.css app.js favicon.svg（CSP 要求 style/script 全部 'self'）
```

Docker：多阶段构建（maven:3.9-eclipse-temurin-17-alpine → jre-alpine），
**无需本地 mvn 预打包**；非 root 用户；busybox wget 探活（无 curl）；
`-XX:MaxRAMPercentage=75`。CI（.github/workflows/ci.yml）跑 `mvn verify` + 镜像构建。

实验步骤（每步固定网段 172.2N.0.0/16 → 网关恒为 .1，示例输出可复现）：

| 步骤 | 端口 | 网段 | TRUSTED_PROXIES | XFF 行为 |
|---|---|---|---|---|
| 1 | 8081/8082 | 172.20/16 | none | 全部忽略（基线） |
| 2 | 9002 | 172.21/16 | nginx=.100 | nginx 追加（伪造保留但被标记） |
| 3 | 9003 | 172.22/16 | nginx1/2=.100/.101 | nginx 覆写（伪造在代理层消灭） |
| 4 | 9004 | 172.23/16 | 同上 | SNAT 丢源 IP（本步教学重点） |
| 5 | 9443 | 172.24/16 | nginx=.100 | 同 2，TLS 1.2/1.3 |
| 6 | 9444 | 172.25/16 | nginx1/2 | 同 3，PROXY 先于 TLS |

## 本次交付完成的事

**产品核心（重写）**
- IpResolver 可信链回溯 + 伪造检测（此前只回显原始头，从不判定）
- 三个端点 + 内容协商 + 双语 HTML 页面（zh/en，Accept-Language + ?lang）
- 限流（429/Retry-After/X-RateLimit 头）、安全头/CSP、自定义错误页、优雅停机、压缩
- Spring Boot 3.2.5 → 3.5.16；版本 1.0.0

**测试（0 → 102）**
- IpResolver 全场景（直连/多跳/伪造/IPv6/畸形/端口/映射地址）
- Inet/TrustedProxies/RateLimiter/HtmlPage 转义/Filter 单测
- MockMvc 控制器层 + 真实 Tomcat 端到端（错误分发、真实 socket）

**Docker / 运维**
- 多阶段构建（消灭"先 mvn package"硬性前置——此前 fresh clone 必挂）
- 非 root、wget 探活、CI workflow
- step4 防火墙：health-gated 启动（haproxy 8999 自检端口）+ 规则自愈守护
  （haproxy 重启换 IP 不再黑洞——实测「检测到 IP 变化…重建规则」流量不中断）
- step5/6 TLS 现代化（1.2/1.3；README 说明为何 localhost 不设 HSTS）
- 全部步骤固定子网 + 固定代理 IP → secure-by-default + 输出可复现

**文档**
- 根 README 重写（产品定位 + API + 安全模型 + 竞品对比表）
- README.en.md 英文镜像 + 六个步骤 README 全部重写（新 JSON schema、伪造实验、修复
  step5 X-Forwarded-Proto 旧文档 bug、统一示例 IP）

## 关键决策与理由（别推翻，除非想清楚了）

1. **TRUSTED_PROXIES 二进制默认 `none`（安全默认）**：`private` 是显式选用的宽松模式，
   其弱点：真实客户端在私网时伪造可越过
   （IpResolverTest.spoofSucceedsFromTrustedNetwork_documentedWeakness 钉死该行为）。
   所有实验与产品 compose 均显式设置。改默认值需同步改该测试与文档。
2. **JSON 诊断文本用英文**（ipSource/notes）：运维输出惯例，与 API 字段命名一致；页面界面双语。
3. **无模板引擎**：单页面 + 占位符替换 + 严格转义足够，保持零依赖、CSP 可锁死。
4. **限流键 = 解析后的客户端 IP**（非 RemoteAddr）：共享代理后的不同用户不互相误伤；
   静态资源与 /error 豁免（页面自身不会耗尽额度）。
5. **限流内存硬上界**：新键超阈值时先清非当分钟桶；当分钟仍超限（超大 IP 攻击）
   时新键合并进共享溢出桶（存量用户不受影响）。XFF 无法伪造 IP，所以攻击者
   难以制造海量键，这是纵深防御的一层。
6. **step2 追加式 vs step3 覆写式 XFF**：故意保留差异作为教学内容
   （标记伪造 vs 消灭伪造），别"统一"掉。
7. **镜像构建跳过测试**（-Dmaven.test.skip=true，连测试依赖都不下载）：测试归 CI。
8. **XFF 中途遇到无法解析条目时**，`ip` 报告最后一个可验证跳（诚实：不编造无法
   验证的地址；对滥用也安全：限流键不会变成攻击者可控的任意字符串）。

## 已知的可改进方向（非阻塞）

- XFF 之外的 RFC 7239 `Forwarded:` 头目前只回显不参与判定
- 限流固定窗口边界允许约 2× 瞬时突发（文档已注明）；要平滑可换滑动窗口/令牌桶
- GeoIP/ASN（echoip 有）：需要外部数据库，违背零依赖无状态设计，暂不做
- 产品模式仅 HTTP：TLS 由用户前置代理终止（步骤 5/6 即完整示范）；可考虑
  提供带 TLS 的 compose 变体
- IPv6 时 TrustedProxies 的 `private` 预设未含所有罕见保留段

## 快速验证清单（接手后 5 分钟自检）

```bash
mvn test                                   # 102 全绿
docker compose up -d --build && curl -s localhost:8080/ip && curl -s localhost:8080/api/ip
docker compose down
cd steps/step2-nginx && docker compose up -d --build
curl -s localhost:9002/api/ip              # hops 可见、TRUSTED_PROXIES=172.21.0.100
curl -s -H "X-Forwarded-For: 6.6.6.6" localhost:9002/api/ip   # 伪造被拒 + 标记
```

注意：改代码后 `docker compose up -d --build`（compose 会复用旧 image tag 不重建）。
