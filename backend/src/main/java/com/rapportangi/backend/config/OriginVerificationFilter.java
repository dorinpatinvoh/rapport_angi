package com.rapportangi.backend.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Optionnel (CLIENT_IP_REQUIRE_ORIGIN_SECRET=true) : refuse en 403 toute requête /api/**
 * qui ne porte pas le secret d'origine posé par notre zone Cloudflare. Ferme l'accès
 * direct par https://rapport-angi.onrender.com, qui contourne cette zone.
 */
public class OriginVerificationFilter extends OncePerRequestFilter {

  private final ClientIpResolver resolver;

  public OriginVerificationFilter(ClientIpResolver resolver) {
    if (!resolver.originSecretConfigured()) {
      throw new IllegalStateException(
        "CLIENT_IP_REQUIRE_ORIGIN_SECRET=true exige CLIENT_IP_ORIGIN_SECRET."
      );
    }
    this.resolver = resolver;
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return !request
      .getRequestURI()
      .substring(request.getContextPath().length())
      .startsWith("/api/");
  }

  @Override
  protected void doFilterInternal(
    HttpServletRequest request,
    HttpServletResponse response,
    FilterChain chain
  ) throws ServletException, IOException {
    if (!resolver.hasValidOriginSecret(request)) {
      response.sendError(403);
      return;
    }
    chain.doFilter(request, response);
  }
}
