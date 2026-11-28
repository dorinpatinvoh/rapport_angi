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
 * Freine les attaques par force brute sur /api/auth/login, avec deux limites :
 *
 * <ul>
 *   <li>par compte : MAX_FAILURES échecs pour un même couple (e-mail, IP) en 15 min
 *       bloquent ce couple 15 min ;</li>
 *   <li>par IP (attaques réparties sur plusieurs comptes) : MAX_IP_FAILURES échecs
 *       depuis une même IP, tous comptes confondus, bloquent cette IP 15 min.
 *       Uniquement si l'IP est fiable (secret d'origine vérifié) : sinon l'« IP » est
 *       celle du proxy Render et ce blocage toucherait tous les utilisateurs.</li>
 * </ul>
 *
 * Une connexion réussie remet à zéro le compteur du compte (pas celui de l'IP).
 * Stockage en mémoire : suffisant pour une instance unique.
 */
public class LoginAttemptGuard extends OncePerRequestFilter {

  static final int MAX_FAILURES = 5;
  static final int MAX_IP_FAILURES = 30;
  static final Duration WINDOW = Duration.ofMinutes(15);
  static final Duration BLOCK = Duration.ofMinutes(15);
  private static final int MAX_ENTRIES = 10_000;
  private static final String LOGIN_PATH = "/api/auth/login";

  private record Attempts(int failures, Instant firstFailure, Instant blockedUntil) {}

  private final ConcurrentHashMap<String, Attempts> perAccount =
    new ConcurrentHashMap<>();
  private final ConcurrentHashMap<String, Attempts> perIp = new ConcurrentHashMap<>();
  private final Clock clock;
  private final ClientIpResolver clientIp;

  public LoginAttemptGuard(ClientIpResolver clientIp) {
    this(Clock.systemUTC(), clientIp);
  }

  LoginAttemptGuard(Clock clock) {
    this(clock, new ClientIpResolver(null));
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
    var resolved = clientIp.resolve(request);
    var now = clock.instant();
    var until = latest(
      blockedUntil(perAccount.get(accountKey(request, resolved)), now),
      resolved.trusted() ? blockedUntil(perIp.get(resolved.ip()), now) : null
    );
    if (until != null) {
      long seconds = Math.max(1, Duration.between(now, until).toSeconds());
      response.setHeader("Retry-After", Long.toString(seconds));
      response.sendError(429);
      return;
    }
    chain.doFilter(request, response);
  }

  public void recordFailure(HttpServletRequest request) {
    var resolved = clientIp.resolve(request);
    var now = clock.instant();
    increment(perAccount, accountKey(request, resolved), MAX_FAILURES, now);
    if (resolved.trusted()) increment(perIp, resolved.ip(), MAX_IP_FAILURES, now);
  }

  public void recordSuccess(HttpServletRequest request) {
    perAccount.remove(accountKey(request, clientIp.resolve(request)));
  }

  private static Instant blockedUntil(Attempts a, Instant now) {
    return a != null && a.blockedUntil() != null && now.isBefore(a.blockedUntil())
      ? a.blockedUntil()
      : null;
  }

  private static Instant latest(Instant a, Instant b) {
    if (a == null) return b;
    if (b == null) return a;
    return a.isAfter(b) ? a : b;
  }

  private static void increment(
    ConcurrentHashMap<String, Attempts> map,
    String key,
    int max,
    Instant now
  ) {
    if (map.size() > MAX_ENTRIES) purgeExpired(map, now);
    map.compute(key, (k, old) -> {
      if (
        old == null ||
        (old.blockedUntil() != null && !now.isBefore(old.blockedUntil())) ||
        now.isAfter(old.firstFailure().plus(WINDOW))
      ) {
        return new Attempts(1, now, max <= 1 ? now.plus(BLOCK) : null);
      }
      if (old.blockedUntil() != null) return old;
      int failures = old.failures() + 1;
      return new Attempts(
        failures,
        old.firstFailure(),
        failures >= max ? now.plus(BLOCK) : null
      );
    });
  }

  private static void purgeExpired(
    ConcurrentHashMap<String, Attempts> map,
    Instant now
  ) {
    map
      .entrySet()
      .removeIf(e -> {
        var a = e.getValue();
        var end = a.blockedUntil() != null
          ? a.blockedUntil()
          : a.firstFailure().plus(WINDOW);
        return !now.isBefore(end);
      });
  }

  private static String accountKey(
    HttpServletRequest request,
    ClientIpResolver.Resolved resolved
  ) {
    var email = request.getParameter("email");
    var normalized = email == null ? "" : email.strip().toLowerCase(Locale.ROOT);
    return normalized + "|" + resolved.ip();
  }
}
