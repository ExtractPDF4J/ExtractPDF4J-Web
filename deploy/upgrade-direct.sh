#!/usr/bin/env bash
# Run only on the existing direct systemd host, using the checked CI artifact.
set -euo pipefail
unit=${1:?Verified systemd service unit required}
candidate=${2:?Candidate JAR required}
revision_file=${3:?Revision file required}
base=${4:?Existing public HTTPS API origin required}
[[ "$unit" =~ ^[A-Za-z0-9_.@-]+\.service$ && "$base" =~ ^https://[A-Za-z0-9.-]+(:[0-9]+)?$ ]]
revision=$(cat "$revision_file")
[[ "$revision" =~ ^[0-9a-f]{40}$ ]]
target=/opt/extractpdf4j-runtime/app-compatible.jar
[[ -f "$target" && ! -L "$target" && -f "$candidate" ]]
systemctl show "$unit" --property=ExecStart --value | grep -Fq "$target"
systemctl is-active --quiet "$unit"
backup="$target.backup.$(date -u +%Y%m%dT%H%M%SZ)"
[[ ! -e "$backup" ]]
cp -p -- "$target" "$backup"
staging=$(mktemp "$target.staged.XXXXXX")
rollback=false
cleanup() {
  status=$?
  rm -f -- "$staging"
  if [[ "$rollback" == true ]]; then
    echo "Candidate failed, restoring $backup" >&2
    mv -f -- "$backup" "$target"
    systemctl restart "$unit" || echo "Rollback restart failed: inspect the unit immediately" >&2
  fi
  exit "$status"
}
trap cleanup EXIT
cat "$candidate" > "$staging"
chmod --reference="$target" "$staging"
chown --reference="$target" "$staging"
if command -v selinuxenabled >/dev/null && selinuxenabled; then chcon --reference="$target" "$staging"; fi
rollback=true
mv -f -- "$staging" "$target"
systemctl restart "$unit"
ready=false
for attempt in $(seq 1 45); do
  if curl -fsS --max-time 5 "$base/api/v1/health" |
      python3 -c 'import json,sys; r=json.load(sys.stdin); assert r["libraryVersion"]=="2.4.0" and r["coreRevision"]==sys.argv[1]' "$revision"; then
    ready=true; break
  fi
  sleep 2
done
[[ "$ready" == true ]]
source "$(dirname "$0")/remote-deploy-verify.sh"
verify_unified_ocr "$base"
rollback=false
echo "Verified source revision $revision. Previous JAR: $backup"
