package br.edu.b2b.common;

import java.security.NoSuchAlgorithmException;
import java.util.*;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

public final class Json {
  private static final JsonMapper MAPPER = new JsonMapper();

  public static String write(Object o) {
    try {
      return MAPPER.writeValueAsString(o);
    } catch (JacksonException e) {
      throw new IllegalArgumentException(e);
    }
  }

  @SuppressWarnings("unchecked")
  public static Map<String, Object> read(String s) {
    return (Map<String, Object>) parse(s, Map.class);
  }

  public static Object readValue(String s) {
    return parse(s, Object.class);
  }

  private static Object parse(String s, Class<?> type) {
    try {
      return MAPPER.readValue(s, type);
    } catch (JacksonException e) {
      throw new IllegalArgumentException("JSON inválido", e);
    }
  }

  @SuppressWarnings("unchecked")
  public static List<Map<String, Object>> list(Object o) {
    return (List<Map<String, Object>>) o;
  }

  public static String str(Map<String, Object> o, String key) {
    Object v = o.get(key);
    if (v == null || v.toString().isBlank()) throw new Problem(400, "Campo obrigatório: " + key);
    return v.toString();
  }

  public static int integer(Map<String, Object> o, String key, int min, int max) {
    long value;
    try {
      value = Long.parseLong(Objects.toString(o.get(key), ""));
    } catch (NumberFormatException e) {
      throw new Problem(400, "Valor inválido: " + key);
    }
    if (value < min || value > max) throw new Problem(400, "Valor inválido: " + key);
    return (int) value;
  }

  public static long number(Object n) {
    return ((Number) n).longValue();
  }

  public static String hash(Object o) {
    try {
      return HexFormat.of()
          .formatHex(
              java.security.MessageDigest.getInstance("SHA-256")
                  .digest(write(canonical(o)).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static Object canonical(Object o) {
    if (o instanceof Map<?, ?> m) {
      var t = new TreeMap<String, Object>();
      m.forEach((k, v) -> t.put(k.toString(), canonical(v)));
      return t;
    }
    if (o instanceof List<?> l) return l.stream().map(Json::canonical).toList();
    return o;
  }
}
