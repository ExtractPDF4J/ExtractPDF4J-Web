package io.github.extractpdf4j.web;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Reject excess requests before servlet multipart parsing, not after file.getBytes(). */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class ResponsePrivacyFilter extends OncePerRequestFilter {
  private final Semaphore admission = new Semaphore(1);
  private final Set<String> allowedOrigins;
  public ResponsePrivacyFilter(@Value("${api.allowed-origins}") String origins) {
    allowedOrigins = Arrays.stream(origins.split(",")).map(String::strip).collect(Collectors.toUnmodifiableSet());
  }
  @Override protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
      throws ServletException, IOException {
    String path = req.getRequestURI();
    if (path.startsWith("/api/v1/")) {
      res.setHeader("Cache-Control", "no-store");
      res.setHeader("X-Content-Type-Options", "nosniff");
    }
    boolean extraction = "POST".equals(req.getMethod()) &&
        (path.equals("/api/v1/extract") || path.equals("/api/v1/extract/upload"));
    if (!extraction) {
      chain.doFilter(req, res);
      return;
    }
    if (!admission.tryAcquire()) {
      // MVC CORS mapping has not executed yet. Preserve only configured origins.
      String origin = req.getHeader("Origin");
      res.addHeader("Vary", "Origin");
      if (origin != null && allowedOrigins.contains(origin)) res.setHeader("Access-Control-Allow-Origin", origin);
      res.setStatus(429);
      res.setHeader("Retry-After", "3");
      res.setContentType("application/json");
      res.getWriter().write("{\"error\":\"Another extraction is running. Please retry shortly.\"}");
      return;
    }
    try { chain.doFilter(req, res); }
    finally { admission.release(); }
  }
}
