# 一个"最小可用防火墙"：iptables 做 NAT 与包过滤
FROM alpine:3.19
# iptables   : NAT 与过滤规则
# musl-utils : 提供 getent，可可靠解析容器名（busybox nslookup 只查 search 域，不查裸名）
RUN apk add --no-cache iptables musl-utils
COPY init.sh /init.sh
RUN chmod +x /init.sh
ENTRYPOINT ["/init.sh"]
