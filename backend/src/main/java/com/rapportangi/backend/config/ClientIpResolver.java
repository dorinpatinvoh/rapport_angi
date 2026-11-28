package com.rapportangi.backend.config;

import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletRequestWrapper;
import jakarta.servlet.http.HttpServletRequest;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.regex.Pattern;

/**
 * Détermine l'adresse IP du client sans faire confiance aux en-têtes du visiteur.
 *
 * <p>Par défaut : adresse de la connexion TCP réelle (sur Render, celle du proxy interne).
 * X-Forwarded-For, Forwarded, X-Real-IP, True-Client-IP et CF-Connecting-IP ne sont jamais
 * lus : Render ajoute à X-Forwarded-For sans retirer les valeurs du client, et rien ne prouve
 * qu'un CF-Connecting-IP reçu a été posé par un Cloudflare que nous contrôlons.
 *
 * <p>Mode « secret d'origine » (CLIENT_IP_ORIGIN_SECRET défini) : notre zone Cloudflare
 * remplace (règle « Set ») l'en-tête {@value #ORIGIN_HEADER} par le secret et
 * {@value #CLIENT_IP_HEADER} par {@code ip.src}. L'IP n'est acceptée que si le secret
 * correspond exactement (comparaison à temps constant) ; un visiteur qui appelle Render
 * directement ne connaît pas le secret et retombe sur l'adresse TCP, marquée non fiable.
 */
public class ClientIpResolver {

  public static final String ORIGIN_HEADER = "X-Angi-Origin-Verify";
  public static final String CLIENT_IP_HEADER = "X-Angi-Client-IP";
  static final int MIN_SECRET_LENGTH = 32;

  /** {@code trusted} : l'IP identifie réellement le visiteur (secret d'origine vérifié). */
  public record Resolved(String ip, boolean trusted) {}

  private static final Pattern IPV4 = Pattern.compile(
    "^(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}$"
  );
  // Seuls des caractères hexadécimaux et ':' : InetAddress ne fera aucune résolution DNS.
  private static final Pattern IPV6 = Pattern.compile("^[0-9a-fA-F:]{2,39}$");

  private final byte[] secret;

  public ClientIpResolver(String originSecret) {
    var s = originSecret == null ? "" : originSecret.strip();
    if (!s.isEmpty() && s.length() < MIN_SECRET_LENGTH) {
      throw new IllegalStateException(
        "CLIENT_IP_ORIGIN_SECRET doit contenir au moins " + MIN_SECRET_LENGTH + " caractères."
      );
    }
    secret = s.isEmpty() ? null : s.getBytes(StandardCharsets.UTF_8);
  }

  public boolean originSecretConfigured() {
    return secret != null;
  }

  /** Vrai seulement si la requête porte exactement un en-tête de secret valide. */
  public boolean hasValidOriginSecret(HttpServletRequest request) {
    if (secret == null) return false;
    var values = Collections.list(request.getHeaders(ORIGIN_HEADER));
    if (values.size() != 1) return false;
    return MessageDigest.isEqual(
      secret,
      values.get(0).getBytes(StandardCharsets.UTF_8)
    );
  }

  public Resolved resolve(HttpServletRequest request) {
    if (hasValidOriginSecret(request)) {
      var values = Collections.list(request.getHeaders(CLIENT_IP_HEADER));
      if (values.size() == 1) {
        var ip = literal(values.get(0));
        if (ip != null) return new Resolved(ip, true);
      }
    }
    return new Resolved(socketAddress(request), false);
  }

  /**
   * Adresse de la connexion TCP, avant toute réécriture par ForwardedHeaderFilter
   * (server.forward-headers-strategy=framework) ou Spring Security.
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
      return ip instanceof Inet6Address && (ip.getAddress()[0] & 0xFE) == 0xFC;
    } catch (Exception e) {
      return false;
    }
  }
}
