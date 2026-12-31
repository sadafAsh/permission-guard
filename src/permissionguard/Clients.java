package permissionguard;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The libraries whose connections count as more than network access, and the calls that use them:
 * email, directories and message brokers.
 *
 * <p>Brokers need the calls. Their clients send on threads of their own, over connections opened
 * long before, so at the socket nobody can tell which method the message came from.
 */
final class Clients {

    /** The packages of the client libraries, whose connections count as the given permission. */
    private static final Map<String, Permission> PACKAGES = Map.ofEntries(
            Map.entry("jakarta.mail.", Permission.EMAIL),
            Map.entry("javax.mail.", Permission.EMAIL),
            Map.entry("com.sun.mail.", Permission.EMAIL),
            Map.entry("org.eclipse.angus.mail.", Permission.EMAIL),
            Map.entry("com.unboundid.ldap.", Permission.DIRECTORY),
            Map.entry("org.apache.directory.", Permission.DIRECTORY),
            Map.entry("org.ldaptive.", Permission.DIRECTORY),
            Map.entry("org.apache.kafka.", Permission.MESSAGING),
            Map.entry("com.rabbitmq.", Permission.MESSAGING),
            Map.entry("org.apache.activemq.", Permission.MESSAGING),
            Map.entry("com.ibm.mq.", Permission.MESSAGING),
            Map.entry("com.ibm.msg.client.", Permission.MESSAGING));

    /** The classes that read the mail libraries' own settings. Any other file there is an attachment. */
    private static final List<String> MAIL_SETTINGS = List.of("jakarta.mail.Session", "javax.mail.Session",
            "jakarta.activation.MailcapCommandMap", "jakarta.activation.MimetypesFileTypeMap",
            "javax.activation.MailcapCommandMap", "javax.activation.MimetypesFileTypeMap",
            "com.sun.activation.registries.", "org.eclipse.angus.activation.");

    /** What the names below start with, to pass over quickly the library classes that use none of them. */
    static final List<String> CALLED_PACKAGES = List.of("org/apache/kafka/clients/", "com/rabbitmq/client/",
            "jakarta/jms/", "javax/jms/", "jakarta/mail/", "javax/mail/");

    private static final Set<String> KAFKA_PRODUCERS = Set.of("org/apache/kafka/clients/producer/Producer",
            "org/apache/kafka/clients/producer/KafkaProducer");
    private static final Set<String> KAFKA_CONSUMERS = Set.of("org/apache/kafka/clients/consumer/Consumer",
            "org/apache/kafka/clients/consumer/KafkaConsumer", "org/apache/kafka/clients/consumer/ShareConsumer",
            "org/apache/kafka/clients/consumer/KafkaShareConsumer");
    private static final Set<String> KAFKA_ADMINS = Set.of("org/apache/kafka/clients/admin/Admin",
            "org/apache/kafka/clients/admin/AdminClient", "org/apache/kafka/clients/admin/KafkaAdminClient");
    /** What the methods that change topics, groups, settings or access rules start with. */
    private static final List<String> KAFKA_ADMIN_CHANGES = List.of("create", "delete", "alter", "incrementalAlter",
            "elect", "add", "remove", "expire", "renew", "updateFeatures", "unregisterBroker", "unregisterController",
            "abort", "fence", "forceTerminate");
    private static final Set<String> RABBIT_CONSUMING = Set.of("basicGet", "basicConsume", "basicAck", "basicNack",
            "basicReject", "queuePurge");
    private static final Set<String> JMS_PRODUCERS = Set.of("MessageProducer", "QueueSender", "TopicPublisher",
            "JMSProducer");
    private static final Set<String> JMS_CONSUMERS = Set.of("MessageConsumer", "QueueReceiver", "TopicSubscriber",
            "JMSConsumer");
    private static final Set<String> SPRING_MESSAGING = Set.of("org/springframework/kafka/core/KafkaTemplate",
            "org/springframework/kafka/core/KafkaOperations", "org/springframework/amqp/rabbit/core/RabbitTemplate",
            "org/springframework/amqp/rabbit/core/RabbitOperations",
            "org/springframework/amqp/rabbit/core/RabbitMessagingTemplate",
            "org/springframework/amqp/core/AmqpTemplate", "org/springframework/jms/core/JmsTemplate",
            "org/springframework/jms/core/JmsOperations", "org/springframework/jms/core/JmsMessagingTemplate");

    private static final Set<String> MAILBOX_CHANGES = Set.of("appendMessages", "expunge", "delete", "create",
            "renameTo", "setFlags", "copyMessages");
    private static final Set<String> SPRING_MAIL = Set.of("org/springframework/mail/MailSender",
            "org/springframework/mail/javamail/JavaMailSender", "org/springframework/mail/javamail/JavaMailSenderImpl");

    private static final Set<String> SPRING_LDAP = Set.of("org/springframework/ldap/core/LdapTemplate",
            "org/springframework/ldap/core/LdapOperations");
    private static final Set<String> UNBOUNDID = Set.of("LDAPConnection", "LDAPConnectionPool", "LDAPInterface",
            "FullLDAPInterface", "AbstractConnectionPool", "LDAPThreadLocalConnectionPool");
    /** The changes to a directory in javax.naming, Spring LDAP and UnboundID. */
    private static final Set<String> DIRECTORY_WRITES = Set.of("bind", "rebind", "unbind", "rename",
            "createSubcontext", "destroySubcontext", "modifyAttributes");
    private static final Set<String> SPRING_LDAP_WRITES = Set.of("create", "update", "delete");
    private static final Set<String> UNBOUNDID_WRITES = Set.of("add", "delete", "modify", "modifyDN",
            "processLDIFChangeRecord", "asyncAdd", "asyncDelete", "asyncModify", "asyncModifyDN");
    private static final Set<String> UNBOUNDID_READS = Set.of("search", "searchForEntry", "getEntry", "compare",
            "asyncSearch", "asyncCompare");
    private static final Set<String> UNBOUNDID_CHANGE_REQUESTS = Set.of("AddRequest", "DeleteRequest", "ModifyRequest",
            "ModifyDNRequest", "PasswordModifyExtendedRequest");
    private static final Set<String> UNBOUNDID_READ_REQUESTS = Set.of("SearchRequest", "CompareRequest");

    /** PostgreSQL's own ways to write without SQL that JDBC sees: bulk copy and large objects. */
    private static final Map<String, Set<String>> POSTGRES_WRITES = Map.of(
            "org/postgresql/copy/CopyManager", Set.of("copyIn", "copyDual"),
            "org/postgresql/largeobject/LargeObject", Set.of("write", "truncate", "truncate64", "getOutputStream"),
            "org/postgresql/largeobject/LargeObjectManager", Set.of("create", "createLO", "delete", "unlink"));

    /**
     * The clients' own classes that every use passes through, whether the call to them is made directly,
     * through a method reference or by reflection. Their methods are checked on entry.
     */
    private static final Set<String> CHECKED_ON_ENTRY = Stream.of(
            Stream.of("org/apache/kafka/clients/producer/KafkaProducer",
                    "org/apache/kafka/clients/consumer/KafkaConsumer",
                    "org/apache/kafka/clients/consumer/KafkaShareConsumer",
                    "org/apache/kafka/clients/admin/KafkaAdminClient", "com/unboundid/ldap/sdk/LDAPConnection"),
            Stream.concat(UNBOUNDID_CHANGE_REQUESTS.stream(), UNBOUNDID_READ_REQUESTS.stream())
                    .map(type -> "com/unboundid/ldap/sdk/" + (type.contains("Extended") ? "extensions/" : "") + type),
            POSTGRES_WRITES.keySet().stream()).flatMap(names -> names).collect(Collectors.toUnmodifiableSet());

    private Clients() {
    }

    /** What a connection opened by the class counts as, or 0 if it is of no known client. */
    static int ofClass(String className) {
        for (Map.Entry<String, Permission> entry : PACKAGES.entrySet()) {
            if (className.startsWith(entry.getKey())) {
                return entry.getValue().mask;
            }
        }
        return 0;
    }

    /** What a file opened by the class counts as: its own settings or key store belong to the client. */
    static int ofFile(String className, int fileUse) {
        if (MAIL_SETTINGS.stream().anyMatch(className::startsWith)) {
            return Permission.EMAIL.mask;
        }
        int client = ofClass(className);
        return client == 0 || client == Permission.EMAIL.mask ? fileUse : client;
    }

    /** Name prefixes of the client libraries' classes. */
    static List<String> prefixes() {
        return List.copyOf(PACKAGES.keySet());
    }

    /** Whether the methods of the class are checked on entry, for what {@link #ofCall} says they use. */
    static boolean isCheckedOnEntry(String owner) {
        return CHECKED_ON_ENTRY.contains(owner);
    }

    /** What a call needs besides {@link #ofCall}: a change to Kafka's topics needs all of MESSAGING. */
    static int alsoNeeds(String owner, String name) {
        return changesKafka(owner, name) ? Permission.MESSAGING_CONSUME.mask : 0;
    }

    /** Not Admin.create, which only makes a client. */
    private static boolean changesKafka(String owner, String name) {
        return KAFKA_ADMINS.contains(owner) && !name.equals("create")
                && KAFKA_ADMIN_CHANGES.stream().anyMatch(name::startsWith);
    }

    /** What a call to a client library, or to PostgreSQL's driver, uses, or 0. */
    static int ofCall(String owner, String name) {
        String type = owner.substring(owner.lastIndexOf('/') + 1);
        if (KAFKA_PRODUCERS.contains(owner)) {
            return name.equals("send") ? Permission.MESSAGING_PUBLISH.mask : 0;
        }
        if (KAFKA_CONSUMERS.contains(owner)) {
            return name.equals("poll") || name.startsWith("commit") ? Permission.MESSAGING_CONSUME.mask : 0;
        }
        if (changesKafka(owner, name)) {
            return Permission.MESSAGING_PUBLISH.mask;
        }
        if (POSTGRES_WRITES.containsKey(owner)) {
            return POSTGRES_WRITES.get(owner).contains(name) ? Permission.DATABASE_WRITE.mask : 0;
        }
        if (owner.equals("com/rabbitmq/client/Channel")) {
            return name.equals("basicPublish") ? Permission.MESSAGING_PUBLISH.mask
                    : RABBIT_CONSUMING.contains(name) ? Permission.MESSAGING_CONSUME.mask : 0;
        }
        if (owner.startsWith("jakarta/jms/") || owner.startsWith("javax/jms/")) {
            boolean publishes = JMS_PRODUCERS.contains(type) && (name.equals("send") || name.equals("publish"));
            boolean consumes = JMS_CONSUMERS.contains(type)
                    && (name.startsWith("receive") || name.equals("setMessageListener"))
                    || name.equals("acknowledge");
            return publishes ? Permission.MESSAGING_PUBLISH.mask : consumes ? Permission.MESSAGING_CONSUME.mask : 0;
        }
        if (SPRING_MESSAGING.contains(owner)) {
            return name.startsWith("send") || name.startsWith("convertAndSend") || name.startsWith("convertSend")
                    ? Permission.MESSAGING_PUBLISH.mask
                    : name.startsWith("receive") || name.startsWith("browse") ? Permission.MESSAGING_CONSUME.mask : 0;
        }
        if (owner.startsWith("jakarta/mail/") || owner.startsWith("javax/mail/")) {
            return switch (type) {
                case "Transport" -> name.startsWith("send") ? Permission.EMAIL_SEND.mask : 0;
                case "Store" -> name.equals("close") ? 0 : Permission.EMAIL_READ.mask;
                case "Folder" -> name.equals("close") ? 0 : MAILBOX_CHANGES.contains(name)
                        ? Permission.EMAIL_SEND.mask : Permission.EMAIL_READ.mask;
                default -> 0;
            };
        }
        if (SPRING_MAIL.contains(owner) || owner.startsWith("org/apache/commons/mail")) {
            return name.startsWith("send") ? Permission.EMAIL_SEND.mask : 0;
        }
        if (SPRING_LDAP.contains(owner)) {
            return name.equals("<init>") || name.startsWith("set") ? 0
                    : DIRECTORY_WRITES.contains(name) || SPRING_LDAP_WRITES.contains(name)
                            ? Permission.DIRECTORY_WRITE.mask : Permission.DIRECTORY_READ.mask;
        }
        if (owner.startsWith("com/unboundid/ldap/sdk/")) {
            if (UNBOUNDID.contains(type)) {
                // Everything goes out through sendMessage. It is checked because a message that is stopped only
                // at the socket stays in the connection's buffer, and leaves with the next one.
                return UNBOUNDID_WRITES.contains(name) ? Permission.DIRECTORY_WRITE.mask
                        : UNBOUNDID_READS.contains(name) ? Permission.DIRECTORY_READ.mask
                        : name.equals("sendMessage") ? Permission.DIRECTORY.mask : 0;
            }
            return !name.equals("process") && !name.equals("processAsync") ? 0
                    : UNBOUNDID_CHANGE_REQUESTS.contains(type) ? Permission.DIRECTORY_WRITE.mask
                    : UNBOUNDID_READ_REQUESTS.contains(type) ? Permission.DIRECTORY_READ.mask : 0;
        }
        // Not the exceptions, nor the classes that only parse names.
        if (owner.startsWith("javax/naming/") && !owner.endsWith("Exception") && !owner.endsWith("Name")
                && !owner.endsWith("/Rdn")) {
            return DIRECTORY_WRITES.contains(name) ? Permission.DIRECTORY_WRITE.mask : Permission.DIRECTORY.mask;
        }
        return 0;
    }
}
