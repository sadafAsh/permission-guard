package org.apache.kafka.clients.consumer;

/** Stands for Kafka's interface of the same name. */
public interface Consumer {

    void poll(long timeout);

    void commitSync();
}
