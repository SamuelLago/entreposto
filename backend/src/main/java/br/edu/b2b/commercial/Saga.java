package br.edu.b2b.commercial;

import br.edu.b2b.common.*;
import jakarta.annotation.PreDestroy;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.service", havingValue = "commercial")
public class Saga {
  final Db db;
  final Remote remote;
  final Faults faults;
  final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
  final Semaphore slots = new Semaphore(32);

  public Saga(Db db, Remote remote, Faults faults) {
    this.db = db;
    this.remote = remote;
    this.faults = faults;
  }

  @PreDestroy
  void stopWorkers() {
    workers.close();
  }

  @Scheduled(fixedDelay = 100)
  public void tick() {
    if (faults.active("orders_pause")) return;
    int n = slots.availablePermits();
    if (n == 0) return;
    var claimed =
        db.tx(
            () ->
                db.rows(
                    "update orders set lease_until=now()+interval '30 seconds' where id in(select"
                        + " id from orders where state not"
                        + " in('CONFIRMED','REJECTED','CANCELLED','NEEDS_ATTENTION') and"
                        + " next_attempt<=now() and (lease_until is null or lease_until<now())"
                        + " order by created_at limit ? for update skip locked) returning id",
                    n));
    for (var row : claimed) {
      slots.acquireUninterruptibly();
      workers.submit(
          () -> {
            String id = row.get("id").toString();
            try {
              process(id);
            } catch (Exception e) {
              db.exec(
                  "update orders set last_error=?,next_attempt=now()+interval '2 seconds' where"
                      + " id=?",
                  e.getClass().getSimpleName(),
                  id);
            } finally {
              try {
                db.exec("update orders set lease_until=null where id=?", id);
              } finally {
                slots.release();
              }
            }
          });
    }
  }

  @SuppressWarnings("unchecked")
  void process(String id) {
    for (int i = 0; i < 12; i++) {
      var order = db.one("select * from orders where id=?", id);
      String state = order.get("state").toString();
      var result = (Map<String, Object>) order.get("result");
      try {
        switch (state) {
          case "RECEIVED" -> move(id, state, "RESERVING", "Iniciando reserva do carrinho");
          case "RESERVING" -> {
            var r =
                invoke(
                    id,
                    "reserve",
                    () ->
                        remote.object(
                            "catalog",
                            "POST",
                            "/internal/reservations/" + id,
                            Map.of("lines", result.get("lines"))));
            String rs = r.get("state").toString();
            move(
                id,
                state,
                rs.equals("HELD") ? "RESERVED" : "REJECTED",
                Objects.toString(r.get("reason"), "Reserva confirmada"));
          }
          case "RESERVE_UNKNOWN" -> {
            try {
              var r =
                  invoke(
                      id,
                      "query_reservation",
                      () -> remote.object("catalog", "GET", "/internal/reservations/" + id, null));
              move(
                  id,
                  state,
                  r.get("state").equals("HELD") ? "RESERVED" : "REJECTED",
                  "Reserva reconciliada");
            } catch (Problem e) {
              if (e.status == 404)
                move(
                    id,
                    state,
                    "RESERVING",
                    "Reserva ainda não localizada; repetir com a mesma identidade");
              else throw e;
            }
          }
          case "RESERVED" -> {
            if (faults.active("before_payment")) {
              db.exec("update orders set next_attempt=now()+interval '1 second' where id=?", id);
              return;
            }
            move(id, state, "PAYING", "Solicitando pagamento simulado");
          }
          case "PAYING" -> {
            var p =
                invoke(
                    id,
                    "payment",
                    () ->
                        remote.object(
                            "payment",
                            "POST",
                            "/internal/payments/" + id,
                            Map.of("amount_cents", result.get("total_cents"))));
            move(
                id,
                state,
                p.get("state").equals("APPROVED") ? "ALLOCATING" : "COMPENSATING",
                p.get("state").equals("APPROVED")
                    ? "Pagamento aprovado"
                    : "Pagamento recusado; liberar reserva");
          }
          case "PAYMENT_UNKNOWN" -> {
            try {
              var p =
                  invoke(
                      id,
                      "query_payment",
                      () -> remote.object("payment", "GET", "/internal/payments/" + id, null));
              move(
                  id,
                  state,
                  p.get("state").equals("APPROVED") ? "ALLOCATING" : "COMPENSATING",
                  "Resultado do pagamento reconciliado");
            } catch (Problem e) {
              if (e.status == 404)
                move(
                    id,
                    state,
                    "PAYING",
                    "Pagamento não localizado; repetir com a mesma identidade");
              else throw e;
            }
          }
          case "ALLOCATING" -> {
            var r =
                invoke(
                    id,
                    "commit",
                    () ->
                        remote.object(
                            "catalog",
                            "POST",
                            "/internal/reservations/" + id + "/commit",
                            Map.of()));
            if (!r.get("state").equals("COMMITTED"))
              throw new Problem(503, "Alocação não confirmada; intervenção pode ser necessária.");
            move(id, state, "CONFIRMED", "Pagamento e alocação confirmados");
          }
          case "COMPENSATING", "CANCELLING" -> {
            var r =
                invoke(
                    id,
                    "release",
                    () ->
                        remote.object(
                            "catalog",
                            "POST",
                            "/internal/reservations/" + id + "/release",
                            Map.of()));
            if (!Set.of("RELEASED", "REJECTED").contains(r.get("state")))
              throw new Problem(503, "Liberação ainda não confirmada.");
            move(
                id,
                state,
                state.equals("CANCELLING") ? "CANCELLED" : "REJECTED",
                "Reserva liberada; recuperação concluída");
          }
          default -> {
            return;
          }
        }
      } catch (Problem e) {
        String target =
            switch (state) {
              case "RESERVING" -> "RESERVE_UNKNOWN";
              case "PAYING" -> "PAYMENT_UNKNOWN";
              default -> state;
            };
        failure(id, state, target, e.getMessage());
        return;
      }
    }
  }

  Map<String, Object> invoke(
      String id, String operation, java.util.function.Supplier<Map<String, Object>> call) {
    try {
      var r = call.get();
      db.exec(
          "insert into saga_attempts(order_id,operation,request_id,outcome,detail)"
              + " values(?,?,?,'RECEIVED',?)",
          id,
          operation,
          id,
          Json.write(r));
      return r;
    } catch (Problem e) {
      db.exec(
          "insert into saga_attempts(order_id,operation,request_id,outcome,detail)"
              + " values(?,?,?,'ERROR',?)",
          id,
          operation,
          id,
          e.getMessage());
      throw e;
    }
  }

  void move(String id, String from, String to, String detail) {
    db.tx(
        () -> {
          var o = db.one("select * from orders where id=? for update", id);
          if (!o.get("state").equals(from)) return null;
          db.exec(
              "update orders set"
                  + " state=?,updated_at=now(),version=version+1,last_error=null,"
                  + " first_failure=case when ? then null else first_failure end,"
                  + " attempts=case when ? then 0 else attempts end,next_attempt=now()"
                  + " where id=?",
              to,
              !Set.of("RESERVING", "PAYING").contains(to),
              !Set.of("RESERVING", "PAYING").contains(to),
              id);
          db.exec(
              "insert into saga_steps(order_id,from_state,to_state,detail) values(?,?,?,?)",
              id,
              from,
              to,
              detail);
          db.audit(
              "saga-worker", "ORDER_" + to, id, Map.of("state", from), Map.of("state", to), id);
          db.event("order.state", id, Json.number(o.get("version")) + 1, id, Map.of("state", to));
          return null;
        });
  }

  void failure(String id, String from, String target, String error) {
    db.tx(
        () -> {
          var o =
              db.one(
                  "select *,first_failure<now()-interval '5 minutes' expired from orders where id=?"
                      + " for update",
                  id);
          if (!o.get("state").equals(from)) return null;
          int attempt = ((Number) o.get("attempts")).intValue();
          int delay = new int[] {1, 5, 15, 30}[Math.min(attempt, 3)];
          boolean expired = Boolean.TRUE.equals(o.get("expired"));
          String next = expired ? "NEEDS_ATTENTION" : target;
          db.exec(
              "update orders set"
                  + " state=?,resume_state=?,version=version+1,attempts=attempts+1,first_failure=coalesce(first_failure,now()),last_error=?,updated_at=now(),next_attempt=now()+make_interval(secs=>?)"
                  + " where id=?",
              next,
              target,
              error,
              delay,
              id);
          db.exec(
              "insert into saga_steps(order_id,from_state,to_state,detail) values(?,?,?,?)",
              id,
              from,
              next,
              error);
          db.audit(
              "saga-worker",
              "RECOVERY_PENDING",
              id,
              Map.of("state", from),
              Map.of("state", next, "reason", error),
              id);
          db.event("order.state", id, Json.number(o.get("version")) + 1, id, Map.of("state", next));
          return null;
        });
  }
}
