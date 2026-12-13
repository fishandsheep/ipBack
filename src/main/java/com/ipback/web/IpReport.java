package com.ipback.web;

import com.ipback.core.Hop;
import com.ipback.core.SourceKind;

import java.util.List;
import java.util.Map;

/**
 * GET /api/ip 的响应体（Jackson 直接序列化 record）。
 *
 * @param ip                         解析出的客户端真实 IP
 * @param ipVersion                  IP 协议版本（4 / 6 / null）
 * @param ipScope                    网段分类（public / private / loopback / link-local / cgnat / documentation / multicast / reserved / unknown）
 * @param scheme                     经信任校验的请求协议（http / https）
 * @param sourceKind                 机器可读判定方式枚举
 * @param ipSource                   人类可读判定依据（这个 IP 是怎么得出来的）
 * @param servedBy                   实际响应的实例（观察负载均衡用）
 * @param remoteAddr                 TCP 层对端地址（上一跳代理）
 * @param clientSuppliedForwardedFor 转发头中存在客户端注入、已被忽略的条目
 * @param ignoredEntries             被忽略的客户端注入/无法解析条目（安全截断）
 * @param hops                       从服务向外的逐跳链路
 * @param notes                      排障提示
 * @param trustedProxies             生效的信任代理配置
 * @param headers                    常见代理头的原始回显（教学对比与排障用）
 */
public record IpReport(
        String ip,
        Integer ipVersion,
        String ipScope,
        String scheme,
        SourceKind sourceKind,
        String ipSource,
        String servedBy,
        String remoteAddr,
        boolean clientSuppliedForwardedFor,
        List<String> ignoredEntries,
        List<Hop> hops,
        List<String> notes,
        String trustedProxies,
        Map<String, String> headers) {
}
