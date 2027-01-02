package org.jskat.tournament;

import org.jskat.ai.ml.InferencePolicy;
import org.jskat.ai.ml.MLPlayer;
import org.jskat.ai.ml.MLPlayerPro;
import org.jskat.ai.ml.ModelManager;
import org.jskat.ai.ml.ModelUnavailable;
import org.jskat.ai.ml.ResolvedModelSet;
import org.jskat.ai.newalgorithm.AlgorithmAI;
import org.jskat.ai.rnd.AIPlayerRND;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Ordered choices for setup. Saved identities always determine playing order. */
public final class EntrantCatalog {
    private final List<Entrant> entries;
    private final ResolvedModelSet models;
    private final LocalFailure failure;

    private record LocalFailure(ModelManager manager, ModelUnavailable reason) {}

    private final Map<EntrantIdentity, Entrant> byIdentity;

    public EntrantCatalog(List<Entrant> entries) {
        this(entries, null, null);
    }

    private EntrantCatalog(List<Entrant> entries, ResolvedModelSet models, LocalFailure failure) {
        this.failure = failure;
        this.models = models;
        this.entries = List.copyOf(entries);
        byIdentity = entries.stream().collect(Collectors.toUnmodifiableMap(Entrant::identity, Function.identity()));
    }

    public List<Entrant> entries() {
        return entries;
    }

    public List<String> verify(List<EntrantIdentity> saved) {
        var problems = new ArrayList<String>();
        var seen = new HashSet<EntrantIdentity>();
        for (var id : saved) {
            if (!seen.add(id)) {
                problems.add("Duplicate entrant: " + id.aiId());
                continue;
            }
            if (id.modelRelease() != null && (models == null || !models.version().equals(id.modelRelease()))) {
                problems.add(id.aiId() + " " + id.implementationVersion() + " (" + id.configurationId()
                        + ") requires model release " + id.modelRelease()
                        + (failure == null ? "" : ": " + failure.reason().message()));
                if (failure != null) verifyArtifacts(id, problems);
                continue;
            }
            int before = problems.size();
            if (!byIdentity.containsKey(id)) {
                problems.add("Unavailable entrant: " + id.aiId() + " " + id.implementationVersion()
                        + " (" + id.configurationId() + ")");
            }
            if (id.modelRelease() != null) {
                verifyArtifacts(id, problems);
                if (problems.size() == before) {
                    try (var player = (AutoCloseable) byIdentity.get(id).factory().get()) {
                        // Construction loads every required ONNX session.
                    } catch (Exception | LinkageError e) {
                        problems.add(id.aiId() + ": " + e.getMessage());
                    }
                }
            }
        }
        return problems;
    }

    /** Resolve an already verified selection without reloading models. */
    public List<Entrant> resolve(List<EntrantIdentity> saved) {
        if (new HashSet<>(saved).size() != saved.size() || !byIdentity.keySet().containsAll(saved)) {
            throw new IllegalArgumentException("Invalid entrant selection");
        }
        return saved.stream().map(byIdentity::get).toList();
    }

    public static EntrantCatalog standard() {
        return local(new ModelManager());
    }

    static EntrantCatalog local(ModelManager manager) {
        var inspection = manager.inspectLocalAvailability();
        return standard(inspection.resolvedModelSet(), inspection.isAvailable() ? null
                : new LocalFailure(manager, inspection.unavailable()));
    }

    public static EntrantCatalog standard(ResolvedModelSet models) {
        return standard(models, null);
    }

    private static EntrantCatalog standard(ResolvedModelSet models, LocalFailure failure) {
        var entries = new ArrayList<Entrant>();
        entries.add(new Entrant(new EntrantIdentity("random", "1", "default"), "Random", AIPlayerRND::new));
        entries.add(new Entrant(new EntrantIdentity("algorithm", "1", "default"), "Algorithm", AlgorithmAI::new));
        if (models != null) {
            entries.add(new Entrant(mlIdentity(models, false), "ML Player", () -> new MLPlayer(models, InferencePolicy.REQUIRE_MODEL)));
            entries.add(new Entrant(mlIdentity(models, true), "ML Player Pro", () -> new MLPlayerPro(models, InferencePolicy.REQUIRE_MODEL)));
        }
        return new EntrantCatalog(entries, models, failure);
    }

    private static EntrantIdentity mlIdentity(ResolvedModelSet models, boolean pro) {
        var checksums = new HashMap<String, String>();
        for (String file : ModelManager.REQUIRED_MODEL_FILES) {
            if (pro ? file.startsWith("game_eval_dense") : file.startsWith("game_eval_transformer")
                    || file.startsWith("bidding_transformer")) {
                continue;
            }
            checksums.put(file, models.checksums().containsKey(file)
                    ? models.checksums().get(file) : checksum(models::path, file));
        }
        return new EntrantIdentity(pro ? "ml-pro" : "ml", "1", pro ? "transformer" : "dense",
                models.version(), checksums);
    }

    private static String checksum(Function<String, Path> paths, String file) {
        try {
            return ModelManager.sha256(paths.apply(file));
        } catch (IOException | IllegalArgumentException e) {
            return "";
        }
    }

    private void verifyArtifacts(EntrantIdentity id, List<String> problems) {
        Function<String, Path> paths = failure == null ? models::path
                : name -> failure.manager().localArtifact(id.modelRelease(), name);
        id.checksums().forEach((file, expected) -> {
            String actual = checksum(paths, file);
            if (actual.isEmpty() || !actual.equalsIgnoreCase(expected)) {
                problems.add(id.aiId() + ": " + file + (actual.isEmpty() ? " missing or unreadable" : " SHA-256 mismatch"));
            }
        });
    }
}
