package org.jskat.tournament

import org.jskat.util.Card
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

internal fun fullDiskCoordinator(catalog: EntrantCatalog): TournamentCoordinator {
    val cards = Card.entries
    val deal = Deal(cards.take(10), cards.subList(10, 20), cards.subList(20, 30), cards.takeLast(2))
    val disk = object : ResultsFile.Disk() {
        override fun append(channel: FileChannel, bytes: ByteBuffer) {
            throw IOException("Disk full")
        }
    }
    return TournamentCoordinator(catalog, { deal }, listOf(TournamentPreset.STANDARD), disk)
}
