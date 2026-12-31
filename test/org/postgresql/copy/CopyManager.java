package org.postgresql.copy;

/** Stands for the PostgreSQL driver's class of the same name. */
public class CopyManager {

    public int copied;

    public void copyIn(String sql) {
        copied++;
    }

    public void copyOut(String sql) {
    }
}
