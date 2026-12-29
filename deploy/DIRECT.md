# Existing Oracle Linux 9 direct systemd API (no Maven Central required)

Use the **oracle-linux9-direct-2.4.0** artifact from a successful API Actions run.
Do not use the container deployment pipeline on the existing direct JVM host.
The candidate is built from the exact core source listed in `core-revision.txt`,
without publishing any Maven artefact. The Java 21, Tesseract, Caddy, systemd
unit, environment settings and firewall already on the VM stay unchanged.

1. Download and unzip the Actions artifact on your machine; run `sha256sum -c SHA256SUMS`
   (on macOS, `shasum -a 256 -c SHA256SUMS`).
2. Upload the three files using your existing trusted SSH connection to a
   staging directory in your OCI user's home. Do not upload confidential PDFs.
3. On the VM, identify the existing API unit with
   `systemctl list-units --type=service | grep -i extractpdf`. Verify
   `systemctl cat UNIT` refers to `/opt/extractpdf4j-runtime/app-compatible.jar`.
   Do not choose the Caddy service. Confirm your VM has enough free disk space
   for a second copy of the runtime JAR.
4. From the staging directory run (replace UNIT with the verified service unit):
   ```sh
   sha256sum -c SHA256SUMS
   sudo bash /path/to/checked-out/ExtractPDF4J-Web/deploy/upgrade-direct.sh UNIT app-compatible.jar core-revision.txt https://161-33-83-98.sslip.io
   ```
   The script checks the unit, backs up the current JAR, replaces it without
   changing ownership/mode, restarts the existing service, verifies exact core
   provenance and performs a synthetic unified OCR extraction over HTTPS.
   It restores the previous JAR and restarts the service if verification fails.
   This incurs a short outage; no second JVM is started.
5. After the test succeeds, merge/publish the React demo update. Check the
   live demo using the scanned synthetic sample. Do not publish the Maven
   release as part of this procedure.

If startup or OCR fails, use `sudo journalctl -u UNIT -n 100 --no-pager`.
Do not expose port 8080 publicly or bypass host-key or TLS verification.
On a 1 GB VM, retain the previous resource limits; neural workers and sustained
enterprise throughput have not been validated on this host.
