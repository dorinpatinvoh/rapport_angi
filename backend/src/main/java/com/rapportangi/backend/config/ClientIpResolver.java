package com.rapportangi.backend.config;

import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletRequestWrapper;
import jakarta.servlet.http.HttpServletRequest;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.regex.Pattern;

/**
 * Détermine l'adresse IP du client sans faire confiance aux en-têtes fournis par le client.
 *
 * <p>Sur Render, le proxy interne (adresse privée) ajoute des valeurs à X-Forwarded-For
 * sans jamais retirer celles envoyées par le client : la première valeur, que
 * {@code server.forward-headers-strategy=framework} expose via getRemoteAddr(), est donc
 * falsifiable. X-Forwarded-For et Forwarded ne sont jamais lus ici.
 *
 * <p>Cloudflare, placé devant Render, fixe lui-même CF-Connecting-IP. Cet en-tête n'est
 * accepté que si {@code trustCloudflare} est activé ET que la connexion TCP réelle provient
 * d'une adresse privée (le proxy interne de Render). Sinon : adresse TCP réelle.
 */
public class ClientIpResolver {

  static final String CF_CONNECTING_IP = "CF-Connecting-IP";
  private static final Pattern IPV4 = Pattern.compile(
    "^(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}$"
  );
  // Seuls des caractères hexadécimaux et ':' : InetAddress ne fera aucune résolution DNS.
  private static final Pattern IPV6 = Pattern.compile("^[0-9a-fA-F:]{2,39}$");

  private final boolean trustCloudflare;

  public ClientIpResolver(boolean trustCloudflare) {
    this.trustCloudflare = trustCloudflare;
  }

  public String resolve(HttpServletRequest request) {
    var peer = socketAddress(request);
    if (trustCloudflare && isPrivate(peer)) {
      var cf = literal(request.getHeader(CF_CONNECTING_IP));
      if (cf != null) return cf;
    }
    return peer;
  }

  /**
   * Adresse de la connexion TCP, avant toute réécriture par ForwardedHeaderFilter
   * ou Spring Security : on remonte jusqu'à la requête d'origine du conteneur.
   */
  static String socketAddress(ServletRequest request) {
    var current = request;
    while (current instanceof ServletRequestWrapper wrapper) {
      current = wrapper.getRequest();
    }
    return current.getRemoteAddr();
  }

  /** Retourne l'IP normalisée si la valeur est un littéral IP valide, sinon null. */
  static String literal(String value) {
    if (value == null) return null;
    var v = value.strip();
    if (!IPV4.matcher(v).matches() && !IPV6.matcher(v).matches()) return null;
    try {
      return InetAddress.getByName(v).getHostAddress();
    } catch (Exception e) {
      return null;
    }
  }

  static boolean isPrivate(String address) {
    var normalized = literal(address);
    if (normalized == null) return false;
    try {
      var ip = InetAddress.getByName(normalized);
      if (
        ip.isLoopbackAddress() || ip.isSiteLocalAddress() || ip.isLinkLocalAddress()
      ) return true;
      // fc00::/7 (adresses IPv6 uniques locales)
      return ip instanceof Inet6Address && (ip.getAddress()[0] & 0xFE) == 0xFC;
    } catch (Exception e) {
      return false;
    }
  }
}
