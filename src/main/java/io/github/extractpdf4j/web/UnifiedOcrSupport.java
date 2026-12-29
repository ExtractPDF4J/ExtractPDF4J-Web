package io.github.extractpdf4j.web;

import com.extractpdf4j.helpers.Table;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Optional capability bridge: a released legacy core never advertises OCR. */
final class UnifiedOcrSupport {
  private static final String PARSER = "com.extractpdf4j.parsers.IntelligentOcrParser";
  private static final String DOCUMENT = "com.extractpdf4j.ocr.OcrDocument";
  private static final String JSON = "com.extractpdf4j.ocr.OcrDocumentJson";
  record Result(List<Table> tables, JsonNode document) {}
  private static Class<?> parser() throws ReflectiveOperationException {
    return Class.forName(PARSER);
  }
  static boolean available() {
    try {
      Class<?> p = parser();
      p.getConstructor(String.class);
      p.getMethod("parseDocument");
      p.getMethod("dpi", float.class);
      p.getMethod("renderSubsampling", boolean.class);
      p.getMethod("adaptivePreparation", boolean.class, boolean.class);
      p.getMethod("maxPages", int.class);
      p.getMethod("maxDocumentPixels", long.class);
      p.getMethod("maxDocumentTokens", int.class);
      p.getMethod("timeBudget", Duration.class);
      Class.forName(JSON).getMethod("export", Class.forName(DOCUMENT));
      return true;
    } catch (ReflectiveOperationException | LinkageError e) {
      return false;
    }
  }
  @SuppressWarnings("unchecked")
  static Result extract(Path file, float dpi, int maxPages) throws Exception {
    Class<?> type = parser();
    Object parser = type.getConstructor(String.class).newInstance(file.toString());
    type.getMethod("dpi", float.class).invoke(parser, dpi);
    type.getMethod("renderSubsampling", boolean.class).invoke(parser, true);
    // Only edge-supported photo boundaries are corrected. Ordinary scans
    // keep their original geometry; no separate orientation probe is enabled.
    type.getMethod("adaptivePreparation", boolean.class, boolean.class).invoke(parser, true, false);
    type.getMethod("maxPages", int.class).invoke(parser, maxPages);
    type.getMethod("maxDocumentPixels", long.class).invoke(parser, 24_000_000L);
    type.getMethod("maxDocumentTokens", int.class).invoke(parser, 20_000);
    type.getMethod("timeBudget", Duration.class).invoke(parser, Duration.ofSeconds(90));
    Object doc = type.getMethod("parseDocument").invoke(parser);
    String json = (String) Class.forName(JSON).getMethod("export", Class.forName(DOCUMENT)).invoke(null, doc);
    return new Result((List<Table>) Class.forName(DOCUMENT).getMethod("tables").invoke(doc),
        new JsonMapper().readTree(json));
  }
}
