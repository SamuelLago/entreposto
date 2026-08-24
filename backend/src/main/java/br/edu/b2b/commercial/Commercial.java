package br.edu.b2b.commercial;

import br.edu.b2b.common.*;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.*;

@RestController
@ConditionalOnProperty(name = "app.service", havingValue = "commercial")
public class Commercial {
  final Db db;
  final Auth auth;
  final Remote remote;
  final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(10);

  public Commercial(Db db, Auth auth, Remote remote) {
    this.db = db;
    this.auth = auth;
    this.remote = remote;
  }

  @PostMapping("/api/auth/login")
  public Object login(@RequestBody Map<String, Object> b) {
    var u =
        db.maybe(
            "select * from users where lower(email)=lower(?) and enabled=true",
            Json.str(b, "email"));
    if (u == null || !encoder.matches(Json.str(b, "password"), u.get("password_hash").toString()))
      throw new Problem(401, "E-mail ou senha inválidos.");
    var a =
        new Auth.Actor(
            u.get("id").toString(),
            u.get("role").toString(),
            u.get("organization_id").toString(),
            u.get("name").toString());
    return Map.of(
        "token",
        auth.token(a, "b2b-api", false),
        "user",
        Map.of(
            "id", a.id(), "name", a.name(), "role", a.role(), "organization_id", a.organization()),
        "expires_in",
        900);
  }

  @GetMapping("/api/auth/me")
  public Object me() {
    return Auth.actor();
  }

  @GetMapping("/api/users")
  public Object users() {
    Auth.require("ADMIN");
    return db.rows(
        "select id,email,name,role,organization_id,enabled from users order by role,name");
  }

  @PostMapping("/api/users")
  public Object user(@RequestBody Map<String, Object> b) {
    var a = Auth.require("ADMIN");
    return db.tx(
        () -> {
          String id = UUID.randomUUID().toString(),
              role = Json.str(b, "role"),
              org = Json.str(b, "organization_id"),
              pass = Json.str(b, "password");
          if (pass.length() < 10 || !Set.of("ADMIN", "SUPPLIER", "RETAILER").contains(role))
            throw new Problem(400, "Perfil inválido ou senha menor que dez caracteres.");
          String kind =
              db.one("select kind from organizations where id=?", org).get("kind").toString();
          if (!kind.equals(role)) throw new Problem(400, "Organização incompatível com o perfil.");
          db.exec(
              "insert into users values(?,?,?,?,?,?,true)",
              id,
              Json.str(b, "email").toLowerCase(Locale.ROOT),
              Json.str(b, "name"),
              encoder.encode(pass),
              role,
              org);
          db.audit(
              a.id(), "USER_CREATED", id, null, Map.of("role", role, "organization_id", org), id);
          return Map.of("id", id);
        });
  }

  @PutMapping("/api/users/{id}/enabled")
  public Object enabled(@PathVariable String id, @RequestBody Map<String, Object> b) {
    var a = Auth.require("ADMIN");
    if (!(b.get("enabled") instanceof Boolean enabled))
      throw new Problem(400, "Informe se o acesso deve ficar ativo.");
    if (id.equals(a.id()) && !enabled) throw new Problem(409, "Não desative a própria conta.");
    return db.tx(
        () -> {
          if (db.exec("update users set enabled=? where id=?", enabled, id) == 0)
            throw new Problem(404, "Usuário não encontrado.");
          db.audit(a.id(), "USER_ACCESS_CHANGED", id, null, Map.of("enabled", enabled), id);
          return Map.of("ok", true);
        });
  }

  @GetMapping("/api/organizations")
  public Object organizations() {
    Auth.require("ADMIN", "SUPPLIER", "RETAILER");
    return db.rows("select * from organizations order by name");
  }

  @PostMapping("/api/organizations")
  public Object organization(@RequestBody Map<String, Object> b) {
    var a = Auth.require("ADMIN");
    String kind = Json.str(b, "kind");
    if (!Set.of("SUPPLIER", "RETAILER").contains(kind)) throw new Problem(400, "Tipo inválido.");
    return db.tx(
        () -> {
          String id = UUID.randomUUID().toString();
          db.exec("insert into organizations values(?,?,?)", id, Json.str(b, "name"), kind);
          if (kind.equals("SUPPLIER"))
            db.exec(
                "insert into storefronts(supplier_id,slug,title,description) values(?,?,?,?)",
                id,
                id,
                Json.str(b, "name"),
                "Catálogo do fornecedor");
          db.audit(a.id(), "ORGANIZATION_CREATED", id, null, b, id);
          return Map.of("id", id);
        });
  }

  @GetMapping("/api/storefronts")
  public Object storefronts() {
    Auth.require("ADMIN", "SUPPLIER", "RETAILER");
    return db.rows("select * from storefronts order by title");
  }

  @PutMapping("/api/storefronts/{id}")
  public Object storefront(@PathVariable String id, @RequestBody Map<String, Object> b) {
    var a = Auth.require("ADMIN", "SUPPLIER");
    Auth.scope(id);
    String color = Json.str(b, "color");
    if (!color.matches("#[0-9a-fA-F]{6}")) throw new Problem(400, "Cor inválida.");
    return db.tx(
        () -> {
          var old = db.one("select * from storefronts where supplier_id=? for update", id);
          db.exec(
              "update storefronts set title=?,description=?,color=? where supplier_id=?",
              Json.str(b, "title"),
              Json.str(b, "description"),
              color,
              id);
          db.audit(a.id(), "STOREFRONT_UPDATED", id, old, b, id);
          return db.one("select * from storefronts where supplier_id=?", id);
        });
  }

  @GetMapping("/api/catalog")
  public Object catalog(@RequestParam(required = false) String supplier) {
    Auth.require("ADMIN", "SUPPLIER", "RETAILER");
    return db.rows("select payload from offer_projection order by id").stream()
        .map(
            x -> {
              @SuppressWarnings("unchecked")
              var p = new LinkedHashMap<>((Map<String, Object>) x.get("payload"));
              boolean fresh =
                  OffsetDateTime.parse(p.get("updated_at").toString().replace(' ', 'T'))
                      .toInstant()
                      .isAfter(Instant.now().minusSeconds(900));
              p.put("fresh", fresh);
              p.put("atp", fresh ? p.get("raw_atp") : 0);
              for (String k : List.of("physical", "held", "committed", "safety", "source_hash"))
                p.remove(k);
              return p;
            })
        .filter(
            x ->
                x.get("variant_id") != null
                    && (supplier == null || supplier.equals(x.get("supplier_id"))))
        .toList();
  }

  @PostMapping("/api/quotes")
  public Object quote(@RequestBody Map<String, Object> b) {
    var a = Auth.require("RETAILER");
    var lines = Json.list(b.get("lines"));
    if (lines == null || lines.isEmpty() || lines.size() > 5)
      throw new Problem(400, "Carrinho inválido.");
    String ids =
        lines.stream().map(x -> Json.str(x, "variant_id")).collect(Collectors.joining(","));
    var offers =
        Json.list(
            remote.call(
                "catalog",
                "GET",
                "/api/catalog/eligible?variants="
                    + java.net.URLEncoder.encode(ids, java.nio.charset.StandardCharsets.UTF_8),
                null));
    String supplier = (String) b.get("supplier_id");
    var result = Routing.choose(lines, offers, supplier);
    String id = UUID.randomUUID().toString();
    db.exec(
        "insert into quotes(id,buyer_id,request,result) values(?,?,?::jsonb,?::jsonb)",
        id,
        a.id(),
        Json.write(b),
        Json.write(result));
    return db.one("select id,result,expires_at from quotes where id=?", id);
  }

  @PostMapping("/api/orders")
  public Object order(
      @RequestHeader("Idempotency-Key") String key, @RequestBody Map<String, Object> b) {
    var a = Auth.require("RETAILER");
    if (key.isBlank() || key.length() > 150)
      throw new Problem(400, "Chave de idempotência inválida.");
    return db.tx(
        () -> {
          db.lock("order:" + a.id() + ":" + key);
          String hash = Json.hash(b);
          var prior =
              db.maybe("select * from orders where buyer_id=? and idempotency_key=?", a.id(), key);
          if (prior != null) {
            if (!hash.equals(prior.get("request_hash")))
              throw new Problem(409, "Chave reutilizada com outro pedido.");
            return publicOrder(prior, a);
          }
          var quote =
              db.one(
                  "select * from quotes where id=? and buyer_id=?",
                  Json.str(b, "quote_id"),
                  a.id());
          if (OffsetDateTime.parse(quote.get("expires_at").toString().replace(' ', 'T'))
              .toInstant()
              .isBefore(Instant.now()))
            throw new Problem(409, "Cotação expirada. Solicite uma nova cotação.");
          String id = UUID.randomUUID().toString();
          db.exec(
              "insert into orders(id,buyer_id,quote_id,idempotency_key,request_hash,result)"
                  + " values(?,?,?,?,?,?::jsonb)",
              id,
              a.id(),
              quote.get("id"),
              key,
              hash,
              Json.write(quote.get("result")));
          @SuppressWarnings("unchecked")
          var result = (Map<String, Object>) quote.get("result");
          for (var l : Json.list(result.get("lines")))
            db.exec(
                "insert into"
                    + " order_items(order_id,offer_id,variant_id,supplier_id,quantity,price_cents)"
                    + " values(?,?,?,?,?,?)",
                id,
                l.get("offer_id"),
                l.get("variant_id"),
                l.get("supplier_id"),
                l.get("quantity"),
                l.get("price_cents"));
          db.exec(
              "insert into saga_steps(order_id,to_state,detail) values(?,'RECEIVED','Pedido"
                  + " recebido')",
              id);
          db.audit(a.id(), "ORDER_CREATED", id, null, result, id);
          db.event("order.created", id, 1, id, Map.of("state", "RECEIVED", "buyer_id", a.id()));
          return publicOrder(db.one("select * from orders where id=?", id), a);
        });
  }

  @GetMapping("/api/orders")
  public Object orders() {
    var a = Auth.require("ADMIN", "SUPPLIER", "RETAILER");
    String where =
        a.role().equals("ADMIN")
            ? "true"
            : a.role().equals("RETAILER")
                ? "buyer_id=?"
                : "exists(select 1 from order_items i where i.order_id=orders.id and"
                    + " i.supplier_id=?)";
    Object[] args =
        a.role().equals("ADMIN")
            ? new Object[] {}
            : new Object[] {a.role().equals("RETAILER") ? a.id() : a.organization()};
    return db
        .rows("select * from orders where " + where + " order by created_at desc limit 100", args)
        .stream()
        .map(o -> publicOrder(o, a))
        .toList();
  }

  @GetMapping("/api/orders/{id}")
  public Object detail(@PathVariable String id) {
    var a = Auth.require("ADMIN", "SUPPLIER", "RETAILER");
    var p = publicOrder(db.one("select * from orders where id=?", id), a);
    p.put(
        "timeline",
        db.rows(
            "select to_state,detail,created_at from saga_steps where order_id=? order by id", id));
    return p;
  }

  @SuppressWarnings("unchecked")
  Map<String, Object> publicOrder(Map<String, Object> o, Auth.Actor a) {
    String id = o.get("id").toString();
    if (a.role().equals("RETAILER") && !a.id().equals(o.get("buyer_id")))
      throw new Problem(403, "Pedido de outro lojista.");
    var result = new LinkedHashMap<>((Map<String, Object>) o.get("result"));
    if (a.role().equals("SUPPLIER")) {
      var lines =
          Json.list(result.get("lines")).stream()
              .filter(x -> a.organization().equals(x.get("supplier_id")))
              .toList();
      if (lines.isEmpty()) throw new Problem(403, "Pedido de outro fornecedor.");
      var groups =
          Json.list(result.get("groups")).stream()
              .filter(x -> a.organization().equals(x.get("supplier_id")))
              .toList();
      result.put("lines", lines);
      result.put("groups", groups);
      result.put(
          "total_cents", groups.stream().mapToLong(x -> Json.number(x.get("total_cents"))).sum());
      result.remove("tie_key");
    }
    var r = new LinkedHashMap<String, Object>();
    for (String k : List.of("id", "state", "created_at", "updated_at", "last_error"))
      r.put(k, o.get(k));
    r.put("result", result);
    return r;
  }

  @PostMapping("/api/orders/{id}/cancel")
  public Object cancel(@PathVariable String id) {
    var a = Auth.require("RETAILER", "ADMIN");
    db.tx(
        () -> {
          var o = db.one("select * from orders where id=? for update", id);
          publicOrder(o, a);
          String state = o.get("state").toString();
          if (state.equals("CANCELLED") || state.equals("CANCELLING")) return null;
          if (!Set.of("RECEIVED", "RESERVING", "RESERVE_UNKNOWN", "RESERVED").contains(state))
            throw new Problem(409, "Cancelamento permitido somente antes do pagamento.");
          db.exec(
              "update orders set"
                  + " state='CANCELLING',next_attempt=now(),updated_at=now(),version=version+1"
                  + " where id=?",
              id);
          db.exec(
              "insert into saga_steps(order_id,from_state,to_state,detail)"
                  + " values(?,?,'CANCELLING','Cancelamento solicitado pelo comprador')",
              id,
              state);
          db.audit(
              a.id(),
              "CANCEL_REQUESTED",
              id,
              Map.of("state", state),
              Map.of("state", "CANCELLING"),
              id);
          db.event(
              "order.state",
              id,
              Json.number(o.get("version")) + 1,
              id,
              Map.of("state", "CANCELLING"));
          return null;
        });
    return detail(id);
  }

  @PostMapping("/api/orders/{id}/retry")
  public Object retry(@PathVariable String id) {
    var a = Auth.require("ADMIN");
    db.tx(
        () -> {
          var o = db.one("select * from orders where id=? for update", id);
          if (!o.get("state").equals("NEEDS_ATTENTION"))
            throw new Problem(409, "Operação não requer intervenção.");
          db.exec(
              "update orders set"
                  + " state=resume_state,first_failure=null,attempts=0,next_attempt=now(),lease_until=null"
                  + " where id=?",
              id);
          db.audit(
              a.id(),
              "RECOVERY_REQUESTED",
              id,
              null,
              Map.of("resume_state", o.get("resume_state")),
              id);
          return null;
        });
    return detail(id);
  }

  @GetMapping("/api/audit")
  public Object audit(@RequestParam(required = false) String correlation) {
    Auth.require("ADMIN");
    return correlation == null
        ? db.rows("select * from audit order by id desc limit 150")
        : db.rows("select * from audit where correlation_id=? order by id", correlation);
  }
}
