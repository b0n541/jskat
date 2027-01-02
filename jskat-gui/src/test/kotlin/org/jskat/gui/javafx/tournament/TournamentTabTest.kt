package org.jskat.gui.javafx.tournament

import com.google.common.eventbus.EventBus
import javafx.scene.control.*
import javafx.event.Event
import javafx.scene.Scene
import javafx.stage.Modality
import javafx.stage.Stage
import javafx.stage.Window
import javafx.stage.WindowEvent
import org.jskat.JSkatExit
import org.jskat.control.command.general.ExitCommand
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.io.TempDir
import java.util.concurrent.TimeUnit
import java.util.concurrent.CountDownLatch
import org.jskat.tournament.*
import org.jskat.tournament.TournamentSnapshot.State.*
import org.jskat.ai.rnd.AIPlayerRND
import javafx.application.Platform
import org.assertj.core.api.Assertions.assertThat
import org.jskat.data.DesktopSavePathResolver
import org.jskat.data.JSkatOptions
import org.jskat.gui.javafx.JavaFxTestSupport
import org.jskat.gui.javafx.onFxThread
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

class TournamentTabTest {
    companion object {
        @BeforeAll
        @JvmStatic
        fun setup() {
            JSkatOptions.instance(DesktopSavePathResolver())
            JavaFxTestSupport.initializeToolkit()
        }
    }

    @Test
    fun `menu returns to the same tournament`() {
        onFxThread {
            val other = Tab("Other")
            val tabs = TabPane(other)
            val menu = TournamentTab.menuItem(tabs)
            menu.fire()
            val tournament = tabs.selectionModel.selectedItem
            assertThat(tournament.text).isEqualTo("AI Tournament")
            tabs.selectionModel.select(other)
            menu.fire()
            assertThat(tabs.tabs).hasSize(2)
            assertThat(tabs.selectionModel.selectedItem).isSameAs(tournament)
        }
    }

    private inline fun <reified T> Tab.control(id: String) = (content as ScrollPane).content.lookup("#$id") as T

    private fun savedFolder(parent: Path): Path = Files.list(parent).use { it.toList().single() }

    @Test
    fun `new previews workload and prevents invalid schedules`(@TempDir parent: Path) {
        val tab = onFxThread { TournamentTab { EntrantCatalog.standard(null) } }
        onFxThread { tab.newTournament(parent) }.get(10, TimeUnit.SECONDS)
        Files.list(parent).use { assertThat(it.toList()).isEmpty() }
        onFxThread {
            assertThat(tab.control<Label>("location").text).isEqualTo("Target directory: $parent")
            val start = tab.control<Button>("start")
            tab.control<CheckBox>("entrant0").fire()
            assertThat(start.isDisabled).isTrue()
            tab.control<CheckBox>("entrant1").fire()
            val deals = tab.control<TextField>("deals")
            deals.text = "166667"
            assertThat(tab.control<Label>("preview").text).contains("1000002 games", "166667 comparisons", "MB including reserve", "Large")
            assertThat(start.isDisabled).isFalse()
            deals.text = "1666666"
            assertThat(tab.control<Label>("preview").text).contains("GB including reserve")
            deals.text = "1666667"
            assertThat(start.isDisabled).isTrue()
            deals.text = "1"
            tab.control<TextField>("workers").text = "0"
            assertThat(start.isDisabled).isTrue()
        }
    }

    @Test
    fun `inspect failed tournament then explicitly resume while using another tab`(@TempDir parent: Path) {
        fun choices(fail: Boolean) = EntrantCatalog(listOf("A", "B").map {
            Entrant(EntrantIdentity(it, "2", "test"), it) {
                check(!Platform.isFxApplicationThread())
                check(!fail) { "Player unavailable" }
                AIPlayerRND()
            }
        })
        val original = onFxThread { TournamentTab { choices(true) } }
        onFxThread { original.newTournament(parent) }.get(10, TimeUnit.SECONDS)
        original.startOneDeal(1).get(10, TimeUnit.SECONDS)
        val folder = savedFolder(parent)
        val timeSeparator = if (parent.fileSystem.separator == "\\") "-" else ":"
        assertThat(folder.fileName.toString())
            .matches("jskat-tournament-\\d{4}-\\d{2}-\\d{2}-\\d{2}$timeSeparator\\d{2}$timeSeparator\\d{2}")
        val location = "Target directory: $parent\nTournament: ${folder.fileName}"
        val tab = onFxThread {
            assertThat(original.control<Label>("location").text).isEqualTo(location)
            assertThat(original.control<Label>("problems").text).contains("Player unavailable")
            TournamentTab { choices(false) }
        }
        onFxThread { tab.openTournament(folder) }.get(10, TimeUnit.SECONDS)
        val completed = onFxThread {
            assertThat(tab.control<Label>("location").text).isEqualTo(location)
            val tabs = TabPane(tab, Tab("Other"))
            assertThat(tab.running).isNull()
            assertThat(tab.control<Label>("progress").text)
                .contains("0 / 6", "0 / 1", "deal 1", "A", "B", "seating 1", "Space required to resume: ${"%.1f".format(104.9)} MB")
            assertThat(tab.control<Label>("standingsStatus").text).isEqualTo("Provisional Elo")
            val standings = tab.control<TableView<TournamentSnapshot.Standing>>("standings")
            assertThat(standings.columns.map { it.text })
                .containsExactly("AI Player", "Elo Ranking", "Wins", "Draws", "Losses")
            assertThat(standings.columns.map { it.getCellData(0) })
                .containsExactly("A v2 (test)", "%.3f".format(1000.0), 0, 0, 0)
            val chart = tab.control<EloChart>("eloChart")
            assertThat(chart.xAxis.label).isEqualTo("Completed comparisons")
            assertThat(chart.yAxis.label).isEqualTo("Elo rating")
            assertThat(chart.data.map { it.name }).containsExactly("A v2 (test)", "B v2 (test)")
            assertThat(chart.data.map { it.data.single().yValue.toDouble() }).containsExactly(1000.0, 1000.0)
            tab.control<TextField>("workers").text = "2"
            tab.control<Button>("resume").fire()
            tabs.selectionModel.selectLast()
            tab.running!!
        }.get(15, TimeUnit.SECONDS)
        assertThat(completed.savedGames()).isEqualTo(6)
        val usedBytes = Files.size(folder.resolve("tournament.json")) + Files.size(folder.resolve("results.jsonl"))
        assertThat(completed.usedBytes()).isEqualTo(usedBytes)
        onFxThread {
            assertThat(tab.control<Label>("progress").text)
                .contains("6 / 6", "1 / 1", "Space used: ${TournamentWorkload.formatBytes(usedBytes)}")
                .doesNotContain("Space required to resume", "Elapsed", "games/s", "ETA")
            assertThat(tab.control<Label>("standingsStatus").text).isEqualTo("Final Elo")
            assertThat(tab.control<TableView<TournamentSnapshot.Standing>>("standings").items)
                .containsExactlyElementsOf(completed.standings().sortedByDescending { it.rating() })
            tab.control<EloChart>("eloChart").data.forEachIndexed { index, series ->
                assertThat(series.data.map { it.xValue.toInt() }).containsExactly(0, 1)
                assertThat(series.data.last().yValue.toDouble()).isEqualTo(completed.standings()[index].rating())
            }
            assertThat(tab.control<Button>("resume").isDisabled).isTrue()
            assertThat(tab.control<Button>("pause").isDisabled).isTrue()
        }
    }

    @Test
    fun `one routine refresh per tick with immediate transitions and failures and no stale deliveries`() {
        val shown = mutableListOf<TournamentSnapshot>()
        val updates = onFxThread { TournamentUpdates { shown.add(it) } }
        fun snapshot(saved: Int, state: TournamentSnapshot.State = RUNNING, problems: List<String> = emptyList()) =
            TournamentSnapshot(state, 2, saved, 6, 0, 1, GameId(1, 0, 1, saved + 1), emptyList(), problems)
        updates.publish(snapshot(0))
        onFxThread {
            assertThat(shown).containsExactly(snapshot(0))
            updates.publish(snapshot(1))
            updates.publish(snapshot(2))
            assertThat(shown).hasSize(1)
            updates.tick()
            updates.tick()
            assertThat(shown).containsExactly(snapshot(0), snapshot(2))
        }
        updates.publish(snapshot(3))
        updates.publish(snapshot(4, PAUSING))
        val failed = snapshot(4, PAUSING, listOf("Cannot save"))
        updates.publish(failed)
        onFxThread {
            assertThat(shown.takeLast(2)).containsExactly(snapshot(4, PAUSING), failed)
            updates.tick()
            updates.publish(snapshot(5, PAUSING, failed.problems()))
            updates.close()
            updates.tick()
            assertThat(shown).hasSize(4)
        }
    }

    @Test
    fun `tab close joins a pause and incompatible reopen lists all blockers`(@TempDir parent: Path) {
        val entered = CountDownLatch(1)
        val displayed = CountDownLatch(1)
        val release = CountDownLatch(1)
        val tab = onFxThread {
            TournamentTab(confirmClose = { true }) {
                blockingCatalog(entered, release)
            }
        }
        onFxThread { tab.newTournament(parent) }.get(10, TimeUnit.SECONDS)
        val tabs = onFxThread { TabPane(tab) }
        val run = onFxThread {
            tab.control<CheckBox>("entrant0").fire()
            tab.control<CheckBox>("entrant1").fire()
            tab.control<TextField>("deals").text = "1"
            tab.control<TextField>("workers").text = "1"
            tab.control<Label>("problems").textProperty().addListener { _, _, message ->
                if (message.isEmpty()) displayed.countDown()
            }
            tab.control<Button>("start").fire()
            tab.running!!
        }
        try {
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue()
            assertThat(displayed.await(10, TimeUnit.SECONDS)).isTrue()
            onFxThread {
                assertThat(tab.control<Label>("progress").text)
                    .containsSubsequence(
                        "RUNNING", "Active workers 1", "Rated comparisons 0 / 1", "Saved games 0 / 6",
                        "Elapsed time", "${"%.2f".format(0.0)} games/s", "ETA —"
                    )
                tab.control<Button>("pause").fire()
                assertThat(tab.isClosable).isTrue()
                Event.fireEvent(tab, Event(Tab.TAB_CLOSE_REQUEST_EVENT))
                assertThat(tabs.tabs).contains(tab)
                assertThat(tab.control<Label>("progress").isDisabled).isFalse()
                assertThat(tab.control<Button>("resume").isDisabled).isTrue()
            }
        } finally {
            release.countDown()
        }
        assertThat(run.get(10, TimeUnit.SECONDS).savedGames()).isEqualTo(1)
        onFxThread { assertThat(tabs.tabs).isEmpty() }
        val incompatible = onFxThread { TournamentTab { EntrantCatalog(emptyList()) } }
        onFxThread { incompatible.openTournament(savedFolder(parent)) }.get(10, TimeUnit.SECONDS)
        onFxThread {
            assertThat(incompatible.control<Label>("problems").text).contains("First", "Second", "Restore", "new tournament")
            assertThat(incompatible.control<Label>("progress").text)
                .contains("1 / 6", "Space required to resume: ${"%.1f".format(104.9)} MB")
            assertThat(incompatible.control<Button>("resume").isDisabled).isTrue()
        }
    }

    @Test
    fun `window close can be cancelled then waits for a durable pause`(@TempDir parent: Path) {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val catalog = blockingCatalog(entered, release)
        val tab = onFxThread { TournamentTab { catalog } }
        onFxThread { tab.newTournament(parent) }.get(10, TimeUnit.SECONDS)
        val run = tab.startOneDeal(1)
        var exits = 0
        try {
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue()
            onFxThread {
                Platform.setImplicitExit(false)
                val tabs = TabPane(tab)
                val stage = Stage().apply { scene = Scene(tabs) }
                JSkatExit(stage, tabs) { exits++ }
                stage.show()
                try {
                    closeWithConfirmation(stage, ButtonType.CANCEL.text)
                    assertThat(exits).isZero()
                    assertThat(tab.control<Button>("pause").isDisabled).isFalse()
                    closeWithConfirmation(stage, "Pause and close")
                    assertThat(exits).isZero()
                    assertThat(tab.control<Button>("pause").isDisabled).isTrue()
                } finally {
                    stage.hide()
                }
            }
        } finally {
            release.countDown()
        }
        run.get(10, TimeUnit.SECONDS)
        onFxThread { assertThat(exits).isOne() }
        assertThat(TournamentCoordinator(catalog).open(savedFolder(parent)).savedGames()).isOne()
    }

    private fun closeWithConfirmation(stage: Stage, buttonText: String) {
        var interaction: Result<Unit>? = null
        Platform.runLater {
            interaction = runCatching {
                val dialog = Window.getWindows().filterIsInstance<Stage>()
                    .single { it.scene?.root is DialogPane }
                try {
                    assertThat(dialog.owner).isSameAs(stage)
                    assertThat(dialog.modality).isEqualTo(Modality.APPLICATION_MODAL)
                    val pane = dialog.scene.root as DialogPane
                    val button = pane.buttonTypes.single { it.text == buttonText }
                    (pane.lookupButton(button) as Button).fire()
                } finally {
                    dialog.hide()
                }
            }
        }
        stage.fireEvent(WindowEvent(stage, WindowEvent.WINDOW_CLOSE_REQUEST))
        checkNotNull(interaction) { "Expected a tournament close confirmation" }.getOrThrow()
    }

    @Test
    fun `exit reveals a failed save while another game drains and keeps JSkat open`(@TempDir parent: Path) {
        val entered = CountDownLatch(2)
        val release = CountDownLatch(1)
        val held = java.util.concurrent.atomic.AtomicBoolean()
        val finish = CountDownLatch(1)
        val catalog = EntrantCatalog(listOf("A", "B").map {
            Entrant(EntrantIdentity(it, "1", "default"), it) {
                val first = held.compareAndSet(false, true)
                entered.countDown()
                check((if (first) release else finish).await(10, TimeUnit.SECONDS))
                AIPlayerRND()
            }
        })
        val tab = onFxThread {
            TournamentTab(confirmClose = { true }, coordinatorFactory = ::fullDiskCoordinator) { catalog }
        }
        onFxThread { tab.newTournament(parent) }.get(10, TimeUnit.SECONDS)
        val run = tab.startOneDeal(2)
        var exits = 0
        val error = CountDownLatch(1)
        val tabs = onFxThread { TabPane(Tab("Other"), tab) }
        try {
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue()
            val folder = savedFolder(parent)
            onFxThread {
                tab.control<Label>("problems").textProperty().addListener { _, _, message ->
                    if ("Disk full" in message) error.countDown()
                }
                val bus = EventBus()
                bus.register(JSkatExit(Stage(), tabs) { exits++ })
                bus.post(ExitCommand())
            }
            finish.countDown()
            assertThat(error.await(10, TimeUnit.SECONDS)).isTrue()
            onFxThread {
                assertThat(tabs.selectionModel.selectedItem).isSameAs(tab)
                assertThat(tab.control<Label>("problems").text).contains(folder.toString(), "Free up space", "resume")
                assertThat(tab.control<Label>("progress").text).contains("0 / 6", "Active workers 1")
            }
        } finally {
            finish.countDown()
            release.countDown()
        }
        run.get(10, TimeUnit.SECONDS)
        onFxThread {
            assertThat(exits).isZero()
            assertThat(tabs.tabs).contains(tab)
            assertThat(tab.control<Label>("progress").text).contains("Active workers 0")
        }
    }

    private fun blockingCatalog(entered: CountDownLatch, release: CountDownLatch) =
        EntrantCatalog(listOf("First", "Second").map {
            Entrant(EntrantIdentity(it, "1", "default"), it) {
                entered.countDown()
                check(release.await(10, TimeUnit.SECONDS))
                AIPlayerRND()
            }
        })

    private fun TournamentTab.startOneDeal(workers: Int) = onFxThread {
        control<CheckBox>("entrant0").fire()
        control<CheckBox>("entrant1").fire()
        control<TextField>("deals").text = "1"
        control<TextField>("workers").text = workers.toString()
        control<Button>("start").fire()
        running!!
    }
}
