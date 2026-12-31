package fixture.runtime;

import com.rabbitmq.client.Channel;
import jakarta.jms.MessageProducer;
import jakarta.mail.Folder;
import jakarta.mail.Transport;
import org.apache.kafka.clients.producer.KafkaProducer;

/** Calls to mail and message brokers in the application's own code. */
public final class Clients {

    private Clients() {
    }

    public static Sources.Action send(KafkaProducer producer) {
        return () -> producer.send("message");
    }

    public static Sources.Action publish(Channel channel) {
        return () -> channel.basicPublish("", "queue", new byte[0]);
    }

    public static Sources.Action sendJms(MessageProducer producer) {
        return () -> producer.send("message");
    }

    public static Sources.Action mail() {
        return () -> Transport.send("message");
    }

    public static Sources.Action readMailbox(Folder folder) {
        return () -> folder.getMessages();
    }

    public static Sources.Action cleanMailbox(Folder folder) {
        return () -> folder.expunge();
    }
}
