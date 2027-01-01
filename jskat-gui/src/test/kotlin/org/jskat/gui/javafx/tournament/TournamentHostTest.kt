package org.jskat.gui.javafx.tournament

import org.jskat.DesktopSavePathResolver
import org.jskat.data.JSkatOptions
import org.jskat.gui.javafx.JavaFxTestSupport
import org.jskat.gui.javafx.JSkatMenuFactory
import org.jskat.gui.javafx.onFxThread
import javafx.scene.control.TabPane
import org.jskat.tournament.CancellationToken
import org.jskat.tournament.DurableTournamentRunStore
import org.jskat.tournament.TournamentConfiguration
import org.jskat.tournament.TournamentConfigurationReader
import org.jskat.tournament.TournamentInvocation
import org.jskat.tournament.TournamentProgress
import org.jskat.tournament.TournamentService
import org.jskat.tournament.TournamentSessionOptions
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.Optional
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class TournamentHostTest {
    @Test fun `inspection resume keeps shared run context when another inspection closes and monitoring reopens`() {
        JavaFxTestSupport.initializeToolkit()
        val entered = CountDownLatch(1)
        val cleanup = CountDownLatch(1)
        val ready = CountDownLatch(1)
        val cancellation = AtomicReference<CancellationToken>()
        val file = Path.of("/tmp/retained/config.json")
        val requested = TournamentConfigurationReader().read(
            """{"schemaVersion":1,"ruleset":"standard-skat-v1","epochs":1,"output":"out","competitors":[{"id":"6edcf945-5b86-49a7-a6e2-2e5e85475da2","name":"Retained first","implementation":"random"},{"id":"f234c44a-617c-4bb1-8d7b-c17fa9f2e742","name":"Retained second","implementation":"algorithmic"}]}""", file).value()
        val backend = object : TournamentBackend() {
            override fun open(directory: Path) = TournamentService.OpenedRun(
                DurableTournamentRunStore.Inspection(directory, Optional.of(UUID.randomUUID()), Optional.of(requested), emptyList()), Optional.empty(), emptyList())
            override fun audit(directory: Path) = "history"
            override fun run(configuration: TournamentConfiguration, invocation: TournamentInvocation,
                options: TournamentSessionOptions, token: CancellationToken,
                observer: TournamentProgress.Observer): TournamentService.RunResult {
                assertEquals(requested, configuration)
                assertEquals(TournamentInvocation.Action.RESUME, invocation.action())
                cancellation.set(token); entered.countDown(); assertTrue(cleanup.await(10, TimeUnit.SECONDS))
                return TournamentService.RunResult(TournamentService.Disposition.CANCELLED,
                    configuration.output().absolute(), Optional.empty(), Optional.empty(), Optional.empty(), emptyList(), emptyList())
            }
        }
        lateinit var host: TournamentTabHost
        lateinit var tabs: TabPane
        lateinit var owner: TournamentController
        onFxThread {
            tabs = TabPane(); owner = TournamentController()
            host = TournamentTabHost(tabs, owner, { true }, backend = backend)
            host.openInspection(requested.output().absolute())
            val panel = tabs.tabs[0].content as TournamentPanel
            panel.status.textProperty().addListener { _, _, text -> if (text.startsWith("Read-only")) ready.countDown() }
        }
        assertTrue(ready.await(10, TimeUnit.SECONDS))
        onFxThread { (tabs.tabs[0].content as TournamentPanel).resumeWithRecovery { true } }
        assertTrue(entered.await(10, TimeUnit.SECONDS))
        onFxThread {
            host.openInspection(requested.output().absolute())
            host.close(tabs.tabs[1])
            assertFalse(cancellation.get().isCancellationRequested)
            host.close(tabs.tabs[0])
            assertTrue(cancellation.get().isCancellationRequested)
            assertTrue(owner.active)
            host.openMonitor()
            val monitor = tabs.tabs[0].content as TournamentPanel
            assertEquals("Retained first", monitor.editor.rows[0].name.text)
            assertEquals(file, monitor.editor.configurationFile)
            assertTrue(monitor.editor.isDisable)
            assertFalse(owner.execute { _, _ -> fail("Second invocation") })
            host.close(tabs.tabs[0])
        }
        cleanup.countDown()
    }

    @Test fun `ordinary menu hides tournament and developer action reattaches one monitor`() {
        JSkatOptions.instance(DesktopSavePathResolver())
        JavaFxTestSupport.initializeToolkit()
        onFxThread {
            val ordinary = JSkatMenuFactory.build(false) { fail("Ordinary mode must not expose entry") }
            assertTrue(ordinary.menus.flatMap { it.items }.none { it.id == "tournament-menu" })
            val tabs = TabPane()
            val host = TournamentTabHost(tabs, TournamentController(), { true })
            val developer = JSkatMenuFactory.build(true) { host.openMonitor() }
            val entry = developer.menus.flatMap { it.items }.single { it.id == "tournament-menu" }
            entry.fire(); entry.fire()
            assertEquals(1, tabs.tabs.size)
            val panel = tabs.tabs[0].content
            host.close(tabs.tabs[0])
            assertTrue(tabs.tabs.isEmpty())
            entry.fire()
            assertSame(panel, tabs.tabs[0].content)
            host.close(tabs.tabs[0])
        }
    }
}
