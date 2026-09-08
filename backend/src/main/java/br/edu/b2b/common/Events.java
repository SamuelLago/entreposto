package br.edu.b2b.common;

import java.util.*;
import java.util.concurrent.TimeUnit;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class Events {
  final Db db;
  final RabbitTemplate rabbit;
  final Faults faults;

  @Value("${app.service}")
  String service;

  public Events(Db db, RabbitTemplate rabbit, Faults faults) {
    this.db = db;
    this.rabbit = rabbit;
    this.faults = faults;
  }

  @Bean
  Declarables topology() {
    return new Declarables(
        new TopicExchange("b2b.events", true, false),
        new DirectExchange("b2b.failed", true, false),
        QueueBuilder.durable("commercial.events")
            .deadLetterExchange("b2b.failed")
            .deadLetterRoutingKey("failed")
            .build(),
        new org.springframework.amqp.core.Queue("commercial.failed", true),
        new Binding("commercial.events", Binding.DestinationType.QUEUE, "b2b.events", "#", null),
        new Binding(
            "commercial.failed", Binding.DestinationType.QUEUE, "b2b.failed", "failed", null));
  }

  @Scheduled(fixedDelay = 250)
  public void publish() {
    if (faults.active("relay_pause")) return;
    var rows =
        db.tx(
            () ->
                db.rows(
                    "update outbox set lease_until=now()+interval '10 seconds', attempts=attempts+1"
                        + " where event_id in(select event_id from outbox where published_at is"
                        + " null and next_attempt<=now() and (lease_until is null or"
                        + " lease_until<now()) order by created_at limit 50 for update skip locked)"
                        + " returning *"));
    var sent = new LinkedHashMap<String, CorrelationData>();
    for (var row : rows) {
      String id = row.get("event_id").toString();
      try {
        var cd = new CorrelationData(id);
        var props = new MessageProperties();
        props.setContentType("application/json");
        props.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        props.setMessageId(id);
        rabbit.send(
            "b2b.events",
            row.get("event_type").toString(),
            new Message(
                Json.write(row.get("payload")).getBytes(java.nio.charset.StandardCharsets.UTF_8),
                props),
            cd);
        sent.put(id, cd);
      } catch (Exception e) {
        retry(id, e.getClass().getSimpleName());
      }
    }
    for (var item : sent.entrySet()) {
      String id = item.getKey();
      try {
        var cd = item.getValue();
        var confirm = cd.getFuture().get(3, TimeUnit.SECONDS);
        if (!confirm.ack() || cd.getReturned() != null)
          throw new IllegalStateException("Publicação não confirmada ou não roteada");
        if (faults.take("relay_after_publish")) {
          db.exec(
              "update outbox set lease_until=now()+interval '1 second',last_error='Falha simulada"
                  + " após publicação' where event_id=?",
              id);
          continue;
        }
        db.exec(
            "update outbox set published_at=now(),lease_until=null,last_error=null where"
                + " event_id=?",
            id);
      } catch (Exception e) {
        retry(id, e.getClass().getSimpleName());
      }
    }
  }

  void retry(String id, String error) {
    db.exec(
        "update outbox set lease_until=null,next_attempt=now()+interval '2 seconds',last_error=?"
            + " where event_id=?",
        error,
        id);
  }
}
