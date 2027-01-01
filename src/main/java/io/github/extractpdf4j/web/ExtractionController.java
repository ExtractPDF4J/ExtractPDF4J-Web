package io.github.extractpdf4j.web;

import static io.github.extractpdf4j.web.Models.*;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1")
public class ExtractionController {
  private final SampleCatalog catalog;
  private final ExtractionService service;
  private final boolean uploads;

  public ExtractionController(
      SampleCatalog catalog,
      ExtractionService service,
      @Value("${api.uploads-enabled}") boolean uploads) {
    this.catalog = catalog;
    this.service = service;
    this.uploads = uploads;
  }

  @GetMapping("/health")
  public Map<String, Object> health() {
    return Map.of("status", "ok", "libraryVersion", LibraryVersion.current(), "coreRevision", LibraryVersion.sourceRevision(), "uploadsEnabled", uploads, "unifiedOcrEnabled", UnifiedOcrSupport.available(), "businessIntelligenceEnabled", UnifiedOcrSupport.businessAvailable());
  }

  @GetMapping("/modes")
  public List<Mode> modes() {
    return java.util.Arrays.stream(Mode.values())
        .filter(m -> m != Mode.OCR || UnifiedOcrSupport.available()).toList();
  }

  @GetMapping("/samples")
  public List<Sample> samples() {
    return SampleCatalog.ALL;
  }

  @GetMapping(value = "/samples/{id}/pdf", produces = "application/pdf")
  public ResponseEntity<byte[]> pdf(@PathVariable String id) throws IOException {
    Sample sample = catalog.find(id);
    return ResponseEntity.ok()
        .header(
            "Content-Disposition",
            ContentDisposition.inline().filename(sample.file()).build().toString())
        .body(catalog.pdf(sample));
  }

  @PostMapping(value = "/extract", consumes = "application/json")
  public Extraction sample(@RequestBody SampleRequest request) throws IOException {
    Sample sample = catalog.find(request.sample());
    return service.extract(
        catalog.pdf(sample), request.mode() == null ? sample.mode() : mode(request.mode()), sample, Boolean.TRUE.equals(request.businessIntelligence()));
  }

  @PostMapping(value = "/extract/upload", consumes = "multipart/form-data")
  public Extraction upload(
      @RequestPart("file") MultipartFile file, @RequestParam(defaultValue = "STREAM") String mode,
      @RequestParam(defaultValue = "false") boolean businessIntelligence)
      throws IOException {
    if (!uploads)
      throw new ApiException(
          403, "Uploads are disabled on this deployment. Choose a synthetic sample.");
    return service.extract(file.getBytes(), mode(mode), null, businessIntelligence);
  }

  private Mode mode(String value) {
    Mode requested;
    try {
      requested = Mode.valueOf(value.toUpperCase(java.util.Locale.ROOT));
    } catch (IllegalArgumentException e) {
      throw new ApiException(
          400, "Unknown extraction mode. Use STREAM, LATTICE, OCRSTREAM, HYBRID or OCR.");
    }
    if (requested == Mode.OCR && !UnifiedOcrSupport.available())
      throw new ApiException(503, "Intelligent OCR is not available on this deployment.");
    return requested;
  }
}
