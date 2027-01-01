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
  private static final String BUSINESS = "com.extractpdf4j.intelligence.BusinessDocumentResult";
  private static final String BUSINESS_JSON = "com.extractpdf4j.intelligence.DocumentIntelligenceJson";
  record Result(List<Table> tables, JsonNode document, JsonNode businessIntelligence) {}
  private static Class<?> parser() throws ReflectiveOperationException {
    return Class.forName(PARSER);
  }
  static boolean available() {
    try {
      Class<?> p = parser();
      p.getConstructor(String.class);
      p.getMethod("parseDocument");
      p.getMethod("dpi", float.class);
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
  static boolean businessAvailable() {
    if (!available()) return false;
    try {
      parser().getMethod("advancedLayoutReconstruction", boolean.class);
      Class.forName(DOCUMENT).getMethod("businessIntelligence");
      Class.forName(BUSINESS_JSON).getMethod("export", Class.forName(BUSINESS));
      return true;
    } catch (ReflectiveOperationException | LinkageError e) {
      return false;
    }
  }
  static Result extract(Path file, float dpi, int maxPages) throws Exception {
    return extract(file, dpi, maxPages, false);
  }
  @SuppressWarnings("unchecked")
  static Result extract(Path file, float dpi, int maxPages, boolean business) throws Exception {
    Class<?> type = parser();
    Object parser = type.getConstructor(String.class).newInstance(file.toString());
    type.getMethod("dpi", float.class).invoke(parser, dpi);
    type.getMethod("maxPages", int.class).invoke(parser, maxPages);
    type.getMethod("maxDocumentPixels", long.class).invoke(parser, 24_000_000L);
    type.getMethod("maxDocumentTokens", int.class).invoke(parser, 20_000);
    type.getMethod("timeBudget", Duration.class).invoke(parser, Duration.ofSeconds(90));
    if (business) type.getMethod("advancedLayoutReconstruction", boolean.class).invoke(parser, true);
    Object doc = type.getMethod("parseDocument").invoke(parser);
    String json = (String) Class.forName(JSON).getMethod("export", Class.forName(DOCUMENT)).invoke(null, doc);
    JsonNode businessJson = null;
    if (business) {
      Object result = Class.forName(DOCUMENT).getMethod("businessIntelligence").invoke(doc);
      String serialized = (String) Class.forName(BUSINESS_JSON).getMethod("export", Class.forName(BUSINESS)).invoke(null, result);
      businessJson = new JsonMapper().readTree(serialized);
    }
    return new Result((List<Table>) Class.forName(DOCUMENT).getMethod("tables").invoke(doc),
        new JsonMapper().readTree(json), businessJson);
  }
}
