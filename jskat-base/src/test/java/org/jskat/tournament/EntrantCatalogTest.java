package org.jskat.tournament;

import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import org.jskat.ai.ml.AbstractMLPlayer;
import org.jskat.ai.ml.InferencePolicy;
import org.jskat.ai.ml.MLPlayer;
import org.jskat.ai.ml.ModelManager;
import org.jskat.ai.ml.ONNXModelWrapper;
import org.jskat.data.GameContract;
import org.jskat.util.Card;
import org.jskat.util.CardList;
import org.jskat.util.GameType;
import org.jskat.util.Player;
import org.jskat.ai.ml.ResolvedModelSet;
import org.jskat.ai.rnd.AIPlayerRND;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

class EntrantCatalogTest {
    private final EntrantIdentity baseline = new EntrantIdentity("test", "1", "default");

    @Test
    void renamedAndReorderedVariantsResolveInSavedOrderWithIndependentPlayers() {
        var saved = List.of(baseline, new EntrantIdentity("test", "1", "fast"),
                new EntrantIdentity("test", "2", "default"));
        var catalog = new EntrantCatalog(saved.reversed().stream()
                .map(identity -> new Entrant(identity, "Renamed", AIPlayerRND::new)).toList());

        assertThat(catalog.verify(saved)).isEmpty();
        var resolved = catalog.resolve(saved);
        assertThat(resolved).extracting(Entrant::identity).containsExactlyElementsOf(saved);
        var factory = resolved.getFirst().factory();
        assertThat(factory.get()).isNotSameAs(factory.get());
    }

    @Test
    void reportsDuplicateAndEveryMissingVersionOrConfigurationTogether() {
        var catalog = new EntrantCatalog(List.of(new Entrant(baseline, "Test", AIPlayerRND::new)));
        var problems = catalog.verify(List.of(baseline, baseline, new EntrantIdentity("test", "old", "default"),
                new EntrantIdentity("test", "1", "retired")));

        assertThat(problems).hasSize(3);
        assertThat(String.join("\n", problems)).contains("Duplicate", "old", "retired");
    }

    @Test
    void verifiesActualFilesAgainstSavedChecksums(@TempDir Path directory) throws IOException {
        var artifacts = new HashMap<String, Path>();
        for (String name : ModelManager.REQUIRED_MODEL_FILES) {
            artifacts.put(name, Files.writeString(directory.resolve(name), "abc"));
        }
        var models = ResolvedModelSet.of("1.4.0", artifacts);
        var catalog = EntrantCatalog.standard(models);
        var pro = catalog.entries().stream().map(Entrant::identity)
                .filter(id -> id.aiId().equals("ml-pro")).findFirst().orElseThrow();

        assertThat(pro.modelRelease()).isEqualTo("1.4.0");
        assertThat(pro.checksums()).containsEntry("bidding_transformer.onnx",
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        Files.delete(models.biddingTransformer());
        Files.writeString(models.cardPlayTransformer(), "def");
        assertThat(String.join("\n", catalog.verify(List.of(pro))))
                .contains("bidding_transformer.onnx", "card_play_transformer.onnx");
    }

    @Test
    void proRejectsBrokenBiddingTransformerEvenWhenDenseLoads(@TempDir Path directory) throws IOException {
        var models = incompatibleModels(directory);
        Files.writeString(models.biddingTransformer(), "broken");
        var catalog = EntrantCatalog.standard(models);
        var selected = catalog.entries().stream().map(Entrant::identity).toList();

        assertThat(catalog.verify(selected)).singleElement().asString().contains("ml-pro", "bidding_transformer");
    }

    @Test
    void tournamentPlayersRejectInferenceFallbacksButOrdinaryBiddingStillWorks(@TempDir Path directory)
            throws IOException {
        var models = incompatibleModels(directory);
        var cards = new CardList(List.of(Card.values()).subList(0, 10));
        for (var entry : EntrantCatalog.standard(models).entries()) {
            if (entry.identity().modelRelease() == null) continue;
            try (var player = (AbstractMLPlayer) entry.factory().get()) {
                player.newGame(Player.FOREHAND);
                player.takeCards(cards);
                assertThatIllegalStateException().isThrownBy(() -> player.bidMore(18))
                        .withMessageContaining("Bidding").withRootCauseInstanceOf(OrtException.class);
                assertThatIllegalStateException().isThrownBy(player::announceGame)
                        .withMessageContaining("Game").withRootCauseInstanceOf(OrtException.class);
                player.startGame(Player.FOREHAND, new GameContract(GameType.GRAND));
                player.newTrick(1, Player.FOREHAND);
                assertThatIllegalStateException().isThrownBy(player::playCard)
                        .withMessageContaining("Card play").withRootCauseInstanceOf(OrtException.class);
            }
        }
        try (var ordinary = new MLPlayer(models)) {
            ordinary.newGame(Player.FOREHAND);
            ordinary.takeCards(cards);
            assertThat(ordinary.bidMore(18)).isEqualTo(18);
        }
    }

    @Test
    void freshPlayersBorrowLiveSessionsOnlyFromTheirOwnWorker(@TempDir Path directory) throws Exception {
        var models = incompatibleModels(directory);
        class BiddingModel extends ONNXModelWrapper {
            BiddingModel() throws IOException, OrtException {
                super(models.biddingDense().toString(), ModelType.BIDDING_DENSE);
            }
            OrtSession loadedSession() { return session; }
        }
        Callable<OrtSession> createSeats = () -> {
            try (var first = new MLPlayer(models, InferencePolicy.REQUIRE_MODEL);
                 var second = new MLPlayer(models, InferencePolicy.REQUIRE_MODEL);
                 var probe = new BiddingModel()) {
                assertThat(first).isNotSameAs(second);
                return probe.loadedSession();
            }
        };
        OrtSession firstSession;
        OrtSession otherSession;
        try (var sessions = new TournamentModelSessions();
             var firstWorker = Executors.newSingleThreadExecutor(sessions);
             var otherWorker = Executors.newSingleThreadExecutor(sessions)) {
            firstSession = firstWorker.submit(createSeats).get();
            otherSession = otherWorker.submit(createSeats).get();
            assertThat(otherSession).isNotSameAs(firstSession);
            Files.delete(models.biddingDense());
            assertThat(firstWorker.submit(createSeats).get()).isSameAs(firstSession);
            assertThat(firstSession.getInputInfo()).isNotEmpty();
        }
        assertThatIllegalStateException().isThrownBy(firstSession::getInputInfo);
        assertThatIllegalStateException().isThrownBy(otherSession::getInputInfo);
    }

    private static ResolvedModelSet incompatibleModels(Path directory) throws IOException {
        // Minimal ONNX graph with one float input, Identity node and one float output.
        var graph = java.util.HexFormat.of().parseHex(
                "08083a370a100a017812017922084964656e746974791201675a0f0a0178120a0a08"
                        + "080112040a020801620f0a0179120a0a08080112040a0208014202100d");
        var artifacts = new HashMap<String, Path>();
        for (String name : ModelManager.REQUIRED_MODEL_FILES) {
            artifacts.put(name, Files.write(directory.resolve(name), graph));
        }
        return ResolvedModelSet.of("1.4.0", artifacts);
    }

    @Test
    void unavailableInstallationReportsInspectionAndEveryBrokenSavedFile(@TempDir Path store) throws IOException {
        var release = Files.createDirectories(store.resolve("releases/v1.4.0"));
        Files.writeString(store.resolve("active"), "v1.4.0");
        var models = incompatibleModels(release);
        var saved = EntrantCatalog.standard(models).entries().getLast().identity();
        Files.delete(models.biddingTransformer());
        Files.writeString(models.cardPlayTransformer(), "damaged");

        var catalog = EntrantCatalog.local(new ModelManager(store, null));
        assertThat(String.join("\n", catalog.verify(List.of(saved, baseline))))
                .contains("models.json", "bidding_transformer.onnx missing", "card_play_transformer.onnx SHA-256 mismatch",
                        "Unavailable entrant: test")
                .doesNotContain("game_eval_transformer.onnx");
    }

    @Test
    void reportsMissingReleaseWhenReopeningWithoutModels() {
        var pro = new EntrantIdentity("ml-pro", "1", "transformer", "1.4.0", java.util.Map.of("model", "sha"));
        assertThat(EntrantCatalog.standard(null).verify(List.of(pro))).singleElement().asString()
                .contains("ml-pro", "1.4.0");
    }

    @Test
    void rejectsMissingVersion() {
        org.assertj.core.api.Assertions.assertThatIllegalArgumentException()
                .isThrownBy(() -> new EntrantIdentity("test", " ", "default"));
    }
}
