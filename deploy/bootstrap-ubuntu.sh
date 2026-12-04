#!/usr/bin/env bash
# Run once on the NEW Ubuntu VM, after reviewing this script.
set -euo pipefail
if [[ $EUID -ne 0 ]]; then echo 'Run using sudo bash deploy/bootstrap-ubuntu.sh'; exit 1; fi
source /etc/os-release
[[ "$ID" == ubuntu ]] || { echo 'This bootstrap supports Ubuntu only.'; exit 1; }
apt-get update
apt-get install -y docker.io curl ca-certificates
systemctl enable --now docker
# The VM login user will run deployments. Docker access is equivalent to root.
deploy_user=${SUDO_USER:-ubuntu}
id "$deploy_user" >/dev/null
usermod -aG docker "$deploy_user"
install -d -o "$deploy_user" -g "$(id -gn "$deploy_user")" /opt/extractpdf4j
printf '\nBootstrap complete. Log out and reconnect for Docker group access.\n'
printf 'Configure OCI networking and the host firewall separately; this script changes neither.\n'
printf 'SSH host key (verify this against OCI console before trusting it):\n'
cat /etc/ssh/ssh_host_ed25519_key.pub
