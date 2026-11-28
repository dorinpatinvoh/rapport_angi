package com.rapportangi.backend;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.rapportangi.backend.entity.User;
import com.rapportangi.backend.repository.*;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest
class LoginThrottlingTests {

  @Autowired
  WebApplicationContext context;

  @Autowired
  UserRepository users;

  @Autowired
  RoleRepository roles;

  @Autowired
  PasswordEncoder passwords;

  @Test
  void loginIsRefusedAfterRepeatedFailures() throws Exception {
    var u = new User();
    u.setFirstName("Brute");
    u.setLastName("Force");
    u.setEmail("throttle@angi.test");
    u.setTeam("AZO");
    u.setPassword(passwords.encode("strong-test-password"));
    u.setRoles(Set.of(roles.findByName("COMMERCIAL").orElseThrow()));
    users.save(u);
    var mvc = MockMvcBuilders.webAppContextSetup(context)
      .apply(springSecurity())
      .build();

    for (int i = 0; i < 5; i++) {
      mvc
        .perform(
          post("/api/auth/login")
            .with(csrf())
            .param("email", "throttle@angi.test")
            .param("password", "wrong-password-" + i)
        )
        .andExpect(status().isUnauthorized());
    }
    // Même le bon mot de passe est refusé pendant le blocage.
    mvc
      .perform(
        post("/api/auth/login")
          .with(csrf())
          .param("email", "throttle@angi.test")
          .param("password", "strong-test-password")
      )
      .andExpect(status().isTooManyRequests())
      .andExpect(header().exists("Retry-After"));
  }
}
