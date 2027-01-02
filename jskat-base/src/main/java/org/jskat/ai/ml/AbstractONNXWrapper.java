package org.jskat.ai.ml;

import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Base class for ONNX model wrappers providing common model loading and lifecycle management.
 */
public abstract class AbstractONNXWrapper implements AutoCloseable {

    private static final Logger logger = LoggerFactory.getLogger(AbstractONNXWrapper.class);

    /**
     * ONNX runtime environment shared by the loaded session.
     */
    protected final OrtEnvironment env;
    /**
     * Loaded model inference session.
     */
    protected final OrtSession session;
    private final boolean ownsSession;

    /**
     * Loads an ONNX model from the given path.
     *
     * @param modelPath Path to the .onnx model file
     * @param modelName Human-readable model name for logging
     * @throws OrtException If model loading fails
     * @throws IOException  If file cannot be read
     */
    protected AbstractONNXWrapper(String modelPath, String modelName) throws OrtException, IOException {
        this.env = OrtEnvironment.getEnvironment();

        Path path = Path.of(modelPath).toAbsolutePath().normalize();
        var cache = OnnxSessionCache.current();
        ownsSession = cache == null;
        session = ownsSession ? load(env, path, modelName, false) : cache.session(env, path, modelName);
    }

    static OrtSession load(OrtEnvironment env, Path path, String modelName, boolean tournament)
            throws OrtException, IOException {
        if (!Files.exists(path)) {
            throw new IOException(String.format(
                    "%s model not found: %s\n" +
                    "  Absolute path tried: %s\n" +
                    "  Current working directory: %s",
                    modelName, path,
                    path.toAbsolutePath(),
                    System.getProperty("user.dir")));
        }

        logger.info("Loading {} from {}", modelName, path);
        try (var options = new OrtSession.SessionOptions()) {
            if (tournament) {
                // Tournament workers already provide parallelism across games.
                options.setIntraOpNumThreads(1);
                options.setInterOpNumThreads(1);
            }
            var loaded = env.createSession(path.toString(), options);
            logger.info("{} loaded successfully", modelName);
            return loaded;
        }
    }

    @Override
    public void close() {
        if (ownsSession) closeSession(session);
    }

    static void closeSession(OrtSession session) {
        try {
            session.close();
        } catch (OrtException e) {
            logger.error("Error closing ONNX session", e);
        }
    }
}
