package com.rapportangi.backend.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Freine les attaques par force brute sur /api/auth/login.
 * Après MAX_FAILURES échecs pour un même couple (email, IP) dans la fenêtre,
 * les tentatives suivantes sont refusées en 429 jusqu'à la fin du blocage,
 * sans même vérifier le mot de passe. Une connexion réussie remet le compteur à zéro.
 * L'IP vient de {@link ClientIpResolver} (jamais de X-Forwarded-For).
 * Stockage en mémoire : suffisant pour une instance unique.
 */
public class LoginAttemptGuard extends OncePerRequestFilter {

  static final int MAX_FAILURES = 5;
  static final Duration WINDOW = Duration.ofMinutes(15);
  static final Duration BLOCK = Duration.ofMinutes(15);
  private static final int MAX_ENTRIES = 10_000;
  private static final String LOGIN_PATH = "/api/auth/login";

  private record Attempts(int failures, Instant firstFailure, Instant blockedUntil) {}

  private final ConcurrentHashMap<String, Attempts> attempts =
    new ConcurrentHashMap<>();
  private final Clock clock;
  private final ClientIpResolver clientIp;

  public LoginAttemptGuard(ClientIpResolver clientIp) {
    this(Clock.systemUTC(), clientIp);
  }

  LoginAttemptGuard(Clock clock) {
    this(clock, new ClientIpResolver(false));
  }

  LoginAttemptGuard(Clock clock, ClientIpResolver clientIp) {
    this.clock = clock;
    this.clientIp = clientIp;
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return !(
      "POST".equals(request.getMethod()) &&
      LOGIN_PATH.equals(
        request.getRequestURI().substring(request.getContextPath().length())
      )
    );
  }

  @Override
  protected void doFilterInternal(
    HttpServletRequest request,
    HttpServletResponse response,
    FilterChain chain
  ) throws ServletException, IOException {
    var current = attempts.get(key(request));
    var now = clock.instant();
    if (
      current != null &&
      current.blockedUntil() != null &&
      now.isBefore(current.blockedUntil())
    ) {
      long seconds = Math.max(
        1,
        Duration.between(now, current.blockedUntil()).toSeconds()
      );
      response.setHeader("Retry-After", Long.toString(seconds));
      response.sendError(429);
      return;
    }
    chain.doFilter(request, response);
  }

  public void recordFailure(HttpServletRequest request) {
    var now = clock.instant();
    if (attempts.size() > MAX_ENTRIES) purgeExpired(now);
    attempts.compute(key(request), (k, old) -> {
      if (
        old == null ||
        (old.blockedUntil() != null && !now.isBefore(old.blockedUntil())) ||
        now.isAfter(old.firstFailure().plus(WINDOW))
      ) {
        return new Attempts(1, now, null);
      }
      int failures = old.failures() + 1;
      return new Attempts(
        failures,
        old.firstFailure(),
        failures >= MAX_FAILURES ? now.plus(BLOCK) : null
      );
    });
  }

  public void recordSuccess(HttpServletRequest request) {
    attempts.remove(key(request));
  }

  private void purgeExpired(Instant now) {
    attempts
      .entrySet()
      .removeIf(e -> {
        var a = e.getValue();
        var end = a.blockedUntil() != null
          ? a.blockedUntil()
          : a.firstFailure().plus(WINDOW);
        return !now.isBefore(end);
      });
  }

  private String key(HttpServletRequest request) {
    var email = request.getParameter("email");
    var normalized = email == null ? "" : email.strip().toLowerCase(Locale.ROOT);
    return normalized + "|" + clientIp.resolve(request);
  }
}
