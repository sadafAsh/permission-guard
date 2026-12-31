package fixture.runtime;

import fixture.library.FakeOrm;
import fixture.library.FakeServerLoader;
import org.slf4j.FakeAppender;
import permissionguard.ReadOnly;
import permissionguard.Source;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/** Reaches the database and files only through libraries, which the startup check does not follow. */
public class LibraryDao {
    protected final Connection connection;

    public LibraryDao(Connection connection) {
        this.connection = connection;
    }

    @ReadOnly
    public void prepare(String sql) throws SQLException {
        FakeOrm.prepare(connection, sql);
    }

    @ReadOnly
    public void prepareWithOptions(String sql) throws SQLException {
        FakeOrm.prepareWithOptions(connection, sql);
    }

    @ReadOnly
    public void executeUpdate(PreparedStatement statement, String sql) throws SQLException {
        FakeOrm.executeUpdate(statement, sql);
    }

    @ReadOnly
    public void executePrepared(PreparedStatement statement) throws SQLException {
        FakeOrm.executePrepared(statement);
    }

    @ReadOnly
    public void log() throws SQLException {
        FakeAppender.log(connection);
    }

    public void write(String sql) throws SQLException {
        FakeOrm.prepare(connection, sql);
    }

    @ReadOnly(sources = Source.DATABASE)
    public boolean loadClass(FakeServerLoader loader) {
        try {
            loader.loadClass("missing.Type");
            return false;
        } catch (ClassNotFoundException e) {
            return e.getMessage().contains("read");
        }
    }

    @ReadOnly(sources = Source.DATABASE)
    public int loaderFileSize(FakeServerLoader loader) throws IOException {
        return loader.size();
    }

    /** Remembers a change, as Hibernate does until the transaction ends. */
    @ReadOnly
    public void change() {
    }

    public void changeAndWrite() {
    }
}
