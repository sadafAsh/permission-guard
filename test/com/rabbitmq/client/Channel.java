package com.rabbitmq.client;

/** Stands for RabbitMQ's interface of the same name. */
public interface Channel {

    void basicPublish(String exchange, String key, byte[] body);

    void basicGet(String queue);
}
