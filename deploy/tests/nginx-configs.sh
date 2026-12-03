#!/usr/bin/env bash
# Checks the nginx site templates in nginx/sites (docs; account and dash are polarweb hosts: port, rate limit,
# own headers, no access log; bot).
#   bash deploy/tests/nginx-configs.sh
# Always: every file exists, every full config maps error_page to /_errors/, every full config includes security-headers.conf, no config adds a
# header inside a location block (that would replace the server-level headers), no inline-script
# or inline-style allowance, docs proxies /search to the right polarweb port. When nginx is installed, also `nginx -t` on every config in a throwaway
# prefix (self-signed certificates, snippets and log paths rewritten); skipped otherwise.
set -uo pipefail
cd "$(dirname "$0")/.." || exit 1

FAILS=0
ok() { echo "ok   $1"; }
fail() { echo "FAIL $1"; FAILS=$((FAILS + 1)); }
# check NAME CMD...: passes when the command succeeds.
check() { local name="$1"; shift; if "$@" >/dev/null 2>&1; then ok "$name"; else fail "$name"; fi; }

# No add_header in any location outside /_errors/ (a location's add_header replaces the server-level ones).
no_location_headers() {
  ! awk '/location \^~ \/_errors\//{skip=1} skip&&/^    }/{skip=0;next} !skip' "$1" | grep -qE '^ {8,}add_header'
}

SNIPPETS=/etc/nginx/snippets/polarsystems
SITES=nginx/sites

check "snippet cloudflare-realip.conf exists" test -s nginx/cloudflare-realip.conf
check "snippet security-headers.conf exists" test -s nginx/security-headers.conf
check "realip file trusts CF-Connecting-IP" grep -q '^real_ip_header CF-Connecting-IP;' nginx/cloudflare-realip.conf
check "realip file has IPv4 and IPv6 ranges" bash -c "grep -q '^set_real_ip_from [0-9.]*/[0-9]*;' nginx/cloudflare-realip.conf && grep -q '^set_real_ip_from [0-9a-f:]*:[0-9a-f:]*/[0-9]*;' nginx/cloudflare-realip.conf"

# Static site: docs.
full="$SITES/docs.example.org.conf"
check "docs: full and bootstrap configs exist" bash -c "test -s '$full' && test -s '$SITES/docs.example.org.bootstrap.conf'"
check "docs: includes security-headers.conf" grep -q "^[[:space:]]*include $SNIPPETS/security-headers.conf;" "$full"
check "docs: no add_header inside a location" no_location_headers "$full"
check "docs: no unsafe-inline or style hashes" bash -c "! grep -qE \"unsafe-inline|unsafe-hashes|sha256-\" '$full' nginx/security-headers.conf"
check "docs: /search goes to 8790" grep -q 'proxy_pass http://127.0.0.1:8790;' "$full"
check "docs: /search is rate limited" grep -q 'limit_req zone=polarweb-docs burst' "$full"
check "docs: /search is not logged" bash -c "awk '/location = \/search/,/^    }/' '$full' | grep -q 'access_log off;'"
# polarweb hosts: proxy only to the right port, own security headers (no shared snippet: its CSP would block the passkey script).
for site in account.example.org dash.example.org; do
  full="$SITES/$site.conf"
  check "$site: full and bootstrap configs exist" bash -c "test -s '$full' && test -s '$SITES/$site.bootstrap.conf'"
  check "$site: proxies only to 127.0.0.1:8790" bash -c "[[ \$(grep -c 'proxy_pass' '$full') -eq 1 ]] && grep -q 'proxy_pass http://127.0.0.1:8790;' '$full'"
  check "$site: rate limit and no access log" bash -c "grep -q 'limit_req_zone \$binary_remote_addr zone=polarweb-.*:10m rate=10r/s;' '$full' && grep -q 'burst=40 nodelay' '$full' && grep -q '^    access_log off;' '$full'"
  check "$site: passes Host and X-Real-IP" bash -c "grep -q 'proxy_set_header Host \$host;' '$full' && grep -q 'proxy_set_header X-Real-IP \$remote_addr;' '$full'"
  check "$site: no add_header inside a location" no_location_headers "$full"
  check "$site: no unsafe-inline" bash -c "! grep -qE 'unsafe-inline|unsafe-hashes' '$full'"
  check "$site: HTTP/2" grep -q 'http2 on;' "$full"
  check "$site: only nginx's own errors are replaced, error pages carry the headers" bash -c "grep -q '^    proxy_intercept_errors off;' '$full' && awk '/location \^~ \/_errors\//,/^    }/' '$full' | grep -q 'include $SNIPPETS/security-headers.conf;'"
done
# Error pages: every full site config (static, polarweb, bot) maps the codes to the shared /var/www/errors alias.
check "snippet error-pages.conf maps 404 429 500 502 503 504" bash -c "for c in 404 429 500 502 503 504; do grep -q \"^error_page \$c /_errors/\$c.html;\" nginx/error-pages.conf || exit 1; done"
for full in "$SITES"/*.conf; do
  [[ "$full" == *bootstrap* ]] && continue
  check "$full: error_page mapping to /_errors/" bash -c "grep -q '^[[:space:]]*include $SNIPPETS/error-pages.conf;' '$full' && grep -qE '^[[:space:]]*error_page 403 (=404 )?/_errors/(403|404).html;' '$full' && grep -q 'location ^~ /_errors/ {' '$full' && grep -q 'alias /var/www/errors/;' '$full'"
done
check "security-headers.conf: CSP base" grep -qF "default-src 'none'; style-src 'self'; img-src 'self' data:; form-action 'self'; frame-ancestors 'none'; base-uri 'none'" nginx/security-headers.conf
for h in Strict-Transport-Security Cross-Origin-Opener-Policy Cross-Origin-Resource-Policy Referrer-Policy X-Content-Type-Options Permissions-Policy; do
  check "security-headers.conf: $h" grep -q "add_header $h " nginx/security-headers.conf
done

if command -v nginx >/dev/null 2>&1 && command -v openssl >/dev/null 2>&1; then
  TMP="$(mktemp -d)"; trap 'rm -rf "$TMP"' EXIT
  mkdir -p "$TMP/snippets" "$TMP/le" "$TMP/log" "$TMP/run"
  cp nginx/*.conf "$TMP/snippets/"
  for f in "$SITES"/*.conf; do
    [[ "$f" == */bot.* ]] && continue
    host="$(basename "$f")"; host="${host%.bootstrap.conf}"; host="${host%.conf}"
    mkdir -p "$TMP/le/$host"
    [[ -f "$TMP/le/$host/fullchain.pem" ]] || openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj "/CN=$host" \
      -keyout "$TMP/le/$host/privkey.pem" -out "$TMP/le/$host/fullchain.pem" 2>/dev/null
    sed -e "s#$SNIPPETS#$TMP/snippets#g" -e "s#/etc/letsencrypt/live#$TMP/le#g" \
        -e "s#/var/log/nginx#$TMP/log#g" "$f" > "$TMP/site.conf"
    cat > "$TMP/nginx.conf" <<CONF
pid $TMP/run/nginx.pid;
error_log $TMP/log/error.log;
events {}
http {
    include /etc/nginx/mime.types;
    access_log off;
    include $TMP/site.conf;
}
CONF
    if nginx -t -p "$TMP" -c "$TMP/nginx.conf" >"$TMP/out.txt" 2>&1; then ok "nginx -t $f"; else fail "nginx -t $f: $(cat "$TMP/out.txt")"; fi
  done
else
  echo "skip nginx -t (nginx or openssl not installed)"
fi

# An instance bot registers in PolarManager as polarbot-NAME, so its config must present that name.
grep -qx 'name = "@N@"' config-instance.toml && ok "config-instance.toml sets [manager] name" || fail "config-instance.toml sets no [manager] name"

[[ $FAILS -eq 0 ]] && echo "all passed" || { echo "$FAILS failed"; exit 1; }
