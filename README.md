# permission-guard

> **Alpha: not ready for production.** This is an early version. It has gaps (see [Limits](#limits)), it changes
> internal classes of the JDK while your application runs, and names and behaviour may change without notice. Use it
> to experiment and to give feedback, and do not rely on it as your only protection.

permission-guard is a Java agent that limits what the code of an application may do. You state the limits with
annotations, and it stops code that goes beyond them. It needs Java 25 and has no other dependencies.

| What it does | How you use it |
|---|---|
| Limits the application, a class or a method to certain access: database, files, network, directory, email, messaging | [`@ApplicationAllows` and `@AllowOnly`](#access-levels) |
| Stops a method, and everything it calls, from writing | [`@ReadOnly`](#what-counts-as-a-write) |
| Refuses to start if SQL can contain text from outside | [On by default](#sql-injection) |
| Lists what each of your services may access | [`--manifest` and `PermissionReport`](#inventory-of-services) |

For example, a bug or a vulnerable library cannot send data over the network from an application that is only allowed
to use its database and files, other than in the ways listed under [Limits](#limits).

## How it works

State what the application may use, then narrow it for a class or a method:

```java
import static permissionguard.Permission.*;

@ApplicationAllows({DATABASE, FILE})            // no network, directory, email or messaging anywhere
public final class Main { ... }

public class InvoiceService {

    @AllowOnly(DATABASE)                        // no files
    public void save(Connection connection, String customer) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement("INSERT INTO invoice (customer) VALUES (?)")) {
            insert.setString(1, customer);
            insert.executeUpdate();
        }
    }

    @AllowOnly(FILE_READ)                       // no database, and no writing or deleting files
    public String template(Path file) throws IOException {
        return Files.readString(file);
    }
}
```

The limits also hold for everything that a method calls. They are checked twice:

1. **At startup**, every call from each limited method is followed through your classes. If one goes beyond the
   limit, the call path is printed and the application does not start. If `template` deleted the file:

   ```
   @AllowOnly InvoiceService.template (line 18)
          file write: java.nio.file.Files.delete
   ```

2. **At run time** (AOP), advice woven into your classes and the JDK throws `PermissionViolationException` before
   the access happens. This catches what the startup check cannot see, such as access inside libraries, SQL built
   dynamically or calls made by reflection.

All the permissions are listed under [Access levels](#access-levels). To stop a method from writing anything, whatever
it uses, mark it `@ReadOnly`; see [What counts as a write](#what-counts-as-a-write).

## Use

The examples are for Windows. On Linux and macOS, separate class path entries with `:` instead of `;`.

Add the jar to the class path and start Java with the agent, naming your base packages
(comma-separated, subpackages included):

```powershell
java "-javaagent:permission-guard.jar=com.example.app" -cp "app.jar;permission-guard.jar" com.example.app.Main
```

Without the agent nothing is enforced, so call `PermissionGuard.requireInstalled()` at startup to
fail instead. Keep the jar's name: under another name it still works, but the JVM prints a
class-sharing warning at startup.

### Spring Boot

Start it as usual, with the agent before `-jar`. The executable jar works as it is, and so does an extracted one:

```powershell
java "-javaagent:permission-guard.jar=com.example.app" -jar app.jar
```

- Grant the application `FILE`, both parts: Spring Boot lists class directories while it starts, and Tomcat creates
  a temporary directory. Without it a web application does not start. Narrow the access on the controllers and
  services instead.
- `@AllowOnly` and `@ReadOnly` work on controllers, services, `@Async`, `@Scheduled` and `@KafkaListener` methods. A
  change that Hibernate writes when a `@Transactional` method commits is blocked too.
- A `@GetMapping` method is not read-only by itself. Mark it `@ReadOnly`.

## At build time

The startup check can also run on the compiled classes, without starting the application, to fail
a build or a CI job. It takes the class path and the agent's options, and exits with 1 on violations,
of `@ReadOnly`, of the [access levels](#access-levels) or of the [SQL injection](#sql-injection) rule:

```powershell
java -cp permission-guard.jar permissionguard.Check "out;lib/*" com.example.app
```

Add `--libraries` to follow the calls into the library jars on the class path as well. This finds
at build time what otherwise only the run-time check sees: a library that reaches a file, a socket
or a write.

```powershell
java -cp permission-guard.jar permissionguard.Check "out;lib/*" "com.example.app;allow=com.example.trusted" --libraries
```

- Calls are not followed into JDBC drivers, nor into mail, LDAP and broker clients, logging
  libraries and the packages given with `allow=`.
- There is one report for each kind of violation behind each call your code makes into a library,
  with a shortest path to an example.
- It over-reports. Every implementation of an interface is assumed callable, so a call can appear
  to reach a file or socket that it never uses in your case. Use `allow=` for those.
- It cannot follow a call that goes through a JDK interface, such as a `Runnable` handed to a
  library, or reflection. The run-time check remains the safety net.

## What counts as a write

- JDBC calls running anything other than a read: `INSERT`, `UPDATE`, `DELETE`, `MERGE`, DDL, `CALL`...
- `executeUpdate`, `executeBatch`, and `ResultSet` row updates
- The same JDBC calls made inside a library, such as Hibernate, Spring Data, MyBatis or Helidon's database
  client. This is a run-time check only, and covers what they write at commit (see [Limits](#limits))
- The same through Spring JDBC, called from your classes: `JdbcTemplate`, `NamedParameterJdbcTemplate` and
  `JdbcClient` running a write, their `update` and `batchUpdate` whatever the SQL, and `SimpleJdbcInsert`
- Changing a directory entry, sending email, and publishing or receiving broker messages (receiving
  removes a message or moves the reader's position). Reading a directory or a mailbox is allowed
- Methods you mark `@Writes`: use it for file writes, HTTP calls, and for ORM calls that you want
  reported at startup instead of blocked when they run

## Access levels

Each level can only narrow the one above it:

```java
@ApplicationAllows({DATABASE, FILE, NETWORK})   // the whole application: all threads and libraries
public final class Main { ... }

@AllowOnly(DATABASE)                            // a class, or a method and everything it calls
void create(...) { ... }

@AllowOnly(FILE_READ)                           // finer: may read files, but not write or delete them
String template(...) { ... }
```

| Permission | Parts | Covers |
|---|---|---|
| `DATABASE` | `DATABASE_READ`, `DATABASE_WRITE` | JDBC, and what is built on it |
| `FILE` | `FILE_READ`, `FILE_WRITE` | Files and directories. Copying needs both |
| `NETWORK` | | Outgoing HTTP and sockets, other than those of the other permissions |
| `DIRECTORY` | `DIRECTORY_READ`, `DIRECTORY_WRITE` | Active Directory and LDAP |
| `EMAIL` | `EMAIL_READ`, `EMAIL_SEND` | Jakarta Mail and JavaMail. An attached file needs `FILE_READ` too |
| `MESSAGING` | `MESSAGING_PUBLISH`, `MESSAGING_CONSUME` | Kafka, RabbitMQ, and JMS (ActiveMQ, Artemis, IBM MQ) |

- **Both checks apply.** The application does not start if your code can reach something its level does not
  grant. At run time the access is blocked with `PermissionViolationException`, in libraries and on other
  threads too.
- **A level cannot widen.** A method that asks for more than its class or the application grants is an error
  at startup. If a database-only method calls a file-only one, neither is available there.
- **`@AllowOnly({})`** allows no access at all. Without `@ApplicationAllows` the application has no limit.
- **With `@ReadOnly`**, or in a GET request, both rules hold.
- `@ApplicationAllows` goes on one class, in the packages given to the agent.
- **Message brokers** are checked where a message is sent or received, not at the socket, because clients
  such as Kafka's send later on a thread of their own. A listener method needs no permission for the
  message it is given, but does need `MESSAGING_CONSUME` to acknowledge it itself.
- **Kafka administration**, such as creating or deleting topics, needs all of `MESSAGING`. `@ReadOnly` blocks it.
  Listing and describing need no permission.
- **PostgreSQL's bulk copy** into a table (`CopyManager.copyIn`) and changes to large objects need `DATABASE_WRITE`.
- **Web APIs** for email or directories, such as SendGrid or Microsoft Graph, are HTTPS and so `NETWORK`.

### Logging

Logging libraries (SLF4J, Logback, Log4j 1 and 2, Commons Logging, JBoss Logging, tinylog) and
`java.util.logging` may use files everywhere, whatever the level. They may not use the network or a
directory unless the level grants it, so an attack such as Log4Shell gains nothing. If a library must log
to a server, name its package with `allow=`.

If you have a logger class of your own that writes a file, mark the class `@LogWriter`. That covers only
the files which the class itself opens.

## Inventory of services

The build-time check can describe what a service may access:

```powershell
java -cp permission-guard.jar permissionguard.Check "out;lib/*" com.example.app --manifest payroll.json payroll 1.4
```

```json
{
  "format": "service-permissions/1",
  "service": "payroll",
  "version": "1.4",
  "language": "java",
  "status": "limited",
  "checkPassed": true,
  "permissions": ["DATABASE_READ", "DATABASE_WRITE", "EMAIL_SEND"],
  "usedInOwnCode": ["DATABASE_READ", "DATABASE_WRITE"],
  "methods": [
    {"method": "com.example.app.Pay.list", "readOnly": true, "permissions": ["DATABASE_READ"]}
  ]
}
```

- `status` is `limited`, `allows-everything`, or `no-application-limit` if there is no `@ApplicationAllows`.
- `permissions` names the parts, never the groups. The format has nothing specific to Java, so tools for
  other languages can write it too.
- `usedInOwnCode` is what your own classes call. Use inside libraries is not in it, so a permission missing
  there is a question to ask, not proof that it is unused.
- A manifest tells what the code declares. It cannot tell whether the service is started with the agent.

Collect the manifests in one directory to compare the services:

```powershell
java -cp permission-guard.jar permissionguard.PermissionReport manifests
java -cp permission-guard.jar permissionguard.PermissionReport manifests --has EMAIL
java -cp permission-guard.jar permissionguard.PermissionReport manifests --services all-services.txt
```

The first counts the services for each permission, the second lists the services and methods with one, and
the third also reports services without a manifest, from a file that names one service on each line.

## SQL injection

At startup and in the build-time check, every call in your packages that takes SQL is checked,
in read and write methods alike, whether or not they are `@ReadOnly`. The SQL must be made of text
that your program wrote itself. If it can contain text from outside, such as a request parameter, a
file or an environment variable, the application does not start:

```
SQL built from text that is not constant
      in UserController.find (line 12)
      -> UserRepository.query (line 40)
         run by: java.sql.Connection.prepareStatement
         contains: parameter 1 of a method that your code does not call directly, from UserController.find
```

- The text is followed through variables, fields, parameters, return values, lambdas, string builders
  and collections. Constants, numbers, dates and enums are accepted, so `"LIMIT " + count`, a sort column
  chosen by a `switch`, and `sql.append(" AND name = ?")` need no change.
- The calls checked are those of JDBC, JPA and Hibernate (`createQuery`, `createNativeQuery`...) and
  Spring's `JdbcTemplate` and `JdbcClient`.
- To fix a report, pass the value as a parameter (`?`). If the SQL is safe for a reason that the check
  cannot see, mark the method that builds it, not a shared method that runs it:

```java
@DynamicSql("the table prefix comes from our own configuration")
private String table(String name) {
    return prefix + name;
}
```

- It reports risky construction, not proven attacks. It does not evaluate conditions, and does not
  recognise code that cleans or validates text.
- Not seen: SQL built inside libraries, values set by reflection, and a method that only a framework
  calls with outside text if your own code also calls it with constants, unless an annotation such as
  `@GetMapping`, `@POST` or `@KafkaListener` tells.

## GET requests are read-only by default

With the JDK's built-in HTTP server, every GET (and HEAD) request handled by an `HttpHandler` class
in your packages is read-only for as long as `handle` runs, with no annotation. This is the run-time
check only; add `@ReadOnly` to the methods that serve reads to get the startup check as well.

A GET endpoint that must write, for example to an audit log, puts that in a method marked
`@AllowWrites`. It does not lift an explicit `@ReadOnly`.

## Limiting the sources

```java
@ReadOnly(sources = Source.DATABASE)
```

allows JDBC and blocks every other source, reads included: files (`FILE`), Active Directory and
LDAP (`DIRECTORY`), mailboxes (`EMAIL`), and outgoing HTTP and sockets (`NETWORK`). List several
to allow several; the default is `Source.ANY`. Both checks apply.

### Access through libraries

The limits also hold for third-party libraries, whichever they are. The agent checks inside the JDK
where files and sockets are actually opened, and looks at the call stack for the nearest caller
outside the JDK:

- a JDBC driver: database access. Drivers on the class path are found automatically; name others
  with `-javaagent:permission-guard.jar=com.example.app;database=com.example.driver`
- a mail, LDAP or broker client: email, directory or messaging access
- anything else: file or network access, blocked unless that is allowed
- the JDK's own work, such as loading classes, time zone data or key stores: always allowed
- a helper library called by a driver, client or logging library counts as that library

Connections that were opened earlier, as in a connection pool, are checked on every read and write.
This is a run-time check only: the startup check cannot know what a library will do.

## Threads

Work handed to another thread from read-only code is read-only too, under the same source limits:
executors (`execute`, `submit`, scheduled tasks), `CompletableFuture`, `new Thread`, virtual threads
and parallel streams. A pool thread is read-only only while it runs such a task. A thread that a driver,
broker client or logging library starts for itself keeps only the application's limits.

## Enforcing it in the database too

`PermissionGuard.isActive()` tells whether the current thread is read-only. Use it where you open
connections, to connect as a user that only has SELECT permission and in a read-only transaction.
The database then rejects writes the library cannot see:

```java
if (PermissionGuard.isActive()) {
    Connection connection = DriverManager.getConnection(url, readOnlyUser, readOnlyPassword);
    connection.setReadOnly(true);
    connection.setAutoCommit(false);
    return connection;
}
```

## Limits

- The startup check considers every branch, so a write behind an `if` is reported even if it never runs.
- Writes made inside third-party libraries are blocked when they run, not reported at startup. Mark your
  methods that call them `@Writes` to have them reported at startup too.
- An ORM often writes only at commit. If the commit happens after the `@ReadOnly` method has returned, the
  write is caught when the framework wraps the method in a generated subclass of your class (Spring's
  CGLIB proxies, Quarkus). It is not caught when the commit is made elsewhere, such as in a Dropwizard
  `@UnitOfWork` resource or behind a JDK interface proxy.
- Not seen inside libraries: JDBC called through a method reference or reflection, databases reached
  without JDBC (R2DBC, MongoDB), and the packages given with `allow=`, which are trusted to write.
- A `SELECT` that calls a database function which writes is not detected; enforce read-only in the
  database for that.
- A library's access to a source is blocked when the code runs, not reported at startup. A library
  that catches the exception can hide the block from you, though the access still does not happen.
- Directory reads and writes are told apart in Java's own LDAP client, in UnboundID and in Spring LDAP. With any
  other LDAP library, one of `DIRECTORY_READ` and `DIRECTORY_WRITE` is enough for both. The same goes for UnboundID's
  extended operations, except its password change, which counts as a write.
- Broker clients that are not in the table above count as `NETWORK`, and only where they open or use a
  connection on the calling thread. Broker administration other than Kafka's, and Kafka Streams, are not
  checked as messaging.
- Kafka's producer, consumer and admin client are checked however they are called. For RabbitMQ and JMS, a send
  or receive made through a method reference, such as `producer::send`, is found by the startup check in your
  classes, but is not blocked at run time, and one made by reflection is not found at all.
- Looking up a host name is not seen, nor is starting another program.
- Not seen: a library doing its I/O on its own long-lived threads, through native code, or through
  UDP or asynchronous socket channels; and file operations that only read metadata or change
  attributes through `java.nio.file`.
- Which JDK work is "its own" is a fixed list (`JdkAccess.JDK_OWN_WORK`). It may need extending if
  an innocent JDK call is blocked.
- GET requests are recognised for `HttpHandler` classes only, not for handlers written as lambdas.
- A callback that runs on a thread the read-only code did not start, such as a `CompletableFuture`
  completed elsewhere, is not covered.
- The agent changes JDK classes in the running JVM: `ForkJoinTask`, `FutureTask` and
  `ThreadPoolExecutor` for threads, and for access `File` and the classes of file streams, the file system
  provider, sockets and the LDAP client. They are internal, so on a JDK where they differ the agent stops at
  startup with an error. A task passed to `ThreadPoolExecutor.execute` from read-only code is wrapped, so
  `remove(task)` will not find it.
- Classes must be on the class path, be named in the manifest of a jar on it, or be in an executable jar of
  Spring Boot. Classes that a server loads from elsewhere, such as a deployed war, are not scanned.

## Build and test

With JDK 25, on Linux, macOS or in Git Bash on Windows:

```bash
./build.sh
```

In PowerShell:

```powershell
javac --release 25 -encoding UTF-8 -d out\main (Get-ChildItem src -Recurse -Filter *.java).FullName
jar --create --file permission-guard.jar --manifest manifest.txt -C out\main .
javac --release 25 -encoding UTF-8 -cp permission-guard.jar -d out\test (Get-ChildItem test -Recurse -Filter *.java).FullName
java -cp "permission-guard.jar;out\test" permissionguard.StaticTest
java "-javaagent:permission-guard.jar=fixture.runtime;database=fixture.driver" -cp "permission-guard.jar;out\test" permissionguard.RuntimeTest
java "-javaagent:permission-guard.jar=fixture.application;database=fixture.driver" -cp "permission-guard.jar;out\test" fixture.application.App (New-TemporaryFile)
```

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md), and [SECURITY.md](SECURITY.md) for reporting a vulnerability.

## Licence

[Apache License 2.0](LICENSE)
