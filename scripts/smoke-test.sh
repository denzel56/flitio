#!/usr/bin/env bash
# End-to-end smoke test for issue #11 (spec #1 HTTP API) + issue #45 (HTTPS).
#
# Flow: launch app → read the actual port from settings (issue #49) →
#       adb forward → status → evil-Host 403 → allowed-Host 200
#       → wrong-port Host 403 → cross-site Origin 403 / same-origin Origin 200
#       → plain HTTP on the TLS port answers 301 to https (issue #45)
#       → served certificate fingerprint == the saved one (issue #45)
#       → cross-site DELETE 403
#       → upload → list → HEAD → download → sha256/diff → hide → gone from list
#       → file still on disk in Download/flitio
#       → dir upload into a subfolder → invalid dir 400 / over-deep 400
#       → same name in another folder without a suffix (issue #44)
#       → status → GET / page
#       → root-relative assets /styles.css + /js/app.js → Cache-Control: no-store.
#
# The server speaks HTTPS only (issue #45) with a device self-signed
# certificate, so every request runs through `curl -k` (see the curl()
# wrapper below) — the certificate is checked by fingerprint instead.
#
# The port is random per install (issue #49): it is read from the app's
# SharedPreferences via `run-as` on a debug build; set DCONNECT_PORT to skip
# that (e.g. for a release build, where run-as is denied).
#
# Requirements: adb in PATH (or ANDROID_HOME set), curl, sha256sum|shasum,
# openssl (certificate fingerprint step; skipped with a note if absent),
# a device/emulator with flitio installed and unlocked.
# Exit 0 = all checks passed, 1 = failure (first failing check is printed).
set -uo pipefail

PORT="${DCONNECT_PORT:-}"
BASE=""
ADB="${ADB:-adb}"
PKG="com.flitio"

if ! command -v "$ADB" >/dev/null 2>&1 && [ -n "${ANDROID_HOME:-}" ] && [ -x "$ANDROID_HOME/platform-tools/adb.exe" ]; then
  ADB="$ANDROID_HOME/platform-tools/adb.exe"
fi
if ! command -v "$ADB" >/dev/null 2>&1; then
  echo "FAIL: adb not found (install platform-tools or set ADB=...)" >&2
  exit 1
fi

fail() { echo "FAIL: $*" >&2; exit 1; }
step() { echo "--- $*"; }

# issue #45: the device serves TLS with a self-signed certificate that no
# trust store knows — every request needs curl's -k (--insecure). The
# function shadows the binary so no call site can forget it; `command curl`
# inside bypasses the shadow for the real executable.
curl() { command curl -k "$@"; }

# The certificate fingerprint step below reads files/tls_cert.pem through
# run-as — the same debug-build constraint as the port read: on a release
# build the step prints a skip note instead of failing (set DCONNECT_PORT
# there, as documented in the header).

sha256_of() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | cut -d' ' -f1
  else
    shasum -a 256 "$1" | cut -d' ' -f1
  fi
}

step "launch app (first try) and read the actual port from settings"
"$ADB" shell am start -n "$PKG/.MainActivity" >/dev/null 2>&1 || true

# issue #49: the port is random per install — read it from the debug app's
# SharedPreferences (AppIdManager, prefs file "app_id"). Re-read on every
# wait iteration: if the saved port was busy the engine binds another one
# and persists it (saveServerPort), so the value can change under us.
read_port() {
  "$ADB" shell run-as "$PKG" cat shared_prefs/app_id.xml 2>/dev/null \
    | tr -d '\r' | sed -n 's/.*name="server_port" value="\([0-9]*\)".*/\1/p'
}

if [ -n "$PORT" ]; then
  BASE="https://127.0.0.1:${PORT}"
  "$ADB" forward "tcp:${PORT}" "tcp:${PORT}" >/dev/null || fail "adb forward (device connected?)"
  echo "    port=${PORT} (DCONNECT_PORT)"
fi

step "wait for server"
up=0
forwarded=""
for i in $(seq 1 30); do
  if [ -z "$PORT" ]; then
    p="$(read_port)"
    if [ -n "$p" ] && [ "$p" != "$forwarded" ]; then
      [ -n "$forwarded" ] && "$ADB" forward --remove "tcp:${forwarded}" >/dev/null 2>&1 || true
      "$ADB" forward "tcp:${p}" "tcp:${p}" >/dev/null || fail "adb forward (device connected?)"
      forwarded="$p"
      PORT="$p"
      BASE="https://127.0.0.1:${PORT}"
      echo "    port=${PORT}"
    fi
  fi
  if [ -n "$BASE" ] && curl -fsS --max-time 2 "$BASE/status" >/dev/null 2>&1; then
    up=1
    break
  fi
  sleep 1
done
[ -n "$PORT" ] || fail "server_port not found in prefs (set DCONNECT_PORT to override)"
[ "$up" -eq 1 ] || fail "server did not answer $BASE/status within 30s"

step "plain HTTP on the TLS port -> 301 to https (issue #45 migration)"
# curl follows no redirects by default, so the 301 itself is what we read.
headers="$(curl -sS -D - -o /dev/null "http://127.0.0.1:${PORT}/")"
printf '%s' "$headers" | grep -qi '^HTTP/.* 301' || fail "plain HTTP expected 301, got: $headers"
printf '%s' "$headers" | grep -qi "^location: https://127.0.0.1:${PORT}/" || fail "301 must point at https://127.0.0.1:${PORT}/, got: $headers"
printf '%s' "$headers" | grep -qi '^cache-control: no-store' || fail "301 missing Cache-Control: no-store: $headers"

step "GET /status shape"
status="$(curl -fsS "$BASE/status")" || fail "GET /status"
for field in '"status"' '"device"' '"port"' '"addresses"' '"serverStartedAt"' '"lastActivityAt"' '"files"' '"version"'; do
  printf '%s' "$status" | grep -qF "$field" || fail "GET /status missing $field: $status"
done

step "Host: evil.com -> 403 forbidden_host"
code="$(curl -s -o /tmp/flitio-host-body -w '%{http_code}' -H 'Host: evil.com' "$BASE/status")"
[ "$code" = "403" ] || fail "Host evil.com expected 403 got $code"
grep -qF '"error":"forbidden_host"' /tmp/flitio-host-body || fail "403 body is not forbidden_host JSON"

step "Host: flitio-ab12.local:${PORT} -> 200"
code="$(curl -s -o /dev/null -w '%{http_code}' -H "Host: flitio-ab12.local:${PORT}" "$BASE/status")"
[ "$code" = "200" ] || fail "Host flitio-ab12.local:${PORT} expected 200 got $code"

step "Host: 192.168.1.42:${PORT} -> 200"
code="$(curl -s -o /dev/null -w '%{http_code}' -H "Host: 192.168.1.42:${PORT}" "$BASE/status")"
[ "$code" = "200" ] || fail "Host 192.168.1.42:${PORT} expected 200 got $code"

step "Host with missing/foreign port -> 403 forbidden_host"
for bad_host in 'localhost' '127.0.0.1:9999' 'flitio-ab12.local:8080'; do
  code="$(curl -s -o /dev/null -w '%{http_code}' -H "Host: $bad_host" "$BASE/status")"
  [ "$code" = "403" ] || fail "Host $bad_host expected 403 got $code"
done

step "cross-site Origin -> 403 forbidden_origin"
code="$(curl -s -o /tmp/flitio-origin-body -w '%{http_code}' -H 'Origin: http://evil.com' "$BASE/status")"
[ "$code" = "403" ] || fail "cross-site Origin expected 403 got $code"
grep -qF '"error":"forbidden_origin"' /tmp/flitio-origin-body || fail "403 body is not forbidden_origin JSON"

step "same-origin Origin -> 200"
code="$(curl -s -o /dev/null -w '%{http_code}' -H "Origin: https://127.0.0.1:${PORT}" "$BASE/status")"
[ "$code" = "200" ] || fail "same-origin Origin expected 200 got $code"

step "Sec-Fetch-Site: cross-site DELETE -> 403 forbidden_origin"
code="$(curl -s -o /dev/null -w '%{http_code}' -X DELETE -H "Origin: http://127.0.0.1:${PORT}" -H 'Sec-Fetch-Site: cross-site' "$BASE/files/abcdef1234")"
[ "$code" = "403" ] || fail "cross-site DELETE expected 403 got $code"

step "GET /files on possibly-empty list -> 200 with arrays"
files="$(curl -fsS "$BASE/files")" || fail "GET /files"
printf '%s' "$files" | grep -qF '"incoming"' || fail "GET /files missing incoming"
printf '%s' "$files" | grep -qF '"outgoing"' || fail "GET /files missing outgoing"

TMP="$(mktemp -d)" || fail "mktemp"
trap 'rm -rf "$TMP"' EXIT

step "TLS certificate: self-signed, offered by the server, matches the saved one (issue #45)"
# Chain validity is deliberately absent: the certificate is self-signed, so
# the check is fingerprint equality — what the browser's one-time exception
# binds to. The saved copy is public material, read from filesDir via run-as
# (debug build, same constraint as the port read above).
if command -v openssl >/dev/null 2>&1; then
  "$ADB" shell run-as "$PKG" cat files/tls_cert.pem 2>/dev/null | tr -d '\r' > "$TMP/saved-cert.pem" || true
  if [ ! -s "$TMP/saved-cert.pem" ]; then
    echo "    skipped: run-as cannot read files/tls_cert.pem (release build?)"
  else
    saved_fp="$(openssl x509 -in "$TMP/saved-cert.pem" -noout -fingerprint -sha256)" || fail "saved certificate does not parse"
    served_fp="$(echo | openssl s_client -connect "127.0.0.1:${PORT}" 2>/dev/null | openssl x509 -noout -fingerprint -sha256)" || true
    [ -n "$served_fp" ] || fail "server presented no certificate on ${PORT}"
    [ "$saved_fp" = "$served_fp" ] || fail "served != saved certificate: $served_fp vs $saved_fp"
    echo "    sha256 fingerprint matches ($saved_fp)"
  fi
else
  echo "    skipped: openssl not found"
fi

step "upload fixture (UTF-8 name)"
printf 'flitio-smoke-%s\n' "$(date +%s)" > "$TMP/smoke.txt"
# Windows/Git Bash: mingw curl reads non-ASCII -F arguments through the ANSI
# codepage (测试/😀 arrived as '?' and the server sanitized them to '_'), and
# MSYS does not rewrite @/tmp/... when ";filename=..." follows (curl exit 26).
# The form line therefore goes through a curl config file — raw UTF-8 bytes,
# no argv — with a path curl opens on this OS (cygpath -m on Git Bash, the
# POSIX path unchanged on Linux, where cygpath is absent).
fixture="$TMP/smoke.txt"
if command -v cygpath >/dev/null 2>&1; then
  fixture="$(cygpath -m "$TMP/smoke.txt")"
fi
printf 'form = "file=@%s;filename=smoke-测试-😀.txt"\n' "$fixture" > "$TMP/upload.cfg"
resp="$(curl -fsS -K "$TMP/upload.cfg" "$BASE/upload")" || fail "POST /upload"
# Pure string slicing instead of sed: GNU sed 4.9 with a UTF-8 locale
# mis-backtracks over the emoji in this JSON response and captures across
# quotes (verified on the owner's toolchain), while ${var#*/%%} is byte-safe.
id="${resp#*\"id\":\"}"
id="${id%%\"*}"
[ -n "$id" ] || fail "no id in upload response: $resp"
printf '%s' "$id" | grep -Eq '^[a-f0-9]{6,32}$' || fail "id does not match ^[a-f0-9]{6,32}$: $id"

step "GET /files lists the uploaded id"
files="$(curl -fsS "$BASE/files")" || fail "GET /files"
printf '%s' "$files" | grep -qF "$id" || fail "uploaded id $id not in list: $files"

step "HEAD /files/$id -> Content-Length, no body"
headers="$(curl -fsSI "$BASE/files/$id")" || fail "HEAD /files/{id}"
printf '%s' "$headers" | grep -qi '^HTTP/.* 200' || fail "HEAD status not 200: $headers"
printf '%s' "$headers" | grep -qi '^content-length:' || fail "HEAD missing Content-Length: $headers"
printf '%s' "$headers" | grep -qi '^content-disposition:' || fail "HEAD missing Content-Disposition: $headers"
printf '%s' "$headers" | grep -qi '^cache-control: no-store' || fail "HEAD missing Cache-Control: no-store: $headers"
# `curl -X HEAD` (unlike -I) waits for the Content-Length body that a HEAD
# never sends, so curl always ends with exit 56 "Failure when receiving data"
# once the server closes — expected here; only the (empty) body matters.
body="$(curl -fsS -X HEAD "$BASE/files/$id" 2>/dev/null)"
[ -z "$body" ] || fail "HEAD returned a body: $body"

step "download and sha256/diff"
curl -fsS -o "$TMP/downloaded.txt" "$BASE/files/$id" || fail "GET /files/{id}"
orig="$(sha256_of "$TMP/smoke.txt")"
got="$(sha256_of "$TMP/downloaded.txt")"
[ "$orig" = "$got" ] || fail "sha256 mismatch: $orig != $got"
diff -q "$TMP/smoke.txt" "$TMP/downloaded.txt" >/dev/null || fail "downloaded bytes differ"

step "Content-Disposition carries UTF-8 filename*"
disp="$(curl -fsSI "$BASE/files/$id" | tr -d '\r' | grep -i '^content-disposition:')"
printf '%s' "$disp" | grep -qF "filename*=UTF-8''" || fail "missing filename*: $disp"
printf '%s' "$disp" | grep -qF '%E6%B5%8B%E8%AF%95' || fail "Cyrillic/CJK not percent-encoded: $disp"

step "DELETE /files/$id -> 204 (hide)"
code="$(curl -s -o /dev/null -w '%{http_code}' -X DELETE "$BASE/files/$id")"
[ "$code" = "204" ] || fail "DELETE expected 204 got $code"

step "hidden id disappears from list and from GET"
files="$(curl -fsS "$BASE/files")" || fail "GET /files after delete"
printf '%s' "$files" | grep -qF "$id" && fail "hidden id still listed: $files"
code="$(curl -s -o /dev/null -w '%{http_code}' "$BASE/files/$id")"
[ "$code" = "404" ] || fail "hidden id GET expected 404 got $code"

step "file still on disk in Download/flitio (FR-3b.4)"
# The path is one quoted adb argument: MSYS would rewrite a bare /sdcard/...
# argument to C:\Program Files\Git\sdcard\... on Windows.
disk="$("$ADB" shell "ls /sdcard/Download/flitio/" 2>/dev/null | tr -d '\r')"
printf '%s' "$disk" | grep -qF "$id" || fail "file vanished from Download/flitio after hide: $disk"

step "upload into a subdirectory (dir field, issue #44)"
# The fixture name is unique per run: the per-dir uniqueness check below must
# collide with *this run's* file only — a leftover from a previous run would
# (correctly!) get a "(1)" suffix and fail the expectation, which made the
# script pass only on a clean Download/flitio.
dir_name="dir-smoke-$(date +%s).txt"
printf 'flitio-dir-smoke\n' > "$TMP/$dir_name"
dir_fixture="$TMP/$dir_name"
if command -v cygpath >/dev/null 2>&1; then
  dir_fixture="$(cygpath -m "$TMP/$dir_name")"
fi
# `dir` must be the FIRST form field: the server stops reading at `file`.
printf 'form = "dir=smoke/sub"\nform = "file=@%s;filename=%s"\n' "$dir_fixture" "$dir_name" > "$TMP/upload-dir.cfg"
resp="$(curl -fsS -K "$TMP/upload-dir.cfg" "$BASE/upload")" || fail "POST /upload with dir"
dir_id="${resp#*\"id\":\"}"
dir_id="${dir_id%%\"*}"
[ -n "$dir_id" ] || fail "no id in dir upload response: $resp"
printf '%s' "$dir_id" | grep -Eq '^[a-f0-9]{6,32}$' || fail "dir upload id invalid: $dir_id"

files="$(curl -fsS "$BASE/files")" || fail "GET /files after dir upload"
printf '%s' "$files" | grep -qF "$dir_id" || fail "dir-uploaded id not in list: $files"
# Android org.json escapes "/" as "\/" — match the escaped form.
printf '%s' "$files" | grep -qF '"dir":"smoke\/sub"' || fail "dir field missing in /files: $files"

step "dir upload lands in Download/flitio/smoke/sub on disk"
disk="$("$ADB" shell "ls /sdcard/Download/flitio/smoke/sub/" 2>/dev/null | tr -d '\r')"
printf '%s' "$disk" | grep -qF "$dir_id" || fail "file not in the subfolder: $disk"

step "unsafe dir -> 400 invalid_path (no file bytes needed)"
printf 'form = "dir=../evil"\nform = "file=@%s;filename=evil.txt"\n' "$dir_fixture" > "$TMP/upload-evil.cfg"
code="$(curl -s -o /tmp/flitio-dir-body -w '%{http_code}' -K "$TMP/upload-evil.cfg" "$BASE/upload")"
[ "$code" = "400" ] || fail "unsafe dir expected 400 got $code"
grep -qF '"error":"invalid_path"' /tmp/flitio-dir-body || fail "400 body is not invalid_path JSON: $(cat /tmp/flitio-dir-body)"

step "over-deep dir -> 400 path_too_long (9 levels > 8)"
printf 'form = "dir=a/b/c/d/e/f/g/h/i"\nform = "file=@%s;filename=deep.txt"\n' "$dir_fixture" > "$TMP/upload-deep.cfg"
code="$(curl -s -o /tmp/flitio-deep-body -w '%{http_code}' -K "$TMP/upload-deep.cfg" "$BASE/upload")"
[ "$code" = "400" ] || fail "over-deep dir expected 400 got $code"
grep -qF '"error":"path_too_long"' /tmp/flitio-deep-body || fail "400 body is not path_too_long JSON: $(cat /tmp/flitio-deep-body)"

step "same file name in another folder gets no collision suffix (per-dir unique)"
printf 'form = "dir=other/sub"\nform = "file=@%s;filename=%s"\n' "$dir_fixture" "$dir_name" > "$TMP/upload-dir2.cfg"
resp="$(curl -fsS -K "$TMP/upload-dir2.cfg" "$BASE/upload")" || fail "POST /upload same name, other dir"
name="${resp#*\"name\":\"}"
name="${name%%\"*}"
[ "$name" = "$dir_name" ] || fail "per-dir uniqueness broken, expected $dir_name got: $name"

step "GET / serves the placeholder page"
headers="$(curl -fsSI "$BASE/")" || fail "GET /"
printf '%s' "$headers" | grep -qi '^HTTP/.* 200' || fail "GET / status not 200: $headers"
printf '%s' "$headers" | grep -qi '^content-type:.*text/html' || fail "GET / not text/html: $headers"
curl -fsS "$BASE/" | grep -qi 'flitio' || fail "GET / body has no flitio marker"

step "GET /styles.css and /js/app.js (root-relative assets, PR #24)"
headers="$(curl -fsSI "$BASE/styles.css")" || fail "GET /styles.css"
printf '%s' "$headers" | grep -qi '^HTTP/.* 200' || fail "/styles.css status not 200: $headers"
printf '%s' "$headers" | grep -qi '^content-type:.*text/css' || fail "/styles.css not text/css: $headers"
curl -fsS "$BASE/js/app.js" | grep -q 'initialize' || fail "GET /js/app.js has no module marker"

step "GET /favicon.ico (issue #81)"
headers="$(curl -fsSI "$BASE/favicon.ico")" || fail "GET /favicon.ico"
printf '%s' "$headers" | grep -qi '^HTTP/.* 200' || fail "/favicon.ico status not 200: $headers"
printf '%s' "$headers" | grep -qi '^content-type:.*image/x-icon' || fail "/favicon.ico not image/x-icon: $headers"

step "Cache-Control: no-store on success responses"
for path in /status /files / /styles.css /favicon.ico; do
  headers="$(curl -sS -D - -o /dev/null "$BASE$path")" || fail "headers for $path"
  printf '%s' "$headers" | grep -qi '^cache-control: no-store' || fail "$path missing Cache-Control: no-store: $headers"
done

echo "OK: all smoke checks passed"
exit 0
