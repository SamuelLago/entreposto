package br.edu.b2b.common;

import java.util.*;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class Db {
  public final JdbcTemplate jdbc;
  private final TransactionTemplate tx;

  public Db(JdbcTemplate jdbc, TransactionTemplate tx) {
    this.jdbc = jdbc;
    this.tx = tx;
  }

  public <T> T tx(Supplier<T> f) {
    return tx.execute(s -> f.get());
  }

  public int exec(String sql, Object... args) {
    return jdbc.update(sql, args);
  }

  public List<Map<String, Object>> rows(String sql, Object... args) {
    return jdbc.query(
        sql,
        (rs, n) -> {
          var r = new LinkedHashMap<String, Object>();
          var md = rs.getMetaData();
          for (int i = 1; i <= md.getColumnCount(); i++) {
            Object v = rs.getObject(i);
            if (v != null
                && (md.getColumnTypeName(i).equals("jsonb")
                    || md.getColumnTypeName(i).equals("json"))) v = Json.readValue(v.toString());
            else if (v instanceof java.sql.Timestamp t) v = t.toInstant().toString();
            else if (v instanceof java.time.temporal.Temporal
                || v instanceof java.util.Date
                || v instanceof java.util.UUID) v = v.toString();
            r.put(md.getColumnLabel(i), v);
          }
          return r;
        },
        args);
  }

  public Map<String, Object> one(String sql, Object... args) {
    var r = rows(sql, args);
    if (r.isEmpty()) throw new Problem(404, "Registro não encontrado.");
    return r.getFirst();
  }

  public Map<String, Object> maybe(String sql, Object... args) {
    var r = rows(sql, args);
    return r.isEmpty() ? null : r.getFirst();
  }

  public void lock(String key) {
    jdbc.queryForObject("select pg_advisory_xact_lock(hashtextextended(?,0))", Object.class, key);
  }

  public void audit(
      String actor, String action, String entity, Object before, Object after, String correlation) {
    exec(
        "insert into audit(actor,action,entity_id,before_data,after_data,correlation_id) values"
            + " (?,?,?,?::jsonb,?::jsonb,?)",
        actor,
        action,
        entity,
        Json.write(before),
        Json.write(after),
        correlation);
  }

  public void event(
      String type, String aggregate, long version, String correlation, Object payload) {
    var id = UUID.randomUUID().toString();
    var envelope =
        Map.of(
            "event_id",
            id,
            "type",
            type,
            "schema_version",
            1,
            "aggregate_id",
            aggregate,
            "aggregate_version",
            version,
            "correlation_id",
            correlation,
            "occurred_at",
            java.time.Instant.now().toString(),
            "payload",
            payload);
    exec(
        "insert into"
            + " outbox(event_id,event_type,aggregate_id,aggregate_version,correlation_id,payload)"
            + " values(?,?,?,?,?,?::jsonb)",
        id,
        type,
        aggregate,
        version,
        correlation,
        Json.write(envelope));
  }
}
