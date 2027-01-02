package org.jskat.ai.ml;

import ai.onnxruntime.OrtSession;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/** Owns model sessions for reuse within a caller-defined, single-threaded scope. */
public final class OnnxSessionCache implements AutoCloseable {
    private static final ScopedValue<OnnxSessionCache> CURRENT = ScopedValue.newInstance();
    private final Map<Path, OrtSession> sessions = new HashMap<>();

    public void run(Runnable task) {
        ScopedValue.where(CURRENT, this).run(task);
    }

    static Map<Path, OrtSession> currentSessions() {
        return CURRENT.isBound() ? CURRENT.get().sessions : null;
    }

    @Override
    public void close() {
        sessions.values().forEach(AbstractONNXWrapper::closeSession);
        sessions.clear();
    }
}
