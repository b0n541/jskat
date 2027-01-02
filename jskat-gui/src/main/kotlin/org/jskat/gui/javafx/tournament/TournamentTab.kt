package org.jskat.gui.javafx.tournament



import javafx.application.Platform
import javafx.animation.Animation
import javafx.animation.KeyFrame
import javafx.animation.Timeline
import javafx.beans.property.ReadOnlyObjectWrapper
import javafx.util.Duration
import javafx.geometry.Insets
import javafx.geometry.Pos
import javafx.scene.control.*
import javafx.scene.layout.HBox
import javafx.scene.layout.VBox
import javafx.stage.DirectoryChooser
import javafx.stage.Modality
import javafx.stage.Window
import org.jskat.tournament.*
import org.jskat.tournament.TournamentSnapshot.Standing
import org.jskat.tournament.TournamentWorkload.formatBytes
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.ceil
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

class TournamentTab(
    private val confirmClose: (Window?) -> Boolean = { owner ->
        val accept = ButtonType("Pause and close")
        Alert(Alert.AlertType.CONFIRMATION, "Finish active games and save results before closing?", accept, ButtonType.CANCEL)
            .apply {
                initOwner(owner)
                initModality(Modality.APPLICATION_MODAL)
                headerText = "AI Tournament is running"
            }
            .showAndWait().orElse(ButtonType.CANCEL) == accept
    },
    private val coordinatorFactory: (EntrantCatalog) -> TournamentCoordinator = ::TournamentCoordinator,
    private val catalog: () -> EntrantCatalog = { EntrantCatalog.standard() }
) : Tab(TITLE) {
    companion object {
        private const val TITLE = "AI Tournament"
        private val tournamentTimestamp = DateTimeFormatter.ofPattern("uuuu-MM-dd-HH:mm:ss", Locale.ROOT)

        fun find(tabs: TabPane) = tabs.tabs.filterIsInstance<TournamentTab>().firstOrNull()

        fun menuItem(tabs: TabPane) = MenuItem(TITLE).apply {
            setOnAction {
                val tournament = find(tabs)
                    ?: TournamentTab().also { tabs.tabs.add(it) }
                tabs.selectionModel.select(tournament)
            }
        }
    }

    private val create = Button("New…")
    private val open = Button("Open…")
    private val location = Label("Create a tournament or open a saved folder.").apply {
        id = "location"
        isWrapText = true
    }
    private val deals = TextField("100").apply { id = "deals"; prefColumnCount = 8 }
    private val workers = TextField(TournamentWorkload.defaultWorkers().toString()).apply {
        id = "workers"
        prefColumnCount = 5
    }
    private val entrants = VBox(6.0)
    private val preview = Label().apply { id = "preview"; isWrapText = true }
    private val start = Button("Start").apply { id = "start" }
    private val problems = Label().apply { id = "problems"; isWrapText = true }
    private val body = VBox(12.0)
    private val pause = Button("Pause").apply { id = "pause"; isDisable = true }
    private val resume = Button("Resume").apply { id = "resume"; isDisable = true }
    private val progress = Label().apply { id = "progress"; isWrapText = true }
    private val standingsStatus = Label().apply { id = "standingsStatus" }
    private val eloChart = EloChart { it.description() }
    private val standings = TableView<Standing>().apply {
        id = "standings"
        prefHeight = 220.0
        columnResizePolicy = TableView.CONSTRAINED_RESIZE_POLICY_FLEX_NEXT_COLUMN
        columns.setAll(
            standingsColumn("AI Player", 350.0) { it.entrant().description() },
            standingsColumn("Elo Ranking", 110.0) { "%.3f".format(it.rating()) },
            standingsColumn("Wins", 65.0, Standing::wins),
            standingsColumn("Draws", 65.0, Standing::draws),
            standingsColumn("Losses", 65.0, Standing::losses)
        )
        columns.drop(1).forEach { it.style = "-fx-alignment: center-right;" }
    }
    private var resumable = false
    var running: CompletableFuture<TournamentSnapshot>? = null
        private set
    private var selection = emptyMap<CheckBox, EntrantIdentity>()
    private lateinit var targetDirectory: Path
    private lateinit var folder: Path
    private lateinit var choices: EntrantCatalog
    private lateinit var coordinator: TournamentCoordinator
    private var busy = false
    private var closing = false

    init {
        content = ScrollPane(VBox(12.0, HBox(10.0, create, open, pause), location, problems, body).apply {
            padding = Insets(20.0)
        }).apply { isFitToWidth = true }
        setOnCloseRequest { event ->
            val tabs = tabPane
            if (running != null) {
                event.consume()
                requestClose { tabs.tabs.remove(this) }
            }
        }
        create.setOnAction { choose("Choose a parent folder")?.let { newTournament(it) } }
        deals.textProperty().addListener { _ -> validateSetup() }
        workers.textProperty().addListener { _ -> validateSetup(); validateResume() }
        open.setOnAction { choose("Open tournament")?.let { openTournament(it) } }
        pause.setOnAction { requestPause() }
        start.setOnAction {
            val ids = selected()
            val count = deals.text.toInt()
            val timestamp = LocalDateTime.now().format(tournamentTimestamp)
            // Windows does not allow colons in directory names.
            val directoryTimestamp =
                if (targetDirectory.fileSystem.separator == "\\") timestamp.replace(':', '-') else timestamp
            val path = targetDirectory.resolve("jskat-tournament-$directoryTimestamp")
            folder = path
            showLocation(path)
            play { limit, updates -> coordinator.start(path, ids, count, limit, updates) }
        }
        resume.setOnAction { play { limit, updates -> coordinator.resume(folder, limit, updates) } }
    }

    private fun choose(prompt: String) = DirectoryChooser().apply { title = prompt }
        .showDialog(tabPane.scene.window)?.toPath()

    fun newTournament(parent: Path): CompletableFuture<Path> {
        return background("Loading tournament setup…", catalog) { choices ->
            targetDirectory = parent
            this.choices = choices
            location.text = "Target directory: ${parent.toAbsolutePath()}"
            selection = choices.entries().mapIndexed { index, entry ->
                val box = CheckBox("${entry.displayName()} · ${entry.identity().description()}").apply {
                    id = "entrant$index"
                    selectedProperty().addListener { _ -> validateSetup() }
                }
                box to entry.identity()
            }.toMap()
            entrants.children.setAll(selection.keys)
            body.children.setAll(Label("Entrants"), entrants,
                HBox(10.0, Label("Deals"), deals, Label("Workers"), workers).apply { alignment = Pos.CENTER_LEFT },
                preview, start)
            validateSetup()
            parent
        }
    }

    private fun showLocation(path: Path) {
        val absolutePath = path.toAbsolutePath()
        location.text = absolutePath.parent?.let {
            "Target directory: $it\nTournament: ${absolutePath.fileName}"
        } ?: "Target directory: $absolutePath"
    }

    private fun EntrantIdentity.description() = "${aiId()} v${implementationVersion()} (${configurationId()})" +
        (modelRelease()?.let { " · model $it" } ?: "")

    private fun <T> standingsColumn(title: String, width: Double, value: (Standing) -> T) =
        TableColumn<Standing, T>(title).apply {
            prefWidth = width
            isSortable = false
            setCellValueFactory { ReadOnlyObjectWrapper(value(it.value)) }
        }

    private fun selected() = selection.filterKeys { it.isSelected }.values.toList()

    private fun validateSetup() {
        try {
            val plan = TournamentWorkload.preview(selected(), deals.text.toLongOrNull() ?: 0,
                workers.text.toIntOrNull() ?: 0)
            preview.text = (if (plan.largeRun()) "Large tournament! " else "") +
                "${plan.comparisons()} comparisons · ${plan.games()} games · ${formatBytes(plan.startBytes())} including reserve"
            start.isDisable = busy
        } catch (error: IllegalArgumentException) {
            preview.text = error.message
            start.isDisable = true
        }
    }

    private fun <T, R> background(message: String, work: () -> T, display: (T) -> R): CompletableFuture<R> {
        check(!busy)
        setBusy(true)
        problems.text = message
        return CompletableFuture.supplyAsync(work).handleAsync({ result, failure ->
            setBusy(false)
            if (failure != null) {
                problems.text = "${failure.cause ?: failure}\nCheck the folder and settings, then retry."
                throw failure
            }
            problems.text = ""
            display(result)
        }, Platform::runLater)
    }

    private fun setBusy(value: Boolean) {
        busy = value
        create.isDisable = value
        open.isDisable = value
        entrants.isDisable = value
        workers.isDisable = value
        deals.isDisable = value
        validateSetup()
        validateResume()
        isClosable = !value
    }

    fun openTournament(path: Path): CompletableFuture<TournamentSnapshot> {
        return background("Reading $path…", {
            val entries = catalog()
            entries to TournamentCoordinator(entries).open(path)
        }) { (entries, snapshot) ->
            choices = entries
            folder = path
            showLocation(path)
            resumable = snapshot.problems().isEmpty() && snapshot.state() == TournamentSnapshot.State.PAUSED
            showMonitor()
            render(snapshot)
            snapshot
        }
    }

    private fun showMonitor() {
        if (progress !in body.children) {
            val controls = HBox(10.0, Label("Workers"), workers, resume).apply {
                alignment = Pos.CENTER_LEFT
            }
            body.children.setAll(controls, progress, VBox(4.0, standingsStatus, standings), eloChart)
        }
        validateResume()
    }

    private fun validateResume() {
        resume.isDisable = busy || !resumable || (workers.text.toIntOrNull() ?: 0) <= 0
    }

    private fun play(run: (Int, (TournamentSnapshot) -> Unit) -> TournamentSnapshot) {
        val limit = workers.text.toInt()
        pause.isDisable = false
        coordinator = coordinatorFactory(choices)
        val startedAt = System.nanoTime()
        val initiallySaved = AtomicReference<Int>()
        var runningSnapshot: TournamentSnapshot? = null
        val updates = TournamentUpdates { snapshot ->
            runningSnapshot = snapshot.takeIf { it.state() == TournamentSnapshot.State.RUNNING }
            showMonitor()
            render(snapshot, runningSnapshot?.let { timing(it, startedAt, initiallySaved.get()) }.orEmpty())
        }
        val timer = Timeline(KeyFrame(Duration.millis(200.0), {
            updates.tick()
            runningSnapshot?.let { renderProgress(it, timing(it, startedAt, initiallySaved.get())) }
        })).apply {
            cycleCount = Animation.INDEFINITE
            play()
        }
        running = background("Preparing tournament…", {
            run(limit) { snapshot ->
                if (initiallySaved.get() == null) initiallySaved.set(snapshot.savedGames())
                updates.publish(snapshot)
            }
        }) { snapshot ->
            resumable = snapshot.state() == TournamentSnapshot.State.PAUSED
            showMonitor()
            render(snapshot)
            snapshot
        }.whenComplete { _, _ ->
            timer.stop()
            updates.close()
            pause.isDisable = true
            running = null
        }
        isClosable = true
    }

    fun requestClose(close: () -> Unit) {
        val run = running ?: return close()
        if (closing || !confirmClose(tabPane?.scene?.window)) return
        closing = true
        requestPause()
        run.whenComplete { snapshot, failure ->
            closing = false
            if (failure == null && snapshot.problems().isEmpty()) close()
            else revealFailure()
        }
    }

    private fun revealFailure() {
        tabPane?.selectionModel?.select(this)
        (content as ScrollPane).vvalue = 0.0
    }

    fun requestPause() {
        if (running == null || pause.isDisabled) return
        pause.isDisable = true
        problems.text = "Pausing…"
        coordinator.pause()
    }

    private fun timing(snapshot: TournamentSnapshot, startedAt: Long, initiallySaved: Int): String {
        val elapsed = (System.nanoTime() - startedAt).nanoseconds
        val completed = snapshot.savedGames() - initiallySaved
        val rate = if (elapsed.isPositive()) completed / (elapsed / 1.seconds) else 0.0
        val remaining = snapshot.totalGames() - snapshot.savedGames()
        val estimate = if (rate > 0) ceil(remaining / rate).toLong().seconds.toString() else "—"
        return " · Elapsed time ${elapsed.inWholeSeconds.seconds} · ${"%.2f".format(rate)} games/s · ETA $estimate"
    }

    private fun renderProgress(snapshot: TournamentSnapshot, timing: String) {
        val rows = snapshot.standings()
        val missing = snapshot.firstMissing()?.let { id ->
            val a = rows[id.first()].entrant().description()
            val b = rows[id.second()].entrant().description()
            "\nFirst missing: deal ${id.deal()}, $a vs $b, seating ${id.seating()}"
        }.orEmpty()
        val storage = if (snapshot.state() == TournamentSnapshot.State.PAUSED) {
            val remaining = snapshot.totalGames() - snapshot.savedGames()
            "\nSpace required to resume: ${formatBytes(TournamentWorkload.resumeBytes(remaining.toLong()))}"
        } else ""
        progress.text = "${snapshot.state()} · Active workers ${snapshot.activeGames()}" +
            " · Rated comparisons ${snapshot.ratedComparisons()} / ${snapshot.totalComparisons()}" +
            " · Saved games ${snapshot.savedGames()} / ${snapshot.totalGames()}" +
            "$timing$missing\nSpace used: ${formatBytes(snapshot.usedBytes())}$storage"
    }

    private fun render(snapshot: TournamentSnapshot, timing: String = "") {
        if (snapshot.state() != TournamentSnapshot.State.RUNNING) pause.isDisable = true
        renderProgress(snapshot, timing)
        standingsStatus.text = if (snapshot.state() == TournamentSnapshot.State.COMPLETED) "Final Elo" else "Provisional Elo"
        standings.items.setAll(snapshot.standings().sortedByDescending { it.rating() })
        eloChart.render(snapshot)
        if (closing && snapshot.problems().isNotEmpty()) revealFailure()
        problems.text = snapshot.problems().joinToString("\n")
    }
}
