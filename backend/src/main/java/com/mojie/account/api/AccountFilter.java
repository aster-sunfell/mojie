package com.mojie.account.api;

import com.mojie.account.service.AccountService;
import com.mojie.common.security.UserScope;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public final class AccountFilter extends OncePerRequestFilter {
  static final String COOKIE = "mojie_session";
  private final AccountService accounts;

  public AccountFilter(AccountService accounts) {
    this.accounts = accounts;
  }

  static String token(HttpServletRequest request) {
    if (request.getCookies() != null)
      for (var cookie : request.getCookies())
        if (COOKIE.equals(cookie.getName())) return cookie.getValue();
    return null;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest req, HttpServletResponse res, FilterChain chain)
      throws ServletException, IOException {
    String path = req.getServletPath();
    if ("GET".equals(req.getMethod())
        && Set.of("/api/v1/health", "/api/v1/system/maintenance").contains(path)) {
      chain.doFilter(req, res);
      return;
    }
    res.setHeader("Cache-Control", "no-store");
    // A cross-origin form cannot supply this header. No cross-origin CORS grants are configured.
    if (!Set.of("GET", "HEAD", "OPTIONS").contains(req.getMethod())
        && (!"1".equals(req.getHeader("X-Mojie-Request"))
            || "cross-site".equals(req.getHeader("Sec-Fetch-Site")))) {
      reject(res, 403, "CSRF_REJECTED", "请从墨界页面提交请求");
      return;
    }
    if (path.equals("/api/v1/auth/login") && req.getMethod().equals("POST")) {
      chain.doFilter(req, res);
      return;
    }
    String sessionToken = token(req);
    var user = accounts.lookup(sessionToken);
    if (user == null) {
      reject(res, 401, "UNAUTHENTICATED", "请先登录");
      return;
    }
    req.setAttribute("mojie.user", user);
    try (var scope =
        UserScope.user(user.id(), () -> accounts.lookup(sessionToken) != null).bind()) {
      chain.doFilter(req, res);
    }
  }

  private static void reject(HttpServletResponse res, int status, String code, String message)
      throws IOException {
    res.setStatus(status);
    res.setContentType("application/json;charset=UTF-8");
    res.getWriter().write("{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}");
  }
}
