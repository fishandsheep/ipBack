package com.ipback.web;

import com.ipback.core.Hop;

import java.util.List;
import java.util.Map;

/**
 * GET /api/ip 的响应体（Jackson 直接序列化 record）。
 *
 * @param ip                        解析出的客户端真实 IP
 * @param ipSource                  判定依据（这个 IP 是怎么得出来的）
 * @param servedBy                  实际响应的实例（观察负载均衡用）
 * @param remoteAddr                TCP 层对端地址（上一跳代理）
 * @param clientSuppliedForwardedFor XFF 中存在客户端注入、已被忽略的条目
 * @param hops                      从服务向外的逐跳链路
 * @param notes                     排障提示
 * @param trustedProxies            生效的信任代理配置
 * @param headers                   常见代理头的原始回显（教学对比用）
 */
public record IpReport(
        String ip,
        String ipSource,
        String servedBy,
        String remoteAddr,
        boolean clientSuppliedForwardedFor,
        List<Hop> hops,
        List<String> notes,
        String trustedProxies,
        Map<String, String> headers) {
}
