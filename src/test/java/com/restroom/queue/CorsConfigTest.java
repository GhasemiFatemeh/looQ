package com.restroom.queue;

import static org.junit.jupiter.api.Assertions.*;

import com.restroom.queue.config.CorsConfig;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.*;
import org.springframework.web.filter.CorsFilter;

class CorsConfigTest {
  MockHttpServletResponse request(String origin, String method, boolean preflight)
      throws Exception {
    var env =
        new MockEnvironment()
            .withProperty(
                "app.cors.allowed-origins", "http://localhost:3000,http://127.0.0.1:3000");
    var filter = new CorsFilter(new CorsConfig().corsConfigurationSource(env));
    var request = new MockHttpServletRequest(method, "/api/v1/auth/login");
    request.setServerName("192.168.16.106");
    request.setServerPort(8081);
    request.addHeader("Origin", origin);
    if (preflight) {
      request.addHeader("Access-Control-Request-Method", "POST");
      request.addHeader("Access-Control-Request-Headers", "content-type");
    }
    var response = new MockHttpServletResponse();
    filter.doFilter(request, response, (req, res) -> res.getWriter().write("forwarded"));
    return response;
  }

  @Test
  void allowsDevelopmentPreflight() throws Exception {
    var r = request("http://localhost:3000", "OPTIONS", true);
    assertEquals(200, r.getStatus());
    assertEquals("http://localhost:3000", r.getHeader("Access-Control-Allow-Origin"));
  }

  @Test
  void allowsProxiedActualRequest() throws Exception {
    var r = request("http://localhost:3000", "POST", false);
    assertEquals("forwarded", r.getContentAsString());
    assertEquals("http://localhost:3000", r.getHeader("Access-Control-Allow-Origin"));
  }

  @Test
  void rejectsUnknownOrigins() throws Exception {
    var r = request("http://untrusted.invalid", "OPTIONS", true);
    assertEquals(403, r.getStatus());
    assertNull(r.getHeader("Access-Control-Allow-Origin"));
  }
}
