package jakarta.jms;

/** Stands for the JMS interface of the same name. */
public interface MessageProducer {

    void send(Object message);
}
