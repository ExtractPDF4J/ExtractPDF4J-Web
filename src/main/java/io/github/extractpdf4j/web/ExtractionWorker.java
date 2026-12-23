package io.github.extractpdf4j.web;

import static io.github.extractpdf4j.web.Models.*;

import com.extractpdf4j.helpers.Table;
import com.extractpdf4j.parsers.*;
import java.nio.file.*;
import java.util.*;
import org.apache.pdfbox.pdmodel.PDDocument;
import tools.jackson.databind.json.JsonMapper;

/** Runs only in a disposable child JVM; never starts Spring. */
public class ExtractionWorker {
  public static void main(String[] args) throws Exception {
    Path input = Path.of(args[0]), output = Path.of(args[2]);
    Mode mode = Mode.valueOf(args[1]);
    int maxPages = Integer.parseInt(args[3]);
    String sampleId = args[4];
    Sample sample =
        SampleCatalog.ALL.stream()
            .filter(s -> s.id().equals(sampleId) && s.mode() == mode)
            .findFirst()
            .orElse(null);
    try (PDDocument document = PDDocument.load(input.toFile())) {
      if (document.isEncrypted()
          || document.getNumberOfPages() > maxPages
          || document.getNumberOfPages() == 0) {
        new JsonMapper()
            .writeValue(
                output.toFile(),
                Map.of(
                    "error", "PDF must be unencrypted and contain 1 to " + maxPages + " pages."));
        return;
      }
    }
    float dpi = Math.max(
        150, Math.min(450, Integer.parseInt(System.getenv().getOrDefault("OCR_DPI", "300"))));
    BaseParser parser =
        switch (mode) {
          case STREAM -> new StreamParser(input.toString());
          case LATTICE -> new LatticeParser(input.toString()).dpi(dpi);
          case OCRSTREAM -> new OcrStreamParser(input.toString()).dpi(dpi);
          case HYBRID -> new HybridParser(input.toString()).dpi(dpi);
        };
    long start = System.nanoTime();
    List<Table> tables = parser.pages("all").parse();
    List<TableOutput> out = new ArrayList<>();
    for (Table table : tables) {
      List<List<String>> cells = table.asList();
      if (cells.isEmpty()) continue;
      boolean header = sample != null && sample.headers();
      List<String> columns =
          header
              ? cells.getFirst()
              : sample != null && !sample.columns().isEmpty()
                  ? sample.columns()
                  : java.util.stream.IntStream.range(
                          0, cells.stream().mapToInt(List::size).max().orElse(0))
                      .mapToObj(i -> "Column " + (i + 1))
                      .toList();
      out.add(
          new TableOutput(
              "table-" + (out.size() + 1) + ".csv",
              columns,
              header ? cells.subList(1, cells.size()) : cells,
              table.toCSV(','),
              header ? "CSV first row" : "Display labels; original CSV is unchanged"));
    }
    new JsonMapper()
        .writeValue(
            output.toFile(),
            new Extraction(
                out,
                Math.round((System.nanoTime() - start) / 1e7) / 100.0,
                mode,
                "Fresh ExtractPDF4J execution",
                LibraryVersion.current()));
  }
}
