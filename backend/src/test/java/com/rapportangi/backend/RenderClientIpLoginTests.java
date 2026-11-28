package com.rapportangi.backend;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.rapportangi.backend.config.ClientIpResolver;
import com.rapportangi.backend.entity.User;
import com.rapportangi.backend.repository.*;
import jakarta.servlet.Filter;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.filter.ForwardedHeaderFilter;

/**
 * Chaîne de production simulée : [notre zone Cloudflare] → Cloudflare de Render → proxy
 * Render (10.x) → ForwardedHeaderFilter (strategy=framework) → Spring Security.
 * Les appels « directs » visent rapport-angi.onrender.com et ne portent pas le secret.
 */
@SpringBootTest(
  properties = "app.client-ip.origin-secret=" + RenderClientIpLoginTests.SECRET
)
class RenderClientIpLoginTests {

  static final String SECRET = "test-origin-secret-0123456789abcdef";
  private static final String RENDER_PROXY = "10.21.157.68";
  private static final String PASSWORD = "strong-test-password";

  @Autowired
  WebApplicationContext context;

  @Autowired
  @Qualifier("springSecurityFilterChain")
  Filter securityChain;

  @Autowired
  UserRepository users;

  @Autowired
  RoleRepository roles;

  @Autowired
  PasswordEncoder passwords;

  private MockMvc mvc(String email) {
    var u = new User();
    u.setFirstName("Render");
    u.setLastName("Ip");
    u.setEmail(email);
    u.setTeam("AZO");
    u.setPassword(passwords.encode(PASSWORD));
    u.setRoles(Set.of(roles.findByName("COMMERCIAL").orElseThrow()));
    users.save(u);
    return MockMvcBuilders.webAppContextSetup(context)
      .addFilters(new ForwardedHeaderFilter(), securityChain)
      .build();
  }

  private static MockHttpServletRequestBuilder base(String email, String password) {
    return post("/api/auth/login")
      .with(csrf())
      .with(r -> {
        r.setRemoteAddr(RENDER_PROXY);
        return r;
      })
      .param("email", email)
      .param("password", password);
  }

  /** Passage par notre zone Cloudflare (règles « Set »). */
  private static MockHttpServletRequestBuilder viaCloudflare(
    String email,
    String clientIp,
    String password
  ) {
    return base(email, password)
      .header(ClientIpResolver.ORIGIN_HEADER, SECRET)
      .header(ClientIpResolver.CLIENT_IP_HEADER, clientIp)
      .header("X-Forwarded-For", clientIp + ", 104.22.17.40");
  }

  /** Appel direct à onrender.com avec tous les en-têtes forgés possibles. */
  private static MockHttpServletRequestBuilder directForged(
    String email,
    String fakeIp,
    String password
  ) {
    return base(email, password)
      .header(ClientIpResolver.ORIGIN_HEADER, "guessed-secret")
      .header(ClientIpResolver.CLIENT_IP_HEADER, fakeIp)
      .header("CF-Connecting-IP", fakeIp)
      .header("True-Client-IP", fakeIp)
      .header("X-Real-IP", fakeIp)
      .header("Forwarded", "for=" + fakeIp)
      .header("X-Forwarded-For", fakeIp + ", 104.22.17.40");
  }

  @Test
  void attackerCannotLockOutCommercialThroughCloudflare() throws Exception {
    var email = "victim-cf@angi.test";
    var mvc = mvc(email);
    var attacker = "198.51.100.7";
    for (int i = 0; i < 5; i++) {
      mvc
        .perform(viaCloudflare(email, attacker, "wrong-" + i))
        .andExpect(status().isUnauthorized());
    }
    mvc
      .perform(viaCloudflare(email, attacker, PASSWORD))
      .andExpect(status().isTooManyRequests())
      .andExpect(header().exists("Retry-After"));
    mvc
      .perform(viaCloudflare(email, "203.0.113.50", PASSWORD))
      .andExpect(status().isNoContent());
  }

  @Test
  void directCallsCannotRotateForgedHeadersToBypassLimit() throws Exception {
    var email = "direct@angi.test";
    var mvc = mvc(email);
    for (int i = 0; i < 5; i++) {
      mvc
        .perform(directForged(email, "6.6.6." + i, "wrong-" + i))
        .andExpect(status().isUnauthorized());
    }
    // Toutes les tentatives directes partagent l'adresse du proxy : bloqué malgré la rotation.
    mvc
      .perform(directForged(email, "7.7.7.7", PASSWORD))
      .andExpect(status().isTooManyRequests());
  }

  @Test
  void directCallCannotImpersonateCommercialIp() throws Exception {
    var email = "impersonate@angi.test";
    var mvc = mvc(email);
    for (int i = 0; i < 5; i++) {
      mvc
        .perform(directForged(email, "203.0.113.60", "wrong-" + i))
        .andExpect(status().isUnauthorized());
    }
    // Le commercial réel (IP 203.0.113.60 via Cloudflare) n'est pas bloqué par ces essais.
    mvc
      .perform(viaCloudflare(email, "203.0.113.60", PASSWORD))
      .andExpect(status().isNoContent());
  }
}
