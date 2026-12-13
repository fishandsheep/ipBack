#!/bin/sh
# 生成自签名证书（供 Step 5 / Step 6 的 HTTPS 演示使用）
# 用法：在任意目录执行  ./gen-cert.sh
set -e
cd "$(dirname "$0")"
mkdir -p certs

openssl req -x509 -nodes -days 3650 -newkey rsa:2048 \
    -keyout certs/server.key \
    -out certs/server.crt \
    -subj "/CN=localhost" \
    -addext "subjectAltName=DNS:localhost,IP:127.0.0.1,IP:::1"

chmod 600 certs/server.key
chmod 644 certs/server.crt

echo "已生成："
echo "  $(pwd)/certs/server.crt  (证书)"
echo "  $(pwd)/certs/server.key  (私钥)"
echo "浏览器访问时会出现自签名证书警告，选择「高级 → 继续访问」即可。"
