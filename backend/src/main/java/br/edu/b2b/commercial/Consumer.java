package br.edu.b2b.commercial;

import br.edu.b2b.common.*;
import com.rabbitmq.client.Channel;
import java.util.*;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.service", havingValue = "commercial")
public class Consumer {
  final Db db;
  final Faults faults;

  public Consumer(Db db, Faults faults) {
    this.db = db;
    this.faults = faults;
  }

  @RabbitListener(queues = "commercial.events")
  public void receive(Message message, Channel channel) throws Exception {
    var properties = message.getMessageProperties();
    long tag = properties.getDeliveryTag();
    String body = new String(message.getBody(), java.nio.charset.StandardCharsets.UTF_8);
    String eventId =
        properties.getMessageId() == null ? Json.hash(body) : properties.getMessageId();
    try {
      var e = Json.read(body);
      db.exec(
          "insert into deliveries(event_id,redelivered) values(?,?)",
          eventId,
          Boolean.TRUE.equals(properties.getRedelivered()));
      db.tx(
          () -> {
            if (!Integer.valueOf(1).equals(e.get("schema_version")))
              throw new Problem(400, "Versão de evento não suportada.");
            if (!eventId.equals(e.get("event_id")))
              throw new Problem(400, "Identidade da mensagem divergente.");
            int inserted =
                db.exec(
                    "insert into inbox(event_id,payload) values(?,?::jsonb) on conflict do nothing",
                    eventId,
                    body);
            if (inserted == 0) return null;
            if (Json.str(e, "type").equals("catalog.offer")) {
              if (!(e.get("payload") instanceof Map<?, ?> payload))
                throw new Problem(400, "Conteúdo da oferta inválido.");
              db.exec(
                  "insert into offer_projection(id,version,payload) values(?,?,?::jsonb) on"
                      + " conflict(id) do update set"
                      + " version=excluded.version,payload=excluded.payload,updated_at=now() where"
                      + " offer_projection.version<excluded.version",
                  e.get("aggregate_id"),
                  e.get("aggregate_version"),
                  Json.write(payload));
            }
            return null;
          });
      if (faults.take("consumer_after_commit")) {
        channel.basicNack(tag, false, true);
        return;
      }
      channel.basicAck(tag, false);
    } catch (Exception ex) {
      var failure =
          db.one(
              """
              insert into message_errors(event_id, attempts, error) values (?, 1, ?)
              on conflict(event_id) do update
              set attempts = message_errors.attempts + 1, error = excluded.error
              returning attempts
              """,
              eventId,
              ex.getClass().getSimpleName());
      channel.basicNack(tag, false, Json.number(failure.get("attempts")) < 3);
    }
  }
}
