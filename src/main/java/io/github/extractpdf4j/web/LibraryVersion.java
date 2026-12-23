package io.github.extractpdf4j.web;

import java.io.IOException;
import java.util.Properties;

/** Reports the version of the core JAR on the running classpath. */
final class LibraryVersion {
  private static final String VERSION = read();

  private LibraryVersion() {}

  static String current() { return VERSION; }

  private static String read() {
    String resource = "/META-INF/maven/io.github.extractpdf4j/extractpdf4j-core/pom.properties";
    try (var input = LibraryVersion.class.getResourceAsStream(resource)) {
      if (input == null) return "unknown";
      var properties = new Properties();
      properties.load(input);
      return properties.getProperty("version", "unknown");
    } catch (IOException e) {
      return "unknown";
    }
  }
}
