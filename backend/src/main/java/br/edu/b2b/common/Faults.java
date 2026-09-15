package br.edu.b2b.common;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class Faults {
  final Db db;

  @Value("${app.lab}")
  boolean enabled;

  public Faults(Db db) {
    this.db = db;
  }

  public boolean take(String key) {
    if (!enabled) return false;
    return db.exec("update lab_faults set remaining=remaining-1 where name=? and remaining>0", key)
        > 0;
  }

  public boolean active(String key) {
    return enabled
        && db.maybe("select name from lab_faults where name=? and remaining>0", key) != null;
  }

  public void set(String key, int n) {
    if (!enabled) throw new Problem(404, "Laboratório desabilitado.");
    db.exec(
        "insert into lab_faults(name,remaining) values(?,?) on conflict(name) do update set"
            + " remaining=excluded.remaining",
        key,
        n);
  }
}
