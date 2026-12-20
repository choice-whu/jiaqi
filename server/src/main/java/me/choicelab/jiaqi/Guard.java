package me.choicelab.jiaqi;

import static java.nio.charset.StandardCharsets.UTF_8;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.*;
import java.security.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
class Guard extends OncePerRequestFilter {
  private final SecureRandom random = new SecureRandom();
  private final Map<String, Integer> counts = new HashMap<>();
  private long window;

  @Value("${COOKIE_SECURE:false}")
  boolean secure;

  String token() {
    byte[] b = new byte[32];
    random.nextBytes(b);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
  }

  private synchronized boolean allow(String key, int max) {
    long minute = System.currentTimeMillis() / 60000;
    if (minute != window) {
      window = minute;
      counts.clear();
    }
    if (counts.size() > 20000 && !counts.containsKey(key)) return false;
    return counts.merge(key, 1, Integer::sum) <= max;
  }

  @Override
  protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain next)
      throws ServletException, IOException {
    res.setHeader(
        "Content-Security-Policy",
        "default-src 'self'; object-src 'none'; frame-ancestors 'none'; base-uri 'none';"
            + " form-action 'self'");
    res.setHeader("X-Content-Type-Options", "nosniff");
    res.setHeader("Referrer-Policy", "no-referrer");
    res.setHeader("Permissions-Policy", "geolocation=(), camera=(), microphone=()");
    res.setHeader("Cache-Control", "no-store");
    if (!req.getServletPath().startsWith("/api/") && !req.getRequestURI().startsWith("/api/")) {
      next.doFilter(req, res);
      return;
    }
    boolean write = !"GET".equals(req.getMethod());
    if (!"1".equals(req.getHeader("X-Jiaqi"))
        || "cross-site".equals(req.getHeader("Sec-Fetch-Site"))) {
      res.setStatus(403);
      return;
    }
    if (req.getContentLengthLong() > 8192
        || req.getHeader("Transfer-Encoding") != null
        || (write && "POST".equals(req.getMethod()) && req.getContentLengthLong() < 0)) {
      res.setStatus(413);
      return;
    }
    String ip = req.getRemoteAddr();
    if (!allow(ip, 240) || (write && !allow("write:" + ip, 24))) {
      res.setStatus(429);
      return;
    }
    String cookie = secure ? "__Host-jiaqi" : "jiaqi";
    String id = null;
    if (req.getCookies() != null)
      for (var c : req.getCookies())
        if (cookie.equals(c.getName()) && c.getValue().matches("[A-Za-z0-9_-]{43}"))
          id = c.getValue();
    if (id == null) {
      if (write) {
        res.setStatus(401);
        return;
      }
      id = token();
    }
    res.addHeader(
        "Set-Cookie",
        ResponseCookie.from(cookie, id)
            .path("/")
            .secure(secure)
            .httpOnly(true)
            .sameSite("Lax")
            .maxAge(30 * 86400)
            .build()
            .toString());
    try {
      req.setAttribute(
          "owner",
          HexFormat.of()
              .formatHex(MessageDigest.getInstance("SHA-256").digest(id.getBytes(UTF_8))));
    } catch (NoSuchAlgorithmException e) {
      throw new ServletException(e);
    }
    next.doFilter(req, res);
  }
}
