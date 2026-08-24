package br.edu.b2b.commercial;

import br.edu.b2b.common.*;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.service", havingValue = "commercial")
@ConditionalOnBooleanProperty("app.demo-data")
public class CommercialSeed implements ApplicationRunner {
  final Db db;

  public CommercialSeed(Db db) {
    this.db = db;
  }

  public void run(ApplicationArguments args) {
    db.tx(
        () -> {
          if (db.maybe("select id from users limit 1") != null) return null;
          String hash = new BCryptPasswordEncoder(10).encode("DemoLocal!2026");
          db.exec(
              "insert into organizations values('admin','Coordenação do"
                  + " laboratório','ADMIN'),('retailer-1','Loja"
                  + " Aurora','RETAILER'),('retailer-2','Loja"
                  + " Maré','RETAILER'),('supplier-1','Ateliê"
                  + " Norte','SUPPLIER'),('supplier-2','Casa"
                  + " Horizonte','SUPPLIER'),('supplier-3','Estação Central','SUPPLIER')");
          db.exec(
              "insert into users"
                  + " values('admin','admin@example.test','Administrador',?,'ADMIN','admin',true)",
              hash);
          for (int i = 1; i <= 2; i++)
            db.exec(
                "insert into users values(?,?,?,?,?,?,true)",
                "retailer-" + i,
                "lojista" + i + "@example.test",
                i == 1 ? "Loja Aurora" : "Loja Maré",
                hash,
                "RETAILER",
                "retailer-" + i);
          String[] names = {"Ateliê Norte", "Casa Horizonte", "Estação Central"};
          String[] colors = {"#176554", "#8b582e", "#384f78"};
          for (int i = 1; i <= 3; i++) {
            db.exec(
                "insert into users values(?,?,?,?,?,?,true)",
                "supplier-" + i,
                "fornecedor" + i + "@example.test",
                names[i - 1],
                hash,
                "SUPPLIER",
                "supplier-" + i);
            db.exec(
                "insert into storefronts values(?,?,?,?,?)",
                "supplier-" + i,
                "fornecedor-" + i,
                names[i - 1],
                "Ofertas e disponibilidade deste fornecedor.",
                colors[i - 1]);
          }
          return null;
        });
  }
}
