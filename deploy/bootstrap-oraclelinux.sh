#!/usr/bin/env bash
# Run once on the Oracle Linux 9 VM, after reviewing this script.
set -euo pipefail
[[ $EUID -eq 0 ]] || { echo 'Run with sudo bash deploy/bootstrap-oraclelinux.sh'; exit 1; }
source /etc/os-release
[[ "$ID" == ol && "${VERSION_ID%%.*}" == 9 ]] || { echo 'Oracle Linux 9 required.'; exit 1; }
dnf install -y podman ca-certificates util-linux
command -v curl >/dev/null || dnf install -y curl
systemctl enable podman-restart.service
deploy_user=${SUDO_USER:-opc}
id "$deploy_user" >/dev/null
install -d -o "$deploy_user" -g "$(id -gn "$deploy_user")" /opt/extractpdf4j
printf '\nSetup complete. Deployment uses sudo podman with your existing OCI sudo access.\n'
printf 'SELinux and firewall policies are unchanged. No swap file was created.\n'
printf 'Verify this public SSH host key through the OCI console before trusting it:\n'
cat /etc/ssh/ssh_host_ed25519_key.pub
