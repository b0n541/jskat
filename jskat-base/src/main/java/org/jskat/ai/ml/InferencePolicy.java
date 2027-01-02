package org.jskat.ai.ml;

/** Whether an ML player may substitute a fallback decision when model inference fails. */
public enum InferencePolicy {
    ALLOW_FALLBACK, REQUIRE_MODEL;

    void rejectFallback(String reason, Exception cause) {
        if (this == REQUIRE_MODEL) throw new IllegalStateException(reason, cause);
    }
}
