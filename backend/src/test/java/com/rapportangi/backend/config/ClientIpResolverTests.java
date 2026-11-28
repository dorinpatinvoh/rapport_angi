package com.rapportangi.backend.config;

import static org.junit.jupiter.api.Assertions.*;

import jakarta.servlet.http.HttpServletRequest;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.filter.ForwardedHeaderFilter;

class ClientIpResolverTests {

  static final String SECRET = "test-origin-secret-0123456789abcdef";
  private static final String RENDER_PROXY = "10.21.157.68";
  private static final ClientIpResolver WITH_SECRET = new ClientIpResolver(SECRET);
  private static final ClientIpResolver NO_SECRET = new ClientIpResolver(null);

  private static MockHttpServletRequest request() {
    var req = new MockHttpServletRequest("POST", "/api/auth/login");
    req.setRemoteAddr(RENDER_PROXY);
    return req;
  }

  /** Tous les en-têtes qu'un visiteur pourrait forger pour usurper une IP. */
  private static void forgeAll(MockHttpServletRequest req, String ip) {
    req.addHeader("X-Forwarded-For", ip + ", 104.22.17.40");
    req.addHeader("Forwarded", "for=" + ip);
    req.addHeader("X-Real-IP", ip);
    req.addHeader("True-Client-IP", ip);
    req.addHeader("CF-Connecting-IP", ip);
    req.addHeader("X-Client-IP", ip);
  }

  private static HttpServletRequest throughForwardedHeaderFilter(
    MockHttpServletRequest req
  ) throws Exception {
    var seen = new AtomicReference<HttpServletRequest>();
    new ForwardedHeaderFilter()
      .doFilter(req, new MockHttpServletResponse(), (r, s) ->
        seen.set((HttpServletRequest) r)
      );
    return seen.get();
  }

  @Test
  void frameworkStrategyMakesGetRemoteAddrSpoofable() throws Exception {
    var req = request();
    req.addHeader("X-Forwarded-For", "6.6.6.6, 99.61.165.29, 104.22.17.40");
    var wrapped = throughForwardedHeaderFilter(req);
    assertEquals("6.6.6.6", wrapped.getRemoteAddr());
    assertEquals(
      new ClientIpResolver.Resolved(RENDER_PROXY, false),
      WITH_SECRET.resolve(wrapped)
    );
  }

  @Test
  void directCallToRenderCannotForgeAnyIpHeader() throws Exception {
    // Appel direct à rapport-angi.onrender.com : pas de secret.
    var req = request();
    forgeAll(req, "6.6.6.6");
    req.addHeader(ClientIpResolver.CLIENT_IP_HEADER, "6.6.6.6");
    var expected = new ClientIpResolver.Resolved(RENDER_PROXY, false);
    assertEquals(expected, WITH_SECRET.resolve(throughForwardedHeaderFilter(req)));
    assertEquals(expected, NO_SECRET.resolve(req));
  }

  @Test
  void wrongOrDuplicatedSecretIsRejected() {
    for (var bad : new String[] {
      "",
      "guess",
      SECRET.substring(1),
      SECRET + "x",
      SECRET.toUpperCase(),
      " " + SECRET,
    }) {
      var req = request();
      req.addHeader(ClientIpResolver.ORIGIN_HEADER, bad);
      req.addHeader(ClientIpResolver.CLIENT_IP_HEADER, "6.6.6.6");
      assertFalse(WITH_SECRET.resolve(req).trusted(), bad);
    }
    var dup = request();
    dup.addHeader(ClientIpResolver.ORIGIN_HEADER, "guess");
    dup.addHeader(ClientIpResolver.ORIGIN_HEADER, SECRET);
    dup.addHeader(ClientIpResolver.CLIENT_IP_HEADER, "6.6.6.6");
    assertFalse(WITH_SECRET.resolve(dup).trusted());
  }

  @Test
  void secretSentToAnAppWithoutSecretIsIgnored() {
    var req = request();
    req.addHeader(ClientIpResolver.ORIGIN_HEADER, SECRET);
    req.addHeader(ClientIpResolver.CLIENT_IP_HEADER, "6.6.6.6");
    assertEquals(new ClientIpResolver.Resolved(RENDER_PROXY, false), NO_SECRET.resolve(req));
  }

  @Test
  void validSecretUsesOnlyCloudflareSetIp() throws Exception {
    // Passage par notre zone Cloudflare : secret + IP posés par la règle « Set ».
    var req = request();
    forgeAll(req, "6.6.6.6");
    req.addHeader(ClientIpResolver.ORIGIN_HEADER, SECRET);
    req.addHeader(ClientIpResolver.CLIENT_IP_HEADER, "99.61.165.29");
    assertEquals(
      new ClientIpResolver.Resolved("99.61.165.29", true),
      WITH_SECRET.resolve(throughForwardedHeaderFilter(req))
    );
  }

  @Test
  void validSecretWithInvalidOrMultipleIpFallsBack() {
    for (var bad : new String[] {
      "unknown",
      "1.2.3.4, 5.6.7.8",
      "999.1.1.1",
      "evil.example.com",
    }) {
      var req = request();
      req.addHeader(ClientIpResolver.ORIGIN_HEADER, SECRET);
      req.addHeader(ClientIpResolver.CLIENT_IP_HEADER, bad);
      assertEquals(
        new ClientIpResolver.Resolved(RENDER_PROXY, false),
        WITH_SECRET.resolve(req),
        bad
      );
    }
    var two = request();
    two.addHeader(ClientIpResolver.ORIGIN_HEADER, SECRET);
    two.addHeader(ClientIpResolver.CLIENT_IP_HEADER, "1.2.3.4");
    two.addHeader(ClientIpResolver.CLIENT_IP_HEADER, "5.6.7.8");
    assertFalse(WITH_SECRET.resolve(two).trusted());
  }

  @Test
  void acceptsAndNormalizesIpv6() {
    var req = request();
    req.addHeader(ClientIpResolver.ORIGIN_HEADER, SECRET);
    req.addHeader(ClientIpResolver.CLIENT_IP_HEADER, "2001:DB8::1");
    assertEquals("2001:db8:0:0:0:0:0:1", WITH_SECRET.resolve(req).ip());
  }

  @Test
  void refusesShortSecret() {
    assertThrows(IllegalStateException.class, () -> new ClientIpResolver("too-short"));
    assertFalse(new ClientIpResolver("  ").originSecretConfigured());
  }
}
