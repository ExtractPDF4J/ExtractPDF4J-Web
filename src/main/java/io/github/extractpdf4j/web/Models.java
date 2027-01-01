package io.github.extractpdf4j.web;

import java.util.List;

public final class Models {
  private Models() {}

  public enum Mode {
    STREAM,
    LATTICE,
    OCRSTREAM,
    HYBRID,
    OCR
  }

  public record Sample(
      String id, String name, String file, Mode mode, boolean headers, List<String> columns) {}

  public record TableOutput(
      String filename,
      List<String> columns,
      List<List<String>> rows,
      String csv,
      String headerSource) {}

  public record ExtractionWarning(String code, Integer page, String message) {}

  public record Extraction(
      List<TableOutput> tables, double seconds, Mode mode, String source, String libraryVersion,
      tools.jackson.databind.JsonNode document, String resultStatus, List<ExtractionWarning> warnings,
      @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
      tools.jackson.databind.JsonNode businessIntelligence) {
    public Extraction {
      var observed = new java.util.ArrayList<ExtractionWarning>();
      boolean hasTables = tables != null && !tables.isEmpty();
      if (document == null || document.isNull()) {
        resultStatus = hasTables ? "TABLES_FOUND" : "NO_TABLES";
        if (!hasTables) observed.add(new ExtractionWarning("NO_TABLES", null,
            "No tables were detected by this mode. The document may still contain text; try OCR."));
      } else {
        boolean hasText = !document.path("text").asText("").isBlank();
        resultStatus = hasText ? (hasTables ? "TEXT_AND_TABLES" : "TEXT_ONLY")
            : (hasTables ? "TABLES_ONLY" : "NO_TEXT_OR_TABLES");
        if (!hasText) observed.add(new ExtractionWarning("NO_TEXT", null,
            "OCR found no readable text in this document. This is not evidence the document is blank."));
        for (var page : document.path("pages")) {
          if (page.path("text").asText("").isBlank())
            observed.add(new ExtractionWarning("PAGE_NO_TEXT", page.path("page").asInt(),
                "OCR found no readable text on this page; review the source or improve scan quality."));
        }
      }
      warnings = List.copyOf(observed);
    }
    public Extraction(List<TableOutput> tables, double seconds, Mode mode, String source, String libraryVersion,
                      tools.jackson.databind.JsonNode document, String resultStatus, List<ExtractionWarning> warnings) {
      this(tables, seconds, mode, source, libraryVersion, document, resultStatus, warnings, null);
    }
    public Extraction(List<TableOutput> tables, double seconds, Mode mode, String source, String libraryVersion,
                      tools.jackson.databind.JsonNode document) {
      this(tables, seconds, mode, source, libraryVersion, document, null, List.of());
    }
    public Extraction(List<TableOutput> tables, double seconds, Mode mode, String source, String libraryVersion) {
      this(tables, seconds, mode, source, libraryVersion, null);
    }
  }

  public record SampleRequest(String sample, String mode, Boolean businessIntelligence) {
    public SampleRequest(String sample, String mode) { this(sample, mode, false); }
  }
}
