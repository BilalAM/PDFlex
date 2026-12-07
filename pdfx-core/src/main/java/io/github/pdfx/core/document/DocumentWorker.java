package io.github.pdfx.core.document;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A single thread that owns all access to one PDFBox document.
 *
 * <p>PDFBox objects ({@code PDDocument}, {@code PDPage}, {@code PDFRenderer}) are not thread-safe, so
 * every read, render, edit and save of a document is funnelled through its worker. Jobs are run by
 * priority (lower value first), FIFO within the same priority. A job may carry a "still wanted"
 * predicate that is checked right before it runs, which lets the UI cancel stale render requests
 * cheaply.
 */
public final class DocumentWorker implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(DocumentWorker.class);

    private final PriorityBlockingQueue<Job<?>> queue = new PriorityBlockingQueue<>();
    private final AtomicLong sequence = new AtomicLong();
    private final Thread thread;
    private volatile boolean closed;

    public DocumentWorker(String name) {
        this.thread = Thread.ofPlatform().name(name).daemon(true).unstarted(this::loop);
        this.thread.start();
    }

    public boolean isWorkerThread() {
        return Thread.currentThread() == thread;
    }

    /** Throws if the caller is not the worker thread. Use in code that touches PDFBox objects. */
    public void checkThread() {
        if (!isWorkerThread()) {
            throw new IllegalStateException("Must be called on document worker thread, was " + Thread.currentThread().getName());
        }
    }

    public <T> CompletableFuture<T> submit(int priority, Callable<T> task) {
        return submit(priority, task, null);
    }

    public <T> CompletableFuture<T> submit(int priority, Callable<T> task, BooleanSupplier stillWanted) {
        CompletableFuture<T> future = new CompletableFuture<>();
        if (closed) {
            future.completeExceptionally(new CancellationException("worker closed"));
            return future;
        }
        if (isWorkerThread()) {
            // Re-entrant call from a running job: run inline to avoid deadlocks.
            runJob(new Job<>(priority, sequence.getAndIncrement(), task, stillWanted, future));
            return future;
        }
        queue.add(new Job<>(priority, sequence.getAndIncrement(), task, stillWanted, future));
        return future;
    }

    /**
     * Stops the worker. Pending jobs are cancelled; {@code finalTask} (e.g. closing the document)
     * runs on the worker thread after the currently running job finished.
     */
    public CompletableFuture<Void> shutdown(Runnable finalTask) {
        CompletableFuture<Void> done = new CompletableFuture<>();
        if (closed) {
            done.complete(null);
            return done;
        }
        closed = true;
        List<Job<?>> pending = new ArrayList<>();
        queue.drainTo(pending);
        for (Job<?> job : pending) {
            job.future.completeExceptionally(new CancellationException("worker closed"));
        }
        queue.add(new Job<Void>(Integer.MIN_VALUE, -1, () -> {
            try {
                if (finalTask != null) {
                    finalTask.run();
                }
            } finally {
                done.complete(null);
            }
            throw new PoisonPill();
        }, null, new CompletableFuture<>()));
        return done;
    }

    @Override
    public void close() {
        shutdown(null);
    }

    private void loop() {
        while (true) {
            Job<?> job;
            try {
                job = queue.take();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (job.sequence == -1) {
                try {
                    job.task.call();
                } catch (PoisonPill ignored) {
                    // expected
                } catch (Exception e) {
                    LOG.warn("final task failed", e);
                }
                return;
            }
            runJob(job);
        }
    }

    private <T> void runJob(Job<T> job) {
        if (job.stillWanted != null && !job.stillWanted.getAsBoolean()) {
            job.future.completeExceptionally(new CancellationException("no longer wanted"));
            return;
        }
        try {
            job.future.complete(job.task.call());
        } catch (Throwable t) {
            if (!(t instanceof CancellationException)) {
                LOG.debug("job failed", t);
            }
            job.future.completeExceptionally(t);
        }
    }

    private static final class PoisonPill extends RuntimeException {
        PoisonPill() {
            super(null, null, false, false);
        }
    }

    private record Job<T>(int priority, long sequence, Callable<T> task, BooleanSupplier stillWanted,
                          CompletableFuture<T> future) implements Comparable<Job<?>> {
        @Override
        public int compareTo(Job<?> o) {
            int c = Integer.compare(priority, o.priority);
            return c != 0 ? c : Long.compare(sequence, o.sequence);
        }
    }
}
