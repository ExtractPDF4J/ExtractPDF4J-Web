package io.github.extractpdf4j.web;

import static io.github.extractpdf4j.web.Models.*;

import java.io.IOException;
import java.util.List;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

@Component
public class SampleCatalog {
  public static final List<Sample> ALL =
      List.of(
          new Sample(
              "scanned",
              "Scanned statement",
              "scanned.pdf",
              Mode.OCRSTREAM,
              false,
              List.of("Date", "Description", "Debit", "Credit", "Balance")),
          new Sample("invoice", "Multiline invoice", "invoice.pdf", Mode.LATTICE, true, List.of()),
          new Sample(
              "statement", "Two-page statement", "statement.pdf", Mode.STREAM, true, List.of()));

  public Sample find(String id) {
    return ALL.stream()
        .filter(s -> s.id().equals(id))
        .findFirst()
        .orElseThrow(() -> new ApiException(404, "Unknown sample."));
  }

  public byte[] pdf(Sample sample) throws IOException {
    try (var in = new ClassPathResource("samples/" + sample.file()).getInputStream()) {
      return in.readAllBytes();
    }
  }
}
