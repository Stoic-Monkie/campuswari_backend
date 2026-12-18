#!/usr/bin/env bash
# Normalise a SILO access-key JSON file into the format the CampusWari app reads.
# Schema reference: scripts/template/silo_accesskey.json
set -euo pipefail

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
template="$script_dir/template/silo_accesskey.json"

in=""
out=""
force=0
anonymous_prefix=""
anonymous_prefix_set=0

usage() {
  cat <<'EOF'
Usage:
  normalise_silo_access_key.sh INPUT_FILE [OPTIONS]

Converts a SILO credential JSON file (as downloaded from the SILO console)
into the normalised SILO access file the app reads.

Accepted input formats:
  {"url":"https://...","accessKey":"...","secretKey":"...","api":"s3v4","path":"auto"}
  {"siloUrl":"https://...","accessKey":"...","secretKey":"...","api":"s3v4","path":"auto","anonymousPrefix":"public/"}

Output format (see scripts/template/silo_accesskey.json):
  {"siloUrl":"https://...","accessKey":"...","secretKey":"...","api":"s3v4","path":"auto","anonymousPrefix":"..."}

Options:
  --out PATH                 Write the normalised file to PATH.
                             Default: beside INPUT_FILE as <name>.normalised.json
  --force                    Overwrite the output file if it already exists.
  --anonymous-prefix PREFIX  Set anonymousPrefix in the output (alias: --prefix).
  -h, --help                 Show this help.

Examples:
  ./scripts/normalise_silo_access_key.sh ~/Downloads/credentials.json
  ./scripts/normalise_silo_access_key.sh credentials.json --anonymous-prefix public/
  ./scripts/normalise_silo_access_key.sh credentials.json --out secrets/silo/silo_acess.json --force

Security:
  Output contains a secret and is written with mode 600.
  The input file is left untouched.
  Requires jq: sudo apt install jq
EOF
  exit "${1:-1}"
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --out)
      [[ $# -ge 2 ]] || { echo "error: --out needs a path" >&2; exit 1; }
      out="$2"; shift 2 ;;
    --force) force=1; shift ;;
    --anonymous-prefix|--prefix)
      [[ $# -ge 2 ]] || { echo "error: $1 needs a value" >&2; exit 1; }
      anonymous_prefix="$2"; anonymous_prefix_set=1; shift 2 ;;
    -h|--help) usage 0 ;;
    --)
      shift
      while [[ $# -gt 0 ]]; do
        [[ -z "$in" ]] || { echo "error: only one input file is allowed" >&2; exit 1; }
        in="$1"; shift
      done ;;
    -*) echo "error: unknown option: $1" >&2; usage 1 ;;
    *)
      [[ -z "$in" ]] || { echo "error: only one input file is allowed" >&2; exit 1; }
      in="$1"; shift ;;
  esac
done

[[ -n "$in" ]] || { echo "error: missing INPUT_FILE" >&2; usage 1; }
command -v jq >/dev/null || { echo "error: jq is not installed (sudo apt install jq)" >&2; exit 1; }
[[ -f "$in" ]] || { echo "error: input file not found: $in" >&2; exit 1; }
[[ -f "$template" ]] || { echo "error: template not found: $template" >&2; exit 1; }

jq -e '.credentialFormat and .siloAccessFormat' "$template" >/dev/null \
  || { echo "error: invalid template: $template (expected credentialFormat and siloAccessFormat)" >&2; exit 1; }

normalized="$(jq -e -c \
  --slurpfile tpl "$template" \
  --arg prefix "$anonymous_prefix" \
  --argjson prefix_set "$anonymous_prefix_set" '
    def valid:
      if type == "string" then (length > 0 and (startswith("<") | not)) else false end;
    ($tpl[0].siloAccessFormat // {}) as $t |
    (.siloUrl // .url) as $url |
    select(($url | valid) and (.accessKey | valid) and (.secretKey | valid)) |
    {
      siloUrl: $url,
      accessKey: .accessKey,
      secretKey: .secretKey,
      api: (.api // $t.api // "s3v4"),
      path: (.path // $t.path // "auto"),
      anonymousPrefix: (if $prefix_set == 1 then $prefix else (.anonymousPrefix // $t.anonymousPrefix // "") end)
    }
  ' "$in")" || {
    echo "error: $in is not valid SILO credentials (need non-empty url/siloUrl, accessKey and secretKey)" >&2
    exit 1
  }

if [[ -z "$out" ]]; then
  in_dir="$(dirname -- "$in")"
  in_base="$(basename -- "$in")"
  if [[ "$in_base" == *.json ]]; then
    stem="${in_base%.json}"
  else
    stem="$in_base"
  fi
  out="$in_dir/${stem}.normalised.json"
fi

if [[ -e "$out" && $force -ne 1 ]]; then
  echo "error: output already exists: $out (use --force to overwrite)" >&2
  exit 1
fi

out_dir="$(dirname -- "$out")"
mkdir -p -- "$out_dir"
tmp="$(umask 077 && mktemp "$out_dir/.silo-key.XXXXXX")"
trap 'rm -f -- "$tmp"' EXIT
printf '%s\n' "$normalized" > "$tmp"
chmod 600 -- "$tmp"
mv -f -- "$tmp" "$out"
trap - EXIT

echo "wrote $out (mode 600)"
echo "siloUrl: $(jq -r .siloUrl "$out")"
echo "anonymousPrefix: $(jq -r .anonymousPrefix "$out")"