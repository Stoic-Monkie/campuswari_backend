#!/usr/bin/env bash
# Quick end-to-end check for a normalised SILO access key file.
# Verifies auth, anonymous-prefix read access, and denial outside the prefix.
set -euo pipefail

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
project_root="$(cd "$script_dir/.." && pwd)"

key_file=""
bucket="campuswaripublic"
private_bucket="campuswariprivate"
region="us-east-1"

usage() {
  cat <<'USAGE'
Usage:
  test_silo_access.sh [KEY_FILE] [OPTIONS]

Runs basic SILO checks using a normalised key file:
  1. Authenticated list buckets
  2. Upload a probe object under anonymousPrefix
  3. Anonymous GET of the probe (must be 200)
  4. Anonymous GET outside anonymousPrefix (must be 403)
  5. Anonymous GET in private bucket (must be 403)
  6. Cleanup probe object

Arguments:
  KEY_FILE               Path to normalised JSON
                         (default: secrets/silo/credentials.normalised.json)

Options:
  --bucket NAME          Bucket with anonymous prefix (default: campuswaripublic)
  --private-bucket NAME  Private bucket to verify denial (default: campuswariprivate)
  --region REGION        SigV4 region (default: us-east-1)
  -h, --help             Show this help.

Examples:
  ./scripts/test_silo_access.sh
  ./scripts/test_silo_access.sh secrets/silo/credentials.normalised.json
USAGE
  exit "${1:-1}"
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --bucket)         [[ $# -ge 2 ]] || { echo "error: --bucket needs a value" >&2; exit 1; }; bucket="$2"; shift 2 ;;
    --private-bucket) [[ $# -ge 2 ]] || { echo "error: --private-bucket needs a value" >&2; exit 1; }; private_bucket="$2"; shift 2 ;;
    --region)         [[ $# -ge 2 ]] || { echo "error: --region needs a value" >&2; exit 1; }; region="$2"; shift 2 ;;
    -h|--help)        usage 0 ;;
    -*)               echo "error: unknown option: $1" >&2; usage 1 ;;
    *)
      [[ -z "$key_file" ]] || { echo "error: only one KEY_FILE allowed" >&2; exit 1; }
      key_file="$1"; shift ;;
  esac
done

if [[ -z "$key_file" ]]; then
  key_file="$project_root/secrets/silo/credentials.normalised.json"
fi

command -v jq >/dev/null || { echo "error: jq is not installed (sudo apt install jq)" >&2; exit 1; }
command -v curl >/dev/null || { echo "error: curl is not installed" >&2; exit 1; }
[[ -f "$key_file" ]] || { echo "error: key file not found: $key_file" >&2; exit 1; }

URL=$(jq -r '.siloUrl // .url // empty' "$key_file")
ACCESS=$(jq -r '.accessKey // empty' "$key_file")
SECRET=$(jq -r '.secretKey // empty' "$key_file")
PREFIX=$(jq -r '.anonymousPrefix // empty' "$key_file")

[[ -n "$URL" ]] || { echo "error: missing siloUrl/url in $key_file" >&2; exit 1; }
[[ -n "$ACCESS" ]] || { echo "error: missing accessKey in $key_file" >&2; exit 1; }
[[ -n "$SECRET" ]] || { echo "error: missing secretKey in $key_file" >&2; exit 1; }
[[ -n "$PREFIX" ]] || { echo "error: anonymousPrefix is empty in $key_file (set it to e.g. public/)" >&2; exit 1; }

tmp_dir="$(mktemp -d)"
probe_key="${PREFIX}silo-probe-$$-${RANDOM}.txt"
outside_key="outside-prefix-$$-${RANDOM}.txt"
payload="silo-anon-test-ok-$$"
uploaded=0

cleanup() {
  if [[ $uploaded -eq 1 ]]; then
    curl -sS --aws-sigv4 "aws:amz:${region}:s3" \
      --user "$ACCESS:$SECRET" \
      -X DELETE \
      "$URL/${bucket}/${probe_key}" \
      -o /dev/null || true
  fi
  rm -rf -- "$tmp_dir"
}
trap cleanup EXIT

fail() {
  local msg="$1" code="${2:-}" body_file="${3:-}"
  echo "[FAIL] $msg${code:+ (HTTP $code)}" >&2
  if [[ -n "$body_file" && -s "$body_file" ]]; then
    echo "       response: $(tr '\n' ' ' < "$body_file" | cut -c1-300)" >&2
  fi
  exit 1
}

echo "Testing key: $key_file"
echo "Endpoint   : $URL"
echo "Bucket     : $bucket (private check: $private_bucket)"
echo "Prefix     : $PREFIX"
echo

# 1. Auth + list buckets
code=$(curl -sS --aws-sigv4 "aws:amz:${region}:s3" \
  --user "$ACCESS:$SECRET" \
  -o "$tmp_dir/buckets.xml" -w '%{http_code}' \
  "$URL/")
[[ "$code" == "200" ]] || fail "authenticated list buckets" "$code" "$tmp_dir/buckets.xml"
buckets=$(grep -oP '(?<=<Name>)[^<]+' "$tmp_dir/buckets.xml" | paste -sd ', ' -)
echo "[PASS] Authenticated list buckets (HTTP 200)"
echo "       Buckets: ${buckets:-<none>}"
grep -q "<Name>${bucket}</Name>" "$tmp_dir/buckets.xml" || fail "bucket '$bucket' not found in bucket list"

# 2. Upload probe under anonymous prefix
code=$(printf '%s' "$payload" | curl -sS --aws-sigv4 "aws:amz:${region}:s3" \
  --user "$ACCESS:$SECRET" \
  -X PUT --data-binary @- \
  -o "$tmp_dir/put.err" -w '%{http_code}' \
  "$URL/${bucket}/${probe_key}")
[[ "$code" == "200" || "$code" == "201" || "$code" == "204" ]] || fail "upload probe object" "$code" "$tmp_dir/put.err"
uploaded=1
echo "[PASS] Upload probe under prefix (HTTP $code): ${bucket}/${probe_key}"

# 3. Anonymous GET of probe
code=$(curl -sS \
  -o "$tmp_dir/get.out" -w '%{http_code}' \
  "$URL/${bucket}/${probe_key}")
[[ "$code" == "200" ]] || fail "anonymous GET under prefix" "$code" "$tmp_dir/get.out"
[[ "$(cat "$tmp_dir/get.out")" == "$payload" ]] || fail "anonymous GET body mismatch"
echo "[PASS] Anonymous GET under prefix (HTTP 200, body matches)"

# 4. Anonymous GET outside prefix must be denied
code=$(curl -sS \
  -o "$tmp_dir/outside.out" -w '%{http_code}' \
  "$URL/${bucket}/${outside_key}")
[[ "$code" == "403" ]] || fail "anonymous GET outside prefix should be 403" "$code" "$tmp_dir/outside.out"
echo "[PASS] Anonymous GET outside prefix denied (HTTP 403)"

# 5. Anonymous GET in private bucket must be denied
if echo "$buckets" | grep -qw "$private_bucket"; then
  code=$(curl -sS \
    -o "$tmp_dir/private.out" -w '%{http_code}' \
    "$URL/${private_bucket}/${outside_key}")
  [[ "$code" == "403" ]] || fail "anonymous GET in $private_bucket should be 403" "$code" "$tmp_dir/private.out"
  echo "[PASS] Anonymous GET in private bucket denied (HTTP 403)"
else
  echo "[SKIP] Private bucket '$private_bucket' not present"
fi

# 6. Cleanup probe now and disarm trap cleanup for it
code=$(curl -sS --aws-sigv4 "aws:amz:${region}:s3" \
  --user "$ACCESS:$SECRET" \
  -X DELETE \
  -o "$tmp_dir/del.err" -w '%{http_code}' \
  "$URL/${bucket}/${probe_key}")
[[ "$code" == "204" || "$code" == "200" ]] || fail "cleanup probe object" "$code" "$tmp_dir/del.err"
uploaded=0
echo "[PASS] Cleanup probe object (HTTP $code)"

echo
echo "All checks passed."
