package br.edu.b2b;

import static org.junit.jupiter.api.Assertions.*;

import br.edu.b2b.catalog.Catalog;
import br.edu.b2b.commercial.Routing;
import br.edu.b2b.common.Json;
import br.edu.b2b.common.Problem;
import java.util.*;
import org.junit.jupiter.api.Test;

class RulesTest {
  @Test
  void fingerprintMatchesExistingIdempotencyRecords() {
    var request =
        Map.of("sku", "Café/A-01", "lines", List.of(Map.of("quantity", 2, "offer_id", "a")));
    assertEquals(
        "aa998bbd4c551bba857bb65f049e58674655c8baa6993cd3fe4929382842f930", Json.hash(request));
  }

  @Test
  void availabilityCountsEachCommitmentOnce() {
    assertEquals(5, Catalog.atp(10, 2, 2, 1, true));
    assertEquals(5, Catalog.atp(10, 0, 4, 1, true));
    assertEquals(0, Catalog.atp(10, 0, 0, 0, false));
    assertEquals(0, Catalog.atp(3, 5, 0, 0, true));
  }

  Map<String, Object> offer(String id, String variant, String supplier, long price, int freight) {
    var o = new HashMap<String, Object>();
    o.put("id", id);
    o.put("variant_id", variant);
    o.put("supplier_id", supplier);
    o.put("supplier_name", supplier);
    o.put("price_cents", price);
    o.put("freight_cents", freight);
    o.put("dispatch_cents", 0);
    o.put("atp", 20);
    o.put("fresh", true);
    return o;
  }

  @Test
  void groupedFreightCanBeatCheapestPerItem() {
    var lines =
        List.<Map<String, Object>>of(
            Map.of("variant_id", "a", "quantity", 1), Map.of("variant_id", "b", "quantity", 1));
    var offers =
        List.of(
            offer("1", "a", "s1", 100, 500),
            offer("2", "a", "s2", 200, 100),
            offer("3", "b", "s1", 200, 500),
            offer("4", "b", "s2", 100, 100));
    var result = Routing.choose(lines, offers, null);
    assertEquals(400L, result.get("total_cents"));
    assertEquals(1, ((List<?>) result.get("groups")).size());
  }

  @Test
  void storefrontCannotSwitchSupplier() {
    var result =
        Routing.choose(
            List.of(Map.of("variant_id", "a", "quantity", 1)),
            List.of(offer("1", "a", "s1", 900, 100), offer("2", "a", "s2", 100, 0)),
            "s1");
    assertEquals(1000L, result.get("total_cents"));
  }

  @Test
  void repeatedVariantAndShortStockRejected() {
    assertThrows(
        Problem.class,
        () ->
            Routing.choose(
                List.of(Map.of("variant_id", "a", "quantity", 21)),
                List.of(offer("1", "a", "s1", 100, 0)),
                null));
    assertThrows(
        Problem.class,
        () ->
            Routing.choose(
                List.of(
                    Map.of("variant_id", "a", "quantity", 1),
                    Map.of("variant_id", "a", "quantity", 1)),
                List.of(offer("1", "a", "s1", 100, 0)),
                null));
  }
}
