package org.jskat.gui.javafx.tournament

import javafx.scene.chart.LineChart
import javafx.scene.chart.NumberAxis
import org.jskat.tournament.EntrantIdentity
import org.jskat.tournament.TournamentSnapshot
import org.jskat.tournament.TournamentSnapshot.EloSample
import kotlin.math.ceil

internal class EloChart(private val playerLabel: (EntrantIdentity) -> String) : LineChart<Number, Number>(
    NumberAxis(0.0, 1.0, 1.0).apply {
        label = "Completed comparisons"
        isMinorTickVisible = false
    },
    NumberAxis().apply {
        label = "Elo rating"
        isForceZeroInRange = false
    }
) {
    private var firstSample: EloSample? = null
    private var plottedSamples = 0
    private var plottedComparisons = -1
    private var hasLivePoint = false

    init {
        id = "eloChart"
        title = "Elo progression"
        animated = false
        createSymbols = false
        prefHeight = 340.0
    }

    fun render(snapshot: TournamentSnapshot) {
        val history = snapshot.eloHistory()
        val initial = history.firstOrNull() ?: return
        val completed = snapshot.ratedComparisons()
        if (firstSample !== initial) {
            firstSample = initial
            plottedSamples = 0
            plottedComparisons = -1
            hasLivePoint = false
            data.setAll(snapshot.standings().map { standing ->
                Series<Number, Number>().apply { name = playerLabel(standing.entrant()) }
            })
        }
        if (completed == plottedComparisons) return
        createSymbols = completed == 0

        val newSamples = history.subList(plottedSamples, history.size)
        val needsLivePoint = completed > history.last().completedComparisons()
        data.forEachIndexed { index, series ->
            if (hasLivePoint) series.data.removeLast()
            series.data.addAll(newSamples.map { Data(it.completedComparisons(), it.ratings()[index]) })
            if (needsLivePoint) series.data.add(Data(completed, snapshot.standings()[index].rating()))
        }
        plottedSamples = history.size
        plottedComparisons = completed
        hasLivePoint = needsLivePoint

        val upper = completed.coerceAtLeast(1).toDouble()
        (xAxis as NumberAxis).apply {
            upperBound = upper
            tickUnit = ceil(upper / 8)
        }
    }
}
