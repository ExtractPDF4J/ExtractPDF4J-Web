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
  void businessIntelligenceIsOptInAndAdvertised() throws Exception {
    boolean available = UnifiedOcrSupport.businessAvailable();
    if (Boolean.getBoolean("extractpdf4j.requireBusiness") || Boolean.getBoolean("extractpdf4j.requireUnified")) assertTrue(available);
    var mapper = new tools.jackson.databind.json.JsonMapper();
    assertEquals(available, mapper.readTree(request("/health", "GET", null, null).body())
        .path("businessIntelligenceEnabled").asBoolean());
    assertEquals(400, request("/extract", "POST",
        "{\"sample\":\"statement\",\"mode\":\"STREAM\",\"businessIntelligence\":true}", null).statusCode());
    var legacy = request("/extract", "POST", "{\"sample\":\"statement\",\"mode\":\"STREAM\"}", null);
    assertEquals(200, legacy.statusCode());
    assertTrue(mapper.readTree(legacy.body()).path("businessIntelligence").isNull()
        || mapper.readTree(legacy.body()).path("businessIntelligence").isMissingNode());
    var response = request("/extract", "POST",
        "{\"sample\":\"statement\",\"mode\":\"OCR\",\"businessIntelligence\":true}", null);
    assertEquals(available ? 200 : 503, response.statusCode(), response.body());
    if (available) {
      var result = mapper.readTree(response.body());
      assertFalse(result.path("document").path("text").asText().isBlank());
      var business = result.path("businessIntelligence");
      assertEquals(1, business.path("schemaVersion").asInt());
      assertFalse(business.path("scopes").isEmpty());
      assertFalse(business.path("source").path("evidence").isEmpty());
      assertTrue(business.path("records").isArray());
      assertTrue(business.path("checks").isArray());
      var limited = new ExtractionService(0, 10, "768m");
      var sample = catalog.find("statement");
      for (int attempt = 0; attempt < 2; attempt++)
        assertEquals(504, assertThrows(ApiException.class,
            () -> limited.extract(catalog.pdf(sample), Mode.OCR, sample, true)).status);
    }
  }

  @Test
  void multipartBusinessOptionPropagatesToWorker() throws Exception {
    var sample = catalog.find("statement");
    String boundary = "SyntheticBusinessTestBoundary";
    var bytes = new ByteArrayOutputStream();
    bytes.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"synthetic.pdf\"\r\nContent-Type: application/pdf\r\n\r\n").getBytes(StandardCharsets.UTF_8));
    bytes.write(catalog.pdf(sample));
    bytes.write(("\r\n--" + boundary + "\r\nContent-Disposition: form-data; name=\"mode\"\r\n\r\nOCR\r\n--" + boundary
        + "\r\nContent-Disposition: form-data; name=\"businessIntelligence\"\r\n\r\ntrue\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
    var response = client.send(HttpRequest.newBuilder(URI.create("http://localhost:"+port+"/api/v1/extract/upload"))
        .header("Content-Type","multipart/form-data; boundary="+boundary)
        .POST(HttpRequest.BodyPublishers.ofByteArray(bytes.toByteArray())).build(), HttpResponse.BodyHandlers.ofString());
    assertEquals(UnifiedOcrSupport.businessAvailable()?200:503,response.statusCode(),response.body());
    if(UnifiedOcrSupport.businessAvailable())
      assertEquals(1,new tools.jackson.databind.json.JsonMapper().readTree(response.body()).path("businessIntelligence").path("schemaVersion").asInt());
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
      if (UnifiedOcrSupport.businessAvailable()) {
        var business = service.extract(bytes.toByteArray(), Mode.OCR, null, true);
        assertEquals("NO_TEXT_OR_TABLES", business.resultStatus());
        assertTrue(business.businessIntelligence().path("records").isEmpty());
        assertTrue(business.businessIntelligence().path("scopes").isArray());
      }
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
