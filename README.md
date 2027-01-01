# ExtractPDF4J Spring Boot API

Backend for the [React demo](https://github.com/ExtractPDF4J/ExtractPDF4J-WebReact), using **ExtractPDF4J 2.4.0**. The CI workflow installs the exact pinned candidate revision until the 2.4.0 artifacts are available from Maven Central. This repository contains no frontend. The previous static website is preserved in Git history.

- [Java library](https://github.com/ExtractPDF4J/ExtractPDF4J)
- [Library documentation](https://extractpdf4j.github.io/ExtractPDF4J/)
- [React website](https://extractpdf4j.github.io/ExtractPDF4J-WebReact/)

## Run locally

Install JDK 21, Maven 3.9+, and Tesseract with English language data. On Debian/Ubuntu, Tesseract is available as `tesseract-ocr tesseract-ocr-eng`.

```sh
# Build the exact source revision before Maven Central publication.
git clone https://github.com/ExtractPDF4J/ExtractPDF4J.git pinned-core
git -C pinned-core checkout --detach "$(cat core-revision.txt)"
mvn -B -s .mvn/central-settings.xml -f pinned-core/pom.xml -pl extractpdf4j-core -am install -DskipTests -Dmaven.javadoc.skip=true -Dmaven.source.skip=true
mvn -B -s .mvn/central-settings.xml verify -Dextractpdf4j.requireUnified=true
java -jar target/app.jar
```

The API listens on port 8080. No API key is embedded in the React app. The public demo is unauthenticated; host it with the documented resource limits and use non-sensitive PDFs.

## Endpoints

| Method | Path | Purpose |
| --- | --- | --- |
| GET | `/api/v1/health` | API availability, library version, pinned core revision and upload capability |
| GET | `/actuator/health` | Spring Boot health check |
| GET | `/api/v1/modes` | STREAM, LATTICE, HYBRID, unified OCR (legacy OCRSTREAM remains compatible) |
| GET | `/api/v1/samples` | Synthetic sample metadata |
| GET | `/api/v1/samples/{id}/pdf` | Original sample PDF |
| POST | `/api/v1/extract` | Fresh extraction of a synthetic sample |
| POST | `/api/v1/extract/upload` | Fresh extraction of a multipart PDF upload (PNG/JPEG in OCR mode) |

```sh
curl http://localhost:8080/api/v1/health
curl -X POST http://localhost:8080/api/v1/extract \
  -H 'Content-Type: application/json' \
  -d '{"sample":"statement","mode":"STREAM"}'
curl -X POST http://localhost:8080/api/v1/extract/upload \
  -F 'file=@your-document.pdf' -F 'mode=STREAM'
```

Sample IDs: `statement` (STREAM), `invoice` (LATTICE), `scanned` (OCRSTREAM). Omit `mode` for a sample's suggested mode. Uploaded files default to STREAM. HYBRID is also available.

Responses contain `tables`, `seconds`, `mode`, `source`, `libraryVersion`, `resultStatus` and `warnings`. Unified OCR also returns the structured `document` (page text, semantic fields and evidence when available). Empty results distinguish no tables from no readable text; they never certify that a source page is blank. Each table contains `filename`, `columns`, `rows`, `csv` and `headerSource`. `csv` is the library's original CSV; the UI downloads it locally. Uploaded documents retain all extracted rows and receive generic display headings. Sample display headings are documented in the catalog; scanned output does not contain a CSV header.

Errors have an `error` message. HTTP statuses: 400 invalid request/mode/file signature, 404 missing sample, 413 oversized input, 422 unreadable/encrypted/over-limit PDF or failed extraction, 429 another extraction is running, 504 extraction timeout. CORS permits only configured browser origins; CORS is not authentication.

## Deploy using Docker

```sh
docker build -t extractpdf4j-api .
docker run --rm -p 8080:8080 \
  -e ALLOWED_ORIGINS=https://extractpdf4j.github.io \
  --memory=2g --cpus=2 extractpdf4j-api
```

The Debian 13 runtime matches the tested Tesseract 5.5 environment. The image includes Java 21, the library's native dependencies and Tesseract. It runs as an unprivileged user. Start with **2 GiB RAM** for OCR; native image processing also uses memory outside the Java heap. The Docker build includes all native platforms required by the published library and may download several hundred MiB.

For Render, import `render.yaml` as a Blueprint from this repository's `master` branch after merging. It specifies a **paid Standard instance** for OCR memory; review provider pricing before creating it. Use the provider-assigned HTTPS service URL and `/api/v1/health` as its health check. No deployment is created by this PR.

For another host, build the Dockerfile, set `PORT` as required, allow outbound access during image build, and use an HTTPS ingress with a request timeout longer than 180 seconds. The API requires no database or persistent disk.

## Connect the React website

After deployment, first verify the public health endpoint and each sample extraction. In `ExtractPDF4J-WebReact`, set `public/demo-config.json` to the real HTTPS origin:

```json
{"apiBaseUrl":"https://YOUR-DEPLOYED-API-HOST"}
```

Run `npm ci && npm run build` in that repository and commit both the config and generated `docs/` output. Alternatively build with `VITE_API_BASE_URL` set to the same origin (without `/api/v1`). The runtime config makes future host changes possible without changing React source. The existing GitHub Pages project path is independent of the API origin.

`ALLOWED_ORIGINS=https://extractpdf4j.github.io` allows the published frontend. Browser origins do not include repository paths. Add other exact origins as comma-separated values when needed. Credentials/cookies and wildcard origins are not enabled.

## Limits and processing

| Setting | Default |
| --- | --- |
| `PORT` | 8080 |
| `ALLOWED_ORIGINS` | GitHub Pages origin and localhost/127.0.0.1 port 5173 |
| `EXTRACTION_TIMEOUT_SECONDS` | 180 |
| `MAX_PDF_PAGES` | 10 (Render blueprint: 5) |
| `UPLOADS_ENABLED` | true; set false for samples only |
| `WORKER_HEAP` | 768m |

Uploads are capped at 20 MiB. One extraction runs per API instance; concurrent requests get 429 rather than forming an unbounded queue. Each request starts a separate JVM using the core library. The API terminates timed-out workers and their child processes, removes temporary files and does not store completed results. Output is capped at 10 MiB. Results are returned to the caller and not logged. OCR creates transient images inside the request directory.

The limits suit a small demonstration, not a general document-processing platform. PDFs are processed on the host you choose; use synthetic or non-sensitive documents on the public demo. Add ingress rate limits and monitoring for larger traffic. Do not place confidential credentials in frontend configuration.

## Validation

`mvn verify` runs the real library on all three fixtures and compares CSV output with the verified baseline, plus HTTP health/catalog, invalid input, CORS, page-limit and timeout checks. Samples and expected CSV were migrated unchanged from the React demo. The statement fixture originates in the core library's synthetic bank-statement example. All PDFs are synthetic. The invoice parser's existing multiline-description joining behavior is preserved.

Licensed under [Apache 2.0](LICENSE).

## Direct Oracle deployment pipeline

See [deploy/ORACLE.md](deploy/ORACLE.md) for one-time VM preparation and the exact GitHub secrets/variables. After setup, pushes to `master` test the app, deploy over pinned SSH, validate all three parsers in a candidate container, and activate HTTPS. Deployment is disabled by default; no Oracle resources are created by this workflow.

For Oracle Linux 9, use the `opc` login and `deploy/bootstrap-oraclelinux.sh`. Hosts under 4 GB use an experimental sequential deployment with reduced memory, page/upload limits and 200 DPI; see the Oracle guide before enabling it. OCR on a 1 GB host is not yet validated.

## Upgrade the direct Oracle systemd deployment to 2.4.0

This is separate from the optional container pipeline. The current direct deployment
uses `/opt/extractpdf4j-runtime/app-compatible.jar` and Java 21. Install the exact pinned core locally using the source build above, or download the verified Oracle artifact from API CI. Maven Central publication is unnecessary.

Build on your development machine with Java 21 and Maven:

```sh
mvn -B -Poracle-linux9 -Djavacpp.platform=linux-x86_64 verify
```

The `oracle-linux9` profile retains the previously verified Bytedeco 1.5.11 native
set (OpenCV 4.10.0 and Tesseract 5.5.0). This avoids reintroducing the glibc 2.35
requirement from upstream native binaries on the glibc 2.34 host. Container builds
on Debian 13 do not require this profile. Do not mix the two native dependency sets.

Deploy `target/app.jar` as the systemd service's `app-compatible.jar`, keeping a
backup of the previous JAR for rollback. Preserve the existing OCR environment,
Tessdata, one-request concurrency and systemd memory limits. Restart only after
the upload completes, allow startup to finish, and then verify:

```sh
curl --fail --show-error --max-time 30 http://127.0.0.1:8080/api/v1/health
```

Health and extraction responses read `libraryVersion` from the bundled core JAR's
Maven metadata, rather than a hardcoded constant. Require `2.4.0`, then verify the
public HTTPS health endpoint and run STREAM/LATTICE/OCRSTREAM sequentially.
Test the fictional NZD upload with STREAM: five columns, 21 rows including the CSV
header, closing balance `4,753.20`, and no account metadata/footer in the table.
The UI will report the actual server version after an explicit extraction.
The new fixture is test-only and does not change the public sample catalog.


## Upgrade an existing direct Oracle Linux 9 systemd deployment

The API build workflow publishes a workflow-run download named
`oracle-linux9-direct-2.4.0` after the exact pinned core has built, both API test
profiles pass and the packaged JAR passes its small-heap smoke tests. This is
not a Maven Central publication. Download the artifact from a successful run,
extract it, and validate `sha256sum -c SHA256SUMS`. The artifact uses the
existing Oracle Linux 9 native dependency profile; target-host validation
is required. It does not enable optional neural-model workers.

For the existing direct JVM/Caddy service, follow [the safe systemd upgrade](deploy/DIRECT.md).
Do not enable the container deployment flag for this direct JVM installation.

### Business intelligence (opt-in Phase 5)

`GET /api/v1/health` reports `businessIntelligenceEnabled`. To request the
versioned strict business projection, use OCR mode with
`"businessIntelligence": true` in a sample JSON request, or
`-F businessIntelligence=true` in an upload multipart request. Older/default
requests have unchanged results. Unsupported mode yields 400; unavailable
business capability yields 503. The response retains the original tables and
OCR document and adds optional `businessIntelligence` (schemaVersion 1), with
observed evidence, scopes, records, cross-page links, reconciliation checks and
unresolved issues. An empty result is not proof the document is blank.
Calculations are separate from printed values; review every unresolved or
mismatched claim. The existing worker isolation, timeout, pixel/page/token,
result-size limits and no-store privacy policy still apply. Use only synthetic
or non-sensitive samples on public deployments. Do not merge this companion
API PR until the exact pinned core candidate has passed review and been merged.
Run the existing pinned-core CI and `mvn -B verify -Dextractpdf4j.requireUnified=true -Dextractpdf4j.requireBusiness=true`.
