#!/usr/bin/env bash
set -euo pipefail

# Submit changed or all indexable offzone.app URLs to IndexNow (Bing, Yandex, Naver, Seznam, Yep).
# Zero-cost endpoint; no API key account needed beyond hosting docs/<KEY>.txt.

HOST="offzone.app"
KEY="a8f4c2e19b7d4036e51a89c7f204d6b8"
KEY_LOCATION="https://${HOST}/${KEY}.txt"
ENDPOINT="https://api.indexnow.org/indexnow"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
SITEMAP_FILE="${REPO_ROOT}/docs/sitemap.xml"

if [[ ! -f "${REPO_ROOT}/docs/${KEY}.txt" ]]; then
  echo "Error: IndexNow key file docs/${KEY}.txt not found." >&2
  exit 1
fi

if [[ $# -gt 0 ]]; then
  URL_ARGS=("$@")
else
  URL_ARGS=()
  while IFS= read -r line; do
    URL_ARGS+=("${line}")
  done < <(python3 -c '
import xml.etree.ElementTree as ET, sys
tree = ET.parse(sys.argv[1])
ns = {"s": "http://www.sitemaps.org/schemas/sitemap/0.9"}
for loc in tree.findall(".//s:loc", ns):
    if loc.text:
        print(loc.text.strip())
' "${SITEMAP_FILE}")
fi

if [[ ${#URL_ARGS[@]} -eq 0 ]]; then
  echo "Error: No URLs found to submit." >&2
  exit 1
fi

PAYLOAD="$(python3 -c '
import json, sys
host = sys.argv[1]
key = sys.argv[2]
key_location = sys.argv[3]
urls = sys.argv[4:]
print(json.dumps({
    "host": host,
    "key": key,
    "keyLocation": key_location,
    "urlList": urls,
}, indent=2))
' "${HOST}" "${KEY}" "${KEY_LOCATION}" "${URL_ARGS[@]}")"

echo "Submitting ${#URL_ARGS[@]} URL(s) to ${ENDPOINT}..."
HTTP_CODE="$(curl -sS -o /tmp/indexnow_resp.txt -w "%{http_code}" \
  -X POST "${ENDPOINT}" \
  -H "Content-Type: application/json; charset=utf-8" \
  -d "${PAYLOAD}")"

echo "HTTP status: ${HTTP_CODE}"
if [[ -s /tmp/indexnow_resp.txt ]]; then
  cat /tmp/indexnow_resp.txt
  echo ""
fi

if [[ "${HTTP_CODE}" != "200" && "${HTTP_CODE}" != "202" ]]; then
  echo "Warning: IndexNow returned non-success status ${HTTP_CODE}." >&2
  exit 1
fi
