package org.jskat.tournament;

import org.jskat.ai.ml.OnnxSessionCache;

import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * One CPU session per model file for the run, including entrant verification.
 * ONNX Runtime supports concurrent inference on a CPU session.
 */
final class TournamentModelSessions implements ThreadFactory, AutoCloseable {
    private final ThreadFactory threads = Executors.defaultThreadFactory();
    private final OnnxSessionCache sessions = new OnnxSessionCache();

    <T, E extends Throwable> T call(ScopedValue.CallableOp<T, E> task) throws E {
        return sessions.call(task);
    }

    @Override
    public Thread newThread(Runnable worker) {
        return threads.newThread(() -> sessions.run(worker));
    }

    @Override
    public void close() {
        sessions.close();
    }
}
