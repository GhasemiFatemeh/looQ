package com.restroom.queue;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.*;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class RateLimit extends OncePerRequestFilter {
  private final Map<String, long[]> clients = new HashMap<>();

  synchronized boolean allow(String key) {
    long now = System.currentTimeMillis();
    clients.entrySet().removeIf(e -> now - e.getValue()[0] >= 60000);
    if (clients.size() >= 10000 && !clients.containsKey(key)) return false;
    var slot = clients.computeIfAbsent(key, k -> new long[] {now, 0});
    return ++slot[1] <= 10;
  }

  protected void doFilterInternal(HttpServletRequest r, HttpServletResponse s, FilterChain c)
      throws ServletException, IOException {
    String p = r.getServletPath();
    if ((p.equals("/api/v1/auth/login") || p.equals("/api/v1/auth/register"))
        && !allow(r.getRemoteAddr())) {
      s.setStatus(429);
      s.setHeader("Retry-After", "60");
      return;
    }
    c.doFilter(r, s);
  }
}
