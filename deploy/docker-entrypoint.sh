#!/bin/sh
# Runs inside the container before the app starts.
#
#  1. JWT signing keys, first match wins:
#       a. JWT_PRIVATE_KEY_B64 + JWT_PUBLIC_KEY_B64 in the environment (put there by make_environment.py):
#          decoded into a private temp folder, nothing is written to /app/secrets.
#       b. ec-private.pem + ec-public.pem already in /app/secrets: reused, never overwritten.
#       c. neither: generate-keys.sh creates them in /app/secrets (only when missing).
#  2. Media (SILO) settings: MEDIA_S3_* from the environment win. Only what is missing is read
#     from the SILO key file (SILO_KEY_FILE, default secrets/silo/silo_acess.json), if it exists.
set -e
cd /app

# ---------------------------------------------------------------- 1. JWT keys
if [ -n "${JWT_PRIVATE_KEY_B64:-}" ] || [ -n "${JWT_PUBLIC_KEY_B64:-}" ]; then
  if [ -z "${JWT_PRIVATE_KEY_B64:-}" ] || [ -z "${JWT_PUBLIC_KEY_B64:-}" ]; then
    echo "[entrypoint] ERROR: set both JWT_PRIVATE_KEY_B64 and JWT_PUBLIC_KEY_B64, or neither." >&2
    exit 1
  fi
  KEY_DIR="$(mktemp -d)"          # mode 700, inside /tmp (writable for whatever user the container runs as)
  ( umask 077
    printf '%s' "$JWT_PRIVATE_KEY_B64" | base64 -d > "$KEY_DIR/ec-private.pem"
    printf '%s' "$JWT_PUBLIC_KEY_B64"  | base64 -d > "$KEY_DIR/ec-public.pem" )
  for f in ec-private.pem ec-public.pem; do
    if ! grep -q -e '-----BEGIN' "$KEY_DIR/$f"; then
      echo "[entrypoint] ERROR: $f decoded from the environment is not a PEM file. Re-run make_environment.py." >&2
      exit 1
    fi
  done
  export JWT_PRIVATE_KEY="file:$KEY_DIR/ec-private.pem"
  export JWT_PUBLIC_KEY="file:$KEY_DIR/ec-public.pem"
  echo "[entrypoint] JWT keys loaded from the environment"
else
  if [ ! -f secrets/ec-private.pem ] || [ ! -f secrets/ec-public.pem ]; then
    echo "[entrypoint] JWT keys not found in the environment or in /app/secrets, generating with generate-keys.sh"
    ./generate-keys.sh
    echo "[entrypoint] NOTE: keep /app/secrets mounted so these keys survive a restart (a new pair signs everyone out)."
  else
    echo "[entrypoint] JWT keys found in /app/secrets, reusing them"
  fi
  export JWT_PRIVATE_KEY="${JWT_PRIVATE_KEY:-file:./secrets/ec-private.pem}"
  export JWT_PUBLIC_KEY="${JWT_PUBLIC_KEY:-file:./secrets/ec-public.pem}"
fi

# ---------------------------------------------------------------- 2. Media (SILO)
if [ -n "${MEDIA_S3_ENDPOINT:-}" ] && [ -n "${MEDIA_S3_ACCESS_KEY_ID:-}" ] && [ -n "${MEDIA_S3_SECRET_ACCESS_KEY:-}" ]; then
  echo "[entrypoint] media settings come from the environment"
  export MEDIA_PUBLIC_BASE_URL="${MEDIA_PUBLIC_BASE_URL:-$MEDIA_S3_ENDPOINT/${MEDIA_PUBLIC_BUCKET:-campuswaripublic}}"
else
  SILO_FILE="${SILO_KEY_FILE:-secrets/silo/silo_acess.json}"
  if [ -f "$SILO_FILE" ]; then
    echo "[entrypoint] loading missing media settings from $SILO_FILE"
    SILO_URL="$(jq -r '.siloUrl' "$SILO_FILE")"
    SILO_URL="${SILO_URL%/}"
    export MEDIA_S3_ENDPOINT="${MEDIA_S3_ENDPOINT:-$SILO_URL}"
    export MEDIA_PUBLIC_BASE_URL="${MEDIA_PUBLIC_BASE_URL:-$SILO_URL/${MEDIA_PUBLIC_BUCKET:-campuswaripublic}}"
    export MEDIA_S3_ACCESS_KEY_ID="${MEDIA_S3_ACCESS_KEY_ID:-$(jq -r '.accessKey' "$SILO_FILE")}"
    export MEDIA_S3_SECRET_ACCESS_KEY="${MEDIA_S3_SECRET_ACCESS_KEY:-$(jq -r '.secretKey' "$SILO_FILE")}"
  else
    echo "[entrypoint] no MEDIA_S3_* in the environment and no SILO key file at $SILO_FILE; using whatever MEDIA_* is set"
  fi
fi

export SERVER_PORT="${SERVER_PORT:-${PORT:-8080}}"

export SERVER_PORT="${SERVER_PORT:-${PORT:-8080}}"

exec java -jar /app/app.jar
