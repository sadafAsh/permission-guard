package org.apache.kafka.clients.producer;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

/** Stands for Kafka's class of the same name: like that one, it sends on a thread of its own. */
public class KafkaProducer implements Producer {

    public interface Connection {
        void write(Object message) throws Exception;
    }

    /** The messages that reached the connection, or the exceptions that stopped them. */
    public final BlockingQueue<Object> sent = new LinkedBlockingQueue<>();
    private final BlockingQueue<Object> queue = new LinkedBlockingQueue<>();

    public KafkaProducer(Connection connection) {
        Thread sender = new Thread(() -> {
            try {
                while (true) {
                    Object message = queue.take();
                    try {
                        connection.write(message);
                        sent.add(message);
                    } catch (Exception e) {
                        sent.add(e);
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        sender.setDaemon(true);
        sender.start();
    }

    @Override
    public void send(Object message) {
        queue.add(message);
    }
}
