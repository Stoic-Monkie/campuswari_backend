#!/usr/bin/env bash
set -euo pipefail

DEFAULT_DIR="secrets"
SECRETS_DIR=""
FORCE=false
PROMPT=false

usage() {
  cat <<EOF
Usage: $(basename "$0") [OPTIONS]

Generate an ES256 key pair (private in PKCS#8, public in SPKI) for
Spring Boot / Nimbus JOSE.

Options:
  -d, --dir DIR     Output directory (default: $DEFAULT_DIR)
  -p, --prompt      Prompt for the output directory
  -f, --force       Overwrite existing files without prompting
  -h, --help        Show this help

Examples:
  $(basename "$0")                       # writes to ./$DEFAULT_DIR
  $(basename "$0") -p                    # prompts for directory
  $(basename "$0") -d config/keys -f     # overwrites config/keys
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    -d|--dir)    SECRETS_DIR="${2:?--dir requires a value}"; shift 2 ;;
    -p|--prompt) PROMPT=true; shift ;;
    -f|--force)  FORCE=true; shift ;;
    -h|--help)   usage; exit 0 ;;
    --)          shift; break ;;
    *)           echo "Unknown option: $1" >&2; usage >&2; exit 1 ;;
  esac
done

# Interactive prompt for the output directory (shows default).
if $PROMPT; then
  read -rp "Output directory [$DEFAULT_DIR]: " input
  SECRETS_DIR="${input:-$DEFAULT_DIR}"
fi
SECRETS_DIR="${SECRETS_DIR:-$DEFAULT_DIR}"

PRIV_KEY="$SECRETS_DIR/ec-private.pem"
PUB_KEY="$SECRETS_DIR/ec-public.pem"

# Refuse to clobber existing keys unless --force or the user confirms.
if [[ -e "$PRIV_KEY" || -e "$PUB_KEY" ]]; then
  if ! $FORCE; then
    if [[ -t 0 ]]; then
      read -rp "Keys already exist in '$SECRETS_DIR'. Overwrite? [y/N] " ans
      case "$ans" in
        [yY]|[yY][eE][sS]) ;;
        *) echo "Aborted."; exit 1 ;;
      esac
    else
      echo "Error: keys already exist in '$SECRETS_DIR'. Re-run with --force to overwrite." >&2
      exit 1
    fi
  fi
fi

mkdir -p "$SECRETS_DIR"

# Use a temp file for the intermediate SEC1 key so a failure never leaves
# a half-written private key in the output directory.
TMP_SEC1="$(mktemp)"
trap 'rm -f "$TMP_SEC1"' EXIT

echo "Generating ES256 private key (SEC1 format)..."
openssl ecparam -name prime256v1 -genkey -noout -out "$TMP_SEC1"

echo "Converting private key to PKCS#8 format (required by Spring/Nimbus)..."
openssl pkcs8 -topk8 -nocrypt -in "$TMP_SEC1" -out "$PRIV_KEY"

echo "Generating public key..."
openssl ec -in "$TMP_SEC1" -pubout -out "$PUB_KEY"

# Lock down the private key
chmod 600 "$PRIV_KEY"
chmod 644 "$PUB_KEY"

echo "✅ Keys successfully generated in '$SECRETS_DIR/'"
echo "   Private: $PRIV_KEY"
echo "   Public:  $PUB_KEY"
echo
echo "Spring Boot will find them at file:./$SECRETS_DIR/ec-private.pem and file:./$SECRETS_DIR/ec-public.pem"
