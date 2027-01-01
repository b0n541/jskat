package org.jskat.gui.javafx.tournament

import javafx.application.Platform
import org.jskat.tournament.TournamentSnapshot
import java.util.concurrent.atomic.AtomicReference

/** One stream per run. Only the coordinator publishes, only JavaFX ticks and closes. */
internal class TournamentUpdates(private val display: (TournamentSnapshot) -> Unit) {
    private data class Update(val sequence: Long, val snapshot: TournamentSnapshot)

    private val pending = AtomicReference<Update>()
    private var previous: TournamentSnapshot? = null
    private var sequence = 0L
    private var displayed = 0L

    fun publish(snapshot: TournamentSnapshot) {
        val update = Update(++sequence, snapshot)
        val last = previous
        previous = snapshot
        if (last == null || last.state() != snapshot.state() || last.problems() != snapshot.problems()) {
            pending.set(null)
            Platform.runLater { deliver(update) }
        } else {
            pending.set(update)
        }
    }

    fun tick() {
        pending.getAndSet(null)?.let(::deliver)
    }

    private fun deliver(update: Update) {
        if (update.sequence <= displayed) return
        displayed = update.sequence
        display(update.snapshot)
    }

    fun close() {
        displayed = Long.MAX_VALUE
        pending.set(null)
    }
}
