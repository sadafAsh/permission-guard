package org.apache.kafka.clients.producer;

/** Stands for Kafka's interface of the same name. */
public interface Producer {

    void send(Object message);
}
