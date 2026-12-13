#!/bin/sh
# 防火墙初始化：DNAT + SNAT(MASQUERADE) + FORWARD 过滤
set -e

echo "[firewall] 等待解析 haproxy 的容器 IP ..."
HA_IP=""
until [ -n "$HA_IP" ]; do
    # getent 走 musl getaddrinfo：先试 search 域、再试裸名，能命中 Docker 内嵌 DNS
    HA_IP=$(getent hosts haproxy 2>/dev/null | awk '{print $1}' | head -n 1)
    [ -n "$HA_IP" ] || sleep 1
done
echo "[firewall] haproxy = $HA_IP"

# ---------- NAT 规则 ----------

# 1. DNAT：目标为"本防火墙:9000"的流量，改发给 haproxy:9000（透明转发，端口不变）
iptables -t nat -A PREROUTING -i eth0 -p tcp --dport 9000 \
    -j DNAT --to-destination "$HA_IP:9000"

# 2. SNAT / MASQUERADE：把源地址改写成防火墙自己
#    ★ 这是本步的教学重点：SNAT 之后，HAProxy 看到的"客户端"就是防火墙，
#      真实客户端 IP 在这里就已经丢了，后面的 PROXY Protocol 也无能为力
iptables -t nat -A POSTROUTING -o eth0 -p tcp -d "$HA_IP" --dport 9000 \
    -j MASQUERADE

# ---------- 过滤规则（防火墙本职工作）----------

# 3. 默认拒绝一切转发
iptables -P FORWARD DROP

# 4. 只放行发往 haproxy:9000 的新连接
iptables -A FORWARD -p tcp -d "$HA_IP" --dport 9000 -j ACCEPT

# 5. 放行已建立连接的回包
iptables -A FORWARD -m conntrack --ctstate ESTABLISHED,RELATED -j ACCEPT

echo "[firewall] 当前 nat 表规则："
iptables -t nat -nL --line-numbers
echo "[firewall] 就绪：9000 -> $HA_IP:9000 (DNAT + SNAT)"
echo "[firewall] FORWARD 策略：默认 DROP，仅放行 9000 相关流量"

exec tail -f /dev/null
