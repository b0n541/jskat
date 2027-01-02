package org.jskat.tournament;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.jskat.util.Card;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.AbstractCollection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import static java.nio.file.StandardOpenOption.CREATE_NEW;

record TournamentRecord(int formatVersion, String presetId, int presetVersion, List<EntrantIdentity> entrants,
                        int dealCount, int workers, PackedDeals deals) {
    static final JsonMapper JSON = JsonMapper.builder()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .enable(DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .build();
    private static final int FORMAT = 1;
    private static final String FILE_NAME = "tournament.json";

    TournamentRecord {
        entrants = List.copyOf(entrants);
        if (formatVersion != FORMAT || deals.size() != dealCount) {
            throw new IllegalArgumentException("Invalid tournament format or deal count");
        }
        TournamentWorkload.preview(entrants, dealCount, workers);
    }

    static TournamentRecord create(Path folder, List<EntrantIdentity> ids, int count, int workers,
                                   Supplier<Deal> generator, TournamentPreset preset) throws IOException {
        var deals = new PackedDeals();
        for (int i = 1; i <= count; i++) {
            deals.add(new NumberedDeal(i, generator.get()));
        }
        var record = new TournamentRecord(FORMAT, preset.id(), preset.version(),
                ids, count, workers, deals);
        try (var output = Files.newOutputStream(folder.resolve(FILE_NAME), CREATE_NEW)) {
            JSON.writeValue(output, record);
        }
        return record;
    }

    static TournamentRecord read(Path folder) throws IOException {
        try (var input = Files.newInputStream(folder.resolve(FILE_NAME))) {
            return JSON.readValue(input, TournamentRecord.class);
        }
    }

    static long size(Path folder) throws IOException {
        return Files.size(folder.resolve(FILE_NAME));
    }

    record NumberedDeal(int number, Deal cards) {}

    /** Jackson streams one numbered deal at a time through this collection.
     * Only the in-memory representation uses ordinals. Disk stores card names. */
    static final class PackedDeals extends AbstractCollection<NumberedDeal> {
        private static final Card[] CARDS = Card.values();
        private static final int CHUNK = 4096;
        private final List<byte[]> chunks = new ArrayList<>();
        private int size;

        @Override public int size() {
            return size;
        }

        @Override public boolean add(NumberedDeal next) {
            if (next.number() != size + 1 || size >= TournamentWorkload.MAX_GAMES / Comparison.SEATING_COUNT) {
                throw new IllegalArgumentException("Invalid deal number " + next.number());
            }
            if (size % CHUNK == 0) {
                chunks.add(new byte[CHUNK * 32]);
            }
            var deal = next.cards();
            int offset = size % CHUNK * 32;
            var packed = chunks.getLast();
            for (var hand : List.of(deal.forehand(), deal.middlehand(), deal.rearhand(), deal.skat())) {
                for (var card : hand) {
                    packed[offset++] = (byte) card.ordinal();
                }
            }
            size++;
            return true;
        }

        Deal get(int number) {
            int index = number - 1;
            var packed = chunks.get(index / CHUNK);
            int offset = index % CHUNK * 32;
            var cards = new Card[32];
            for (int i = 0; i < cards.length; i++) {
                cards[i] = CARDS[packed[offset + i]];
            }
            var deck = Arrays.asList(cards);
            return Deal.fromDeck(deck);
        }

        @Override public Iterator<NumberedDeal> iterator() {
            return IntStream.rangeClosed(1, size).mapToObj(i -> new NumberedDeal(i, get(i))).iterator();
        }
    }
}
