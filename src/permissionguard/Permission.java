package permissionguard;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * What {@link ApplicationAllows} and {@link AllowOnly} can grant. The permissions form a tree:
 * DATABASE stands for both DATABASE_READ and DATABASE_WRITE, and so on.
 */
public enum Permission {
    /** Databases, through JDBC. */
    DATABASE(0b11),
    DATABASE_READ(0b01),
    DATABASE_WRITE(0b10),
    /** The file system. */
    FILE(0b11 << 2),
    /** Reading files and listing directories. */
    FILE_READ(0b01 << 2),
    /** Creating, changing, moving and deleting files and directories. */
    FILE_WRITE(0b10 << 2),
    /** Outgoing HTTP and socket connections, other than those of the permissions below. */
    NETWORK(1 << 4),
    /** Directory services such as Active Directory and LDAP. */
    DIRECTORY(0b11 << 5),
    DIRECTORY_READ(0b01 << 5),
    DIRECTORY_WRITE(0b10 << 5),
    /** Email, through Jakarta Mail or JavaMail. */
    EMAIL(0b11 << 7),
    /** Reading a mailbox. */
    EMAIL_READ(0b01 << 7),
    /** Sending email, and changing a mailbox. */
    EMAIL_SEND(0b10 << 7),
    /** Message brokers: Kafka, RabbitMQ and those used through JMS. */
    MESSAGING(0b11 << 9),
    MESSAGING_PUBLISH(0b01 << 9),
    /** Receiving and acknowledging messages. */
    MESSAGING_CONSUME(0b10 << 9);

    /** Everything that can be granted. */
    static final int ALL = (1 << 11) - 1;

    /** What {@link ReadOnly} blocks. File writes are not in it: they only count if marked @Writes. */
    static final int READ_ONLY_BLOCKS = DATABASE_WRITE.mask | DIRECTORY_WRITE.mask | EMAIL_SEND.mask | MESSAGING.mask;

    /** Everything that a method marked @Writes may be doing. */
    static final int ANY_WRITE = READ_ONLY_BLOCKS | FILE_WRITE.mask | NETWORK.mask;

    /** One bit for each permission without parts. */
    final int mask;

    Permission(int mask) {
        this.mask = mask;
    }

    /** The permissions without parts that a mask holds. */
    static List<String> parts(int mask) {
        return Arrays.stream(values()).filter(p -> Integer.bitCount(p.mask) == 1 && (p.mask & mask) != 0)
                .map(Permission::name).toList();
    }

    /** Names a use for messages: "file read", or "file access" if it could be any kind. */
    static String describe(int mask) {
        for (Permission permission : values()) {
            if (permission.mask == mask) {
                String name = permission.name().toLowerCase(Locale.ROOT).replace('_', ' ');
                return name.contains(" ") ? name : name + " access";
            }
        }
        return "access";
    }

    /** The permissions that make up a mask, in their shortest form: "DATABASE, FILE_READ". */
    static String names(int mask) {
        StringBuilder names = new StringBuilder();
        int left = mask;
        for (Permission permission : values()) {
            if ((left & permission.mask) == permission.mask) {
                names.append(names.isEmpty() ? "" : ", ").append(permission.name());
                left &= ~permission.mask;
            }
        }
        return names.isEmpty() ? "nothing" : names.toString();
    }
}
