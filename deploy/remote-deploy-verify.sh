#!/usr/bin/env bash
# Sourced by both Oracle deployment profiles and the CI runtime acceptance job.
# Synthetic sample only; never print returned document contents.
verify_unified_ocr() {
  local base=${1:?API base URL required}
  curl --fail --silent --show-error --max-time 10 "$base/api/v1/modes" |
    python3 -c 'import json,sys; assert "OCR" in json.load(sys.stdin), "Unified OCR capability missing"' || return 1
  curl --fail --silent --show-error --max-time 190 -H 'Content-Type: application/json' \
    -d '{"sample":"scanned","mode":"OCR"}' "$base/api/v1/extract" |
    python3 -c 'import json,sys; r=json.load(sys.stdin); d=r.get("document") or {}; t=d.get("text","").lower(); assert r.get("mode")=="OCR" and d.get("pages") and "salary credit" in t and "26250.00" in t, "Synthetic unified OCR verification failed"' || return 1
}
