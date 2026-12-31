package permissionguard;

import com.rabbitmq.client.Channel;
import com.unboundid.ldap.sdk.LDAPConnection;
import com.sun.net.httpserver.HttpServer;
import fixture.driver.FakeDriver;
import fixture.library.FakeClients;
import fixture.library.FakeFiles;
import fixture.library.FakeLibrary;
import fixture.library.FakeServerLoader;
import fixture.library.FakeTemplate;
import fixture.runtime.AppLogger;
import fixture.runtime.Clients;
import fixture.runtime.Dao;
import fixture.runtime.Handler;
import fixture.runtime.Levels;
import fixture.runtime.LibraryDao;
import fixture.runtime.LibraryDao_Subclass;
import fixture.runtime.Sources;
import fixture.runtime.SpringDao;
import fixture.runtime.Tasks;
import jakarta.jms.MessageConsumer;
import jakarta.jms.MessageProducer;
import jakarta.mail.Folder;
import org.apache.kafka.clients.admin.KafkaAdminClient;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.postgresql.copy.CopyManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Checks the run-time advice, through the public API only.
 * Run with -javaagent:permission-guard.jar=fixture.runtime;database=fixture.driver. Exits with 1 on failure.
 */
public final class RuntimeTest {

    private static final String WRITE = "DELETE FROM t";
    private static final AtomicInteger PREPARED = new AtomicInteger();
    private static int failures;

    public static void main(String[] args) throws Exception {
        PermissionGuard.requireInstalled();
        Dao dao = new Dao((Connection) Proxy.newProxyInstance(RuntimeTest.class.getClassLoader(),
                new Class<?>[] {Connection.class}, (proxy, method, arguments) -> {
                    PREPARED.incrementAndGet();
                    return null;
                }));
        jdbc(dao);
        spring();
        libraries();
        sources(dao);
        levels(dao);
        clients();
        insideClients();
        requests(dao);
        threads(dao);
        System.out.println(failures == 0 ? "All checks passed" : failures + " check(s) FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void jdbc(Dao dao) throws Exception {
        check("read is allowed and result kept", dao.readOnly("SELECT 1") == 42L && PREPARED.get() == 1);
        PREPARED.set(0);
        blocked("write", () -> dao.readOnly(WRITE));
        blocked("write with generated keys", () -> dao.readOnlyWithKeys(WRITE));
        blocked("write with statement options", () -> dao.readOnlyWithOptions(WRITE));
        blocked("write after a nested @ReadOnly call", () -> dao.nested(WRITE));
        blocked("@Writes method called by reflection", dao::reflective);
        check("only the nested read reached the database", PREPARED.get() == 1);
        try {
            dao.fails();
            check("exceptions pass through", false);
        } catch (IllegalArgumentException e) {
            check("exceptions pass through", true);
        }
        PREPARED.set(0);
        dao.run(WRITE);
        dao.save();
        check("writes work again outside @ReadOnly", PREPARED.get() == 1);
    }

    private static void spring() throws Exception {
        JdbcTemplate template = new JdbcTemplate();
        SimpleJdbcInsert insert = new SimpleJdbcInsert();
        AtomicInteger statements = new AtomicInteger();
        SpringDao dao = new SpringDao(template, sql -> {
            statements.incrementAndGet();
            return null;
        }, insert);
        for (String method : List.of("execute", "query", "update", "batchUpdate", "client", "clientStatement",
                "insert")) {
            blocked("Spring write: " + method, () -> dao.readOnly(method, WRITE));
        }
        check("no Spring write reached the database", template.calls + insert.calls + statements.get() == 0);
        for (String method : List.of("execute", "query", "client")) {
            allowed("Spring read: " + method, () -> dao.readOnly(method, "SELECT 1"));
        }
        check("the Spring reads reached the database", template.calls == 2 && statements.get() == 1);
        dao.update(WRITE);
        dao.batchUpdate(WRITE);
        dao.execute(WRITE);
        dao.insert("a");
        check("Spring writes work outside @ReadOnly", template.calls == 5 && insert.calls == 1);
    }

    private static void libraries() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        LibraryDao dao = new LibraryDao(counting(Connection.class, calls));
        PreparedStatement statement = counting(PreparedStatement.class, calls);
        blocked("write made by a library", () -> dao.prepare(WRITE));
        blocked("write made by a library with statement options", () -> dao.prepareWithOptions(WRITE));
        blocked("a library's executeUpdate", () -> dao.executeUpdate(statement, WRITE));
        blocked("a library's prepared executeUpdate", () -> dao.executePrepared(statement));
        LibraryDao wrapper = new LibraryDao_Subclass(counting(Connection.class, calls));
        blocked("write by a generated wrapper after a @ReadOnly method", wrapper::change);
        check("no library write reached the database", calls.get() == 0);
        allowed("a library's read", () -> dao.prepare("SELECT 1"));
        allowed("a library's executeUpdate of a setting", () -> dao.executeUpdate(statement, "SET TRANSACTION READ ONLY"));
        allowed("a logging library's write", dao::log);
        allowed("a library's write outside @ReadOnly", () -> dao.write(WRITE));
        allowed("write by a generated wrapper after another method", wrapper::changeAndWrite);
        check("the allowed calls reached the database", calls.get() == 5);

        Path file = Files.createTempFile("permission-guard", ".txt");
        try {
            FakeServerLoader loader = new FakeServerLoader(file);
            check("database-only: a server's class loader may read files", dao.loadClass(loader));
            blocked("database-only: other file reads of a class loader", () -> dao.loaderFileSize(loader));
        } finally {
            Files.delete(file);
        }
    }

    private static <T> T counting(Class<T> type, AtomicInteger calls) {
        return type.cast(Proxy.newProxyInstance(RuntimeTest.class.getClassLoader(), new Class<?>[] {type},
                (proxy, method, arguments) -> {
                    calls.incrementAndGet();
                    return method.getReturnType() == int.class ? 0 : null;
                }));
    }

    private static void sources(Dao dao) throws Exception {
        Sources sources = new Sources();
        Path file = Files.createTempFile("permission-guard", ".txt");
        try (ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            int port = server.getLocalPort();
            blocked("database-only: file read", () -> sources.databaseOnly(Sources.readFile(file)));
            blocked("database-only: file stream", () -> sources.databaseOnly(Sources.openFileStream(file)));
            blocked("database-only: socket", () -> sources.databaseOnly(Sources.openSocket(port)));
            blocked("database-only: HTTP client", () -> sources.databaseOnly(Sources.httpClient()));
            blocked("database-only: URL connection", () -> sources.databaseOnly(Sources.urlConnection(port)));
            blocked("database-only: LDAP", () -> sources.databaseOnly(Sources.ldap()));
            allowed("database-only: query", () -> sources.databaseOnly(Sources.query(dao)));
            allowed("database-only: the driver's own socket", () -> sources.databaseOnly(Sources.driverSocket(port)));
            allowed("database and files: file read", () -> sources.databaseAndFiles(Sources.readFile(file)));
            blocked("database and files: socket", () -> sources.databaseAndFiles(Sources.openSocket(port)));
            blocked("files-only: query", () -> sources.filesOnly(Sources.query(dao)));
            allowed("any source: file read", () -> sources.anySource(Sources.readFile(file)));
            allowed("any source: socket", () -> sources.anySource(Sources.openSocket(port)));
            allowed("any source: LDAP", () -> sources.anySource(Sources.ldap()));

            // Through a library, with connections opened before as a pool would have.
            try (Socket libraryConnection = FakeLibrary.connect(port); Socket driverConnection = FakeDriver.connect(port)) {
                blocked("database-only: library file read", () -> sources.databaseOnly(Sources.libraryFile(file)));
                blocked("database-only: library file stream",
                        () -> sources.databaseOnly(Sources.libraryFileStream(file)));
                blocked("database-only: library socket", () -> sources.databaseOnly(Sources.librarySocket(port)));
                blocked("database-only: library NIO channel", () -> sources.databaseOnly(Sources.libraryChannel(port)));
                blocked("database-only: library LDAP", () -> sources.databaseOnly(Sources.libraryLdap(port)));
                blocked("database-only: library's open connection",
                        () -> sources.databaseOnly(Sources.librarySend(libraryConnection)));
                allowed("database-only: driver's open connection",
                        () -> sources.databaseOnly(Sources.driverSend(driverConnection)));
                allowed("database-only: logging library file write",
                        () -> sources.databaseOnly(Sources.libraryLog(file)));
                allowed("database-only: loading a class", () -> sources.databaseOnly(Sources.loadClass()));
                blocked("files-only: driver's socket", () -> sources.filesOnly(Sources.driverSocket(port)));
                allowed("database and files: library file read",
                        () -> sources.databaseAndFiles(Sources.libraryFile(file)));
                blocked("database and files: library socket",
                        () -> sources.databaseAndFiles(Sources.librarySocket(port)));
                allowed("any source: library file read", () -> sources.anySource(Sources.libraryFile(file)));
                allowed("any source: library socket", () -> sources.anySource(Sources.librarySocket(port)));
                allowed("no @ReadOnly: library socket", Sources.librarySocket(port));
            }
        } finally {
            Files.delete(file);
        }
    }

    private static void levels(Dao dao) throws Exception {
        Levels levels = new Levels();
        Sources.Action write = () -> dao.run(WRITE);
        Sources.Action read = Sources.query(dao);
        Path file = Files.createTempFile("permission-guard", ".txt");
        try (ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            int port = server.getLocalPort();
            allowed("only database: query", () -> levels.database(read));
            allowed("only database: write", () -> levels.database(write));
            blocked("only database: file read", () -> levels.database(Sources.readFile(file)));
            blocked("only database: library file read", () -> levels.database(Sources.libraryFile(file)));
            blocked("only database: socket", () -> levels.database(Sources.openSocket(port)));
            blocked("only database: library socket", () -> levels.database(Sources.librarySocket(port)));
            blocked("only database: HTTP client", () -> levels.database(Sources.httpClient()));
            blocked("only database: library LDAP", () -> levels.database(Sources.libraryLdap(port)));
            allowed("only database: the driver's own socket", () -> levels.database(Sources.driverSocket(port)));
            blocked("only database: file read on another thread",
                    () -> levels.databaseOnOtherThread(Sources.libraryFile(file)));
            allowed("only database: write on another thread", () -> levels.databaseOnOtherThread(write));

            allowed("only database read: query", () -> levels.databaseRead(read));
            blocked("only database read: write", () -> levels.databaseRead(write));
            blocked("only database read: @Writes method", () -> levels.databaseRead(dao::save));
            allowed("only database: @Writes method", () -> levels.database(dao::save));
            blocked("only database read: write in @AllowWrites", () -> levels.allowWritesInside(write));
            check("isActive tells that database writes are blocked", levels.writeIsBlocked());
            check("isActive tells that database writes are allowed", !levels.databaseWriteIsBlocked());

            for (var reading : files(file, "read", "readChannel", "readRandomAccess", "list").entrySet()) {
                allowed("only file read: " + reading.getKey(), () -> levels.fileRead(reading.getValue()));
                blocked("only file write: " + reading.getKey(), () -> levels.fileWrite(reading.getValue()));
                blocked("only database: " + reading.getKey(), () -> levels.database(reading.getValue()));
                allowed("only files: " + reading.getKey(), () -> levels.file(reading.getValue()));
            }
            for (var writing : files(file, "write", "append", "writeStream", "writeRandomAccess", "copy", "move",
                    "delete", "createDirectory", "deleteOldStyle", "renameOldStyle").entrySet()) {
                long size = Files.size(file);
                blocked("only file read: " + writing.getKey(), () -> levels.fileRead(writing.getValue()));
                blocked("only database: " + writing.getKey(), () -> levels.database(writing.getValue()));
                check("the blocked " + writing.getKey() + " changed nothing", Files.size(file) == size);
                allowed("only files: " + writing.getKey(), () -> levels.file(writing.getValue()));
            }
            allowed("only file write: write", () -> levels.fileWrite(files(file, "write").get("write")));
            blocked("only file write: copy", () -> levels.fileWrite(files(file, "copy").get("copy")));

            allowed("only network: library socket", () -> levels.network(Sources.librarySocket(port)));
            blocked("only network: file read", () -> levels.network(Sources.libraryFile(file)));
            blocked("only network: query", () -> levels.network(read));
            blocked("nothing: query", () -> levels.nothing(read));
            blocked("nothing: file read", () -> levels.nothing(Sources.libraryFile(file)));
            blocked("nothing: socket", () -> levels.nothing(Sources.librarySocket(port)));

            blocked("database, then files inside: file read", () -> levels.databaseThenFile(Sources.libraryFile(file)));
            blocked("database, then files inside: query", () -> levels.databaseThenFile(read));
            allowed("after a narrower call: write", () -> levels.narrowedThenBack(write));
            allowed("after a narrower call: file read", () -> levels.narrowedThenBack(Sources.libraryFile(file)));
            blocked("@ReadOnly with @AllowOnly: write", () -> levels.readOnlyDatabase(write));
            blocked("@ReadOnly with @AllowOnly: file read", () -> levels.readOnlyDatabase(Sources.libraryFile(file)));
            allowed("@ReadOnly with @AllowOnly: query", () -> levels.readOnlyDatabase(read));
            allowed("@AllowOnly on a class: file read", () -> levels.wholeClass(Sources.libraryFile(file)));
            blocked("@AllowOnly on a class: query", () -> levels.wholeClass(read));

            allowed("logging library file, only database", () -> levels.database(Sources.libraryLog(file)));
            allowed("logging library file, nothing allowed", () -> levels.nothing(Sources.libraryLog(file)));
            allowed("logging library file through a helper library",
                    () -> levels.database(() -> org.slf4j.FakeLogger.rollOver(file)));
            blocked("logging library connection, only database",
                    () -> levels.database(() -> org.slf4j.FakeLogger.logToServer(port)));
            allowed("logging library connection, only network",
                    () -> levels.network(() -> org.slf4j.FakeLogger.logToServer(port)));
            allowed("@LogWriter file, only database", () -> levels.database(() -> AppLogger.log(file)));
            blocked("@LogWriter connection, only database", () -> levels.database(() -> AppLogger.logToServer(port)));
        } finally {
            Files.delete(file);
        }
    }

    private static Map<String, Sources.Action> files(Path file, String... names) {
        Map<String, Sources.Action> actions = new LinkedHashMap<>();
        for (String name : names) {
            actions.put(name, () -> FakeFiles.class.getMethod(name, Path.class).invoke(null, file));
        }
        return actions;
    }

    private static void clients() throws Exception {
        Levels levels = new Levels();
        Sources sources = new Sources();
        AtomicInteger calls = new AtomicInteger();
        Producer producer = counting(Producer.class, calls);
        Consumer consumer = counting(Consumer.class, calls);
        Channel channel = counting(Channel.class, calls);
        MessageProducer jmsProducer = counting(MessageProducer.class, calls);
        MessageConsumer jmsConsumer = counting(MessageConsumer.class, calls);
        Map<String, Sources.Action> publishing = Map.of(
                "Kafka send", () -> FakeTemplate.kafkaSend(producer),
                "RabbitMQ publish", () -> FakeTemplate.rabbitPublish(channel),
                "JMS send", () -> FakeTemplate.jmsSend(jmsProducer),
                "RabbitMQ publish, own code", Clients.publish(channel),
                "JMS send, own code", Clients.sendJms(jmsProducer));
        Map<String, Sources.Action> consuming = Map.of(
                "Kafka poll", () -> FakeTemplate.kafkaPoll(consumer),
                "RabbitMQ get", () -> FakeTemplate.rabbitGet(channel),
                "JMS receive", () -> FakeTemplate.jmsReceive(jmsConsumer));
        publishing.forEach((name, action) -> {
            blocked("only database: " + name, () -> levels.database(action));
            blocked("only consuming: " + name, () -> levels.consume(action));
            blocked("@ReadOnly: " + name, () -> sources.anySource(action));
        });
        consuming.forEach((name, action) -> {
            blocked("only database: " + name, () -> levels.database(action));
            blocked("database and publishing: " + name, () -> levels.databaseAndPublish(action));
            blocked("@ReadOnly: " + name, () -> sources.anySource(action));
        });
        check("no blocked message reached the broker", calls.get() == 0);
        publishing.forEach((name, action) -> {
            allowed("database and publishing: " + name, () -> levels.databaseAndPublish(action));
            allowed("no rule: " + name, action);
        });
        consuming.forEach((name, action) -> allowed("only consuming: " + name, () -> levels.consume(action)));
        check("the allowed messages reached the broker", calls.get() == 13);

        try (ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            KafkaProducer.Connection connection =
                    message -> new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort()).close();
            KafkaProducer running = new KafkaProducer(connection);
            blocked("only database: sending with a running producer", () -> levels.database(Clients.send(running)));
            check("the blocked message was not even queued", running.sent.poll(200, TimeUnit.MILLISECONDS) == null);
            allowed("sending with a running producer", Clients.send(running));
            check("the allowed message was sent", "message".equals(running.sent.poll(5, TimeUnit.SECONDS)));
            // The producer's thread must not keep the limits of the method that created it.
            KafkaProducer created = levels.create(() -> new KafkaProducer(connection));
            created.send("message");
            check("a producer created in a limited method works elsewhere",
                    "message".equals(created.sent.poll(5, TimeUnit.SECONDS)));
        }

        blocked("only database: sending mail", () -> levels.database(Clients.mail()));
        blocked("only database: sending mail in a library", () -> levels.database(FakeTemplate::mail));
        blocked("@ReadOnly: sending mail in a library", () -> sources.anySource(FakeTemplate::mail));
        blocked("only reading mail: sending mail", () -> levels.emailRead(Clients.mail()));
        allowed("only sending mail: sending mail", () -> levels.emailSend(FakeTemplate::mail));
        Folder folder = new Folder() {
            @Override
            public Object getMessages() {
                return null;
            }

            @Override
            public void expunge() {
            }
        };
        allowed("only reading mail: reading", () -> levels.emailRead(Clients.readMailbox(folder)));
        blocked("only reading mail: removing", () -> levels.emailRead(Clients.cleanMailbox(folder)));
        blocked("only sending mail: reading", () -> levels.emailSend(Clients.readMailbox(folder)));
        allowed("@ReadOnly: reading mail", () -> sources.anySource(Clients.readMailbox(folder)));
    }

    /** Uses of a client that are only seen inside the client. */
    private static void insideClients() throws Exception {
        Levels levels = new Levels();
        Sources sources = new Sources();
        KafkaProducer producer = new KafkaProducer(message -> { });
        Map<String, Sources.Action> sending = Map.of(
                "Kafka send through a method reference", () -> FakeClients.sendByReference(producer),
                "Kafka send by reflection", () -> FakeClients.sendByReflection(producer));
        sending.forEach((name, action) -> {
            blocked("only database: " + name, () -> levels.database(action));
            blocked("only consuming: " + name, () -> levels.consume(action));
            blocked("@ReadOnly: " + name, () -> sources.anySource(action));
        });
        check("no blocked message was queued", producer.sent.poll(200, TimeUnit.MILLISECONDS) == null);
        sending.forEach((name, action) -> allowed("publishing: " + name, () -> levels.databaseAndPublish(action)));

        KafkaAdminClient admin = new KafkaAdminClient();
        Map<String, Sources.Action> administering = Map.of(
                "creating a topic", () -> FakeClients.createTopic(admin),
                "deleting a topic", () -> FakeClients.deleteTopic(admin));
        administering.forEach((name, action) -> {
            blocked("only database: " + name, () -> levels.database(action));
            blocked("only consuming: " + name, () -> levels.consume(action));
            blocked("only publishing: " + name, () -> levels.databaseAndPublish(action));
            blocked("@ReadOnly: " + name, () -> sources.anySource(action));
        });
        check("no blocked change reached the topics", admin.changes == 0);
        administering.forEach((name, action) -> allowed("all of messaging: " + name, () -> levels.messaging(action)));
        allowed("only database: listing topics", () -> levels.database(() -> FakeClients.listTopics(admin)));

        LDAPConnection directory = new LDAPConnection();
        Map<String, Sources.Action> changing = Map.of(
                "LDAP modify", () -> FakeClients.modify(directory),
                "LDAP asyncModify", () -> FakeClients.asyncModify(directory),
                "LDAP modify by reflection", () -> FakeClients.modifyByReflection(directory));
        changing.forEach((name, action) -> {
            blocked("only reading the directory: " + name, () -> levels.directoryRead(action));
            blocked("only network: " + name, () -> levels.network(action));
            blocked("@ReadOnly: " + name, () -> sources.anySource(action));
        });
        blocked("only network: LDAP search", () -> levels.network(() -> FakeClients.search(directory)));
        blocked("only network: LDAP extended operation", () -> levels.network(() -> FakeClients.extended(directory)));
        check("nothing blocked is left in the connection's buffer", directory.buffer.isEmpty());
        changing.forEach((name, action) -> allowed("directory: " + name, () -> levels.directory(action)));
        allowed("only reading the directory: LDAP search", () -> levels.directoryRead(() -> FakeClients.search(directory)));

        CopyManager copy = new CopyManager();
        blocked("only reading the database: bulk copy", () -> levels.databaseRead(() -> FakeClients.copyIn(copy)));
        blocked("@ReadOnly: bulk copy", () -> sources.anySource(() -> FakeClients.copyIn(copy)));
        check("no blocked bulk copy ran", copy.copied == 0);
        allowed("database: bulk copy", () -> levels.database(() -> FakeClients.copyIn(copy)));
        allowed("only reading the database: copying out", () -> levels.databaseRead(() -> FakeClients.copyOut(copy)));
    }

    private static void requests(Dao dao) throws Exception {
        Sources.Action write = () -> dao.run(WRITE);
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/plain", new Handler(write, false));
        server.createContext("/allowed", new Handler(write, true));
        server.start();
        try (HttpClient client = HttpClient.newHttpClient()) {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            check("GET request cannot write", status(client, "GET", base + "/plain") == 403);
            check("HEAD request cannot write", status(client, "HEAD", base + "/plain") == 403);
            check("POST request can write", status(client, "POST", base + "/plain") == 200);
            check("GET request can write in @AllowWrites", status(client, "GET", base + "/allowed") == 200);
        } finally {
            server.stop(0);
        }
        blocked("@AllowWrites does not lift @ReadOnly", () -> new Handler(write, true).auditInsideReadOnly());
    }

    private static void threads(Dao dao) throws Exception {
        Tasks tasks = new Tasks(dao);
        PREPARED.set(0);
        try (ExecutorService pool = Executors.newFixedThreadPool(2);
                ExecutorService fresh = Executors.newSingleThreadExecutor();
                ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
                ExecutorService perTask = Executors.newVirtualThreadPerTaskExecutor()) {
            check("threads: executor submit", tasks.submit(pool, WRITE));
            check("threads: executor execute", tasks.execute(pool, WRITE));
            check("threads: scheduled executor", tasks.schedule(scheduler, WRITE));
            check("threads: virtual thread executor", tasks.submit(perTask, WRITE));
            check("threads: CompletableFuture", tasks.completableFuture(WRITE));
            check("threads: CompletableFuture with executor", tasks.completableFuture(pool, WRITE));
            check("threads: new Thread", tasks.newThread(WRITE));
            check("threads: virtual thread", tasks.virtualThread(WRITE));
            check("threads: fork/join worker", tasks.forkJoinWorker(WRITE));
            check("threads: parallel stream", tasks.parallelStream(20_000, WRITE) == 0);
            check("threads: no write reached the database", PREPARED.get() == 0);

            // A pool thread that was created or used under @ReadOnly must not stay read-only.
            check("threads: new pool worker", tasks.submit(fresh, WRITE));
            check("pool worker can write afterwards", !fresh.submit(() -> tasks.blocked(WRITE)).get());
            check("used pool worker can write afterwards", !pool.submit(() -> tasks.blocked(WRITE)).get()
                    && !scheduler.submit(() -> tasks.blocked(WRITE)).get());
            check("parallel stream can write afterwards", tasks.unblockedInParallelStream(20_000, WRITE) == 20_000);
        }
    }

    private static int status(HttpClient client, String method, String url) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .method(method, HttpRequest.BodyPublishers.noBody()).build();
        return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private static void blocked(String name, Sources.Action action) {
        check("blocks " + name, !runs(action));
    }

    private static void allowed(String name, Sources.Action action) {
        check("allows " + name, runs(action));
    }

    /** Whether the action runs without being blocked. */
    private static boolean runs(Sources.Action action) {
        try {
            action.run();
            return true;
        } catch (PermissionViolationException e) {
            return false;
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof PermissionViolationException) {
                return false;
            }
            throw new IllegalStateException(e);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void check(String name, boolean ok) {
        if (!ok) {
            failures++;
        }
        System.out.println((ok ? "ok    " : "FAIL  ") + name);
    }
}
