# Unified OCR demo candidate

The web API exposes OCR only when the runtime core contains the unified
IntelligentOcrParser and OcrDocumentJson APIs. GET /api/v1/modes is the
capability contract. OCRSTREAM remains a compatibility table mode, but the
React demo presents the single OCR mode when available.

POST /api/v1/extract with a synthetic sample and mode OCR or
POST /api/v1/extract/upload with mode=OCR accepts PDF, PNG and JPEG by
signature. The result retains tables and adds document (versioned source-linked
OCR JSON). Other modes continue to require PDFs. Review flags aren't verified
truth; medical/identity/financial information requires human validation.
Do not upload real sensitive documents to the public demonstration.

The candidate is pinned by core-revision.txt. Both CI and the gated Oracle
deploy workflow install the exact source core before Maven verification.
To exercise locally, install that core with
`mvn -B -pl extractpdf4j-core -am install -DskipTests` from its checkout,
then run `mvn -B verify -Dextractpdf4j.requireUnified=true` here. A standard
build against the published legacy artifact has OCR disabled.

The child worker is limited by its existing hard timeout and JVM heap;
input signature, page/pixel and document token limits are enforced. API
responses are no-store. Public deployment remains gated by the existing
production environment and OCI configuration. Deploy only after both the
library and web API acceptance checks are green, then verify the actual
public /api/v1/modes and real synthetic sample extraction over HTTPS. The
public demo does not enable neural or handwriting models; those require
separate operator-provisioned models and validation.
