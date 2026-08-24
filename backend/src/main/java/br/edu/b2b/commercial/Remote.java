package br.edu.b2b.commercial;

import br.edu.b2b.common.*;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.service", havingValue = "commercial")
public class Remote {
  final Auth auth;
  final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

  @Value("${app.catalog-url}")
  String catalog;

  @Value("${app.payment-url}")
  String payment;

  public Remote(Auth auth) {
    this.auth = auth;
  }

  public Object call(String service, String method, String path, Object body) {
    try {
      var b =
          HttpRequest.newBuilder(URI.create((service.equals("catalog") ? catalog : payment) + path))
              .timeout(Duration.ofSeconds(5))
              .header("Authorization", "Bearer " + auth.serviceToken(service))
              .header("Content-Type", "application/json");
      b.method(
          method,
          body == null
              ? HttpRequest.BodyPublishers.noBody()
              : HttpRequest.BodyPublishers.ofString(Json.write(body)));
      var r = client.send(b.build(), HttpResponse.BodyHandlers.ofString());
      if (r.statusCode() >= 400) {
        String msg = "Falha no serviço " + service;
        try {
          var error = Json.read(r.body());
          if (error != null) msg = Objects.toString(error.get("message"), msg);
        } catch (IllegalArgumentException ignored) {
          // Um proxy pode responder sem JSON.
        }
        throw new Problem(r.statusCode(), msg);
      }
      return Json.readValue(r.body());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new Problem(503, "Resultado desconhecido no serviço " + service);
    } catch (IOException | IllegalArgumentException e) {
      throw new Problem(503, "Resultado desconhecido no serviço " + service);
    }
  }

  @SuppressWarnings("unchecked")
  public Map<String, Object> object(String service, String method, String path, Object body) {
    return (Map<String, Object>) call(service, method, path, body);
  }
}
