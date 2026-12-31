package fixture.runtime;

import permissionguard.ReadOnly;
import permissionguard.PermissionViolationException;

import java.sql.SQLException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

/** Tries a write on threads started from @ReadOnly methods. Each method tells whether it was blocked. */
public class Tasks {

    private final Dao dao;

    public Tasks(Dao dao) {
        this.dao = dao;
    }

    /** Tries a write on the calling thread. */
    public boolean blocked(String sql) {
        try {
            dao.run(sql);
            return false;
        } catch (PermissionViolationException e) {
            return true;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    @ReadOnly
    public boolean submit(ExecutorService executor, String sql) throws Exception {
        return executor.submit(() -> blocked(sql)).get();
    }

    @ReadOnly
    public boolean execute(Executor executor, String sql) throws Exception {
        CompletableFuture<Boolean> result = new CompletableFuture<>();
        executor.execute(() -> result.complete(blocked(sql)));
        return result.get();
    }

    @ReadOnly
    public boolean schedule(ScheduledExecutorService executor, String sql) throws Exception {
        return executor.schedule(() -> blocked(sql), 1, TimeUnit.MILLISECONDS).get();
    }

    @ReadOnly
    public boolean completableFuture(String sql) {
        return CompletableFuture.supplyAsync(() -> blocked(sql)).thenApplyAsync(first -> first && blocked(sql)).join();
    }

    @ReadOnly
    public boolean completableFuture(Executor executor, String sql) {
        return CompletableFuture.supplyAsync(() -> blocked(sql), executor).join();
    }

    @ReadOnly
    public boolean newThread(String sql) throws Exception {
        CompletableFuture<Boolean> result = new CompletableFuture<>();
        new Thread(() -> result.complete(blocked(sql))).start();
        return result.get();
    }

    @ReadOnly
    public boolean virtualThread(String sql) throws Exception {
        CompletableFuture<Boolean> result = new CompletableFuture<>();
        Thread.ofVirtual().start(() -> result.complete(blocked(sql)));
        return result.get();
    }

    @ReadOnly
    public boolean forkJoinWorker(String sql) throws Exception {
        return ForkJoinPool.commonPool().submit(() -> blocked(sql)).get();
    }

    /** Returns how many of the stream's elements were not blocked. */
    @ReadOnly
    public long parallelStream(int size, String sql) {
        return unblockedInParallelStream(size, sql);
    }

    public long unblockedInParallelStream(int size, String sql) {
        return IntStream.range(0, size).parallel().filter(i -> !blocked(sql)).count();
    }
}
