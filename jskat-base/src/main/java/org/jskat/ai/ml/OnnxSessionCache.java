package org.jskat.ai.ml;

import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/** Owns model sessions for reuse across tournament workers. Close after all borrowers finish. */
public final class OnnxSessionCache implements AutoCloseable {
    private static final ScopedValue<OnnxSessionCache> CURRENT = ScopedValue.newInstance();
    private final Map<Path, OrtSession> sessions = new HashMap<>();
    final Cache<CardSetEvaluatorWrapper.Evaluation, Float> cardSetPredictions =
            CacheBuilder.newBuilder().maximumSize(32_768).build();
    final Cache<TransformerModelWrapper.Evaluation, float[]> cardPlayPredictions =
            CacheBuilder.newBuilder().maximumSize(8_192).build();

    public void run(Runnable task) {
        ScopedValue.where(CURRENT, this).run(task);
    }

    public <T, E extends Throwable> T call(ScopedValue.CallableOp<T, E> task) throws E {
        return ScopedValue.where(CURRENT, this).call(task);
    }

    static OnnxSessionCache current() {
        return CURRENT.isBound() ? CURRENT.get() : null;
    }

    synchronized OrtSession session(OrtEnvironment env, Path path, String modelName)
            throws OrtException, IOException {
        var session = sessions.get(path);
        if (session == null) {
            session = AbstractONNXWrapper.load(env, path, modelName, true);
            sessions.put(path, session);
        }
        return session;
    }

    @Override
    public void close() {
        sessions.values().forEach(AbstractONNXWrapper::closeSession);
        sessions.clear();
        cardSetPredictions.invalidateAll();
        cardPlayPredictions.invalidateAll();
    }
}
