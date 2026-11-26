package com.store.traveltools;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

// For concurrency tests: runs some work in its own transaction on another thread, then keeps that transaction open
// - its locks held, its rows uncommitted - until commit(). A test can then start a second transaction, wait until
// the database reports it blocked by this one, and only then let this one commit. That forces the exact
// interleaving a race needs, instead of starting two threads together and hoping they overlap.
//
// The locks held are those the work's statements took. Changes Hibernate hasn't flushed yet are written at commit.
public final class HeldTransaction<T> implements AutoCloseable {

    private static final long TIMEOUT_SECONDS = 10;

    private final JdbcTemplate jdbcTemplate;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final CountDownLatch workDone = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final Future<T> outcome;
    private volatile RuntimeException failure;
    private volatile int backendPid;

    private HeldTransaction(PlatformTransactionManager transactionManager, JdbcTemplate jdbcTemplate,
            Supplier<T> work) {
        this.jdbcTemplate = jdbcTemplate;
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        outcome = executor.submit(() -> transaction.execute(status -> {
            T result;
            try {
                result = work.get();
                // The database session this transaction runs in, to recognize who it blocks.
                backendPid = jdbcTemplate.queryForObject("SELECT pg_backend_pid()", Integer.class);
            } catch (RuntimeException e) {
                failure = e;
                throw e;
            } finally {
                workDone.countDown();
            }
            awaitRelease();
            return result;
        }));
    }

    // Returns once the work has run; its transaction is still open.
    public static <T> HeldTransaction<T> start(PlatformTransactionManager transactionManager,
            JdbcTemplate jdbcTemplate, Supplier<T> work) throws InterruptedException {
        HeldTransaction<T> held = new HeldTransaction<>(transactionManager, jdbcTemplate, work);
        if (!held.workDone.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            held.close();
            throw new AssertionError("The held transaction's work did not finish in time.");
        }
        if (held.failure != null) {
            held.close();
            throw held.failure;
        }
        return held;
    }

    // Waits (bounded) until Postgres reports another transaction waiting for a lock this one holds - a locked row,
    // or a uniquely indexed value this one has inserted but not yet committed.
    public void awaitAnotherTransactionBlocked() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        while (!Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE ? = ANY (pg_blocking_pids(pid)))",
                Boolean.class, backendPid))) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("No other transaction was blocked by the held transaction.");
            }
            Thread.sleep(10);
        }
    }

    // Commits and returns the work's result.
    public T commit() throws Exception {
        release.countDown();
        return outcome.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    // Rolls back if commit() wasn't called (the waiting thread is interrupted).
    @Override
    public void close() throws InterruptedException {
        executor.shutdownNow();
        executor.awaitTermination(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    private void awaitRelease() {
        try {
            if (!release.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                throw new IllegalStateException("The held transaction was never released; rolling back.");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("The held transaction was interrupted; rolling back.", e);
        }
    }
}
