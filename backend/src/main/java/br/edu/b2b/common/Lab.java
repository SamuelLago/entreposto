package br.edu.b2b.common;

import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

@RestController
@ConditionalOnProperty(name = "app.lab", havingValue = "true")
public class Lab {
  final Db db;
  final Faults faults;

  @Value("${app.service}")
  String service;

  public Lab(Db db, Faults faults) {
    this.db = db;
    this.faults = faults;
  }

  @GetMapping("/api/lab/status")
  public Object status() {
    Auth.require("ADMIN", "SERVICE");
    return Map.of(
        "service",
        service,
        "synthetic",
        true,
        "outbox",
        db.one(
            "select count(*) total,count(*) filter(where published_at is null)"
                + " pending,coalesce(sum(attempts),0) attempts from outbox"),
        "consumer",
        db.one(
            "select (select count(*) from inbox) processed,(select count(*) from deliveries)"
                + " deliveries,(select count(*) from message_errors where attempts>=3) failed"),
        "faults",
        db.rows("select * from lab_faults where remaining>0 order by name"));
  }

  @PostMapping("/api/lab/faults")
  public Object fault(@RequestBody Map<String, Object> b) {
    var a = Auth.require("ADMIN", "SERVICE");
    String key = Json.str(b, "name");
    if (!Set.of(
            "relay_pause",
            "relay_after_publish",
            "consumer_after_commit",
            "orders_pause",
            "before_payment",
            "reserve_before",
            "reserve_after",
            "release_before",
            "commit_before",
            "payment_before",
            "payment_after",
            "payment_timeout",
            "payment_decline",
            "payment_query")
        .contains(key)) throw new Problem(400, "Falha desconhecida.");
    faults.set(key, Json.integer(b, "remaining", 0, 100000));
    db.audit(a.id(), "LAB_FAULT_CONFIGURED", key, null, b, "lab");
    return Map.of("ok", true);
  }

  @GetMapping("/api/lab/evidence")
  public Object evidence(@RequestParam String correlation) {
    Auth.require("ADMIN", "SERVICE");
    var r = new LinkedHashMap<String, Object>();
    r.put("audit", db.rows("select * from audit where correlation_id=? order by id", correlation));
    r.put(
        "outbox",
        db.rows("select * from outbox where correlation_id=? order by created_at", correlation));
    if (service.equals("commercial")) {
      r.put("order", db.maybe("select * from orders where id=?", correlation));
      r.put("steps", db.rows("select * from saga_steps where order_id=? order by id", correlation));
      r.put(
          "attempts",
          db.rows("select * from saga_attempts where order_id=? order by id", correlation));
      r.put(
          "deliveries",
          db.rows(
              "select d.* from deliveries d join inbox i on i.event_id=d.event_id where"
                  + " i.payload->>'correlation_id'=? order by d.id",
              correlation));
      r.put(
          "inbox",
          db.rows(
              "select * from inbox where payload->>'correlation_id'=? order by processed_at",
              correlation));
    }
    if (service.equals("catalog")) {
      r.put("reservation", db.maybe("select * from reservations where id=?", correlation));
      r.put(
          "items", db.rows("select * from reservation_items where reservation_id=?", correlation));
    }
    if (service.equals("payment"))
      r.put("payment", db.maybe("select * from payments where id=?", correlation));
    return r;
  }

  @GetMapping("/api/lab/metrics")
  public Object metrics() {
    Auth.require("ADMIN", "SERVICE");
    return Map.of(
        "database",
        db.rows(
            "select state,wait_event_type,count(*) from pg_stat_activity where"
                + " datname=current_database() group by state,wait_event_type"),
        "deadlocks",
        db.one(
            "select deadlocks,xact_commit,xact_rollback from pg_stat_database where"
                + " datname=current_database()"));
  }
}
