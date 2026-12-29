#!/usr/bin/env bash
# Exercise the packaged standalone JAR, not the test classpath, with small-host JVM settings.
set -euo pipefail
jar=${1:?Pass the packaged API JAR}
base=http://127.0.0.1:18882
export PORT=18882 WORKER_HEAP=256m MAX_PDF_PAGES=2 MAX_UPLOAD_SIZE=5MB MAX_REQUEST_SIZE=6MB OCR_DPI=200 OMP_THREAD_LIMIT=1
export JAVA_TOOL_OPTIONS='-Xms32m -Xmx128m -XX:MaxDirectMemorySize=32m -XX:ReservedCodeCacheSize=48m -XX:ActiveProcessorCount=1 -Xss512k -Djava.awt.headless=true'
log=$(mktemp)
java -jar "$jar" --server.address=127.0.0.1 > "$log" 2>&1 &
pid=$!
trap 'kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; rm -f "$log"' EXIT
ready=false
for attempt in $(seq 1 60); do
  if curl -fsS --max-time 3 "$base/api/v1/health" > /dev/null 2>&1; then ready=true; break; fi
  if ! kill -0 "$pid" 2>/dev/null; then break; fi
  sleep 2
done
if [[ "$ready" != true ]]; then cat "$log"; exit 1; fi
curl -fsS --max-time 10 "$base/api/v1/health" |
  python3 -c 'import json,sys; r=json.load(sys.stdin); assert r["libraryVersion"]=="2.4.0" and r["coreRevision"]==open("core-revision.txt").read().strip(); print(r)'
source "$(dirname "$0")/remote-deploy-verify.sh"
verify_unified_ocr "$base"
for sample in statement invoice scanned; do
  case $sample in statement) mode=STREAM;; invoice) mode=LATTICE;; scanned) mode=OCRSTREAM;; esac
  curl -fsS --max-time 190 -H 'Content-Type: application/json' \
    -d "{\"sample\":\"$sample\",\"mode\":\"$mode\"}" "$base/api/v1/extract" |
    python3 -c 'import json,sys; r=json.load(sys.stdin); assert r["tables"]; print(r["mode"], len(r["tables"]), "tables")'
done
echo "Standalone candidate smoke passed (JVM limits, not host RAM measurement)."
