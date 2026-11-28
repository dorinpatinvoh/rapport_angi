package com.rapportangi.backend.config;

import static org.junit.jupiter.api.Assertions.*;

import jakarta.servlet.http.HttpServletRequest;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.filter.ForwardedHeaderFilter;

class ClientIpResolverTests {

  private static final String RENDER_PROXY = "10.21.157.68";

  private static MockHttpServletRequest request(String peer) {
    var req = new MockHttpServletRequest("POST", "/api/auth/login");
    req.setRemoteAddr(peer);
    return req;
  }

  /** Requête telle que la voit l'application avec server.forward-headers-strategy=framework. */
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
    // Preuve du problème : la première valeur de X-Forwarded-For, choisie par le client,
    // devient getRemoteAddr(). Le résolveur, lui, garde l'adresse TCP réelle.
    var req = request(RENDER_PROXY);
    req.addHeader("X-Forwarded-For", "6.6.6.6, 99.61.165.29, 104.22.17.40");
    var wrapped = throughForwardedHeaderFilter(req);
    assertEquals("6.6.6.6", wrapped.getRemoteAddr());
    assertEquals(RENDER_PROXY, new ClientIpResolver(false).resolve(wrapped));
  }

  @Test
  void usesCloudflareHeaderOnlyWhenEnabledAndPeerIsRenderProxy() throws Exception {
    var req = request(RENDER_PROXY);
    req.addHeader("CF-Connecting-IP", "99.61.165.29");
    req.addHeader("X-Forwarded-For", "6.6.6.6, 99.61.165.29, 104.22.17.40");
    var wrapped = throughForwardedHeaderFilter(req);
    assertEquals("99.61.165.29", new ClientIpResolver(true).resolve(wrapped));
    assertEquals(RENDER_PROXY, new ClientIpResolver(false).resolve(wrapped));
  }

  @Test
  void ignoresCloudflareHeaderFromPublicPeer() {
    // Connexion directe depuis Internet : l'en-tête est fourni par le client lui-même.
    var req = request("203.0.113.9");
    req.addHeader("CF-Connecting-IP", "1.2.3.4");
    assertEquals("203.0.113.9", new ClientIpResolver(true).resolve(req));
  }

  @Test
  void neverUsesForwardedHeaders() {
    var req = request(RENDER_PROXY);
    req.addHeader("X-Forwarded-For", "6.6.6.6");
    req.addHeader("Forwarded", "for=6.6.6.6");
    req.addHeader("X-Real-IP", "6.6.6.6");
    req.addHeader("True-Client-IP", "6.6.6.6");
    assertEquals(RENDER_PROXY, new ClientIpResolver(true).resolve(req));
  }

  @Test
  void rejectsInvalidCloudflareValues() {
    for (var bad : new String[] {
      "",
      "unknown",
      "1.2.3.4, 5.6.7.8",
      "999.1.1.1",
      "evil.example.com",
      "1.2.3.4\r\nX: y",
    }) {
      var req = request(RENDER_PROXY);
      req.addHeader("CF-Connecting-IP", bad);
      assertEquals(RENDER_PROXY, new ClientIpResolver(true).resolve(req), bad);
    }
  }

  @Test
  void acceptsAndNormalizesIpv6() {
    var req = request(RENDER_PROXY);
    req.addHeader("CF-Connecting-IP", "2001:DB8::1");
    assertEquals("2001:db8:0:0:0:0:0:1", new ClientIpResolver(true).resolve(req));
  }

  @Test
  void privateRanges() {
    assertTrue(ClientIpResolver.isPrivate("10.1.2.3"));
    assertTrue(ClientIpResolver.isPrivate("172.16.0.1"));
    assertTrue(ClientIpResolver.isPrivate("192.168.1.1"));
    assertTrue(ClientIpResolver.isPrivate("127.0.0.1"));
    assertTrue(ClientIpResolver.isPrivate("fd00::1"));
    assertFalse(ClientIpResolver.isPrivate("104.22.17.40"));
    assertFalse(ClientIpResolver.isPrivate("2001:db8::1"));
    assertFalse(ClientIpResolver.isPrivate(null));
  }
}
