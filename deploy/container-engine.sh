#!/usr/bin/env bash
# Use the distro-supported rootful Podman on Oracle Linux; Docker on Ubuntu.
if command -v podman >/dev/null 2>&1; then
  docker() { sudo -n podman "$@"; }
fi
