#!/usr/bin/env bash
# Experimental 1 GB profile: stop the previous API before building/starting its replacement.
set -euo pipefail
release=${1:?}; domain=${2:?}; origins=${3:?}
[[ "$release" =~ ^[a-f0-9]{40}$ ]] || exit 2
[[ "$domain" =~ ^[a-zA-Z0-9]([a-zA-Z0-9.-]*[a-zA-Z0-9])?$ && "$domain" == *.* ]] || exit 2
[[ "$origins" =~ ^https://[a-zA-Z0-9.-]+(:[0-9]+)?(,https://[a-zA-Z0-9.-]+(:[0-9]+)?)*$ ]] || exit 2
cd "$(dirname "$(realpath "$0")")"
source ./container-engine.sh
source ./remote-deploy-verify.sh
for tool in docker curl flock python3; do command -v "$tool" >/dev/null; done
[[ $(awk '/MemTotal/ {print $2}' /proc/meminfo) -ge 800000 ]] || { echo 'At least 1 GB VM required.'; exit 1; }
[[ -d /opt/extractpdf4j && -w /opt/extractpdf4j ]] || { echo 'Run the bootstrap first.'; exit 1; }
exec 9>/opt/extractpdf4j/deploy.lock
flock -n 9 || { echo 'Another deployment is running.'; exit 1; }
docker info >/dev/null
sha256sum -c app.jar.sha256
healthy() {
 for attempt in $(seq 1 60); do
  curl --fail --silent --max-time 3 http://127.0.0.1:8080/api/v1/health >/dev/null && return 0
  sleep 2
 done
 return 1
}
# Snapshot the current proxy config for this deployment only.
rm -f /opt/extractpdf4j/Caddyfile.previous
if [[ -f /opt/extractpdf4j/Caddyfile ]]; then cp /opt/extractpdf4j/Caddyfile /opt/extractpdf4j/Caddyfile.previous; fi
# Keep exactly one previous container available for rollback.
docker rm -f extractpdf4j-previous >/dev/null 2>&1 || true
previous=false
if docker container inspect extractpdf4j-api >/dev/null 2>&1; then
  docker stop -t 190 extractpdf4j-api >/dev/null
  docker rename extractpdf4j-api extractpdf4j-previous
  previous=true
fi
rollback() {
  docker rm -f extractpdf4j-api >/dev/null 2>&1 || true
  if $previous; then
    docker rename extractpdf4j-previous extractpdf4j-api
    docker start extractpdf4j-api >/dev/null
  fi
}
on_exit() {
  local code=$?
  if [[ $code -ne 0 ]]; then
    rollback
    if [[ -f /opt/extractpdf4j/Caddyfile.previous ]]; then
      cat /opt/extractpdf4j/Caddyfile.previous > /opt/extractpdf4j/Caddyfile
      docker exec extractpdf4j-proxy caddy reload --config /etc/caddy/Caddyfile --adapter caddyfile >/dev/null 2>&1 || true
    fi
    echo 'Deployment failed; restored previous API when available.'
  fi
}
trap on_exit EXIT
# The previous API is stopped: no candidate/live overlap on a 1 GB VM.
docker build -f Dockerfile.runtime -t "extractpdf4j-api:$release" .
if ! docker run -d --name extractpdf4j-api --read-only --tmpfs /tmp:rw,exec,nosuid,nodev,size=192m,mode=1777 --cap-drop ALL --security-opt no-new-privileges --restart unless-stopped --memory=700m --cpus=1 --pids-limit=256 \
  -p 127.0.0.1:8080:8080 -e "ALLOWED_ORIGINS=$origins" \
  -e 'JAVA_TOOL_OPTIONS=-Xms32m -Xmx128m -XX:MaxDirectMemorySize=32m -XX:ReservedCodeCacheSize=48m -XX:ActiveProcessorCount=1 -Xss512k -Djava.awt.headless=true' \
  -e WORKER_HEAP=256m -e MAX_PDF_PAGES=2 -e MAX_UPLOAD_SIZE=5MB -e MAX_REQUEST_SIZE=6MB -e OCR_DPI=200 \
  --label "org.opencontainers.image.revision=$release" "extractpdf4j-api:$release" >/dev/null; then
  exit 1
fi
if ! healthy; then echo 'API health check failed.'; exit 1; fi
# Verify all parser native dependencies on this host. OCR quality is not a benchmark.
for sample in statement invoice scanned; do
 case $sample in statement) mode=STREAM;; invoice) mode=LATTICE;; scanned) mode=OCRSTREAM;; esac
 curl --fail --silent --show-error --max-time 190 -H 'Content-Type: application/json' \
  -d "{\"sample\":\"$sample\",\"mode\":\"$mode\"}" \
  http://127.0.0.1:8080/api/v1/extract > "$sample-result.json"
 grep -Eq '"tables"[[:space:]]*:[[:space:]]*\[[[:space:]]*\{' "$sample-result.json" || { echo "No output for $sample"; exit 1; }
 rm "$sample-result.json"
done
verify_unified_ocr http://127.0.0.1:8080 || { echo "Candidate OCR failed."; exit 1; }
# Caddy manages HTTPS certificates for the supplied DNS name. The API remains loopback-only.
printf '%s {\n  reverse_proxy 127.0.0.1:8080\n}\n' "$domain" > /opt/extractpdf4j/Caddyfile.next
docker run --rm -v /opt/extractpdf4j/Caddyfile.next:/etc/caddy/Caddyfile:ro,Z docker.io/library/caddy:2 \
  caddy validate --config /etc/caddy/Caddyfile --adapter caddyfile
# Preserve the bind-mounted inode when reloading an existing proxy.
cat /opt/extractpdf4j/Caddyfile.next > /opt/extractpdf4j/Caddyfile
if docker container inspect extractpdf4j-proxy >/dev/null 2>&1; then
  docker start extractpdf4j-proxy >/dev/null
  docker exec extractpdf4j-proxy caddy reload --config /etc/caddy/Caddyfile --adapter caddyfile
else
  docker run -d --name extractpdf4j-proxy --restart unless-stopped --memory=96m --network host \
    -v /opt/extractpdf4j/Caddyfile:/etc/caddy/Caddyfile:ro,Z \
    -v extractpdf4j-caddy-data:/data -v extractpdf4j-caddy-config:/config docker.io/library/caddy:2 >/dev/null
fi
if ! curl --fail --silent --show-error --retry 12 --retry-all-errors --retry-delay 5 --max-time 10 "https://$domain/api/v1/health" >/dev/null; then
  echo 'Public HTTPS check failed.'; exit 1
fi
verify_unified_ocr "https://$domain" || { echo "Public HTTPS OCR verification failed."; exit 1; }
printf '%s\n' "$release" > /opt/extractpdf4j/current-release
trap - EXIT
# Delete older application images while retaining the active and rollback images.
for image in $(docker images --format '{{.Repository}}:{{.Tag}}' extractpdf4j-api); do
  [[ "$image" == "extractpdf4j-api:$release" ]] && continue
  docker image rm "$image" >/dev/null 2>&1 || true
done
printf 'Deployment healthy: https://%s/api/v1/health\n' "$domain"
