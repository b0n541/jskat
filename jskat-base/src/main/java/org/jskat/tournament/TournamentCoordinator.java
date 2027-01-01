package org.jskat.tournament;

import org.jskat.util.Card;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.WRITE;

/** Blocking operations intended for use off the application thread. */
public final class TournamentCoordinator {
    private static final String RESULTS = "results.jsonl";
    private final Future<GameAttempt> pauseSignal = CompletableFuture.completedFuture(null);
    private final LinkedBlockingQueue<Future<GameAttempt>> events = new LinkedBlockingQueue<>();
    private boolean running;
    private volatile boolean pausing;
    private final List<TournamentPreset> presets;
    private final EntrantCatalog catalog;
    private final Supplier<Deal> generator;

    public TournamentCoordinator(EntrantCatalog catalog) {
        this(catalog, TournamentCoordinator::shuffle);
    }

    public TournamentCoordinator(EntrantCatalog catalog, Supplier<Deal> generator) {
        this(catalog, generator, List.of(TournamentPreset.STANDARD));
    }

    /** The first preset is the default for new tournaments only. */
    TournamentCoordinator(EntrantCatalog catalog, Supplier<Deal> generator, List<TournamentPreset> presets) {
        this.presets = List.copyOf(presets);
        this.catalog = catalog;
        this.generator = generator;
    }

    public TournamentSnapshot open(Path folder) throws IOException {
        var record = TournamentRecord.read(folder);
        try (var channel = FileChannel.open(folder.resolve(RESULTS), READ)) {
            return TournamentResults.read(record, channel).snapshot(0, false, compatibility(record));
        }
    }

    /** Stops new dispatch even when requested before setup finishes. */
    public synchronized void pause() {
        if (!pausing) {
            pausing = true;
            events.add(pauseSignal);
        }
    }

    private synchronized void begin() throws IOException {
        if (running) throw new IOException("Tournament coordinator already running");
        running = true;
    }

    private synchronized void reset() {
        running = false;
        pausing = false;
        events.clear();
    }

    public TournamentSnapshot resume(Path folder, int workers) throws IOException {
        return resume(folder, workers, snapshot -> {});
    }

    public TournamentSnapshot resume(Path folder, int workers, Consumer<TournamentSnapshot> progress) throws IOException {
        begin();
        try (var channel = FileChannel.open(folder.resolve(RESULTS), READ, WRITE);
             var lock = channel.tryLock()) {
            if (lock == null) throw new IOException("Tournament already locked: " + folder);
            var record = TournamentRecord.read(folder);
            TournamentWorkload.preview(record.entrants(), record.dealCount(), workers);
            var problems = compatibility(record);
            if (!problems.isEmpty()) throw new IllegalArgumentException(String.join("\n", problems));
            var results = TournamentResults.read(record, channel);
            var snapshot = results.snapshot();
            TournamentWorkload.checkResumeSpace(folder, snapshot.totalGames() - snapshot.savedGames());
            channel.truncate(channel.position());
            return play(record, results, catalog.resolve(record.entrants()), workers, channel, progress);
        } catch (OverlappingFileLockException conflict) {
            throw new IOException("Tournament already locked: " + folder, conflict);
        } finally {
            reset();
        }
    }

    public TournamentSnapshot start(Path folder, List<EntrantIdentity> selection, int deals, int workers)
            throws IOException {
        return start(folder, selection, deals, workers, snapshot -> {});
    }

    /** Publishes immutable snapshots on the coordinating thread. */
    public TournamentSnapshot start(Path folder, List<EntrantIdentity> selection, int deals, int workers,
                                    Consumer<TournamentSnapshot> progress) throws IOException {
        begin();
        try {
            return create(folder, selection, deals, workers, progress);
        } finally {
            reset();
        }
    }

    private TournamentSnapshot create(Path folder, List<EntrantIdentity> selection, int deals, int workers,
                                     Consumer<TournamentSnapshot> progress) throws IOException {
        var ids = List.copyOf(selection);
        var workload = TournamentWorkload.preview(ids, deals, workers);
        verify(ids);
        workload.checkStartSpace(folder);
        Files.createDirectories(folder);
        try (var files = Files.list(folder)) {
            if (files.findAny().isPresent()) {
                throw new IOException("Choose a fresh tournament directory: " + folder);
            }
        }
        try (var channel = FileChannel.open(folder.resolve(RESULTS), CREATE_NEW, WRITE);
             var lock = channel.tryLock()) {
            if (lock == null) throw new IOException("Tournament already locked: " + folder);
            verify(ids);
            workload.checkStartSpace(folder);
            var entrants = catalog.resolve(ids);
            var record = TournamentRecord.create(folder, ids, deals, workers, generator, presets.getFirst());
            return play(record, new TournamentResults(record), entrants, workers, channel, progress);
        } catch (OverlappingFileLockException conflict) {
            throw new IOException("Tournament already locked: " + folder, conflict);
        }
    }

    private TournamentSnapshot play(TournamentRecord record, TournamentResults results, List<Entrant> entrants,
                                    int workers, FileChannel channel, Consumer<TournamentSnapshot> progress) throws IOException {
        var runner = presets.stream().filter(preset -> preset.matches(record)).findFirst().orElseThrow().runner();
        try (var pool = Executors.newFixedThreadPool(workers)) {
            var completed = new ExecutorCompletionService<GameAttempt>(pool, events);
            var problems = new ArrayList<String>();
            var next = GameId.FIRST;
            int active = 0;
            while (true) {
                while (active < workers && next.deal() <= record.dealCount()) {
                    var id = next;
                    synchronized (this) {
                        if (pausing) break;
                        if (!results.saved(id)) {
                            var deal = record.deals().get(id.deal());
                            completed.submit(() -> runner.play(id, deal, entrants));
                            active++;
                        }
                    }
                    next = id.next(entrants.size());
                }
                var snapshot = results.snapshot(active, pausing, problems);
                progress.accept(snapshot);
                if (active == 0) return snapshot;
                var event = completed.take();
                if (event == pauseSignal) continue;
                var attempt = event.get();
                active--;
                if (attempt.failure() != null) {
                    problems.add("Failed game " + attempt.id() + ": " + attempt.failure()
                            + ". Fix the cause and resume.");
                    pause();
                } else {
                    results.append(channel, attempt.id(), attempt.outcome());
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Tournament interrupted", interrupted);
        } catch (ExecutionException failed) {
            throw new IOException("Tournament worker failed", failed.getCause());
        }
    }

    private List<String> compatibility(TournamentRecord record) {
        var problems = new ArrayList<>(catalog.verify(record.entrants()));
        if (presets.stream().noneMatch(preset -> preset.matches(record))) {
            problems.add("Unsupported preset " + record.presetId() + " version " + record.presetVersion());
        }
        if (!problems.isEmpty()) {
            problems.add("Restore the original entrants, models and rules or start a new tournament.");
        }
        return problems;
    }

    private void verify(List<EntrantIdentity> ids) {
        var problems = catalog.verify(ids);
        if (!problems.isEmpty()) throw new IllegalArgumentException(String.join("\n", problems));
    }

    private static Deal shuffle() {
        var deck = new ArrayList<>(List.of(Card.values()));
        Collections.shuffle(deck);
        return new Deal(deck.subList(0, 10), deck.subList(10, 20), deck.subList(20, 30), deck.subList(30, 32));
    }
}
