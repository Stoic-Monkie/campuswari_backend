#!/usr/bin/env bash
# Writes the API description to docs/frontend/openapi.json (pretty printed), generated from the real controllers.
# Needs the test database, like the normal build. Run from anywhere:  scripts/export-openapi.sh
# Then, in the frontend project, for example:  npx openapi-typescript ../CampusWari/docs/frontend/openapi.json -o src/api/schema.d.ts
set -euo pipefail
cd "$(dirname "$0")/.."
./mvnw -q -Dtest=OpenApiSpecIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test
mkdir -p docs/frontend
python3 -m json.tool target/openapi/openapi.json > docs/frontend/openapi.json
echo "wrote docs/frontend/openapi.json ($(wc -c < docs/frontend/openapi.json) bytes)"
