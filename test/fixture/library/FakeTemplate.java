package fixture.library;

import com.rabbitmq.client.Channel;
import jakarta.jms.MessageConsumer;
import jakarta.jms.MessageProducer;
import jakarta.mail.Transport;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.producer.Producer;

/** Stands for a library such as Spring's KafkaTemplate, RabbitTemplate, JmsTemplate or mail sender. */
public final class FakeTemplate {

    private FakeTemplate() {
    }

    public static void kafkaSend(Producer producer) {
        producer.send("message");
    }

    public static void kafkaPoll(Consumer consumer) {
        consumer.poll(1);
    }

    public static void rabbitPublish(Channel channel) {
        channel.basicPublish("", "queue", new byte[0]);
    }

    public static void rabbitGet(Channel channel) {
        channel.basicGet("queue");
    }

    public static void jmsSend(MessageProducer producer) {
        producer.send("message");
    }

    public static void jmsReceive(MessageConsumer consumer) {
        consumer.receive();
    }

    public static void mail() {
        Transport.send("message");
    }
}
