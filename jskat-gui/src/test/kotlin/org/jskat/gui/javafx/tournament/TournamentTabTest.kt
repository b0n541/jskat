package org.jskat.gui.javafx.tournament

import javafx.scene.control.*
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

    @Test
    fun `new previews workload and prevents invalid schedules`(@TempDir parent: Path) {
        val tab = onFxThread { TournamentTab { EntrantCatalog.standard(null) } }
        val folder = onFxThread { tab.newTournament(parent) }.get(10, TimeUnit.SECONDS)
        assertThat(folder).isDirectory()
        assertThat(folder.parent).isEqualTo(parent)
        onFxThread {
            val start = tab.control<Button>("start")
            tab.control<CheckBox>("entrant0").fire()
            assertThat(start.isDisabled).isTrue()
            tab.control<CheckBox>("entrant1").fire()
            val deals = tab.control<TextField>("deals")
            deals.text = "166667"
            assertThat(tab.control<Label>("preview").text).contains("1000002 games", "166667 comparisons", "bytes", "Large")
            assertThat(start.isDisabled).isFalse()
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
        val folder = onFxThread { original.newTournament(parent) }.get(10, TimeUnit.SECONDS)
        onFxThread {
            original.control<CheckBox>("entrant0").fire()
            original.control<CheckBox>("entrant1").fire()
            original.control<TextField>("deals").text = "1"
            original.control<TextField>("workers").text = "1"
            original.control<Button>("start").fire()
            original.running!!
        }.get(10, TimeUnit.SECONDS)
        val tab = onFxThread {
            assertThat(original.control<Label>("problems").text).contains("Player unavailable")
            TournamentTab { choices(false) }
        }
        onFxThread { tab.openTournament(folder) }.get(10, TimeUnit.SECONDS)
        val completed = onFxThread {
            val tabs = TabPane(tab, Tab("Other"))
            assertThat(tab.running).isNull()
            assertThat(tab.control<Label>("progress").text).contains("0 / 6", "0 / 1", "deal 1", "A", "B", "seating 1")
            assertThat(tab.control<Label>("standings").text).contains("Provisional", "A v2 (test)")
            tab.control<TextField>("workers").text = "2"
            tab.control<Button>("resume").fire()
            tabs.selectionModel.selectLast()
            tab.running!!
        }.get(15, TimeUnit.SECONDS)
        assertThat(completed.savedGames()).isEqualTo(6)
        onFxThread {
            assertThat(tab.control<Label>("progress").text).contains("6 / 6", "1 / 1")
            assertThat(tab.control<Label>("standings").text).contains("Final")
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
    fun `pause drains an active game and incompatible reopen lists all blockers`(@TempDir parent: Path) {
        val entered = CountDownLatch(1)
        val displayed = CountDownLatch(1)
        val release = CountDownLatch(1)
        val tab = onFxThread {
            TournamentTab {
                EntrantCatalog(listOf("First", "Second").map {
                    Entrant(EntrantIdentity(it, "1", "default"), it) {
                        entered.countDown()
                        check(release.await(10, TimeUnit.SECONDS))
                        AIPlayerRND()
                    }
                })
            }
        }
        val folder = onFxThread { tab.newTournament(parent) }.get(10, TimeUnit.SECONDS)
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
                tab.control<Button>("pause").fire()
                assertThat(tab.control<Label>("progress").isDisabled).isFalse()
                assertThat(tab.control<Button>("resume").isDisabled).isTrue()
            }
        } finally {
            release.countDown()
        }
        assertThat(run.get(10, TimeUnit.SECONDS).savedGames()).isEqualTo(1)
        val incompatible = onFxThread { TournamentTab { EntrantCatalog(emptyList()) } }
        onFxThread { incompatible.openTournament(folder) }.get(10, TimeUnit.SECONDS)
        onFxThread {
            assertThat(incompatible.control<Label>("problems").text).contains("First", "Second", "Restore", "new tournament")
            assertThat(incompatible.control<Label>("progress").text).contains("1 / 6")
            assertThat(incompatible.control<Button>("resume").isDisabled).isTrue()
        }
    }
}
