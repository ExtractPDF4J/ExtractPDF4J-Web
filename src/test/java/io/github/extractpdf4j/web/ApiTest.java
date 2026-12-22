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
    assertTrue(request("/health", "GET", null, null).body().contains("2.3.1"));
    assertTrue(request("/modes", "GET", null, null).body().contains("OCRSTREAM"));
    assertEquals(200, request("/samples", "GET", null, null).statusCode());
    assertEquals(404, request("/samples/missing/pdf", "GET", null, null).statusCode());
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

  void verify(String id, int tables) throws Exception {
    var sample = catalog.find(id);
    var result = service.extract(catalog.pdf(sample), sample.mode(), sample);
    assertEquals(tables, result.tables().size());
    assertEquals("2.3.1", result.libraryVersion());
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
