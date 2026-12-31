package org.apache.kafka.clients.admin;

/** Stands for Kafka's class of the same name. */
public class KafkaAdminClient {

    public int changes;

    public void createTopics(Object topics) {
        changes++;
    }

    public void deleteTopics(Object topics) {
        changes++;
    }

    public void listTopics() {
    }
}
