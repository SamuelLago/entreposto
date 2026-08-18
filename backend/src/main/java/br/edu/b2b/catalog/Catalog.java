package br.edu.b2b.catalog;

import br.edu.b2b.common.*;
import java.time.*;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

@RestController
@ConditionalOnProperty(name = "app.service", havingValue = "catalog")
public class Catalog {
  private static final String OFFER_QUERY =
      """
      select o.*, p.name product_name, p.category, v.name variant_name, v.attributes,
             o.updated_at > now() - interval '15 minutes' fresh,
             o.physical < o.held + o.committed deficit
      from offers o
      left join variants v on v.id = o.variant_id
      left join products p on p.id = v.product_id
      where
      """;

  final Db db;
  final Faults faults;

  public Catalog(Db db, Faults faults) {
    this.db = db;
    this.faults = faults;
  }

  public static int atp(int physical, int held, int committed, int safety, boolean fresh) {
    return fresh ? Math.max(0, physical - held - committed - safety) : 0;
  }

  Map<String, Object> offer(String id) {
    return withAvailability(db.one(OFFER_QUERY + "o.id = ?", id));
  }

  private static Map<String, Object> withAvailability(Map<String, Object> offer) {
    int raw =
        atp(
            (int) offer.get("physical"),
            (int) offer.get("held"),
            (int) offer.get("committed"),
            (int) offer.get("safety"),
            true);
    offer.put("raw_atp", raw);
    offer.put("atp", Boolean.TRUE.equals(offer.get("fresh")) ? raw : 0);
    return offer;
  }

  void emit(String id, String correlation) {
    var r = offer(id);
    db.event("catalog.offer", id, Json.number(r.get("aggregate_version")), correlation, r);
  }

  @GetMapping("/api/catalog/products")
  public Object products() {
    Auth.require("ADMIN", "SUPPLIER");
    return db.rows(
        "select p.*,coalesce((select jsonb_agg(to_jsonb(v)) from variants v where"
            + " v.product_id=p.id),'[]'::jsonb) variants from products p order by p.name");
  }

  @PostMapping("/api/catalog/products")
  public Object product(@RequestBody Map<String, Object> b) {
    var a = Auth.require("ADMIN");
    return db.tx(
        () -> {
          String id = UUID.randomUUID().toString();
          db.exec(
              "insert into products(id,name,category) values(?,?,?)",
              id,
              Json.str(b, "name"),
              Json.str(b, "category"));
          db.audit(a.id(), "PRODUCT_CREATED", id, null, b, id);
          return Map.of("id", id);
        });
  }

  @PostMapping("/api/catalog/products/{id}/variants")
  public Object variant(@PathVariable String id, @RequestBody Map<String, Object> b) {
    var a = Auth.require("ADMIN");
    return db.tx(
        () -> {
          String v = UUID.randomUUID().toString();
          db.exec(
              "insert into variants(id,product_id,name,attributes,gtin,upc,manufacturer,mpn)"
                  + " values(?,?,?,?::jsonb,?,?,?,?)",
              v,
              id,
              Json.str(b, "name"),
              Json.write(b.getOrDefault("attributes", Map.of())),
              b.get("gtin"),
              b.get("upc"),
              b.get("manufacturer"),
              b.get("mpn"));
          db.audit(a.id(), "VARIANT_CREATED", v, null, b, v);
          return Map.of("id", v);
        });
  }

  @GetMapping("/api/catalog/offers")
  public Object offers() {
    var a = Auth.require("ADMIN", "SUPPLIER", "SERVICE");
    var rows =
        a.role().equals("SUPPLIER")
            ? db.rows(OFFER_QUERY + "o.supplier_id = ? order by o.id", a.organization())
            : db.rows(OFFER_QUERY + "true order by o.id");
    return rows.stream().map(Catalog::withAvailability).toList();
  }

  @GetMapping("/api/catalog/eligible")
  public Object eligible(@RequestParam String variants) {
    Auth.require("SERVICE");
    return db
        .rows(OFFER_QUERY + "o.variant_id = any(string_to_array(?, ',')) order by o.id", variants)
        .stream()
        .map(Catalog::withAvailability)
        .toList();
  }

  @PostMapping("/api/catalog/offers")
  public Object createOffer(@RequestBody Map<String, Object> b) {
    var a = Auth.require("ADMIN", "SUPPLIER");
    String supplier = a.role().equals("SUPPLIER") ? a.organization() : Json.str(b, "supplier_id");
    return db.tx(
        () -> {
          String id = UUID.randomUUID().toString();
          int physical = Json.integer(b, "physical", 0, 1000000);
          int freight = Json.integer(b, "freight_cents", 0, 10000000);
          int dispatch = Json.integer(b, "dispatch_cents", 0, 10000000);
          db.lock("supplier-fees:" + supplier);
          var previous =
              db.maybe(
                  "select supplier_name,freight_cents,dispatch_cents from offers where"
                      + " supplier_id=? order by id limit 1",
                  supplier);
          if (previous != null) {
            if (Json.number(previous.get("freight_cents")) != freight
                || Json.number(previous.get("dispatch_cents")) != dispatch)
              throw new Problem(
                  409,
                  "Frete e expedição são fixos por fornecedor e devem coincidir com as ofertas"
                      + " existentes.");
            b.put("supplier_name", previous.get("supplier_name"));
          }
          db.exec(
              "insert into"
                  + " offers(id,supplier_id,supplier_name,variant_id,sku,price_cents,freight_cents,dispatch_cents,physical,safety,source_hash)"
                  + " values(?,?,?,?,?,?,?,?,?,?,?)",
              id,
              supplier,
              Json.str(b, "supplier_name"),
              b.get("variant_id"),
              Json.str(b, "sku"),
              Json.integer(b, "price_cents", 1, 100000000),
              freight,
              dispatch,
              physical,
              Json.integer(b, "safety", 0, 1000000),
              Json.hash(Map.of("physical", physical)));
          db.audit(a.id(), "OFFER_CREATED", id, null, b, id);
          emit(id, id);
          return offer(id);
        });
  }

  @PutMapping("/api/catalog/offers/{id}")
  public Object editOffer(@PathVariable String id, @RequestBody Map<String, Object> b) {
    var a = Auth.require("ADMIN", "SUPPLIER");
    return db.tx(
        () -> {
          var old = db.one("select * from offers where id=? for update", id);
          Auth.scope(old.get("supplier_id").toString());
          db.exec(
              "update offers set price_cents=?,safety=?,aggregate_version=aggregate_version+1 where"
                  + " id=?",
              Json.integer(b, "price_cents", 1, 100000000),
              Json.integer(b, "safety", 0, 1000000),
              id);
          db.audit(a.id(), "OFFER_UPDATED", id, old, b, id);
          emit(id, id);
          return offer(id);
        });
  }

  @PutMapping("/api/catalog/offers/{id}/association")
  public Object associate(@PathVariable String id, @RequestBody Map<String, Object> b) {
    var a = Auth.require("ADMIN", "SUPPLIER");
    return db.tx(
        () -> {
          var old = db.one("select * from offers where id=? for update", id);
          Auth.scope(old.get("supplier_id").toString());
          db.exec(
              "update offers set variant_id=?,aggregate_version=aggregate_version+1 where id=?",
              Json.str(b, "variant_id"),
              id);
          db.audit(a.id(), "OFFER_ASSOCIATED", id, old, b, id);
          emit(id, id);
          return offer(id);
        });
  }

  @PutMapping("/api/catalog/offers/{id}/inventory")
  public Object inventory(@PathVariable String id, @RequestBody Map<String, Object> b) {
    var a = Auth.require("ADMIN", "SUPPLIER");
    return db.tx(() -> updateInventory(id, b, a.id(), true));
  }

  Map<String, Object> updateInventory(
      String id, Map<String, Object> b, String actor, boolean checkScope) {
    var old = db.one("select * from offers where id=? for update", id);
    if (checkScope) Auth.scope(old.get("supplier_id").toString());
    int physical = Json.integer(b, "physical", 0, 1000000);
    long version = Json.integer(b, "source_version", 1, Integer.MAX_VALUE);
    String hash = Json.hash(Map.of("physical", physical));
    long prior = Json.number(old.get("source_version"));
    if (version < prior) {
      db.audit(actor, "INVENTORY_OLD_IGNORED", id, old, b, id);
      return offer(id);
    }
    if (version == prior) {
      if (!hash.equals(old.get("source_hash")))
        throw new Problem(409, "Mesma versão com conteúdo diferente.");
      return offer(id);
    }
    Instant now = Instant.now();
    Instant when;
    try {
      when = b.containsKey("observed_at") ? Instant.parse(Json.str(b, "observed_at")) : now;
    } catch (DateTimeParseException e) {
      throw new Problem(400, "Data do inventário inválida.");
    }
    if (when.isAfter(now.plusSeconds(30)))
      throw new Problem(400, "Data do inventário está no futuro.");
    db.exec(
        "update offers set"
            + " physical=?,source_version=?,source_hash=?,updated_at=?::timestamptz,aggregate_version=aggregate_version+1"
            + " where id=?",
        physical,
        version,
        hash,
        when.toString(),
        id);
    db.audit(actor, "INVENTORY_UPDATED", id, old, b, id);
    emit(id, id);
    return offer(id);
  }

  @PostMapping("/api/catalog/imports/preview")
  public Object preview(@RequestBody Map<String, Object> b) {
    var a = Auth.require("ADMIN", "SUPPLIER");
    String org = a.role().equals("SUPPLIER") ? a.organization() : Json.str(b, "supplier_id");
    String csv = Json.str(b, "csv");
    if (csv.length() > 200000) throw new Problem(400, "Arquivo excede 200 KB.");
    var lines = csv.strip().split("\\R");
    if (!lines[0].strip().equals("sku,physical,source_version"))
      throw new Problem(400, "Cabeçalho esperado: sku,physical,source_version");
    var rows = new ArrayList<Map<String, Object>>();
    var errors = new ArrayList<Map<String, Object>>();
    var seen = new HashSet<String>();
    for (int i = 1; i < lines.length; i++) {
      try {
        var c = lines[i].split(",", -1);
        if (c.length != 3) throw new Problem(400, "São necessárias três colunas.");
        String sku = c[0].strip();
        if (!seen.add(sku)) throw new Problem(400, "SKU repetido no lote.");
        var o = db.maybe("select id from offers where supplier_id=? and sku=?", org, sku);
        if (o == null) throw new Problem(400, "SKU não encontrado para este fornecedor.");
        var row = new LinkedHashMap<String, Object>();
        row.put("offer_id", o.get("id"));
        row.put("sku", sku);
        row.put("physical", Integer.parseInt(c[1].strip()));
        row.put("source_version", Integer.parseInt(c[2].strip()));
        Json.integer(row, "physical", 0, 1000000);
        Json.integer(row, "source_version", 1, Integer.MAX_VALUE);
        rows.add(row);
      } catch (NumberFormatException e) {
        errors.add(
            Map.of("line", i + 1, "message", "Saldo e versão devem ser números inteiros válidos."));
      } catch (Problem e) {
        errors.add(Map.of("line", i + 1, "message", e.getMessage()));
      }
    }
    if (rows.isEmpty() && errors.isEmpty())
      errors.add(Map.of("line", 1, "message", "Lote sem dados."));
    String hash = Json.hash(Map.of("csv", csv));
    String id = UUID.randomUUID().toString();
    db.exec(
        "insert into imports(id,supplier_id,request_hash,payload,errors)"
            + " values(?,?,?,?::jsonb,?::jsonb) on conflict(supplier_id,request_hash) do nothing",
        id,
        org,
        hash,
        Json.write(rows),
        Json.write(errors));
    return db.one("select * from imports where supplier_id=? and request_hash=?", org, hash);
  }

  @PostMapping("/api/catalog/imports/{id}/apply")
  public Object apply(@PathVariable String id) {
    var a = Auth.require("ADMIN", "SUPPLIER");
    return db.tx(
        () -> {
          var batch = db.one("select * from imports where id=? for update", id);
          Auth.scope(batch.get("supplier_id").toString());
          if (batch.get("applied_at") != null) return batch;
          if (!((List<?>) batch.get("errors")).isEmpty())
            throw new Problem(409, "Corrija todas as linhas antes de aplicar.");
          var rows =
              Json.list(batch.get("payload")).stream()
                  .sorted(Comparator.comparing(r -> r.get("offer_id").toString()))
                  .toList();
          for (var row : rows) updateInventory(row.get("offer_id").toString(), row, a.id(), false);
          db.exec("update imports set applied_at=now() where id=?", id);
          db.audit(a.id(), "IMPORT_APPLIED", id, null, rows, id);
          return db.one("select * from imports where id=?", id);
        });
  }

  @PostMapping("/internal/reservations/{id}")
  public Object reserve(@PathVariable String id, @RequestBody Map<String, Object> b) {
    Auth.require("SERVICE");
    if (faults.take("reserve_before")) throw new Problem(503, "Falha controlada antes da reserva.");
    var result =
        db.tx(
            () -> {
              db.lock("reservation:" + id);
              String hash = Json.hash(b);
              var existing = db.maybe("select * from reservations where id=?", id);
              if (existing != null) {
                if (existing.get("request_hash") != null
                    && !hash.equals(existing.get("request_hash")))
                  throw new Problem(
                      409, "Identificador da reserva reutilizado com outro conteúdo.");
                return existing;
              }
              var lines = Json.list(b.get("lines"));
              if (lines == null || lines.isEmpty() || lines.size() > 5)
                throw new Problem(400, "Reserva exige de um a cinco itens.");
              var sorted =
                  lines.stream()
                      .sorted(Comparator.comparing(x -> Json.str(x, "offer_id")))
                      .toList();
              var seen = new HashSet<String>();
              String reason = null;
              for (var line : sorted) {
                String oid = Json.str(line, "offer_id");
                if (!seen.add(oid)) throw new Problem(400, "Oferta duplicada.");
                db.one("select id from offers where id=? for update", oid);
                var o = offer(oid);
                int q = Json.integer(line, "quantity", 1, 1000);
                if (o.get("variant_id") == null || Json.number(o.get("atp")) < q)
                  reason = "Estoque insuficiente ou vencido.";
                if (Json.number(line.get("price_cents")) != Json.number(o.get("price_cents"))
                    || Json.number(line.get("freight_cents")) != Json.number(o.get("freight_cents"))
                    || Json.number(line.get("dispatch_cents"))
                        != Json.number(o.get("dispatch_cents"))) reason = "Cotação desatualizada.";
              }
              if (reason != null) {
                db.exec(
                    "insert into reservations(id,request_hash,state,reason)"
                        + " values(?,?,'REJECTED',?)",
                    id,
                    hash,
                    reason);
                db.audit(
                    "commercial-service",
                    "RESERVATION_REJECTED",
                    id,
                    null,
                    Map.of("reason", reason),
                    id);
                return db.one("select * from reservations where id=?", id);
              }
              db.exec(
                  "insert into reservations(id,request_hash,state) values(?,?,'HELD')", id, hash);
              for (var line : sorted) {
                String oid = Json.str(line, "offer_id");
                int q = Json.integer(line, "quantity", 1, 1000);
                db.exec(
                    "update offers set held=held+?,aggregate_version=aggregate_version+1 where"
                        + " id=?",
                    q,
                    oid);
                db.exec("insert into reservation_items values(?,?,?)", id, oid, q);
                emit(oid, id);
              }
              db.audit("commercial-service", "RESERVATION_HELD", id, null, b, id);
              return db.one("select * from reservations where id=?", id);
            });
    if (faults.take("reserve_after"))
      throw new Problem(503, "Resposta perdida após reserva persistida.");
    return result;
  }

  @GetMapping("/internal/reservations/{id}")
  public Object reservation(@PathVariable String id) {
    Auth.require("SERVICE");
    return db.one("select * from reservations where id=?", id);
  }

  @PostMapping("/internal/reservations/{id}/{action}")
  public Object transition(@PathVariable String id, @PathVariable String action) {
    Auth.require("SERVICE");
    if (!Set.of("release", "commit").contains(action))
      throw new Problem(404, "Operação inexistente.");
    if (faults.take(action + "_before"))
      throw new Problem(503, "Falha controlada na operação " + action);
    return db.tx(
        () -> {
          db.lock("reservation:" + id);
          var old = db.maybe("select * from reservations where id=? for update", id);
          if (old == null) {
            if (action.equals("commit")) throw new Problem(404, "Reserva não encontrada.");
            db.exec("insert into reservations(id,state) values(?,'RELEASED')", id);
            return db.one("select * from reservations where id=?", id);
          }
          String state = old.get("state").toString();
          if (action.equals("release") && state.equals("COMMITTED"))
            throw new Problem(409, "Alocação confirmada não pode ser liberada neste MVP.");
          if (!state.equals("HELD")) return old;
          var items =
              db.rows(
                  "select * from reservation_items where reservation_id=? order by offer_id", id);
          for (var item : items) {
            String oid = item.get("offer_id").toString();
            db.one("select id from offers where id=? for update", oid);
            int q = ((Number) item.get("quantity")).intValue();
            db.exec(
                "update offers set"
                    + " held=held-?,committed=committed+?,aggregate_version=aggregate_version+1"
                    + " where id=?",
                q,
                action.equals("commit") ? q : 0,
                oid);
            emit(oid, id);
          }
          String next = action.equals("commit") ? "COMMITTED" : "RELEASED";
          db.exec("update reservations set state=? where id=?", next, id);
          db.audit("commercial-service", "RESERVATION_" + next, id, old, Map.of("state", next), id);
          return db.one("select * from reservations where id=?", id);
        });
  }
}
