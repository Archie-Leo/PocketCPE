#!/bin/bash
# 重新生成并部署管理面板与家庭对讲所需的自签 HTTPS 证书（本地 CA + 服务器证书）。
# 需要：openssl、可用的 adb root（仅初始化时使用，不保留 root 依赖）。
# 用法：bash setup-https.sh [--force-ca]
set -e
cd "$(dirname "$0")/../.."
ADB="${ADB:-platform-tools/adb.exe}"
OUT_HTTPS="P4/https"; OUT_IPHONE="P4/iphone"
mkdir -p "$OUT_HTTPS" "$OUT_IPHONE"
IP=$("$ADB" -d shell 'ip -o -4 addr show tun1' | sed -n 's/.*inet \([0-9.]*\)\/.*/\1/p' | head -1)
if [ -z "$IP" ]; then echo "无法获取设备 Tailnet IP（请确认 Tailscale 已连接）"; exit 1; fi
echo "设备 Tailnet IP: $IP"
if [ "$1" = "--force-ca" ] || [ ! -f "$OUT_HTTPS/ca.key" ] || [ ! -f "$OUT_HTTPS/ca.crt" ]; then
  echo "生成新的本地 CA ..."
  openssl genrsa -out "$OUT_HTTPS/ca.key" 2048
  openssl req -x509 -new -nodes -key "$OUT_HTTPS/ca.key" -sha256 -days 3650 \
    -subj "/CN=PocketCPE Local CA" -addext "basicConstraints=critical,CA:TRUE" \
    -addext "keyUsage=critical,keyCertSign,cRLSign" -out "$OUT_HTTPS/ca.crt"
else
  echo "复用已有本地 CA（iPhone 无需重新安装 CA 描述文件）"
fi
echo "为当前设备 IP 签发服务器证书 ..."
openssl genrsa -out "$OUT_HTTPS/server.key" 2048
openssl req -new -key "$OUT_HTTPS/server.key" -subj "/CN=$IP" -out "$OUT_HTTPS/server.csr"
printf "subjectAltName=IP:%s,IP:127.0.0.1,DNS:localhost\nextendedKeyUsage=serverAuth\nkeyUsage=digitalSignature,keyEncipherment\n" "$IP" > "$OUT_HTTPS/ext.cnf"
openssl x509 -req -in "$OUT_HTTPS/server.csr" -CA "$OUT_HTTPS/ca.crt" -CAkey "$OUT_HTTPS/ca.key" -CAcreateserial \
  -out "$OUT_HTTPS/server.crt" -days 825 -sha256 -extfile "$OUT_HTTPS/ext.cnf" >/dev/null
TLS_PASS="${PANEL_TLS_PASS:-$(openssl rand -hex 16)}"
openssl pkcs12 -export -legacy -out "$OUT_HTTPS/panel-tls.p12" -inkey "$OUT_HTTPS/server.key" \
  -in "$OUT_HTTPS/server.crt" -certfile "$OUT_HTTPS/ca.crt" -passout "pass:$TLS_PASS"
printf '%s' "$TLS_PASS" > "$OUT_HTTPS/panel-tls.pass"
cp "$OUT_HTTPS/ca.crt" "$OUT_IPHONE/PocketCPE-Local-CA.crt"
openssl x509 -in "$OUT_HTTPS/ca.crt" -outform DER -out "$OUT_IPHONE/PocketCPE-Local-CA.cer"
cp "$OUT_IPHONE/PocketCPE-Local-CA.cer" "P3/src/assets/ca.cer"
echo "推送证书到手机应用私有目录（需要 adb root）..."
"$ADB" -d root >/dev/null
sleep 2
"$ADB" -d push "$OUT_HTTPS/panel-tls.p12" /data/user_de/0/io.github.archieleo.pocketcpe/files/panel-tls.p12 >/dev/null
"$ADB" -d push "$OUT_HTTPS/panel-tls.pass" /data/user_de/0/io.github.archieleo.pocketcpe/files/panel-tls.pass >/dev/null
UIDGID=$("$ADB" -d shell 'stat -c "%u:%g" /data/user_de/0/io.github.archieleo.pocketcpe/files' | tr -d '\r')
"$ADB" -d shell "chown $UIDGID /data/user_de/0/io.github.archieleo.pocketcpe/files/panel-tls.*; chmod 600 /data/user_de/0/io.github.archieleo.pocketcpe/files/panel-tls.*; chcon u:object_r:app_data_file:s0 /data/user_de/0/io.github.archieleo.pocketcpe/files/panel-tls.* 2>/dev/null || true"
echo "重启 :core 进程以加载新证书 ..."
"$ADB" -d shell 'CORE=$(pidof io.github.archieleo.pocketcpe:core); [ -n "$CORE" ] && kill -9 $CORE; sleep 4; tail -4 /data/user_de/0/io.github.archieleo.pocketcpe/files/events'
"$ADB" -d unroot >/dev/null 2>&1 || true
sleep 2
echo "校验:"
curl -s --ssl-no-revoke --cacert "$OUT_HTTPS/ca.crt" --max-time 20 "https://$IP:8787/status" | head -c 120; echo
echo "完成。访问地址: https://$IP:8787/  （iPhone 需安装并信任 $OUT_IPHONE/PocketCPE-Local-CA.crt）"
