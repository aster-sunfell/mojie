package com.mojie.account.api;

import com.mojie.account.service.AccountService;
import jakarta.servlet.http.*;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth")
public final class AccountController {
  private final AccountService accounts;
  private final boolean secure;

  public AccountController(
      AccountService accounts, @Value("${mojie.session.secure:true}") boolean secure) {
    this.accounts = accounts;
    this.secure = secure;
  }

  public record LoginRequest(String username, String password) {
    @Override
    public String toString() {
      return "Login[redacted]";
    }
  }

  @PostMapping("/login")
  public Map<String, Object> login(
      @RequestBody LoginRequest input, HttpServletRequest request, HttpServletResponse response) {
    String token = accounts.login(input.username(), input.password());
    String previous = AccountFilter.token(request);
    if (previous != null) accounts.logout(previous);
    cookie(response, token, 604800);
    return Map.of("data", accounts.lookup(token));
  }

  @GetMapping("/me")
  public Map<String, Object> me(HttpServletRequest request) {
    return Map.of("data", request.getAttribute("mojie.user"));
  }

  @PostMapping("/logout")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void logout(HttpServletRequest request, HttpServletResponse response) {
    accounts.logout(AccountFilter.token(request));
    cookie(response, "", 0);
  }

  private void cookie(HttpServletResponse response, String token, long seconds) {
    response.addHeader(
        HttpHeaders.SET_COOKIE,
        ResponseCookie.from(AccountFilter.COOKIE, token)
            .path("/")
            .httpOnly(true)
            .sameSite("Lax")
            .secure(secure)
            .maxAge(seconds)
            .build()
            .toString());
  }
}
