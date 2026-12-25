package io.github.extractpdf4j.web;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import static org.junit.jupiter.api.Assertions.*;

class ResponsePrivacyFilterTest {
  @Test void rejectsConcurrentBeforeCallingMultipartChainAndReleasesAdmission() throws Exception {
    var filter = new ResponsePrivacyFilter("https://extractpdf4j.github.io");
    var first = new MockHttpServletRequest("POST", "/api/v1/extract");
    var firstResponse = new MockHttpServletResponse();
    filter.doFilter(first, firstResponse, (req,res) -> {
      var nested = new MockHttpServletRequest("POST", "/api/v1/extract/upload");
      nested.addHeader("Origin", "https://extractpdf4j.github.io");
      var busy = new MockHttpServletResponse();
      filter.doFilter(nested,busy,(r,s)->fail("Must not parse rejected request"));
      assertEquals(429,busy.getStatus());
      assertEquals("3",busy.getHeader("Retry-After"));
      assertEquals("no-store",busy.getHeader("Cache-Control"));
      assertEquals("https://extractpdf4j.github.io",busy.getHeader("Access-Control-Allow-Origin"));
    });
    assertEquals("no-store", firstResponse.getHeader("Cache-Control"));
    var third = new MockHttpServletRequest("POST", "/api/v1/extract/upload");
    var response = new MockHttpServletResponse();
    filter.doFilter(third,response,(req,res)->response.setStatus(202));
    assertEquals(202,response.getStatus());
  }
}
