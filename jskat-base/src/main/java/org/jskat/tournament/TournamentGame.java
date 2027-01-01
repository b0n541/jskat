package org.jskat.tournament;

import com.google.common.eventbus.EventBus;
import org.jskat.control.SkatGame;
import org.jskat.player.JSkatPlayer;

import java.util.List;
import java.util.function.Supplier;

/** Standard ISPA, without Ramsch, forced Ramsch, Contra/Re, Bock or Revolution. */
public final class TournamentGame {
    public static final String PRESET_ID = "ispa";
    /** Increment for every rules or scoring change, including bug fixes. */
    public static final int PRESET_VERSION = 1;

    private TournamentGame() {}

    public static GameAttempt play(GameId id, Deal deal, List<? extends Supplier<? extends JSkatPlayer>> seats) {
        try (var forehand = new Seat(seats.get(0).get());
             var middlehand = new Seat(seats.get(1).get());
             var rearhand = new Seat(seats.get(2).get())) {
            var game = SkatGame.tournament(id.toString(), new EventBus(), forehand.player,
                    middlehand.player, rearhand.player);
            game.setCardDeck(deal.deck());
            var result = game.run();
            var declarer = game.getDeclarer();
            var outcome = new GameOutcome(declarer == null ? null : declarer.getOrder(), result.getGameValue());
            return new GameAttempt(id, outcome, null);
        } catch (Exception | LinkageError failure) {
            return new GameAttempt(id, null, failure);
        }
    }

    private record Seat(JSkatPlayer player) implements AutoCloseable {
        @Override
        public void close() throws Exception {
            if (player instanceof AutoCloseable resource) {
                resource.close();
            }
        }
    }
}
