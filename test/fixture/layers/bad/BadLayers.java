package fixture.layers.bad;

import com.unboundid.ldap.sdk.LDAPConnection;
import com.unboundid.ldap.sdk.ModifyRequest;
import jakarta.mail.Transport;
import org.apache.kafka.clients.admin.KafkaAdminClient;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.postgresql.copy.CopyManager;
import permissionguard.AllowOnly;
import permissionguard.ApplicationAllows;
import permissionguard.Permission;
import permissionguard.ReadOnly;
import permissionguard.Source;
import permissionguard.Writes;

import java.io.File;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import javax.naming.NamingException;
import javax.naming.directory.DirContext;

/** Each method breaks one rule, which its name tells. Everything that is granted only by NETWORK is not. */
@ApplicationAllows({Permission.DATABASE, Permission.FILE, Permission.DIRECTORY, Permission.EMAIL,
        Permission.MESSAGING})
public class BadLayers {

    interface Service {
        @AllowOnly(Permission.DATABASE)
        void onAbstractMethod();
    }

    private Connection connection;
    private KafkaProducer producer;
    private DirContext directory;
    private KafkaAdminClient admin;
    private CopyManager copy;
    private LDAPConnection ldap;

    @AllowOnly(Permission.DATABASE)
    void databaseOnlyReadsFile() throws IOException {
        read();
    }

    @AllowOnly(Permission.DATABASE_READ)
    void databaseReadInserts() throws SQLException {
        connection.prepareStatement("INSERT INTO t VALUES (1)");
    }

    @AllowOnly(Permission.FILE_READ)
    void fileReadDeletes() {
        new File("x").delete();
    }

    @AllowOnly(Permission.FILE_WRITE)
    void fileWriteCopies() throws IOException {
        Files.copy(Path.of("x"), Path.of("y"));
    }

    @AllowOnly(Permission.DATABASE)
    void databaseOnlyPublishes() {
        producer.send("x");
    }

    @AllowOnly(Permission.MESSAGING_PUBLISH)
    void publishOnlyDeletesTopic() {
        admin.deleteTopics("x");
    }

    @AllowOnly(Permission.DATABASE_READ)
    void databaseReadCopiesIn() {
        copy.copyIn("COPY t FROM STDIN");
    }

    @AllowOnly(Permission.DIRECTORY_READ)
    void directoryReadModifiesLater() {
        ldap.asyncModify(new ModifyRequest());
    }

    @AllowOnly(Permission.DATABASE)
    void databaseOnlySendsMail() {
        Transport.send("x");
    }

    @AllowOnly(Permission.DIRECTORY_READ)
    void directoryReadRemoves() throws NamingException {
        directory.unbind("cn=x");
    }

    @AllowOnly(Permission.DATABASE_READ)
    void readsButCallsWrites() {
        marked();
    }

    @ReadOnly
    void readOnlyPublishes() {
        producer.send("x");
    }

    @ReadOnly
    void readOnlySendsMail() {
        Transport.send("x");
    }

    @ReadOnly
    void readOnlyRemovesEntry() throws NamingException {
        directory.unbind("cn=x");
    }

    /** Beyond what the application may do, although nothing calls it. */
    void applicationUsesNetwork() {
        HttpClient.newHttpClient();
    }

    @AllowOnly(Permission.NETWORK)
    void asksMoreThanApplication() {
    }

    @ReadOnly(sources = Source.NETWORK)
    void sourceBeyondApplication() {
    }

    @AllowOnly(Permission.DATABASE)
    static class DatabaseClass {
        @AllowOnly(Permission.FILE_READ)
        void asksMoreThanClass() {
        }
    }

    private String read() throws IOException {
        return Files.readString(Path.of("x"));
    }

    @Writes
    void marked() {
    }
}
