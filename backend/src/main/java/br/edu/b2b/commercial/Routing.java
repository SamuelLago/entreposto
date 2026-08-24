package br.edu.b2b.commercial;

import br.edu.b2b.common.*;
import java.util.*;
import java.util.stream.Collectors;

public final class Routing {
  public static Map<String, Object> choose(
      List<Map<String, Object>> lines, List<Map<String, Object>> offers, String supplier) {
    if (lines == null || lines.isEmpty() || lines.size() > 5)
      throw new Problem(400, "O carrinho deve ter de uma a cinco variantes.");
    var options = new ArrayList<List<Map<String, Object>>>();
    var seen = new HashSet<String>();
    for (var line : lines) {
      String variant = Json.str(line, "variant_id");
      if (!seen.add(variant)) throw new Problem(400, "Variante repetida no carrinho.");
      int q = Json.integer(line, "quantity", 1, 1000);
      var choices =
          offers.stream()
              .filter(
                  o ->
                      variant.equals(o.get("variant_id"))
                          && (supplier == null || supplier.equals(o.get("supplier_id")))
                          && Boolean.TRUE.equals(o.get("fresh"))
                          && Json.number(o.get("atp")) >= q)
              .sorted(Comparator.comparing(o -> o.get("supplier_id").toString()))
              .limit(3)
              .map(
                  o -> {
                    var x = new LinkedHashMap<>(o);
                    x.put("quantity", q);
                    x.put("offer_id", o.get("id"));
                    return (Map<String, Object>) x;
                  })
              .toList();
      if (choices.isEmpty()) throw new Problem(409, "Não há oferta elegível para todos os itens.");
      options.add(choices);
    }
    var all = new ArrayList<Map<String, Object>>();
    enumerate(options, 0, new ArrayList<>(), all);
    var order =
        Comparator.<Map<String, Object>>comparingLong(x -> Json.number(x.get("total_cents")))
            .thenComparingInt(x -> ((List<?>) x.get("groups")).size())
            .thenComparing(x -> x.get("tie_key").toString());
    var best = Collections.min(all, order);
    best.put("combinations_evaluated", all.size());
    best.put("channel", supplier == null ? "AGGREGATE" : "STOREFRONT");
    return best;
  }

  static void enumerate(
      List<List<Map<String, Object>>> choices,
      int i,
      List<Map<String, Object>> current,
      List<Map<String, Object>> results) {
    if (i < choices.size()) {
      for (var o : choices.get(i)) {
        current.add(o);
        enumerate(choices, i + 1, current, results);
        current.removeLast();
      }
      return;
    }
    var lines = new ArrayList<Map<String, Object>>();
    var groups = new TreeMap<String, Map<String, Object>>();
    long total = 0;
    for (var o : current) {
      int q = ((Number) o.get("quantity")).intValue();
      long amount = q * Json.number(o.get("price_cents"));
      String sid = o.get("supplier_id").toString();
      var g =
          groups.computeIfAbsent(
              sid,
              s -> {
                var m = new LinkedHashMap<String, Object>();
                m.put("supplier_id", s);
                m.put("supplier_name", o.get("supplier_name"));
                m.put("freight_cents", o.get("freight_cents"));
                m.put("dispatch_cents", o.get("dispatch_cents"));
                m.put("items_cents", 0L);
                return m;
              });
      g.put("items_cents", Json.number(g.get("items_cents")) + amount);
      var l = new LinkedHashMap<String, Object>();
      for (String k :
          List.of(
              "offer_id",
              "variant_id",
              "supplier_id",
              "supplier_name",
              "product_name",
              "variant_name",
              "sku",
              "price_cents",
              "freight_cents",
              "dispatch_cents",
              "quantity")) l.put(k, o.get(k));
      l.put("subtotal_cents", amount);
      lines.add(l);
    }
    for (var g : groups.values()) {
      long n =
          Json.number(g.get("items_cents"))
              + Json.number(g.get("freight_cents"))
              + Json.number(g.get("dispatch_cents"));
      g.put("total_cents", n);
      total += n;
    }
    var r = new LinkedHashMap<String, Object>();
    r.put("lines", lines);
    r.put("groups", new ArrayList<>(groups.values()));
    r.put("total_cents", total);
    r.put(
        "tie_key",
        current.stream()
            .map(x -> x.get("id").toString())
            .sorted()
            .collect(Collectors.joining("|", "|", "")));
    results.add(r);
  }
}
