package org.jskat

import com.google.common.eventbus.Subscribe
import javafx.application.Application
import javafx.application.Platform
import javafx.geometry.Rectangle2D
import javafx.scene.Scene
import javafx.scene.control.TabPane
import org.jskat.gui.javafx.tournament.TournamentTab
import javafx.scene.image.Image
import javafx.stage.Screen
import javafx.stage.Stage
import org.jskat.control.JSkatEventBus
import org.jskat.control.JSkatMaster
import org.jskat.ai.ml.ModelManager
import org.jskat.gui.javafx.model.ModelStartupLifecycle
import org.jskat.control.command.general.ExitCommand
import org.jskat.data.JSkatOptions
import org.jskat.data.WindowGeometry
import org.jskat.gui.human.SwingHumanPlayer
import org.jskat.gui.javafx.JavaFxHostDocumentOpener
import org.jskat.gui.javafx.JSkatTheme
import org.jskat.gui.javafx.JSkatViewFX
import org.jskat.gui.javafx.main.JSkatMainWindowFX
import org.slf4j.Logger
import org.slf4j.LoggerFactory

class JSkatFX : Application() {

    private val log: Logger = LoggerFactory.getLogger(JSkatFX::class.java)

    private val eventBus = JSkatEventBus.INSTANCE
    private val jskatMaster: JSkatMaster = JSkatMaster.INSTANCE
    private val jskatOptions: JSkatOptions = JSkatOptions.instance()

    override fun start(stage: Stage) {
        JSkatTheme.install()

        // TODO: Replace with better approach
        val human = SwingHumanPlayer()
        val mainWindow = JSkatMainWindowFX()
        val jskatView = JSkatViewFX(
            mainWindow,
            human,
            JavaFxHostDocumentOpener(hostServices::showDocument),
            applicationVersion
        )
        jskatMaster.view = jskatView

        stage.title = "JSkat"
        JSkatFX::class.java.getResourceAsStream("/org/jskat/gui/img/gui/jskat_logo.png")?.use {
            stage.icons.add(Image(it))
        }
        eventBus.register(JSkatExit(stage, mainWindow.tabs) {
            jskatOptions.setMainFrameMaximized(stage.isMaximized)
            jskatOptions.saveJSkatProperties()
            Platform.exit()
        })

        val screen = Screen.getPrimary()
        val bounds = screen.visualBounds

        val restoredGeometry = restoreWindowGeometry(jskatOptions.mainFrameGeometry, bounds)
        stage.x = restoredGeometry.minX
        stage.y = restoredGeometry.minY
        stage.width = restoredGeometry.width
        stage.height = restoredGeometry.height
        stage.isMaximized = jskatOptions.isMainFrameMaximized

        stage.xProperty().addListener { _, _, newValue ->
            if (!stage.isMaximized) {
                jskatOptions.setMainFrameXPosition(newValue.toInt())
            }
        }
        stage.yProperty().addListener { _, _, newValue ->
            if (!stage.isMaximized) {
                jskatOptions.setMainFrameYPosition(newValue.toInt())
            }
        }
        stage.widthProperty().addListener { _, _, newValue ->
            if (!stage.isMaximized) {
                jskatOptions.setMainFrameWidth(newValue.toInt())
            }
        }
        stage.heightProperty().addListener { _, _, newValue ->
            if (!stage.isMaximized) {
                jskatOptions.setMainFrameHeight(newValue.toInt())
            }
        }

        stage.scene = Scene(jskatView.mainWindow, stage.width, stage.height)

        stage.show()

        Platform.runLater {
            ModelStartupLifecycle(ModelManager(), stage, mainWindow::updateModelInspection).start()
        }
    }

    companion object {
        private lateinit var applicationVersion: String

        @JvmStatic
        fun main(args: Array<String>, applicationVersion: String) {
            this.applicationVersion = applicationVersion
            JSkatOptions.instance(DesktopSavePathResolver())
            launch(JSkatFX::class.java)
        }
    }
}

internal fun restoreWindowGeometry(saved: WindowGeometry, screenBounds: Rectangle2D): Rectangle2D {
    val x = if (saved.hasPosition()) saved.x().toDouble() else screenBounds.minX
    val y = if (saved.hasPosition()) saved.y().toDouble() else screenBounds.minY
    val width = if (saved.hasSize()) saved.width().toDouble() else screenBounds.width
    val height = if (saved.hasSize()) saved.height().toDouble() else screenBounds.height
    return Rectangle2D(x, y, width, height)
}

internal class JSkatExit(stage: Stage, private val tabs: TabPane, private val exit: () -> Unit) {
    init {
        stage.setOnCloseRequest {
            it.consume()
            requestExit()
        }
    }

    @Subscribe
    fun exitJSkatOn(command: ExitCommand) = requestExit()

    private fun requestExit() {
        val tournament = tabs.tabs.filterIsInstance<TournamentTab>().firstOrNull()
        if (tournament == null) exit() else tournament.requestClose(exit)
    }
}
