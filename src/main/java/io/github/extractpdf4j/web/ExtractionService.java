package io.github.extractpdf4j.web;

import static io.github.extractpdf4j.web.Models.*;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.system.ApplicationHome;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

@Service
public class ExtractionService {
  private final Semaphore slot = new Semaphore(1);
  private final long timeout;
  private final int maxPages;
  private final String heap;
  private final JsonMapper mapper = new JsonMapper();

  public ExtractionService(
      @Value("${api.timeout-seconds}") long timeout,
      @Value("${api.max-pages}") int maxPages,
      @Value("${api.worker-heap}") String heap) {
    this.timeout = timeout;
    this.maxPages = maxPages;
    this.heap = heap;
  }

  public Extraction extract(byte[] data, Mode mode, Sample sample) throws IOException {
    return extract(data, mode, sample, false);
  }

  public Extraction extract(byte[] data, Mode mode, Sample sample, boolean businessIntelligence) throws IOException {
    if (businessIntelligence && mode != Mode.OCR)
      throw new ApiException(400, "Business intelligence requires OCR mode.");
    if (businessIntelligence && !UnifiedOcrSupport.businessAvailable())
      throw new ApiException(503, "Business intelligence is not available on this deployment.");
    if (data.length == 0 || data.length > 20 * 1024 * 1024)
      throw new ApiException(413, "Choose a document between 1 byte and 20 MiB.");
    if (mode == Mode.OCR && !UnifiedOcrSupport.available())
      throw new ApiException(503, "Intelligent OCR is not available on this deployment.");
    String extension = extension(data, mode);
    if (!slot.tryAcquire())
      throw new ApiException(429, "Another extraction is running. Please try again shortly.");
    Path dir = null;
    Process process = null;
    Set<ProcessHandle> descendants = new HashSet<>();
    try {
      dir = Files.createTempDirectory("extractpdf4j-");
      Path input = dir.resolve("input" + extension), output = dir.resolve("output.json");
      Files.write(input, data);
      List<String> cmd =
          new ArrayList<>(
              List.of(
                  Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                  "-Xmx" + heap,
                  "-XX:ActiveProcessorCount=2",
                  "-Djava.awt.headless=true",
                  "-Djava.io.tmpdir=" + dir,
                  "-Duser.home=" + dir,
                  "-Dorg.bytedeco.javacpp.cachedir=" + dir.resolve("javacpp-cache"),
                  "-Docr=cli"));
      java.io.File source = new ApplicationHome(Application.class).getSource();
      if (source != null && source.isFile() && source.getName().endsWith(".jar"))
        cmd.addAll(
            List.of(
                "-Dloader.main=" + ExtractionWorker.class.getName(),
                "-cp",
                source.getAbsolutePath(),
                "org.springframework.boot.loader.launch.PropertiesLauncher"));
      else
        cmd.addAll(
            List.of(
                "-cp",
                absoluteClasspath(
                    System.getProperty(
                        "surefire.test.class.path", System.getProperty("java.class.path"))),
                ExtractionWorker.class.getName()));
      cmd.addAll(
          List.of(
              input.toString(),
              mode.name(),
              output.toString(),
              String.valueOf(maxPages),
              sample == null ? "" : sample.id(), Boolean.toString(businessIntelligence)));
      process =
          new ProcessBuilder(cmd)
              .directory(dir.toFile())
              .redirectOutput(ProcessBuilder.Redirect.DISCARD)
              .redirectError(ProcessBuilder.Redirect.DISCARD)
              .start();
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeout);
      while (process.isAlive()) {
        process.descendants().forEach(descendants::add);
        long left = deadline - System.nanoTime();
        if (left <= 0) throw new ApiException(504, "Extraction timed out. Try a smaller document.");
        process.waitFor(Math.min(left, TimeUnit.MILLISECONDS.toNanos(100)), TimeUnit.NANOSECONDS);
      }
      if (timeout <= 0) throw new ApiException(504, "Extraction timed out. Try a smaller document.");
      if (process.exitValue() != 0 || !Files.isRegularFile(output)) {
        org.slf4j.LoggerFactory.getLogger(ExtractionService.class)
            .warn("Extraction worker failed: mode={}, exit={}", mode, process.exitValue());
        throw new ApiException(
            422, "Unable to extract this document. Try another mode or a smaller document.");
      }
      if (Files.size(output) > 10 * 1024 * 1024)
        throw new ApiException(422, "The result is too large. Try a smaller document.");
      var tree = mapper.readTree(output.toFile());
      if (tree.has("error")) throw new ApiException(422, tree.get("error").asText());
      if (businessIntelligence && (!tree.path("businessIntelligence").isObject()
          || tree.path("businessIntelligence").path("schemaVersion").asInt() != 1))
        throw new ApiException(422, "Business intelligence result was unavailable. Retry or review the source.");
      return mapper.treeToValue(tree, Extraction.class);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new ApiException(503, "Extraction was interrupted. Please retry.");
    } finally {
      if (process != null) {
        process.descendants().forEach(descendants::add);
        descendants.forEach(p -> { if (p.isAlive()) p.destroyForcibly(); });
        if (process.isAlive()) process.destroyForcibly();
        try {
          process.waitFor(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
      if (dir != null)
        try (var paths = Files.walk(dir)) {
          for (Path path : paths.sorted(Comparator.reverseOrder()).toList())
            Files.deleteIfExists(path);
        } finally {
          slot.release();
        }
      else slot.release();
    }
  }

  private static String extension(byte[] data, Mode mode) {
    if (data.length >= 5 && new String(data, 0, 5, java.nio.charset.StandardCharsets.US_ASCII).equals("%PDF-"))
      return ".pdf";
    if (mode == Mode.OCR) {
      byte[] png = {(byte)137,80,78,71,13,10,26,10};
      if (data.length >= 8 && Arrays.equals(data, 0, 8, png, 0, 8)) return ".png";
      if (data.length >= 3 && (data[0]&255)==255 && (data[1]&255)==216 && (data[2]&255)==255) return ".jpg";
    }
    throw new ApiException(400, mode == Mode.OCR ? "Choose a valid PDF, PNG or JPEG." : "Choose a valid PDF file.");
  }

  private static String absoluteClasspath(String cp) {
    return Arrays.stream(cp.split(java.io.File.pathSeparator))
        .map(p -> Path.of(p).toAbsolutePath().toString())
        .collect(java.util.stream.Collectors.joining(java.io.File.pathSeparator));
  }
}
