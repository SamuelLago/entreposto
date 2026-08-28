package br.edu.b2b.payment;

import br.edu.b2b.common.*;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

@RestController
@ConditionalOnProperty(name = "app.service", havingValue = "payment")
public class Payment {
  final Db db;
  final Faults faults;

  public Payment(Db db, Faults faults) {
    this.db = db;
    this.faults = faults;
  }

  @PostMapping("/internal/payments/{id}")
  public Object pay(@PathVariable String id, @RequestBody Map<String, Object> b) {
    Auth.require("SERVICE");
    if (faults.take("payment_before"))
      throw new Problem(503, "Provedor temporariamente indisponível.");
    var r =
        db.tx(
            () -> {
              db.lock("payment:" + id);
              String h = Json.hash(b);
              var old = db.maybe("select * from payments where id=?", id);
              if (old != null) {
                if (!h.equals(old.get("request_hash")))
                  throw new Problem(409, "Pagamento repetido com valor diferente.");
                return old;
              }
              String state = faults.take("payment_decline") ? "DECLINED" : "APPROVED";
              long amount = Json.number(b.get("amount_cents"));
              if (amount <= 0) throw new Problem(400, "Valor inválido.");
              db.exec(
                  "insert into payments(id,amount_cents,state,request_hash) values(?,?,?,?)",
                  id,
                  amount,
                  state,
                  h);
              db.audit("commercial-service", "PAYMENT_" + state, id, null, b, id);
              db.event("payment.result", id, 1, id, Map.of("state", state, "amount_cents", amount));
              return db.one("select * from payments where id=?", id);
            });
    if (faults.take("payment_after"))
      throw new Problem(503, "Resposta perdida após processamento.");
    if (faults.take("payment_timeout")) {
      try {
        Thread.sleep(6000);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
    return r;
  }

  @GetMapping("/internal/payments/{id}")
  public Object get(@PathVariable String id) {
    Auth.require("SERVICE");
    if (faults.take("payment_query"))
      throw new Problem(503, "Consulta temporariamente indisponível.");
    return db.one("select * from payments where id=?", id);
  }
}
