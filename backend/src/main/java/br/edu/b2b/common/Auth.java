package br.edu.b2b.common;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class Auth {
  @Value("${app.jwt-secret}")
  String secret;

  @Value("${app.internal-secret}")
  String internal;

  @Value("${app.service}")
  String service;

  public record Actor(String id, String role, String organization, String name) {}

  public static Actor actor() {
    var a = SecurityContextHolder.getContext().getAuthentication();
    if (a == null || !(a.getPrincipal() instanceof Actor actor))
      throw new Problem(401, "Autenticação necessária.");
    return actor;
  }

  public static Actor require(String... roles) {
    var a = actor();
    if (Arrays.stream(roles).noneMatch(x -> x.equals(a.role())))
      throw new Problem(403, "Operação não permitida para este perfil.");
    return a;
  }

  public static void scope(String org) {
    var a = actor();
    if (!a.role().equals("ADMIN") && !Objects.equals(a.organization(), org))
      throw new Problem(403, "Acesso a outra organização não permitido.");
  }

  private String b64(byte[] v) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(v);
  }

  private byte[] sign(String data, String key) {
    try {
      Mac m = Mac.getInstance("HmacSHA256");
      m.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      return m.doFinal(data.getBytes(StandardCharsets.UTF_8));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  public String token(Actor a, String audience, boolean s2s) {
    long now = Instant.now().getEpochSecond();
    String h = b64("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
    String p =
        b64(
            Json.write(
                    Map.of(
                        "iss",
                        "b2b-local",
                        "aud",
                        audience,
                        "sub",
                        a.id(),
                        "role",
                        a.role(),
                        "org",
                        a.organization(),
                        "name",
                        a.name(),
                        "iat",
                        now,
                        "exp",
                        now + (s2s ? 60 : 900)))
                .getBytes(StandardCharsets.UTF_8));
    return h + "." + p + "." + b64(sign(h + "." + p, s2s ? internal : secret));
  }

  public String serviceToken(String aud) {
    return token(
        new Actor("commercial-service", "SERVICE", "internal", "Serviço comercial"), aud, true);
  }

  Actor verify(String jwt) {
    try {
      String[] p = jwt.split("\\.", -1);
      if (p.length != 3) throw invalidSession();
      var h = Json.read(new String(Base64.getUrlDecoder().decode(p[0]), StandardCharsets.UTF_8));
      var c = Json.read(new String(Base64.getUrlDecoder().decode(p[1]), StandardCharsets.UTF_8));
      if (h == null || c == null) throw invalidSession();
      boolean s = "SERVICE".equals(c.get("role"));
      long now = Instant.now().getEpochSecond();
      if (!"HS256".equals(h.get("alg"))
          || !"JWT".equals(h.get("typ"))
          || !"b2b-local".equals(c.get("iss"))
          || !(s ? service : "b2b-api").equals(c.get("aud"))
          || !(c.get("exp") instanceof Number expires)
          || expires.longValue() <= now
          || !(c.get("iat") instanceof Number issued)
          || issued.longValue() > now + 10
          || !MessageDigest.isEqual(
              sign(p[0] + "." + p[1], s ? internal : secret), Base64.getUrlDecoder().decode(p[2])))
        throw invalidSession();
      return new Actor(
          Json.str(c, "sub"), Json.str(c, "role"), Json.str(c, "org"), Json.str(c, "name"));
    } catch (IllegalArgumentException | Problem e) {
      throw invalidSession();
    }
  }

  private static Problem invalidSession() {
    return new Problem(401, "Sessão inválida ou expirada.");
  }

  @Bean
  org.springframework.security.core.userdetails.UserDetailsService jwtOnlyUsers() {
    return username -> {
      throw new org.springframework.security.core.userdetails.UsernameNotFoundException(
          "Autenticação por JWT");
    };
  }

  @Bean
  SecurityFilterChain security(HttpSecurity http) throws Exception {
    return http.csrf(c -> c.disable())
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(
            r ->
                r.requestMatchers("/actuator/health", "/api/auth/login")
                    .permitAll()
                    .anyRequest()
                    .authenticated())
        .exceptionHandling(
            e ->
                e.authenticationEntryPoint(
                    (q, r, x) -> {
                      r.setStatus(401);
                      r.setContentType("application/json;charset=UTF-8");
                      r.getWriter().write("{\"message\":\"Autenticação necessária.\"}");
                    }))
        .addFilterBefore(
            new OncePerRequestFilter() {
              protected void doFilterInternal(
                  HttpServletRequest q, HttpServletResponse r, FilterChain chain)
                  throws java.io.IOException, ServletException {
                String h = q.getHeader("Authorization");
                if (h != null && h.startsWith("Bearer ")) {
                  try {
                    var a = verify(h.substring(7));
                    SecurityContextHolder.getContext()
                        .setAuthentication(
                            new UsernamePasswordAuthenticationToken(a, null, List.of()));
                  } catch (Problem e) {
                    r.setStatus(401);
                    r.setContentType("application/json;charset=UTF-8");
                    r.getWriter().write(Json.write(Map.of("message", e.getMessage())));
                    return;
                  }
                }
                chain.doFilter(q, r);
              }
            },
            UsernamePasswordAuthenticationFilter.class)
        .build();
  }
}
