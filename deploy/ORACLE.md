# Direct deployment from GitHub Actions to Oracle Always Free

This pipeline deploys to an existing VM. It does **not** create Oracle infrastructure or upgrade your account. It is disabled until you set `OCI_DEPLOY_ENABLED=true`.

## 1. Create the VM once

For this demonstration use an Always Free-eligible **VM.Standard.A1.Flex**, **1 OCPU / 6 GB RAM**, with **Canonical Ubuntu 24.04 Minimal aarch64**. Confirm eligibility and your account's remaining free allowances in Oracle before creation. Keep boot volumes within the free allowance too. A 1 GB E2 Micro can use the experimental small-host profile described below; it does not run a candidate alongside the live API.

The VM needs a public IPv4 address, a public subnet and a route to an Internet Gateway. Allow inbound HTTP/HTTPS on TCP 80/443 in the OCI subnet/NSG rules and host firewall. Port 8080 stays bound to loopback and must not be exposed. SSH must be reachable from the GitHub Actions runner; hosted-runner addresses change, so coordinate your SSH allowlist accordingly. Keep key-based authentication. This pipeline does not modify OCI networking or firewall rules.

Choose a DNS hostname pointing to the VM's public IP. For an initial no-purchase demo, a free DNS provider or an IP-based DNS name from a service such as sslip.io can be used; availability and certificate issuance depend on that external provider. A hostname you control is preferable. Never put `https://` or a path into `OCI_API_DOMAIN`.

## 2. Bootstrap Ubuntu once

SSH into an Ubuntu VM as `ubuntu` using the private key you downloaded during instance creation. Keep that key private.

After the PR is merged:

```sh
git clone https://github.com/ExtractPDF4J/ExtractPDF4J-Web.git
cd ExtractPDF4J-Web
# Read this script before running it: it installs Docker and grants your login user Docker access.
sudo bash deploy/bootstrap-ubuntu.sh
```

If the Minimal image has no Git, first run `sudo apt-get update && sudo apt-get install -y git`. Log out of SSH and reconnect after bootstrap, then verify `docker info` works without sudo. Docker group access is equivalent to root access on this VM; use a dedicated VM and deployment key.

For **Oracle Linux 9**, use username `opc`, install Git with `sudo dnf install -y git`, clone this repository and run **`sudo bash deploy/bootstrap-oraclelinux.sh`** instead. This installs the distro-supported Podman. Deployment scripts use `sudo -n podman` via a compatibility function, relying on the OCI login user's existing sudo access. SELinux remains enabled; proxy mounts are relabeled for the container. The bootstrap enables `podman-restart.service` so running containers restart after a reboot.

The bootstrap installs Docker from Ubuntu packages, creates `/opt/extractpdf4j`, and prints the SSH server's **public** host key. It does not install a self-hosted GitHub runner, configure passwords or open firewall ports.

## 3. Configure GitHub

In **ExtractPDF4J-Web → Settings → Environments**, create `production`. You can add required reviewers if desired. In its **Environment secrets**, add:

| Secret | Value |
| --- | --- |
| `OCI_SSH_HOST` | VM public IPv4 address or SSH hostname |
| `OCI_SSH_USER` | `ubuntu` for Ubuntu, **`opc` for Oracle Linux** |
| `OCI_SSH_PRIVATE_KEY` | Entire private deployment key, including BEGIN/END lines |
| `OCI_SSH_KNOWN_HOSTS` | Verified SSH known-hosts line for that exact host and port |

Enter secret values directly in GitHub, never in chat or a source file. The pipeline does not automatically trust a key retrieved from the network.

To build the known-hosts entry, retrieve the host's public SSH key through the OCI instance console (or another already-trusted connection). A line for standard port 22 is:

```text
YOUR_VM_PUBLIC_IP ssh-ed25519 PUBLIC_KEY_FROM_THE_VM
```

For a nonstandard SSH port, use `[YOUR_VM_PUBLIC_IP]:PORT` as the first field. Verify the fingerprint against the server through the trusted console. The bootstrap's printed public key includes an optional comment; the key itself is safe to use here. An unverified `ssh-keyscan` result is not sufficient verification.

Under **Settings → Secrets and variables → Actions → Variables**, add these **repository variables**:

| Variable | Value |
| --- | --- |
| `OCI_DEPLOY_ENABLED` | `true`, only after setup is complete |
| `OCI_API_DOMAIN` | DNS name pointing to the VM, e.g. `api.example.com` |
| `OCI_SSH_PORT` | Optional; defaults to `22` |
| `OCI_ALLOWED_ORIGINS` | Optional; defaults to `https://extractpdf4j.github.io` |

Use repository variables for these settings because the build job checks the enable flag before the production environment is entered. The URL and allowed origin are configuration, not credentials. Multiple browser origins must be HTTPS origins separated by commas, without spaces or repository paths.

## 4. Run and verify

After merging, a push to `master` runs tests and deploys only when enabled. To deploy the latest `master` without changing code, open **Actions → API build and extraction tests → Run workflow → master**. PRs and other branches run tests but cannot deploy or receive deployment secrets.

The workflow:

1. Runs all eight API tests with the same Debian 13/Tesseract 5.5 environment used by the runtime.
2. Rebuilds and verifies the exact JAR in the production job, then bundles it with a SHA-256 checksum and the deployment script. No GitHub artifact storage or container registry is required.
3. Connects with key-only SSH and strict, pinned host-key verification.
4. Builds the runtime image natively on the Oracle VM, supporting ARM64 and AMD64 without a cross-compiled image registry.
5. Starts a candidate on loopback port 18080 and runs fresh STREAM, LATTICE and OCRSTREAM sample extractions. Native ARM support is verified here before the running service is replaced.
6. Replaces the API, sets up Caddy HTTPS and verifies the public health endpoint. A failed activation/HTTPS check restores the previous API container when one exists.

The health endpoint is `https://YOUR_API_DOMAIN/api/v1/health`. Caddy automatically requests and renews certificates; DNS and public ports 80/443 must work first. First deployment may take several minutes for package downloads and certificate issuance. Temporary upload bundles are removed; one previous stopped container/image is retained for rollback. Do not run unrelated workloads in these named containers or `/opt/extractpdf4j`.

There is a short interruption when the old API stops. The candidate checks and rollback do not make this a zero-downtime deployment. On an initial deployment there is no previous service to restore. Docker, SSH and the live Oracle deployment cannot be exercised until the VM and secrets exist; the PR does not claim they have been deployed.

## 5. Connect React once

Set the frontend repository's `public/demo-config.json` to:

```json
{"apiBaseUrl":"https://YOUR_API_DOMAIN"}
```

Rebuild and commit its `docs/` output, as described in React PR #11. Later backend pushes deploy to the same hostname, so no frontend change is needed. GitHub Pages stays free and separate from the API host.

## Disable or troubleshoot

Set `OCI_DEPLOY_ENABLED=false` to stop future automatic deployments; it does not stop the VM or the running API. Inspect Actions logs, `docker ps -a` and `docker logs extractpdf4j-proxy` on the VM. An SSH permission or host-key error must be fixed in the settings, not bypassed by disabling verification. API containers deliberately suppress parser document contents from logs.


## Experimental 1 GB Oracle Linux profile

The deployment entry point automatically chooses `remote-deploy-small.sh` when the host has less than 4 GB RAM. It requires at least approximately 1 GB. On the user's E2 Micro, it:

- Stops the existing API before building the replacement runtime image. This introduces downtime during build, startup and extraction checks.
- Uses a 700 MiB API-container limit, 128 MiB API heap, 256 MiB worker heap and a 96 MiB proxy-container limit. A worker still runs in a separate process; only one extraction runs at a time.
- Caps PDFs at 2 pages and multipart uploads at 5 MiB, with 200 DPI for image-based parsers instead of the standard 300 DPI. Lower resolution can reduce accuracy.
- Runs actual STREAM, LATTICE and OCRSTREAM smoke requests and rolls back if a request fails or returns no tables. This checks operability, not exact cell accuracy.

**This is an experiment, not a promise that OCR fits on the 1 GB machine.** Java heap limits do not bound native OpenCV/Tesseract memory or host services. The VM can still run out of memory, especially during OCR. No swap is created and no OS security settings are disabled. If it fails, retain the failure logs and use a larger host rather than presenting cached output as live extraction. The existing eight CSV-baseline tests continue to use the standard 300 DPI configuration.
