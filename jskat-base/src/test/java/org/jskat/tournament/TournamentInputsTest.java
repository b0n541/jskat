package org.jskat.tournament;

import static org.assertj.core.api.Assertions.*;

import org.jskat.ai.ml.ModelAsset;
import org.jskat.ai.ml.ModelReleaseManifest;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;

class TournamentInputsTest {
    @TempDir Path dir;

    TournamentCompetitor competitor(
            String id, PlayerImplementation implementation, ModelSource source) {
        return new TournamentCompetitor(
                UUID.fromString(id), implementation.id() + id, implementation, source);
    }

    TournamentConfiguration config(List<TournamentCompetitor> roster) {
        return new TournamentConfiguration(
                1,
                "standard-skat-v1",
                Optional.of(1L),
                1,
                new ConfiguredPath("out", dir.resolve("out")),
                roster,
                dir.resolve("config.json"),
                "{}");
    }

    @Test
    void modelFreeRosterDoesNotNeedModelStore() {
        var roster =
                List.of(
                        competitor(
                                "00000000-0000-4000-8000-000000000001",
                                PlayerImplementation.RANDOM,
                                null),
                        competitor(
                                "00000000-0000-4000-8000-000000000002",
                                PlayerImplementation.ALGORITHMIC,
                                null));
        var result =
                new DefaultTournamentInputResolver(dir.resolve("absent-store"))
                        .prepare(
                                config(roster),
                                1,
                                new TournamentBuildIdentity("a".repeat(40), Optional.empty()),
                                dir.resolve("snapshots"),
                                CancellationToken.NONE);
        assertThat(result.valid()).isTrue();
        assertThat(result.value().competitors()).hasSize(2);
        assertThat(dir.resolve("snapshots")).doesNotExist();
    }

    @Test
    void aggregatesIndependentRosterFailuresWithoutCreatingSnapshots() {
        var roster =
                List.of(
                        competitor(
                                "00000000-0000-4000-8000-000000000001",
                                PlayerImplementation.ML,
                                new ModelSource.Active()),
                        competitor(
                                "00000000-0000-4000-8000-000000000002",
                                PlayerImplementation.ML_PRO,
                                new ModelSource.Installed("missing")));
        var result =
                new DefaultTournamentInputResolver(dir.resolve("absent-store"))
                        .prepare(
                                config(roster),
                                1,
                                new TournamentBuildIdentity("a".repeat(40), Optional.empty()),
                                dir.resolve("snapshots"),
                                CancellationToken.NONE);
        assertThat(result.valid()).isFalse();
        assertThat(result.issues())
                .extracting(ValidationIssue::path)
                .containsExactly("/competitors/0", "/competitors/1");
        assertThat(dir.resolve("snapshots")).doesNotExist();
    }

    @Test
    void snapshotsSurviveSourceRemovalAndRejectRetainedTampering() throws Exception {
        Path installed = Path.of(System.getProperty("user.home"), ".jskat/models/releases/v1.4.0");
        Assumptions.assumeTrue(
                Files.exists(installed.resolve("models.json")),
                "Local ONNX integration fixture not installed");
        Path development = dir.resolve("development");
        Files.createDirectory(development);
        try (var files = Files.list(installed)) {
            for (var file : files.toList())
                if (Files.isRegularFile(file))
                    Files.copy(file, development.resolve(file.getFileName()));
        }
        var manifest =
                ModelReleaseManifest.parse(
                        Files.readString(development.resolve("models.json")));
        Files.writeString(
                development.resolve("models.json"),
                new ModelReleaseManifest(
                                "local-workbench", manifest.baseUrl(), manifest.assets())
                        .sourceJson());
        var roster =
                List.of(
                        competitor(
                                "00000000-0000-4000-8000-000000000001",
                                PlayerImplementation.ML_PRO,
                                new ModelSource.Development(
                                        new ConfiguredPath("development", development))),
                        competitor(
                                "00000000-0000-4000-8000-000000000002",
                                PlayerImplementation.RANDOM,
                                null));
        var resolver = new DefaultTournamentInputResolver(dir.resolve("absent"));
        var preflight =
                new TournamentService(resolver)
                        .preflightNew(config(roster), CancellationToken.NONE);
        assertThat(preflight.competitors()).hasSize(2);
        assertThat(preflight.competitors().getFirst().releaseLabel()).isEqualTo("local-workbench");
        assertThat(preflight.competitors().getFirst().fingerprint()).matches("[0-9a-f]{64}");
        assertThat(dir.resolve("out")).doesNotExist();
        assertThat(dir.resolve("snapshots")).doesNotExist();
        var result =
                resolver.prepare(
                        config(roster),
                        1,
                        new TournamentBuildIdentity("a".repeat(40), Optional.empty()),
                        dir.resolve("snapshots"),
                        CancellationToken.NONE);
        assertThat(result.issues()).isEmpty();
        assertThat(result.valid()).isTrue();
        assertThat(result.value().competitors().getFirst().fingerprint())
                .isEqualTo(preflight.competitors().getFirst().fingerprint());
        assertThat(result.value().competitors().getFirst().releaseLabel())
                .isEqualTo("local-workbench");
        try (var files = Files.list(development)) {
            for (var file : files.toList()) Files.delete(file);
        }
        Files.delete(development);
        assertThat(resolver.verify(result.value(), CancellationToken.NONE).valid()).isTrue();
        var snapshot = result.value().competitors().getFirst().snapshot();
        Files.write(snapshot.resolve("bidding_dense.onnx"), new byte[] {1});
        assertThat(resolver.verify(result.value(), CancellationToken.NONE).issues())
                .extracting(ValidationIssue::message)
                .anyMatch(m -> m.contains("size"));
    }

    @Test
    void sourcePreflightDoesNotCreateOutputOrSnapshots() {
        var roster =
                List.of(
                        competitor(
                                "00000000-0000-4000-8000-000000000001",
                                PlayerImplementation.ML,
                                new ModelSource.Active()),
                        competitor(
                                "00000000-0000-4000-8000-000000000002",
                                PlayerImplementation.ML_PRO,
                                new ModelSource.Installed("missing")));
        var result =
                new DefaultTournamentInputResolver(dir.resolve("absent-store"))
                        .validate(config(roster), CancellationToken.NONE);
        assertThat(result.valid()).isFalse();
        assertThat(result.issues()).hasSize(2);
        assertThat(dir.resolve("out")).doesNotExist();
        assertThat(dir.resolve("absent-store")).doesNotExist();
    }

    @Test
    void activeAndInstalledAliasesRejectDuplicateEffectiveCompetitors() throws Exception {
        Path store = Path.of(System.getProperty("user.home"), ".jskat/models");
        Assumptions.assumeTrue(
                Files.exists(store.resolve("active")),
                "Local model integration fixture not installed");
        String active = Files.readString(store.resolve("active")).strip();
        var roster =
                List.of(
                        competitor(
                                "00000000-0000-4000-8000-000000000001",
                                PlayerImplementation.ML,
                                new ModelSource.Active()),
                        competitor(
                                "00000000-0000-4000-8000-000000000002",
                                PlayerImplementation.ML,
                                new ModelSource.Installed(active.replaceFirst("^v", ""))));
        var result =
                new DefaultTournamentInputResolver(store)
                        .validate(config(roster), CancellationToken.NONE);
        assertThat(result.issues())
                .extracting(ValidationIssue::code)
                .containsExactly("duplicate-inputs");
        assertThat(Files.readString(store.resolve("active")).strip())
                .isEqualTo(active);
        assertThat(dir.resolve("out")).doesNotExist();
    }

    @Test
    void discoveryChecksOnlyTheSelectedImplementationsSignatures() throws Exception {
        Path installed = Path.of(System.getProperty("user.home"), ".jskat/models/releases/v1.4.0");
        Assumptions.assumeTrue(
                Files.exists(installed.resolve("models.json")),
                "Local ONNX integration fixture not installed");
        Path store = dir.resolve("discovery-store");
        Path release = store.resolve("releases/local");
        Files.createDirectories(release);
        try (var files = Files.list(installed)) {
            for (var file : files.toList())
                if (Files.isRegularFile(file))
                    Files.copy(file, release.resolve(file.getFileName()));
        }
        var original = ModelReleaseManifest.parse(
                Files.readString(release.resolve("models.json")));
        var replacement = original.asset("game_eval_dense.onnx");
        Files.copy(release.resolve("game_eval_dense.onnx"),
                release.resolve("bidding_transformer.onnx"), StandardCopyOption.REPLACE_EXISTING);
        var assets = original.assets().stream().map(a -> a.name().equals("bidding_transformer.onnx")
                ? new ModelAsset(a.name(), replacement.sizeBytes(), replacement.sha256()) : a).toList();
        Files.writeString(release.resolve("models.json"),
                new ModelReleaseManifest("local", original.baseUrl(), assets).sourceJson());
        Files.writeString(store.resolve("active"), "local");
        var resolver = new DefaultTournamentInputResolver(store);
        assertThat(resolver.discover(PlayerImplementation.ML)).hasSize(1);
        assertThat(resolver.discover(PlayerImplementation.ML).getFirst().issues()).isEmpty();
        assertThat(resolver.discover(PlayerImplementation.ML_PRO).getFirst().issues()).isNotEmpty();
        assertThat(resolver.candidate(new ModelSource.Active()).issues()).isNotEmpty();
        Files.delete(release.resolve("bidding_transformer.onnx.data"));
        assertThat(resolver.discover(PlayerImplementation.ML).getFirst().issues()).isNotEmpty();
    }

    @Test
    void hashValidArtifactsWithWrongTensorSignatureAreRejected() throws Exception {
        Path installed = Path.of(System.getProperty("user.home"), ".jskat/models/releases/v1.4.0");
        Assumptions.assumeTrue(
                Files.exists(installed.resolve("models.json")),
                "Local ONNX integration fixture not installed");
        Path development = dir.resolve("development");
        Files.createDirectory(development);
        try (var files = Files.list(installed)) {
            for (var file : files.toList())
                if (Files.isRegularFile(file))
                    Files.copy(file, development.resolve(file.getFileName()));
        }
        var original =
                ModelReleaseManifest.parse(
                        Files.readString(installed.resolve("models.json")));
        var replacement = original.asset("game_eval_dense.onnx");
        Files.copy(
                development.resolve("game_eval_dense.onnx"),
                development.resolve("bidding_dense.onnx"),
                StandardCopyOption.REPLACE_EXISTING);
        var inventory =
                original.assets().stream()
                        .map(
                                a ->
                                        a.name().equals("bidding_dense.onnx")
                                                ? new ModelAsset(
                                                        a.name(),
                                                        replacement.sizeBytes(),
                                                        replacement.sha256())
                                                : a)
                        .toList();
        Files.writeString(
                development.resolve("models.json"),
                new ModelReleaseManifest(
                                "different-label", original.baseUrl(), inventory)
                        .sourceJson());
        var roster =
                List.of(
                        competitor(
                                "00000000-0000-4000-8000-000000000001",
                                PlayerImplementation.ML,
                                new ModelSource.Development(
                                        new ConfiguredPath("development", development))),
                        competitor(
                                "00000000-0000-4000-8000-000000000002",
                                PlayerImplementation.RANDOM,
                                null));
        var result =
                new DefaultTournamentInputResolver(dir.resolve("absent"))
                        .validate(config(roster), CancellationToken.NONE);
        assertThat(result.issues()).hasSize(1);
        assertThat(result.issues().getFirst().message()).contains("incompatible");
        assertThat(dir.resolve("out")).doesNotExist();
    }
}
