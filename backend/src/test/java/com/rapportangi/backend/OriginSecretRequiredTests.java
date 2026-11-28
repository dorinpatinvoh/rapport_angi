package com.rapportangi.backend;

import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.rapportangi.backend.config.ClientIpResolver;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/** CLIENT_IP_REQUIRE_ORIGIN_SECRET=true : l'URL onrender.com directe est refusée. */
@SpringBootTest(
  properties = {
    "app.client-ip.origin-secret=" + OriginSecretRequiredTests.SECRET,
    "app.client-ip.require-origin-secret=true",
  }
)
class OriginSecretRequiredTests {

  static final String SECRET = "test-origin-secret-0123456789abcdef";

  @Autowired
  WebApplicationContext context;

  @Test
  void apiRequiresCloudflareOriginSecret() throws Exception {
    var mvc = MockMvcBuilders.webAppContextSetup(context)
      .apply(springSecurity())
      .build();
    mvc.perform(get("/api/auth/csrf")).andExpect(status().isForbidden());
    mvc
      .perform(
        get("/api/auth/csrf")
          .header(ClientIpResolver.ORIGIN_HEADER, "guessed-secret")
          .header("CF-Connecting-IP", "6.6.6.6")
          .header("X-Forwarded-For", "6.6.6.6")
      )
      .andExpect(status().isForbidden());
    mvc
      .perform(get("/api/auth/csrf").header(ClientIpResolver.ORIGIN_HEADER, SECRET))
      .andExpect(status().isOk());
  }
}
