package fixture.sql.unsafe;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/** SQL that contains text from outside. Every method whose name starts with "bad" must be reported. */
public class Unsafe {

    record User(String name) {
    }

    interface Source {
        String text();
    }

    interface Runner {
        void run(String sql) throws SQLException;
    }

    static final class Text {
        private final String text;

        Text(String text) {
            this.text = text;
        }

        @Override
        public String toString() {
            return text;
        }
    }

    private Connection connection;
    private String injected;
    private String field;

    public void badConcatenation(String name) throws SQLException {
        connection.prepareStatement("SELECT * FROM t WHERE name = '" + name + "'");
    }

    public void badWholeStatement(String sql) throws SQLException {
        connection.createStatement().execute(sql);
    }

    public void badInWrite(String name) throws SQLException {
        connection.createStatement().executeUpdate("UPDATE t SET name = '" + name + "'");
    }

    public void badBuilder(String name) throws SQLException {
        StringBuilder sql = new StringBuilder("SELECT * FROM t WHERE name = '");
        sql.append(name).append('\'');
        connection.prepareStatement(sql.toString());
    }

    public void badBuilderInHelper(String name) throws SQLException {
        StringBuilder sql = new StringBuilder("SELECT * FROM t WHERE name = ");
        quote(sql, name);
        connection.prepareStatement(sql.toString());
    }

    private static void quote(StringBuilder sql, String name) {
        sql.append('\'').append(name).append('\'');
    }

    public void badFormat(String name) throws SQLException {
        connection.prepareStatement(String.format("SELECT * FROM t WHERE name = '%s'", name));
    }

    public void badFormatted(String name) throws SQLException {
        connection.prepareStatement("SELECT * FROM t WHERE name = '%s'".formatted(name));
    }

    public void badCharacter(String name) throws SQLException {
        StringBuilder sql = new StringBuilder();
        for (char c : name.toCharArray()) {
            sql.append(c);
        }
        connection.prepareStatement(sql.toString());
    }

    public void badArray(String name) throws SQLException {
        String[] parts = {"SELECT * FROM ", name};
        connection.prepareStatement(parts[0] + parts[1]);
    }

    public void badList(String name) throws SQLException {
        List<String> conditions = new ArrayList<>();
        conditions.add("a = ?");
        conditions.add("name = '" + name + "'");
        connection.prepareStatement("SELECT * FROM t WHERE " + String.join(" AND ", conditions));
    }

    public void badMap(String name) throws SQLException {
        Map<String, String> map = new HashMap<>();
        map.put("name", name);
        connection.prepareStatement("SELECT * FROM " + map.get("name"));
    }

    public void badStream(List<String> names) throws SQLException {
        connection.prepareStatement("SELECT * FROM t WHERE name IN (" + names.stream().map(n -> "'" + n + "'")
                .collect(Collectors.joining(", ")) + ")");
    }

    public void badMethodReference(List<String> names) throws SQLException {
        StringBuilder sql = new StringBuilder("SELECT ");
        names.forEach(sql::append);
        connection.prepareStatement(sql.toString());
    }

    public void badLambda(String name) throws SQLException {
        Function<String, String> build = value -> "SELECT * FROM t WHERE name = '" + value + "'";
        connection.prepareStatement(build.apply(name));
    }

    public void badSupplier(String name) throws SQLException {
        Supplier<String> build = () -> "SELECT * FROM t WHERE name = '" + name + "'";
        connection.prepareStatement(build.get());
    }

    public void badLambdaChain(String name) throws SQLException {
        Function<String, String> quote = value -> "'" + value + "'";
        connection.prepareStatement(quote.andThen(value -> "SELECT " + value).apply(name));
    }

    public void badStoredLambda(String name) throws SQLException {
        List<Function<String, String>> all = List.of(value -> "SELECT " + value);
        connection.prepareStatement(all.get(0).apply(name));
    }

    public void badIdentity(List<String> names) throws SQLException {
        connection.prepareStatement(names.stream().map(Function.identity()).collect(Collectors.joining()));
    }

    public void badTrimmed(List<String> names) throws SQLException {
        connection.prepareStatement(names.stream().map(String::trim).collect(Collectors.joining()));
    }

    public void badBranch(String name) throws SQLException {
        connection.prepareStatement(name == null ? "SELECT 1" : name);
    }

    public void badLoop(String name) throws SQLException {
        String sql = "SELECT ";
        String next = "a";
        for (int i = 0; i < 2; i++) {
            sql += next;
            next = name;
        }
        connection.prepareStatement(sql);
    }

    public void setField(String name) {
        field = name;
    }

    public void badField() throws SQLException {
        connection.prepareStatement("SELECT " + field);
    }

    public void badUnsetField() throws SQLException {
        connection.prepareStatement("SELECT " + injected);
    }

    public void badRecord(User user) throws SQLException {
        connection.prepareStatement("SELECT " + user.name());
    }

    public User create(String name) {
        return new User(name);
    }

    public void badToString(String name) throws SQLException {
        connection.prepareStatement("SELECT " + new Text(name));
    }

    public void badObject(String name) throws SQLException {
        Object text = new Text(name);
        connection.prepareStatement(String.valueOf(text));
    }

    public void badSource(Source source) throws SQLException {
        connection.prepareStatement(source.text());
    }

    public void badThroughHelper(String name) throws SQLException {
        connection.prepareStatement("SELECT * FROM t WHERE name = " + quoted(name));
        connection.prepareStatement("SELECT * FROM " + quoted("t"));
    }

    private static String quoted(String text) {
        return "'" + text + "'";
    }

    @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
    @interface GetMapping {
    }

    /** Called by a framework, as well as with a constant. */
    @GetMapping
    public void badEntryPoint(String name) throws SQLException {
        connection.prepareStatement("SELECT " + name);
    }

    public void callsEntryPoint() throws SQLException {
        badEntryPoint("id");
    }

    public void badEnvironment() throws SQLException {
        connection.prepareStatement("SELECT " + System.getenv("X"));
    }

    public void badFile() throws SQLException, IOException {
        connection.prepareStatement(Files.readString(Path.of("x.sql")));
    }

    public void badException() throws SQLException {
        try {
            connection.commit();
        } catch (SQLException e) {
            connection.prepareStatement("INSERT INTO log VALUES ('" + e.getMessage() + "')");
        }
    }

    public void badSinkReference(String name) throws SQLException {
        Runner runner = connection::prepareStatement;
        runner.run(name);
    }

    public void badSharedOne(String name) throws SQLException {
        shared("SELECT " + name);
    }

    public void badSharedTwo(String name) throws SQLException {
        shared("SELECT x" + name);
        shared("SELECT 1");
    }

    private ResultSet shared(String sql) throws SQLException {
        return connection.createStatement().executeQuery(sql);
    }
}
