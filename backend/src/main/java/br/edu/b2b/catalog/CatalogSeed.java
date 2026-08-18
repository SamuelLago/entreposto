package br.edu.b2b.catalog;

import br.edu.b2b.common.*;
import java.util.*;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.service", havingValue = "catalog")
@ConditionalOnBooleanProperty("app.demo-data")
public class CatalogSeed implements ApplicationRunner {
  final Db db;
  final Catalog catalog;

  public CatalogSeed(Db db, Catalog catalog) {
    this.db = db;
    this.catalog = catalog;
  }

  public void run(ApplicationArguments args) {
    db.tx(
        () -> {
          if (db.maybe("select id from products limit 1") != null) return null;
          String[] names = {
            "Caderno pontilhado",
            "Luminária de mesa",
            "Garrafa térmica",
            "Organizador modular",
            "Suporte para notebook",
            "Caneca de cerâmica",
            "Mochila urbana",
            "Kit de canetas",
            "Mouse sem fio",
            "Teclado compacto"
          };
          String[] cats = {
            "Papelaria",
            "Iluminação",
            "Utilidades",
            "Organização",
            "Tecnologia",
            "Utilidades",
            "Acessórios",
            "Papelaria",
            "Tecnologia",
            "Tecnologia"
          };
          String[] suppliers = {"Ateliê Norte", "Casa Horizonte", "Estação Central"};
          for (int i = 1; i <= 30; i++) {
            String k = "%02d".formatted(i), p = "p-" + k, v = "v-" + k;
            db.exec(
                "insert into products values(?,?,?,now())",
                p,
                names[(i - 1) % 10],
                cats[(i - 1) % 10]);
            db.exec(
                "insert into variants(id,product_id,name,attributes) values(?,?,?,?::jsonb)",
                v,
                p,
                new String[] {"Areia", "Grafite", "Verde"}[(i - 1) / 10],
                Json.write(
                    Map.of("cor", new String[] {"Areia", "Grafite", "Verde"}[(i - 1) / 10])));
            for (int s = 1; s <= 3; s++) {
              String id = "o-" + s + "-" + k;
              int physical = i == 1 ? 10 : 25 + i * 2;
              db.exec(
                  "insert into"
                      + " offers(id,supplier_id,supplier_name,variant_id,sku,price_cents,freight_cents,dispatch_cents,physical,safety,source_hash,updated_at)"
                      + " values(?,?,?,?,?,?,?,?,?,?,?,now()-?::interval)",
                  id,
                  "supplier-" + s,
                  suppliers[s - 1],
                  i == 30 && s == 3 ? null : v,
                  "SKU-" + k,
                  1800 + i * 137 + s * 91,
                  900 + s * 200,
                  100 * s,
                  physical,
                  i == 1 ? 0 : 2,
                  Json.hash(Map.of("physical", physical)),
                  i == 29 ? "20 minutes" : "0 seconds");
              catalog.emit(id, "seed-20260909");
            }
          }
          return null;
        });
  }
}
