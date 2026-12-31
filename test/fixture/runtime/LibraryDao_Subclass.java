package fixture.runtime;

import fixture.library.FakeOrm;

import java.sql.Connection;

/** Stands for a generated wrapper, which commits after the method it wraps has returned. */
public class LibraryDao_Subclass extends LibraryDao {

    public LibraryDao_Subclass(Connection connection) {
        super(connection);
    }

    @Override
    public void change() {
        super.change();
        commit();
    }

    @Override
    public void changeAndWrite() {
        super.changeAndWrite();
        commit();
    }

    private void commit() {
        try {
            FakeOrm.prepare(connection, "UPDATE t SET a = 1");
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
