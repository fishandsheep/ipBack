#!/bin/sh
# 防火墙初始化：DNAT + SNAT(MASQUERADE) + FORWARD 过滤
#
# 可靠性设计（原版两个坑的修复）：
#   1. 规则是幂等函数（先 -C 检查再 -A）—— 可安全重复执行；
#   2. 后台守护每 3 秒检查 haproxy 容器 IP：容器重启换 IP 后
#      自动重建 DNAT/FORWARD 规则，流量不再黑洞（旧版要手动 restart firewall）；
#   3. 捕获 SIGTERM/SIGINT 立即退出，docker compose down 无需等待 10s 强杀。
set -e

trap 'echo "[firewall] 收到退出信号，停止守护"; exit 0' TERM INT

HA_PORT=9000
APPLIED_IP=""

resolve_ha() {
    # getent 走 musl getaddrinfo：先试 search 域、再试裸名，能命中 Docker 内嵌 DNS
    getent hosts haproxy 2>/dev/null | awk '{print $1}' | head -n 1
}

# 幂等地把全部规则指向 $1（新的 haproxy IP）
apply_rules() {
    new_ip="$1"
    [ "$new_ip" = "$APPLIED_IP" ] && return 0

    # 清理指向旧 IP 的规则（首次运行时表是空的，失败可忽略）
    if [ -n "$APPLIED_IP" ]; then
        iptables -t nat -D PREROUTING -i eth0 -p tcp --dport $HA_PORT \
            -j DNAT --to-destination "$APPLIED_IP:$HA_PORT" 2>/dev/null || true
        iptables -t nat -D POSTROUTING -o eth0 -p tcp -d "$APPLIED_IP" --dport $HA_PORT \
            -j MASQUERADE 2>/dev/null || true
        iptables -D FORWARD -p tcp -d "$APPLIED_IP" --dport $HA_PORT \
            -j ACCEPT 2>/dev/null || true
    fi

    # 1. DNAT：目标为"本防火墙:9000"的流量，改发给 haproxy:9000（透明转发，端口不变）
    iptables -t nat -C PREROUTING -i eth0 -p tcp --dport $HA_PORT \
        -j DNAT --to-destination "$new_ip:$HA_PORT" 2>/dev/null || \
        iptables -t nat -A PREROUTING -i eth0 -p tcp --dport $HA_PORT \
            -j DNAT --to-destination "$new_ip:$HA_PORT"

    # 2. SNAT / MASQUERADE：把源地址改写成防火墙自己
    #    ★ 这是本步的教学重点：SNAT 之后，HAProxy 看到的"客户端"就是防火墙，
    #      真实客户端 IP 在这里就已经丢了，后面的 PROXY Protocol 也无能为力
    iptables -t nat -C POSTROUTING -o eth0 -p tcp -d "$new_ip" --dport $HA_PORT \
        -j MASQUERADE 2>/dev/null || \
        iptables -t nat -A POSTROUTING -o eth0 -p tcp -d "$new_ip" --dport $HA_PORT \
            -j MASQUERADE

    # 3. 默认拒绝一切转发，只放行发往 haproxy:9000 的新连接与已建立连接的回包
    iptables -P FORWARD DROP
    iptables -C FORWARD -p tcp -d "$new_ip" --dport $HA_PORT -j ACCEPT 2>/dev/null || \
        iptables -A FORWARD -p tcp -d "$new_ip" --dport $HA_PORT -j ACCEPT
    iptables -C FORWARD -m conntrack --ctstate ESTABLISHED,RELATED -j ACCEPT 2>/dev/null || \
        iptables -A FORWARD -m conntrack --ctstate ESTABLISHED,RELATED -j ACCEPT

    APPLIED_IP="$new_ip"
    echo "[firewall] 规则就绪：9000 -> $new_ip:$HA_PORT (DNAT + MASQUERADE)"
}

echo "[firewall] 等待解析 haproxy 的容器 IP ..."
until [ -n "$(resolve_ha)" ]; do
    sleep 1 &
    wait $!
done
apply_rules "$(resolve_ha)"
echo "[firewall] FORWARD 策略：默认 DROP，仅放行 9000 相关流量"
echo "[firewall] 当前 nat 表规则："
iptables -t nat -nL --line-numbers

# 守护循环：haproxy 重启换 IP → 自动重定向（sleep 放后台 + wait 以便即时响应 SIGTERM）
echo "[firewall] 进入守护模式（haproxy 换 IP 自动重建规则）"
while true; do
    current=$(resolve_ha)
    if [ -n "$current" ] && [ "$current" != "$APPLIED_IP" ]; then
        echo "[firewall] 检测到 haproxy IP 变化：$APPLIED_IP -> $current，重建规则"
        apply_rules "$current"
    fi
    sleep 3 &
    wait $!
done
