package io.github.extractpdf4j.web;

import static io.github.extractpdf4j.web.Models.*;
import static org.junit.jupiter.api.Assertions.*;

import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApiTest {
  @LocalServerPort int port;
  @Autowired ExtractionService service;
  @Autowired SampleCatalog catalog;
  final HttpClient client = HttpClient.newHttpClient();

  HttpResponse<String> request(String path, String method, String body, String origin)
      throws Exception {
    var b =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + path))
            .header("Content-Type", "application/json");
    if (origin != null) b.header("Origin", origin);
    return client.send(
        b.method(
                method,
                body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body))
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void healthAndCatalog() throws Exception {
    assertEquals(200, request("/health", "GET", null, null).statusCode());
    assertTrue(request("/health", "GET", null, null).body().contains("2.4.0"));
    assertTrue(LibraryVersion.sourceRevision().matches("[0-9a-f]{40}"));
    assertTrue(request("/health", "GET", null, null).body().contains(LibraryVersion.sourceRevision()));
    assertTrue(request("/modes", "GET", null, null).body().contains("OCRSTREAM"));
    assertEquals(200, request("/samples", "GET", null, null).statusCode());
    assertEquals(404, request("/samples/missing/pdf", "GET", null, null).statusCode());
  }

  @Test
  void unifiedOcrCapabilityAndRealExtraction() throws Exception {
    boolean available = UnifiedOcrSupport.available();
    if (Boolean.getBoolean("extractpdf4j.requireUnified")) assertTrue(available);
    var modes = request("/modes", "GET", null, null);
    assertEquals(available, modes.body().contains("\"OCR\""));
    assertEquals("no-store", modes.headers().firstValue("Cache-Control").orElse(""));
    var result = request("/extract", "POST", "{\"sample\":\"scanned\",\"mode\":\"OCR\"}", null);
    assertEquals(available ? 200 : 503, result.statusCode(), result.body());
    if (available) {
      var doc = new tools.jackson.databind.json.JsonMapper().readTree(result.body()).get("document");
      assertNotNull(doc);
      assertFalse(doc.get("text").asText().isBlank());
      assertFalse(doc.get("pages").isEmpty());
      var img = new java.awt.image.BufferedImage(900, 500, java.awt.image.BufferedImage.TYPE_INT_RGB);
      var g = img.createGraphics();
      g.setColor(java.awt.Color.WHITE); g.fillRect(0,0,900,500);
      g.setColor(java.awt.Color.BLACK); g.setFont(new java.awt.Font("SansSerif", 0, 36));
      g.drawString("Invoice number: TEST-7319", 40, 80);
      g.drawString("Total: $27.50", 40, 145); g.dispose();
      var bytes = new java.io.ByteArrayOutputStream();
      javax.imageio.ImageIO.write(img, "png", bytes);
      var parsed = service.extract(bytes.toByteArray(), Mode.OCR, null);
      assertTrue(parsed.document().get("text").asText().contains("TEST-7319"));
      assertEquals(400, assertThrows(ApiException.class, () -> service.extract(bytes.toByteArray(), Mode.STREAM, null)).status);
    }
  }

  @Test
  void highResolutionImageOnlyPdfWorksIn256MiBWorker() throws Exception {
    if (!UnifiedOcrSupport.available()) return;
    try (var pdf = new org.apache.pdfbox.pdmodel.PDDocument();
         var bytes = new ByteArrayOutputStream()) {
      // Physical page size is ordinary, but each source JPEG has almost 35 million pixels.
      // Generate the fixture at test time rather than shipping large binary documents.
      for (String reference : List.of("TEST-SCAN-1042", "TEST-SCAN-9876")) {
        var image = new java.awt.image.BufferedImage(4950, 7050, java.awt.image.BufferedImage.TYPE_3BYTE_BGR);
        var graphics = image.createGraphics();
        try {
          graphics.setColor(java.awt.Color.WHITE);
          graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
          graphics.setColor(java.awt.Color.BLACK);
          graphics.setFont(new java.awt.Font("SansSerif", java.awt.Font.PLAIN, 160));
          graphics.drawString("FICTIONAL QA DOCUMENT", 350, 600);
          graphics.drawString("Reference: " + reference, 350, 1000);
          graphics.drawString("Total: NZD 57.50", 350, 1400);
        } finally {
          graphics.dispose();
        }
        try {
          var page = new org.apache.pdfbox.pdmodel.PDPage(
              new org.apache.pdfbox.pdmodel.common.PDRectangle(594, 846));
          pdf.addPage(page);
          var jpeg = org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory.createFromImage(pdf, image);
          try (var content = new org.apache.pdfbox.pdmodel.PDPageContentStream(pdf, page)) {
            content.drawImage(jpeg, 0, 0, 594, 846);
          }
        } finally {
          image.flush();
        }
      }
      pdf.save(bytes);
      assertTrue(bytes.size() < 5 * 1024 * 1024);
      var constrained = new ExtractionService(180, 2, "256m");
      var result = constrained.extract(bytes.toByteArray(), Mode.OCR, null);
      var pages = result.document().get("pages");
      assertEquals(2, pages.size());
      assertTrue(pages.get(0).get("text").asText().contains("TEST-SCAN-1042"), pages.get(0).get("text").asText());
      assertTrue(pages.get(1).get("text").asText().contains("TEST-SCAN-9876"), pages.get(1).get("text").asText());
    }
  }

  @Test
  void photographedMedicalReceiptRetainsLabelsItemsAndValuesIn256MiBWorker() throws Exception {
    if (!UnifiedOcrSupport.available()) return;
    // Exact fictional image-only, shadowed perspective receipt reported by the maintainer.
    // Test resources are not included in the packaged runtime.
    try (var input = getClass().getResourceAsStream("/samples/fictional-gp-phone-scan.pdf")) {
      assertNotNull(input);
      var constrained = new ExtractionService(180, 2, "256m");
      var result = constrained.extract(input.readAllBytes(), Mode.OCR, null);
      var document = result.document();
      assertEquals("MEDICAL_RECEIPT", document.get("documentType").asText());
      var page = document.get("pages").get(0);
      var fields = new LinkedHashMap<String,String>();
      var labels = new LinkedHashMap<String,String>();
      for (var field : page.get("fields")) {
        assertNull(fields.put(field.get("key").asText(), field.get("value").asText()));
        labels.put(field.get("key").asText(), field.get("label").asText());
        assertFalse(field.get("tokenIndices").isEmpty());
        var box = field.get("sourceBox");
        assertTrue(box.get(0).asDouble() >= 0 && box.get(1).asDouble() >= 0);
        assertTrue(box.get(0).asDouble() + box.get(2).asDouble() <= 615);
        assertTrue(box.get(1).asDouble() + box.get(3).asDouble() <= 823);
      }
      assertEquals(Map.of("receipt_number","TEST-GP-1042","patient_name","SAMPLE PATIENT",
          "consultation_date","29/12/2026","payment_currency","NZD","payment_method","CARD",
          "amount_paid","NZD 57.50","amount_due","NZD 0.00"),fields);
      assertEquals(Map.of("receipt_number","Receipt number","patient_name","Patient",
          "consultation_date","Visit date","payment_currency","Currency","payment_method","Payment method",
          "amount_paid","Total paid","amount_due","Balance due"),labels);
      String text = page.get("text").asText();
      for (String line : List.of("Receipt number: TEST-GP-1042","Patient: SAMPLE PATIENT",
          "Visit date: 29/12/2026","Currency: NZD","Payment method: CARD",
          "GP consultation\t50.00","Administration\t7.50","Total paid: NZD 57.50","Balance due: NZD 0.00")) {
        assertTrue(text.contains(line), text);
      }
      assertEquals(1, result.tables().size());
      assertEquals(List.of(List.of("Description","Amount"),List.of("GP consultation","50.00"),
          List.of("Administration","7.50")),result.tables().getFirst().rows());
      // Records retain the original cell evidence and are review-required
      // because the table is reconstructed from alignment, not printed gridlines.
      var records = page.get("records");
      assertEquals(2, records.size());
      assertEquals("RECEIPT_LINE", records.get(0).get("kind").asText());
      assertEquals("GP consultation", records.get(0).get("values").get("description").get("text").asText());
      assertEquals("50.00", records.get(0).get("values").get("amount").get("text").asText());
      assertEquals("Administration", records.get(1).get("values").get("description").get("text").asText());
      assertEquals("7.50", records.get(1).get("values").get("amount").get("text").asText());
      assertTrue(records.get(0).get("requiresReview").asBoolean());
      assertTrue(records.get(1).get("requiresReview").asBoolean());
      assertEquals(new java.math.BigDecimal("57.50"),
          new java.math.BigDecimal(records.get(0).get("values").get("amount").get("text").asText())
              .add(new java.math.BigDecimal(records.get(1).get("values").get("amount").get("text").asText())));
    }
  }

  @Test
  void memoryFailureClassificationDoesNotExposeDocumentContent() {
    assertTrue(ExtractionWorker.isMemoryFailure(new OutOfMemoryError()));
    assertTrue(ExtractionWorker.isMemoryFailure(
        new java.lang.reflect.InvocationTargetException(new OutOfMemoryError())));
    assertFalse(ExtractionWorker.isMemoryFailure(new IOException("private text")));
  }

  @Test
  void reportsEmptyPagesWithoutCallingThemBlank() throws Exception {
    if (!UnifiedOcrSupport.available()) return;
    try (var pdf = new org.apache.pdfbox.pdmodel.PDDocument();
         var bytes = new ByteArrayOutputStream()) {
      pdf.addPage(new org.apache.pdfbox.pdmodel.PDPage());
      pdf.addPage(new org.apache.pdfbox.pdmodel.PDPage());
      pdf.save(bytes);
      var result = service.extract(bytes.toByteArray(), Mode.OCR, null);
      assertEquals("NO_TEXT_OR_TABLES", result.resultStatus());
      assertTrue(result.warnings().stream().anyMatch(w -> w.code().equals("NO_TEXT")));
      assertEquals(List.of(1, 2), result.warnings().stream()
          .filter(w -> w.code().equals("PAGE_NO_TEXT")).map(ExtractionWarning::page).toList());
      var legacy = service.extract(bytes.toByteArray(), Mode.STREAM, null);
      assertEquals("NO_TABLES", legacy.resultStatus());
      assertTrue(legacy.warnings().stream().noneMatch(w -> w.code().equals("NO_TEXT")));
    }
  }

  @Test
  void rejectsInvalidModeAndUntrustedCors() throws Exception {
    assertEquals(
        400,
        request("/extract", "POST", "{\"sample\":\"statement\",\"mode\":\"INVALID\"}", null)
            .statusCode());
    assertEquals(
        403,
        request("/extract", "POST", "{\"sample\":\"statement\"}", "https://untrusted.example")
            .statusCode());
    var options =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/extract"))
            .header("Origin", "https://extractpdf4j.github.io")
            .header("Access-Control-Request-Method", "POST")
            .header("Access-Control-Request-Headers", "content-type")
            .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
            .build();
    var response = client.send(options, HttpResponse.BodyHandlers.ofString());
    assertEquals(200, response.statusCode());
    assertEquals(
        "https://extractpdf4j.github.io",
        response.headers().firstValue("Access-Control-Allow-Origin").orElse(""));
  }

  @Test
  void rejectsInvalidPdf() {
    assertEquals(
        400,
        assertThrows(
                ApiException.class, () -> service.extract("not pdf".getBytes(), Mode.STREAM, null))
            .status);
  }

  @Test
  void streamMatchesVerifiedOutput() throws Exception {
    verify("statement", 2);
  }

  @Test
  void latticeMatchesVerifiedOutput() throws Exception {
    verify("invoice", 2);
  }

  @Test
  void ocrMatchesVerifiedOutput() throws Exception {
    verify("scanned", 1);
  }

  @Test
  void enforcesPageLimit() throws Exception {
    var sample = catalog.find("statement");
    var limited = new ExtractionService(180, 1, "768m");
    assertEquals(
        422,
        assertThrows(
                ApiException.class, () -> limited.extract(catalog.pdf(sample), Mode.STREAM, sample))
            .status);
  }

  @Test
  void timeoutStopsWorkerAndReleasesSlot() throws Exception {
    var sample = catalog.find("statement");
    var limited = new ExtractionService(0, 10, "768m");
    for (int attempt = 0; attempt < 2; attempt++) {
      assertEquals(
          504,
          assertThrows(
                  ApiException.class,
                  () -> limited.extract(catalog.pdf(sample), Mode.STREAM, sample))
              .status);
    }
  }

  @Test
  void uploadedFiveColumnStatementExcludesPageProse() throws Exception {
    try (var input = getClass().getResourceAsStream("/samples/fictional-nzd-statement.pdf")) {
      assertNotNull(input);
      var result = service.extract(input.readAllBytes(), Mode.STREAM, null);
      assertEquals("2.4.0", result.libraryVersion());
      assertEquals(1, result.tables().size());
      var table = result.tables().getFirst();
      assertEquals(5, table.columns().size());
      // Uploaded PDFs retain the CSV header as a row; no rows are dropped.
      assertEquals(21, table.rows().size());
      assertEquals(List.of("01 Nov", "Opening balance", "-", "-", "1,250.00"), table.rows().get(1));
      assertEquals(List.of("30 Nov", "Interest credit", "-", "2.45", "4,753.20"), table.rows().getLast());
      assertFalse(table.csv().contains("Account holder"));
      assertFalse(table.csv().contains("Total withdrawals"));
    }
  }

  void verify(String id, int tables) throws Exception {
    var sample = catalog.find(id);
    var result = service.extract(catalog.pdf(sample), sample.mode(), sample);
    assertEquals(tables, result.tables().size());
    assertEquals("2.4.0", result.libraryVersion());
    for (int i = 0; i < tables; i++) {
      try (var in = getClass().getResourceAsStream("/expected/" + id + "-" + (i + 1) + ".csv")) {
        assertNotNull(in);
        String expected = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(
            expected.replace("\r\n", "\n").stripTrailing(),
            result.tables().get(i).csv().replace("\r\n", "\n").stripTrailing());
      }
    }
  }
}
