#!/usr/bin/env bash
# GitHub runner entry point. Required values come from environment secrets/variables.
set -euo pipefail
: "${OCI_SSH_HOST:?Set OCI_SSH_HOST}"
: "${OCI_SSH_USER:?Set OCI_SSH_USER}"
: "${OCI_SSH_PRIVATE_KEY:?Set OCI_SSH_PRIVATE_KEY}"
: "${OCI_SSH_KNOWN_HOSTS:?Set OCI_SSH_KNOWN_HOSTS}"
: "${OCI_API_DOMAIN:?Set OCI_API_DOMAIN}"
: "${GITHUB_SHA:?Missing commit SHA}"
port=${OCI_SSH_PORT:-22}
origins=${OCI_ALLOWED_ORIGINS:-https://extractpdf4j.github.io}
[[ "$OCI_SSH_HOST" =~ ^[a-zA-Z0-9][a-zA-Z0-9.-]*$ ]] || exit 2
[[ "$OCI_SSH_USER" =~ ^[a-z_][a-z0-9_-]*$ ]] || exit 2
[[ "$port" =~ ^[0-9]{1,5}$ ]] && ((10#$port > 0 && 10#$port < 65536)) || exit 2
[[ "$GITHUB_SHA" =~ ^[a-f0-9]{40}$ ]] || exit 2
[[ "$OCI_API_DOMAIN" =~ ^[a-zA-Z0-9]([a-zA-Z0-9.-]*[a-zA-Z0-9])?$ && "$OCI_API_DOMAIN" == *.* ]] || exit 2
[[ "$origins" =~ ^https://[a-zA-Z0-9.-]+(:[0-9]+)?(,https://[a-zA-Z0-9.-]+(:[0-9]+)?)*$ ]] || exit 2
keydir=$(mktemp -d)
remote=''
cleanup() {
  local code=$?
  if [[ -n "$remote" ]]; then "${ssh_cmd[@]}" "rm -rf -- '$remote'" >/dev/null 2>&1 || true; fi
  rm -rf -- "$keydir"
  return "$code"
}
trap cleanup EXIT
printf '%s\n' "$OCI_SSH_PRIVATE_KEY" > "$keydir/key"
printf '%s\n' "$OCI_SSH_KNOWN_HOSTS" > "$keydir/known_hosts"
chmod 600 "$keydir/key" "$keydir/known_hosts"
options=(-i "$keydir/key" -o BatchMode=yes -o IdentitiesOnly=yes -o StrictHostKeyChecking=yes -o "UserKnownHostsFile=$keydir/known_hosts" -o ConnectTimeout=20 -o ServerAliveInterval=30 -o ServerAliveCountMax=10)
ssh_cmd=(ssh "${options[@]}" -p "$port" "$OCI_SSH_USER@$OCI_SSH_HOST")
remote=$("${ssh_cmd[@]}" 'mktemp -d /tmp/extractpdf4j-release.XXXXXXXX')
[[ "$remote" =~ ^/tmp/extractpdf4j-release\.[a-zA-Z0-9]+$ ]] || { remote=''; echo 'Invalid remote temporary directory'; exit 1; }
scp "${options[@]}" -P "$port" deploy-bundle.tar.gz "$OCI_SSH_USER@$OCI_SSH_HOST:$remote/"
"${ssh_cmd[@]}" "tar -xzf '$remote/deploy-bundle.tar.gz' -C '$remote' && bash '$remote/remote-deploy.sh' '$GITHUB_SHA' '$OCI_API_DOMAIN' '$origins'"
curl --fail --silent --show-error --retry 3 --max-time 15 "https://$OCI_API_DOMAIN/api/v1/health" >/dev/null
printf 'API deployment verified: https://%s\n' "$OCI_API_DOMAIN"
