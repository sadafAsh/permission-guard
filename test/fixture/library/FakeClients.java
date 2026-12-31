package fixture.library;

import com.unboundid.ldap.sdk.LDAPConnection;
import com.unboundid.ldap.sdk.ModifyRequest;
import com.unboundid.ldap.sdk.SearchRequest;
import java.util.function.Consumer;
import org.apache.kafka.clients.admin.KafkaAdminClient;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.postgresql.copy.CopyManager;

/** Stands for a library that uses clients in ways that are not seen where it calls them. */
public final class FakeClients {

    private FakeClients() {
    }

    public static void sendByReference(KafkaProducer producer) {
        Consumer<Object> send = producer::send;
        send.accept("message");
    }

    public static void sendByReflection(KafkaProducer producer) throws Exception {
        KafkaProducer.class.getMethod("send", Object.class).invoke(producer, "message");
    }

    public static void createTopic(KafkaAdminClient admin) {
        admin.createTopics("topic");
    }

    public static void deleteTopic(KafkaAdminClient admin) {
        admin.deleteTopics("topic");
    }

    public static void listTopics(KafkaAdminClient admin) {
        admin.listTopics();
    }

    public static void modify(LDAPConnection directory) {
        directory.modify(new ModifyRequest());
    }

    public static void asyncModify(LDAPConnection directory) {
        directory.asyncModify(new ModifyRequest());
    }

    public static void modifyByReflection(LDAPConnection directory) throws Exception {
        LDAPConnection.class.getMethod("modify", ModifyRequest.class).invoke(directory, new ModifyRequest());
    }

    public static void search(LDAPConnection directory) {
        directory.search(new SearchRequest());
    }

    public static void extended(LDAPConnection directory) {
        directory.processExtendedOperation("operation");
    }

    public static void copyIn(CopyManager copy) {
        copy.copyIn("COPY t FROM STDIN");
    }

    public static void copyOut(CopyManager copy) {
        copy.copyOut("COPY t TO STDOUT");
    }
}
