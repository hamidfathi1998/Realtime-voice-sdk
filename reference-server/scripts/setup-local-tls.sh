#!/bin/sh
set -eu
umask 077
server_dir=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
tls_dir="${RVSDK_TLS_DIR:-$server_dir/.local}"
if [ -f "$tls_dir/server.p12" ] && [ -f "$tls_dir/ca.pem" ]; then
    printf 'Existing local TLS files: %s\n' "$tls_dir"
    exit 0
fi
if [ -e "$tls_dir/ca.key" ] || [ -e "$tls_dir/server.p12" ]; then
    printf 'Incomplete TLS setup in %s; inspect it before regenerating.\n' "$tls_dir" >&2
    exit 1
fi
mkdir -p "$tls_dir"
cat > "$tls_dir/ca.cnf" <<'EOF'
[req]
distinguished_name=dn
x509_extensions=ca
prompt=no
[dn]
CN=RVSDK Local Test CA
[ca]
basicConstraints=critical,CA:TRUE
keyUsage=critical,keyCertSign,cRLSign
subjectKeyIdentifier=hash
authorityKeyIdentifier=keyid:always
EOF
openssl req -x509 -newkey rsa:2048 -nodes -days 365 -config "$tls_dir/ca.cnf" -keyout "$tls_dir/ca.key" -out "$tls_dir/ca.pem"
openssl req -new -newkey rsa:2048 -nodes -subj '/CN=localhost' -keyout "$tls_dir/server.key" -out "$tls_dir/server.csr"
cat > "$tls_dir/server.ext" <<'EOF'
basicConstraints=critical,CA:FALSE
keyUsage=critical,digitalSignature,keyEncipherment
extendedKeyUsage=serverAuth
subjectKeyIdentifier=hash
authorityKeyIdentifier=keyid,issuer
subjectAltName=DNS:localhost,IP:127.0.0.1
EOF
openssl x509 -req -in "$tls_dir/server.csr" -CA "$tls_dir/ca.pem" -CAkey "$tls_dir/ca.key" -CAcreateserial -days 30 -extfile "$tls_dir/server.ext" -out "$tls_dir/server.pem"
openssl pkcs12 -export -name rvsdk -inkey "$tls_dir/server.key" -in "$tls_dir/server.pem" -certfile "$tls_dir/ca.pem" -out "$tls_dir/server.p12" -passout "pass:${RVSDK_TLS_PASSWORD:-changeit}"
printf 'Local TLS ready in %s. Import only ca.pem into Android user CA storage.\n' "$tls_dir"
