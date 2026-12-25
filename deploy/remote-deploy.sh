#!/usr/bin/env bash
# Executed by GitHub Actions over authenticated, host-key-pinned SSH.
set -euo pipefail
release=${1:?Commit SHA required}
domain=${2:?HTTPS DNS name required}
origins=${3:-https://extractpdf4j.github.io}
[[ "$release" =~ ^[a-f0-9]{40}$ ]] || exit 2
[[ "$domain" =~ ^[a-zA-Z0-9]([a-zA-Z0-9.-]*[a-zA-Z0-9])?$ && "$domain" == *.* ]] || exit 2
[[ "$origins" =~ ^https://[a-zA-Z0-9.-]+(:[0-9]+)?(,https://[a-zA-Z0-9.-]+(:[0-9]+)?)*$ ]] || exit 2
cd "$(dirname "$(realpath "$0")")"
source ./container-engine.sh
source ./remote-deploy-verify.sh
if [[ $(awk '/MemTotal/ {print $2}' /proc/meminfo) -lt 4000000 ]]; then
  exec bash ./remote-deploy-small.sh "$release" "$domain" "$origins"
fi
for tool in docker curl flock python3; do command -v "$tool" >/dev/null; done
[[ -d /opt/extractpdf4j && -w /opt/extractpdf4j ]] || { echo 'Run bootstrap-ubuntu.sh first.'; exit 1; }
exec 9>/opt/extractpdf4j/deploy.lock
flock -n 9 || { echo 'Another deployment is running.'; exit 1; }
docker info >/dev/null
[[ $(awk '/MemTotal/ {print $2}' /proc/meminfo) -ge 4000000 ]] || { echo 'Candidate validation needs at least 4 GiB RAM; use the A1 6 GB VM.'; exit 1; }
# Build the runtime natively on the VM: supports both ARM64 and AMD64.
sha256sum -c app.jar.sha256
docker build -f Dockerfile.runtime -t "extractpdf4j-api:$release" .
# Start on a separate loopback port. The running API stays up during validation.
docker rm -f extractpdf4j-candidate >/dev/null 2>&1 || true
docker run -d --name extractpdf4j-candidate --read-only --tmpfs /tmp:rw,exec,nosuid,nodev,size=192m,mode=1777 --cap-drop ALL --security-opt no-new-privileges --memory=2g --cpus=1 --pids-limit=256 \
  -p 127.0.0.1:18080:8080 -e "ALLOWED_ORIGINS=$origins" \
  --label "org.opencontainers.image.revision=$release" "extractpdf4j-api:$release" >/dev/null
cleanup_candidate() { docker rm -f extractpdf4j-candidate >/dev/null 2>&1 || true; }
trap cleanup_candidate EXIT
healthy() {
  local port=$1
  for attempt in $(seq 1 45); do
    if curl --fail --silent --max-time 3 "http://127.0.0.1:$port/api/v1/health" >/dev/null; then return 0; fi
    sleep 2
  done
  return 1
}
healthy 18080 || { echo 'Candidate did not become healthy. Existing deployment retained.'; exit 1; }
# Exercise real extraction and native dependencies before replacing the live container.
for sample in statement invoice scanned; do
  case $sample in statement) mode=STREAM;; invoice) mode=LATTICE;; scanned) mode=OCRSTREAM;; esac
  curl --fail --silent --show-error --max-time 190 \
    -H 'Content-Type: application/json' \
    -d "{\"sample\":\"$sample\",\"mode\":\"$mode\"}" \
    http://127.0.0.1:18080/api/v1/extract > "$sample-result.json"
  # Check results without printing any document contents to the CI logs.
  # Reject empty results without printing document contents.
  grep -Eq '"tables"[[:space:]]*:[[:space:]]*\[[[:space:]]*\{' "$sample-result.json" || { echo "No tables returned for $sample"; exit 1; }
  rm "$sample-result.json"
done
verify_unified_ocr http://127.0.0.1:18080 || { echo "Candidate OCR failed; existing deployment retained."; exit 1; }
cleanup_candidate
trap - EXIT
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
if ! docker run -d --name extractpdf4j-api --read-only --tmpfs /tmp:rw,exec,nosuid,nodev,size=192m,mode=1777 --cap-drop ALL --security-opt no-new-privileges --restart unless-stopped --memory=2g --cpus=1 --pids-limit=256 \
  -p 127.0.0.1:8080:8080 -e "ALLOWED_ORIGINS=$origins" \
  --label "org.opencontainers.image.revision=$release" "extractpdf4j-api:$release" >/dev/null; then
  exit 1
fi
if ! healthy 8080; then echo 'API health check failed.'; exit 1; fi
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
  docker run -d --name extractpdf4j-proxy --restart unless-stopped --network host \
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
