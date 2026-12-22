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

  @Value("${PUBLIC_ORIGIN:}")
  String publicOrigin;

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

  private void reject(HttpServletResponse res, int status, String code, String msg)
      throws IOException {
    res.setStatus(status);
    res.setContentType("application/json;charset=UTF-8");
    res.getWriter()
        .write(
            Store.obj(
                    "requestId",
                    Store.id(),
                    "message",
                    msg,
                    "code",
                    code,
                    "retryable",
                    status == 429,
                    "fields",
                    List.of(),
                    "currentRevision",
                    null)
                .toString());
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
      reject(res, 403, "FORBIDDEN", "请求来源或请求头不符合要求");
      return;
    }
    boolean v2 = req.getRequestURI().startsWith("/api/v2/");
    String origin = req.getHeader("Origin");
    if (v2
        && write
        && ((origin != null
                && !origin.equals(
                    publicOrigin.isBlank()
                        ? (secure ? "https" : req.getScheme()) + "://" + req.getHeader("Host")
                        : publicOrigin))
            || (req.getHeader("Sec-Fetch-Site") != null
                && !"same-origin".equals(req.getHeader("Sec-Fetch-Site"))))) {
      reject(res, 403, "FORBIDDEN", "请求来源或请求头不符合要求");
      return;
    }
    if (req.getContentLengthLong() > (v2 ? 32768 : 8192)
        || req.getHeader("Transfer-Encoding") != null
        || (write && "POST".equals(req.getMethod()) && req.getContentLengthLong() < 0)) {
      reject(res, 413, "SIZE", "请求过大或未指定长度");
      return;
    }
    String ip = req.getRemoteAddr();
    if (!allow(ip, 240) || (write && !allow("write:" + ip, 24))) {
      res.setHeader("Retry-After", "60");
      reject(res, 429, "RATE_LIMIT", "操作频繁，请稍后再试");
      return;
    }
    String cookie = secure ? "__Host-jiaqi" : "jiaqi";
    String id = null;
    if (req.getCookies() != null)
      for (var c : req.getCookies())
        if (cookie.equals(c.getName()) && c.getValue().matches("[A-Za-z0-9_-]{43}"))
          id = c.getValue();
    if (v2) {
      if (id == null && !req.getRequestURI().equals("/api/v2/config")) {
        reject(res, 401, "SESSION", "请初始化会话");
        return;
      }
      if (id != null) req.setAttribute("owner", Store.hash(id));
      next.doFilter(req, res);
      return;
    }
    if (id == null) {
      if (write) {
        reject(res, 401, "SESSION", "请初始化会话");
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
