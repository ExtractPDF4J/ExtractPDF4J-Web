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

  public record Extraction(
      List<TableOutput> tables, double seconds, Mode mode, String source, String libraryVersion,
      tools.jackson.databind.JsonNode document) {
    public Extraction(List<TableOutput> tables, double seconds, Mode mode, String source, String libraryVersion) {
      this(tables, seconds, mode, source, libraryVersion, null);
    }
  }

  public record SampleRequest(String sample, String mode) {}
}
