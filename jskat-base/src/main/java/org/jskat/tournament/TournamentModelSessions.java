package org.jskat.tournament;

import org.jskat.ai.ml.OnnxSessionCache;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/** One session per model file per tournament worker. Close after its executor terminates. */
final class TournamentModelSessions implements ThreadFactory, AutoCloseable {
    private final ThreadFactory threads = Executors.defaultThreadFactory();
    private final ConcurrentLinkedQueue<OnnxSessionCache> workers = new ConcurrentLinkedQueue<>();

    @Override
    public Thread newThread(Runnable worker) {
        var sessions = new OnnxSessionCache();
        workers.add(sessions);
        return threads.newThread(() -> sessions.run(worker));
    }

    @Override
    public void close() {
        for (var sessions : workers) {
            sessions.close();
        }
        workers.clear();
    }
}
