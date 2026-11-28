package com.rapportangi.backend;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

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
 * Reproduit la chaîne de production : Cloudflare → proxy Render (10.x) → Spring avec
 * ForwardedHeaderFilter (server.forward-headers-strategy=framework) → Spring Security.
 */
@SpringBootTest(properties = "app.client-ip.trust-cloudflare=true")
class RenderClientIpLoginTests {

  private static final String RENDER_PROXY = "10.21.157.68";
  private static final String EMAIL = "render-ip@angi.test";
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

  private MockMvc mvc() {
    if (users.findByEmailIgnoreCase(EMAIL).isEmpty()) {
      var u = new User();
      u.setFirstName("Render");
      u.setLastName("Ip");
      u.setEmail(EMAIL);
      u.setTeam("AZO");
      u.setPassword(passwords.encode(PASSWORD));
      u.setRoles(Set.of(roles.findByName("COMMERCIAL").orElseThrow()));
      users.save(u);
    }
    return MockMvcBuilders.webAppContextSetup(context)
      .addFilters(new ForwardedHeaderFilter(), securityChain)
      .build();
  }

  private static MockHttpServletRequestBuilder login(
    String clientIp,
    String forwardedFor,
    String password
  ) {
    var b = post("/api/auth/login")
      .with(csrf())
      .with(r -> {
        r.setRemoteAddr(RENDER_PROXY);
        return r;
      })
      .header("CF-Connecting-IP", clientIp)
      .param("email", EMAIL)
      .param("password", password);
    return forwardedFor == null ? b : b.header("X-Forwarded-For", forwardedFor);
  }

  @Test
  void attackerCannotLockOutCommercialFromAnotherIpNorBypassByForgingHeaders()
    throws Exception {
    var mvc = mvc();
    var attacker = "198.51.100.7";
    for (int i = 0; i < 5; i++) {
      // L'attaquant change X-Forwarded-For à chaque essai : cela ne l'aide pas.
      mvc
        .perform(login(attacker, "6.6.6." + i + ", " + attacker + ", 104.22.17.40", "wrong-" + i))
        .andExpect(status().isUnauthorized());
    }
    mvc
      .perform(login(attacker, "7.7.7.7, " + attacker + ", 104.22.17.40", "wrong-again"))
      .andExpect(status().isTooManyRequests())
      .andExpect(header().exists("Retry-After"));

    // Le commercial, depuis son propre réseau, se connecte normalement.
    mvc
      .perform(login("203.0.113.50", "203.0.113.50, 104.22.17.40", PASSWORD))
      .andExpect(status().isNoContent());

    // L'attaquant ne peut pas non plus se faire passer pour le commercial via X-Forwarded-For.
    mvc
      .perform(login(attacker, "203.0.113.50, 104.22.17.40", PASSWORD))
      .andExpect(status().isTooManyRequests());
  }
}
