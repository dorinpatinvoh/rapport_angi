package com.rapportangi.backend.config;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class LoginAttemptGuardTests {

  /** Horloge réglable pour simuler l'écoulement du temps. */
  static class MutableClock extends Clock {

    Instant now = Instant.parse("2026-11-28T08:00:00Z");

    @Override
    public java.time.ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(java.time.ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  private static MockHttpServletRequest login(String email, String ip) {
    var req = new MockHttpServletRequest("POST", "/api/auth/login");
    req.setParameter("email", email);
    req.setRemoteAddr(ip);
    return req;
  }

  private static int status(LoginAttemptGuard guard, MockHttpServletRequest req)
    throws Exception {
    var res = new MockHttpServletResponse();
    guard.doFilter(req, res, new MockFilterChain());
    return res.getStatus();
  }

  @Test
  void blocksAfterFiveFailuresThenReleasesAfterBlock() throws Exception {
    var clock = new MutableClock();
    var guard = new LoginAttemptGuard(clock);
    for (int i = 0; i < LoginAttemptGuard.MAX_FAILURES - 1; i++) {
      guard.recordFailure(login("A@angi.test", "1.1.1.1"));
    }
    assertEquals(200, status(guard, login("a@angi.test", "1.1.1.1")));
    guard.recordFailure(login("a@angi.test ", "1.1.1.1"));

    var res = new MockHttpServletResponse();
    guard.doFilter(login("a@angi.test", "1.1.1.1"), res, new MockFilterChain());
    assertEquals(429, res.getStatus());
    assertNotNull(res.getHeader("Retry-After"));

    // Un autre compte ou une autre IP n'est pas bloqué.
    assertEquals(200, status(guard, login("b@angi.test", "1.1.1.1")));
    assertEquals(200, status(guard, login("a@angi.test", "2.2.2.2")));

    clock.now = clock.now.plus(LoginAttemptGuard.BLOCK).plusSeconds(1);
    assertEquals(200, status(guard, login("a@angi.test", "1.1.1.1")));
  }

  @Test
  void successResetsCounterAndOldFailuresExpire() throws Exception {
    var clock = new MutableClock();
    var guard = new LoginAttemptGuard(clock);
    for (int i = 0; i < LoginAttemptGuard.MAX_FAILURES - 1; i++) {
      guard.recordFailure(login("c@angi.test", "1.1.1.1"));
    }
    guard.recordSuccess(login("c@angi.test", "1.1.1.1"));
    guard.recordFailure(login("c@angi.test", "1.1.1.1"));
    assertEquals(200, status(guard, login("c@angi.test", "1.1.1.1")));

    for (int i = 0; i < LoginAttemptGuard.MAX_FAILURES - 2; i++) {
      guard.recordFailure(login("c@angi.test", "1.1.1.1"));
    }
    clock.now = clock.now.plus(LoginAttemptGuard.WINDOW).plus(Duration.ofSeconds(1));
    guard.recordFailure(login("c@angi.test", "1.1.1.1"));
    assertEquals(200, status(guard, login("c@angi.test", "1.1.1.1")));
  }

  @Test
  void ignoresOtherRequests() throws Exception {
    var guard = new LoginAttemptGuard(new MutableClock());
    for (int i = 0; i < 10; i++) guard.recordFailure(login("d@angi.test", "1.1.1.1"));
    var get = new MockHttpServletRequest("GET", "/api/reports");
    get.setParameter("email", "d@angi.test");
    get.setRemoteAddr("1.1.1.1");
    assertEquals(200, status(guard, get));
  }

  private static MockHttpServletRequest viaCloudflare(String email, String ip) {
    var req = login(email, "10.21.157.68");
    req.addHeader(ClientIpResolver.ORIGIN_HEADER, ClientIpResolverTests.SECRET);
    req.addHeader(ClientIpResolver.CLIENT_IP_HEADER, ip);
    return req;
  }

  @Test
  void globalIpLimitStopsAttacksSpreadOverAccounts() throws Exception {
    var clock = new MutableClock();
    var guard = new LoginAttemptGuard(
      clock,
      new ClientIpResolver(ClientIpResolverTests.SECRET)
    );
    // 30 comptes différents, 1 échec chacun : la limite par compte ne se déclenche jamais.
    for (int i = 0; i < LoginAttemptGuard.MAX_IP_FAILURES; i++) {
      var req = viaCloudflare("victim" + i + "@angi.test", "198.51.100.7");
      assertEquals(200, status(guard, req));
      guard.recordFailure(req);
    }
    assertEquals(429, status(guard, viaCloudflare("new@angi.test", "198.51.100.7")));
    // Une autre IP n'est pas touchée.
    assertEquals(200, status(guard, viaCloudflare("new@angi.test", "203.0.113.50")));
    clock.now = clock.now.plus(LoginAttemptGuard.BLOCK).plusSeconds(1);
    assertEquals(200, status(guard, viaCloudflare("new@angi.test", "198.51.100.7")));
  }

  @Test
  void globalIpLimitIsOffWhenIpIsNotTrusted() throws Exception {
    // Sans secret, toutes les requêtes ont l'IP du proxy Render : une limite globale
    // bloquerait tout le monde. Seule la limite par compte s'applique.
    var guard = new LoginAttemptGuard(
      new MutableClock(),
      new ClientIpResolver(ClientIpResolverTests.SECRET)
    );
    for (int i = 0; i < LoginAttemptGuard.MAX_IP_FAILURES + 5; i++) {
      guard.recordFailure(login("victim" + i + "@angi.test", "10.21.157.68"));
    }
    assertEquals(200, status(guard, login("new@angi.test", "10.21.157.68")));
  }
}
