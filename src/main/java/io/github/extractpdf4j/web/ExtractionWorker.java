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
  static final int MEMORY_LIMIT_EXIT = 72;

  public static void main(String[] args) throws Exception {
    try {
      run(args);
    } catch (OutOfMemoryError | Exception failure) {
      // Do not attempt to serialize a response or print document data after heap exhaustion.
      if (isMemoryFailure(failure)) System.exit(MEMORY_LIMIT_EXIT);
      throw failure;
    }
  }

  static boolean isMemoryFailure(Throwable failure) {
    // The reflective unified OCR bridge wraps errors thrown by the parser.
    while (failure instanceof java.lang.reflect.InvocationTargetException wrapped
        && wrapped.getCause() != null) {
      failure = wrapped.getCause();
    }
    return failure instanceof OutOfMemoryError;
  }

  private static void run(String[] args) throws Exception {
    Path input = Path.of(args[0]), output = Path.of(args[2]);
    Mode mode = Mode.valueOf(args[1]);
    int maxPages = Integer.parseInt(args[3]);
    String sampleId = args[4];
    Sample sample =
        SampleCatalog.ALL.stream()
            .filter(s -> s.id().equals(sampleId) && s.mode() == mode)
            .findFirst()
            .orElse(null);
    float dpi = Math.max(150, Math.min(300, Integer.parseInt(System.getenv().getOrDefault("OCR_DPI", mode == Mode.OCR ? "150" : "300"))));
    if (input.toString().endsWith(".pdf")) {
      try (PDDocument document = PDDocument.load(input.toFile())) {
        if (document.isEncrypted() || document.getNumberOfPages() > maxPages || document.getNumberOfPages() == 0) {
          reject(output, "PDF must be unencrypted and contain 1 to " + maxPages + " pages.");
          return;
        }
        long total = 0;
        for (var page : document.getPages()) {
          var box = page.getCropBox();
          double pixels = Math.ceil(box.getWidth()*dpi/72.0) * Math.ceil(box.getHeight()*dpi/72.0);
          if (!Double.isFinite(pixels) || pixels < 1 || pixels > 12_000_000 || (total += (long)pixels) > 24_000_000) {
            reject(output, "Document exceeds the page or pixel budget.");
            return;
          }
        }
      }
    } else {
      if (mode != Mode.OCR) { reject(output, "Only OCR supports images."); return; }
      try (var stream = javax.imageio.ImageIO.createImageInputStream(input.toFile())) {
        var readers = javax.imageio.ImageIO.getImageReaders(stream);
        if (!readers.hasNext()) { reject(output, "Unsupported image."); return; }
        var reader = readers.next();
        try {
          reader.setInput(stream, true, true);
          if ((long)reader.getWidth(0)*reader.getHeight(0) > 12_000_000) {
            reject(output, "Image exceeds the pixel budget."); return;
          }
        } finally { reader.dispose(); }
      }
    }
    long start = System.nanoTime();
    List<Table> tables;
    tools.jackson.databind.JsonNode documentJson = null;
    if (mode == Mode.OCR) {
      var result = UnifiedOcrSupport.extract(input, dpi, maxPages);
      tables = result.tables();
      documentJson = result.document();
    } else {
      BaseParser parser = switch (mode) {
        case STREAM -> new StreamParser(input.toString());
        case LATTICE -> new LatticeParser(input.toString()).dpi(dpi);
        case OCRSTREAM -> new OcrStreamParser(input.toString()).dpi(dpi);
        case HYBRID -> new HybridParser(input.toString()).dpi(dpi);
        case OCR -> throw new IllegalStateException();
      };
      tables = parser.pages("all").parse();
    }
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
                LibraryVersion.current(), documentJson));
  }
  private static void reject(Path output, String reason) throws Exception {
    new JsonMapper().writeValue(output.toFile(), Map.of("error", reason));
  }
}
