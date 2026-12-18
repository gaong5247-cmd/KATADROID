package io.github.gaong5247.katago

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.BatteryManager
import android.os.Debug
import android.os.PowerManager
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

enum class GameMode(val label: String, val aiBlack: Boolean = false, val aiWhite: Boolean = false) {
    ANALYSIS("Analysis"), HUMAN("Human vs Human"), BLACK("KataGo vs Human", aiBlack = true),
    WHITE("Human vs KataGo", aiWhite = true), SELF("KataGo vs KataGo", true, true),
    MODELS("Model A vs Model B", true, true), REVIEW("SGF Review");

    fun ai(color: String) = if (color.equals("B", true)) aiBlack else aiWhite
}

enum class Performance(val threads: Int, val visits: Int, val slice: Double) {
    Eco(1, 64, 0.25),
    Balanced(3, 200, 0.19),
    Performance(5, 450, 0.15),
    Extreme(7, 1000, 0.11),
    Custom(4, 400, 0.20)
}

data class GameSettings(
    val size: Int = 19,
    val rules: String = "japanese",
    val komi: Double = 6.5,
    val handicap: Int = 0,
    val mode: GameMode = GameMode.ANALYSIS,
    val visits: Int = 200,
    val seconds: Double = 3.0,
    val mainSeconds: Int = 0,
    val byoSeconds: Int = 30,
    val byoPeriods: Int = 3,
    val seed: Long = 0L,
    val modelB: String? = null,
    val modelBBackend: Backend = Backend.AUTO,
)

data class ClockReading(val mainMs: Long, val byoMs: Long, val periods: Int) {
    fun minus(ms: Long, byo: Long): ClockReading {
        if (ms <= mainMs) return copy(mainMs = mainMs - ms)
        val remaining = ms - mainMs
        if (remaining < byoMs) return copy(mainMs = 0, byoMs = byoMs - remaining)
        val lost = 1 + (remaining - byoMs) / byo
        if (lost >= periods) return ClockReading(0, 0, 0)
        return ClockReading(0, byo - (remaining - byoMs) % byo, periods - lost.toInt())
    }

    fun label(): String {
        val time = ceil((if (mainMs > 0) mainMs else byoMs) / 1000.0).toLong()
        val text = "%d:%02d".format(Locale.ROOT, time / 60, time % 60)
        return if (mainMs > 0) text else "$text · $periods"
    }
}

data class Candidate(val point: Int, val name: String, val rateWhite: Double, val scoreWhite: Double,
                     val policy: Double, val visits: Int, val pv: List<String>)

data class Evaluation(
    val whiteWin: Double,
    val whiteScore: Double,
    val visits: Int,
    val visitsPerSecond: Double,
    val evalsPerSecond: Double,
    val averageEvaluationMs: Double?,
    val elapsed: Double,
    val candidates: List<Candidate>,
    val ownership: List<Double>,
)

data class GameBoard(
    val size: Int = 19,
    val stones: List<Int> = List(361) { 0 },
    val numbers: List<Int> = List(361) { 0 },
    val next: String = "B",
    val last: Int = -1,
    val turn: Int = 0,
    val blackPrisoners: Int = 0,
    val whitePrisoners: Int = 0,
    val finished: Boolean = false,
    val winner: String = "",
    val whiteScore: Double = 0.0,
    val scored: Boolean = false,
    val resignation: Boolean = false,
)

data class Benchmark(
    val backend: String,
    val model: String,
    val rows: List<String>,
)

data class MobileUi(
    val board: GameBoard = GameBoard(),
    val settings: GameSettings = GameSettings(),
    val models: List<Model> = emptyList(),
    val activeModel: Model? = null,
    val requestedBackend: Backend = Backend.AUTO,
    val activeBackend: String = "",
    val device: String = "",
    val engineModelVersion: Int = 0,
    val parameters: Long = 0,
    val fallback: String? = null,
    val busy: Boolean = false,
    val running: Boolean = false,
    val aiPaused: Boolean = false,
    val analysisEnabled: Boolean = false,
    val ownership: Boolean = false,
    val evaluation: Evaluation? = null,
    val graph: Map<Int, Evaluation> = emptyMap(),
    val message: String? = null,
    val thermal: Int = 0,
    val powerSave: Boolean = false,
    val performance: Performance = Performance.Balanced,
    val threads: Int = 0,
    val possibleReviewTurns: Int = 0,
    val memoryMiB: Long = 0,
    val cpuPercent: Double? = null,
    val battery: Int? = null,
    val benchmark: Benchmark? = null,
    val tournament: TournamentSummary? = null,
    val clocks: List<ClockReading>? = null,
    val scoreMarking: Boolean = false,
    val deadStones: Set<Int> = emptySet(),
)

class GameViewModel(app: Application) : AndroidViewModel(app) {
    private val storage = ModelStore(app)
    private val engineProcess = EngineProcess(app)
    private val vulkanProcess = EngineProcess(app, vulkan = true)
    private val nativeWorker = Dispatchers.IO.limitedParallelism(1)
    private val ui = MutableStateFlow(MobileUi())
    val state: StateFlow<MobileUi> = ui.asStateFlow()
    private val power = app.getSystemService(PowerManager::class.java)
    private val engineCache = File(app.cacheDir, "kata").apply { mkdirs() }

    private var game: JSONObject? = null
    private var review: JSONObject? = null
    private var base: NativeEngine? = null
    @Volatile private var searchEngine: EngineSession? = null
    @Volatile private var opponent: EngineSession? = null
    @Volatile private var matchEngine: EngineSession? = null
    private var generation = 0L
    private var completedAnalysis = -1L
    private var search: Job? = null
    private var mutation: Job? = null
    private var tournamentJob: Job? = null
    private var foreground = false
    private var started = false
    private var turnStart = 0L
    private var turnClocks: List<ClockReading>? = null
    private val clockHistory = mutableListOf<List<ClockReading>>()
    private val thermalListener = PowerManager.OnThermalStatusChangedListener { level ->
        ui.update { it.copy(thermal = level) }
        if (level >= PowerManager.THERMAL_STATUS_SEVERE) { stopTournament(); stopSearch() }
        else launchSearch()
    }

    init {
        power.addThermalStatusListener(app.mainExecutor, thermalListener)
        viewModelScope.launch {
            var lastEngineCpu: Long? = null
            while (isActive) {
                val lastSample = SystemClock.elapsedRealtime()
                val lastCpu = android.os.Process.getElapsedCpuTime()
                delay(1000)
                val saving = power.isPowerSaveMode
                val battery = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                    ?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)?.takeIf { it >= 0 }
                val engineStats = withContext(Dispatchers.IO) { combinedEngineStats() }
                val engineCpu = engineStats?.get(1)
                val workerCpu = if (engineCpu != null && lastEngineCpu != null)
                    (engineCpu - lastEngineCpu).coerceAtLeast(0) else 0
                lastEngineCpu = engineCpu
                ui.update {
                    it.copy(powerSave = saving, battery = battery,
                        memoryMiB = (Debug.getPss() + (engineStats?.get(0) ?: 0)) / 1024,
                        cpuPercent = (android.os.Process.getElapsedCpuTime() - lastCpu + workerCpu) * 100.0 /
                            (SystemClock.elapsedRealtime() - lastSample).coerceAtLeast(1))
                }
                tickClock()
            }
        }
        mutate {
            val (board, models) = withContext(nativeWorker) {
                val engine = NativeEngine(Backend.CPU, null, engineCache).also { base = it }
                engine.call(command("new")) to storage.knownModels()
            }
            display(board)
            ui.update { it.copy(models = models) }
        }
    }

    fun onForeground(visible: Boolean) {
        foreground = visible
        if (visible) launchSearch() else {
            stopTournament()
            stopSearch()
        }
    }

    fun setPerformance(profile: Performance) {
        stopSearch()
        ui.update { it.copy(performance = profile) }
        launchSearch()
    }

    fun start(settings: GameSettings) = mutate {
        if (settings.mode != GameMode.HUMAN && settings.mode != GameMode.REVIEW) ensureEngine()
        val opponentFile = if (settings.mode == GameMode.MODELS) {
            val model = ui.value.models.find { it.id == settings.modelB && it.installed }
                ?: error("Install a second model before starting this game")
            withContext(nativeWorker) { storage.materialize(model) }
        } else null
        val currentModel = ui.value.activeModel
        val backend = ui.value.requestedBackend
        val board = withContext(nativeWorker) {
            opponent?.close()
            opponent = null
            if (opponentFile != null && settings.modelB != currentModel?.id) {
                if (ui.value.models.first { it.id == settings.modelB }.bytes >= 90L * 1024 * 1024 &&
                    (currentModel?.bytes ?: 0L) >= 90L * 1024 * 1024) {
                    error("Two large models cannot remain loaded together. Select a smaller opponent.")
                }
                opponent = loadEngine(opponentFile, settings.modelBBackend, settings.seed).first
            }
            if (currentModel != null && settings.seed != ui.value.settings.seed) {
                searchEngine?.close()
                searchEngine = null
                searchEngine = loadEngine(storage.materialize(currentModel), backend, settings.seed).first
            }
            requireBase().call(command("new", "size" to settings.size, "rules" to settings.rules,
                "komi" to settings.komi, "handicap" to settings.handicap))
        }
        review = null
        started = true
        resetClocks(settings)
        ui.update {
            it.copy(settings = settings, analysisEnabled = settings.mode == GameMode.ANALYSIS, aiPaused = false,
                graph = emptyMap(), possibleReviewTurns = 0, evaluation = null, clocks = turnClocks,
                scoreMarking = false, deadStones = emptySet())
        }
        display(board)
    }

    fun pauseAi() {
        if (ui.value.aiPaused && searchEngine?.isAlive != true) {
            mutate {
                ensureEngine()
                ui.update { it.copy(aiPaused = false) }
            }
            return
        }
        stopSearch()
        ui.update { it.copy(aiPaused = !it.aiPaused) }
        launchSearch()
    }

    fun setAnalysis(enabled: Boolean) {
        if (enabled && searchEngine?.isAlive != true) {
            mutate {
                ensureEngine()
                ui.update { it.copy(analysisEnabled = true) }
            }
            return
        }
        stopSearch()
        ui.update { it.copy(analysisEnabled = enabled, evaluation = if (enabled) it.evaluation else null) }
        launchSearch()
    }

    fun setOwnership(enabled: Boolean) {
        stopSearch()
        ui.update { it.copy(ownership = enabled) }
        launchSearch()
    }

    fun play(point: Int) {
        val snapshot = ui.value
        if (snapshot.scoreMarking && point >= 0) {
            if (snapshot.board.stones[point] != 0) toggleChain(point)
            return
        }
        if (snapshot.settings.mode.ai(snapshot.board.next) || snapshot.board.finished) return
        mutate {
            if (!started && snapshot.settings.mode == GameMode.REVIEW) started = true
            updatePosition("play", "point" to point)
            advanceClock()
        }
    }

    fun undo() = mutate {
        updatePosition("undo")
        if (clockHistory.isNotEmpty()) {
            turnClocks = clockHistory.removeAt(clockHistory.lastIndex)
            turnStart = SystemClock.elapsedRealtime()
            ui.update { it.copy(clocks = turnClocks) }
        }
    }

    fun resign() = mutate { updatePosition("resign") }

    fun score() {
        if (!ui.value.scoreMarking && !ui.value.board.resignation) {
            stopSearch()
            ui.update { it.copy(scoreMarking = true, deadStones = emptySet()) }
            return
        }
        mutate {
            updatePosition("score", "dead" to JSONArray(ui.value.deadStones.toList()))
            ui.update { it.copy(scoreMarking = false, deadStones = emptySet()) }
        }
    }

    fun cancelScoring() {
        ui.update { it.copy(scoreMarking = false, deadStones = emptySet()) }
        launchSearch()
    }

    private fun toggleChain(point: Int) {
        val board = ui.value.board
        val chain = mutableSetOf(point)
        val queue = ArrayDeque(listOf(point))
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            val x = node % board.size
            val y = node / board.size
            val adjacent = listOfNotNull(
                (node - 1).takeIf { x > 0 }, (node + 1).takeIf { x < board.size - 1 },
                (node - board.size).takeIf { y > 0 }, (node + board.size).takeIf { y < board.size - 1 },
            )
            for (neighbor in adjacent) {
                if (board.stones[neighbor] == board.stones[point] && chain.add(neighbor)) queue.add(neighbor)
            }
        }
        ui.update { it.copy(deadStones = if (point in it.deadStones) it.deadStones - chain else it.deadStones + chain) }
    }

    fun loadSgf(uri: Uri) = mutate {
        val board = withContext(nativeWorker) {
            val reader = getApplication<Application>().contentResolver.openInputStream(uri)?.bufferedReader()
                ?: error("Could not open SGF")
            val data = reader.use {
                val buffer = CharArray(8192)
                buildString {
                    while (true) {
                        val count = it.read(buffer)
                        if (count < 0) break
                        check(length + count <= 8 * 1024 * 1024) { "SGF exceeds 8 MiB" }
                        append(buffer, 0, count)
                    }
                }
            }
            requireBase().call(command("loadSgf", "sgf" to data))
        }
        review = board.getJSONObject("position")
        resetClocks(GameSettings())
        ui.update {
            it.copy(settings = it.settings.copy(mode = GameMode.REVIEW), analysisEnabled = false,
                graph = emptyMap(), evaluation = null, clocks = null,
                possibleReviewTurns = review!!.getJSONArray("moves").length())
        }
        showReview(0)
    }

    fun jump(turn: Int) = mutate { showReview(turn) }

    private suspend fun showReview(turn: Int) {
        val source = review ?: return
        val position = JSONObject(source.toString())
        val moves = source.getJSONArray("moves")
        position.put("moves", JSONArray().apply {
            for (index in 0 until turn.coerceIn(0, moves.length())) put(moves[index])
        })
        val board = withContext(nativeWorker) {
            requireBase().call(command("show", "position" to position))
        }
        display(board)
    }

    fun saveSgf(uri: Uri) = mutate {
        val position = game ?: return@mutate
        withContext(nativeWorker) {
            val record = requireBase().call(command("saveSgf", "position" to position)).getString("sgf")
            val stream = getApplication<Application>().contentResolver.openOutputStream(uri, "wt")
                ?: error("Could not save SGF")
            stream.bufferedWriter().use { it.write(record) }
        }
        ui.update { it.copy(message = "SGF saved") }
    }

    fun switchModel(model: Model, backend: Backend) = mutate { openModel(model, backend, true) }

    fun importModel(uri: Uri) = mutate {
        val imported = withContext(nativeWorker) { storage.import(uri) }
        refreshModels()
        ui.update { it.copy(message = if (imported.supported) "Model imported. Select it to validate and load." else
            "Model imported. ONNX execution requires an additional backend.") }
    }

    fun download(model: Model) = mutate {
        withContext(nativeWorker) { storage.download(model) }
        refreshModels()
    }

    fun checkUpdates() = mutate {
        val official = withContext(nativeWorker) { storage.officialStrongest() }
        ui.update { it.copy(message = "Official strongest network: $official") }
    }

    fun delete(model: Model) = mutate {
        require(model.id != ui.value.settings.modelB || !ui.value.settings.mode.aiBlack) { "End the active match first" }
        withContext(nativeWorker) { storage.delete(model) }
        refreshModels()
    }

    fun clearCache() = mutate {
        withContext(nativeWorker) { searchEngine?.call(command("clearCache")) }
        ui.update { it.copy(message = "Search and neural cache cleared") }
    }

    fun benchmark(seconds: Int) = mutate {
        ensureEngine()
        val model = ui.value.activeModel ?: error("Load a model first")
        val actualBackend = ui.value.activeBackend
        val results = mutableListOf<String>()
        val engine = requireNotNull(searchEngine)
        val token = generation
        val positions = withContext(nativeWorker) {
            val rules = requireBase()
            val points = listOf(20, 60, 56, 24, 40, 31, 49, 30, 50, 39, 41, 12, 68, 13, 67,
                11, 69, 21, 59, 22, 58, 32, 48, 57, 23, 14, 66, 15, 65, 16, 64, 25, 55, 34, 46)
            var pos = rules.call(command("new", "size" to 9, "rules" to "chinese", "komi" to 7.5))
                .getJSONObject("position")
            val samples = mutableListOf(pos)
            for ((index, point) in points.withIndex()) {
                pos = rules.call(command("play", "position" to pos, "point" to point)).getJSONObject("position")
                if (index == 11 || index == points.lastIndex) samples.add(pos)
            }
            samples
        }
        val perPositionMs = seconds * 1000L / positions.size
        for ((index, position) in positions.withIndex()) {
            var visits = 0.0
            var evaluations = 0L
            var elapsed = 0.0
            var peak = 0L
            val begin = SystemClock.elapsedRealtime()
            do {
                if (generation != token || ui.value.thermal >= PowerManager.THERMAL_STATUS_SEVERE) return@mutate
                val result = withContext(nativeWorker) {
                    engine.call(command("clearCache"))
                    engine.call(command("analyze", "position" to position, "generation" to token,
                        "visits" to 100000, "seconds" to 1.0, "threads" to ui.value.performance.threads))
                }
                if (result.optBoolean("cancelled")) return@mutate
                val time = result.getDouble("elapsedSeconds")
                visits += result.getDouble("visitsPerSecond") * time
                evaluations += result.getLong("newEvaluations")
                elapsed += time
                val workerPss = withContext(Dispatchers.IO) { combinedEngineStats()?.get(0) ?: 0 }
                peak = max(peak, (Debug.getPss() + workerPss) / 1024)
            } while (SystemClock.elapsedRealtime() - begin < perPositionMs)
            val stage = listOf("Opening", "Middle game", "Late game")[index]
            results.add("$stage · %.1f visits/s · %.1f NN rows/s · peak %d MiB PSS · thermal %d".format(
                Locale.ROOT, visits / elapsed, evaluations / elapsed, peak, ui.value.thermal))
            ui.update { it.copy(benchmark = Benchmark(actualBackend, model.name, results.toList())) }
        }
    }

    fun stopTournament() {
        tournamentJob?.cancel()
        matchEngine?.cancel(generation)
        tournamentJob = null
    }

    fun tournament(plan: TournamentPlan) {
        if (ui.value.busy || tournamentJob?.isActive == true || plan.models.size < 2) return
        stopSearch()
        val token = generation
        val settings = ui.value.settings
        val pairs = plan.models.indices.flatMap { left ->
            (left + 1 until plan.models.size).mapNotNull { right ->
                if (plan.format == TournamentFormat.RoundRobin || left == 0) left to right else null
            }
        }
        val scheduled = pairs.size * plan.gamesPerPair
        val scores = plan.models.map { TournamentRow(it.name) }.toMutableList()
        val folder = File(getApplication<Application>().filesDir, "tournaments/${System.currentTimeMillis()}")
        ui.update { it.copy(busy = true, tournament = TournamentSummary(scores.toList(), 0, scheduled, true, folder.name)) }
        tournamentJob = viewModelScope.launch {
            var completed = 0
            try {
                // The game engine remains isolated from the analysis state. The two smaller neural
                // models can share process memory without sharing either player's search tree.
                withContext(nativeWorker) { folder.mkdirs() }
                for ((first, second) in pairs) {
                    val files = withContext(nativeWorker) {
                        listOf(storage.materialize(plan.models[first]), storage.materialize(plan.models[second]))
                    }
                    for (round in 0 until plan.gamesPerPair) {
                        val indices = if (round % 2 == 0) listOf(first, second) else listOf(second, first)
                        val gameFiles = if (round % 2 == 0) files else files.reversed()
                        val large = files.any { it.length() >= 70L * 1024 * 1024 }
                        val engines = arrayOfNulls<EngineSession>(2)
                        try {
                            var result = withContext(nativeWorker) {
                                if (!large) {
                                    engines[0] = loadEngine(gameFiles[0], Backend.AUTO, settings.seed + round).first
                                    engines[1] = loadEngine(gameFiles[1], Backend.AUTO, settings.seed + round).first
                                }
                                requireBase().call(command("new", "size" to settings.size,
                                    "rules" to settings.rules, "komi" to settings.komi, "handicap" to settings.handicap))
                            }
                            var turns = 0
                            while (!result.getBoolean("finished") && turns < plan.maxMoves) {
                                if (!isActive || generation != token || ui.value.thermal >= PowerManager.THERMAL_STATUS_SEVERE)
                                    throw CancellationException()
                                val player = if (result.getString("next").equals("B", true)) 0 else 1
                                val position = result.getJSONObject("position")
                                val (move, next) = withContext(nativeWorker) {
                                    if (matchEngine !== engines[player]) matchEngine = null
                                    val engine = engines[player] ?: loadEngine(gameFiles[player], Backend.AUTO,
                                        settings.seed + round + turns).first
                                    matchEngine = engine
                                    try {
                                        val output = engine.call(command("analyze", "position" to position,
                                            "generation" to token, "visits" to settings.visits, "fresh" to true,
                                            "seconds" to settings.seconds, "threads" to ui.value.performance.threads))
                                        if (output.optBoolean("cancelled")) throw CancellationException()
                                        output to requireBase().call(command("play", "position" to position,
                                            "point" to output.getInt("chosen")))
                                    } finally {
                                        if (large) {
                                            matchEngine = null
                                            engine.close()
                                        }
                                    }
                                }
                                result = next
                                val elapsed = move.getDouble("elapsedSeconds")
                                val row = scores[indices[player]]
                                scores[indices[player]] = row.copy(searches = row.searches + 1,
                                    seconds = row.seconds + elapsed, visits = row.visits + move.getDouble("visitsPerSecond") * elapsed)
                                turns++
                            }
                            val finished = result.getBoolean("finished")
                            val winner = result.getString("winner").uppercase(Locale.ROOT)
                            for ((side, index) in indices.withIndex()) {
                                val row = scores[index]
                                val won = winner == if (side == 0) "B" else "W"
                                scores[index] = when {
                                    !finished -> row.copy(unfinished = row.unfinished + 1)
                                    winner.isEmpty() -> row.copy(draws = row.draws + 1)
                                    won -> row.copy(wins = row.wins + 1)
                                    else -> row.copy(losses = row.losses + 1)
                                }
                            }
                            withContext(nativeWorker) {
                                val sgf = requireBase().call(command("saveSgf", "position" to result.getJSONObject("position"),
                                    "black" to scores[indices[0]].name, "white" to scores[indices[1]].name)).getString("sgf")
                                File(folder, "game-${completed + 1}.sgf").writeText(sgf)
                            }
                            completed++
                            ui.update { it.copy(tournament = TournamentSummary(scores.toList(), completed, scheduled, true, folder.name)) }
                        } finally {
                            matchEngine = null
                            engines.forEach { it?.close() }
                        }
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                clearStoppedEngine()
                ui.update { it.copy(message = error.message ?: "Tournament failed") }
            } finally {
                ui.update { it.copy(busy = false, tournament = TournamentSummary(scores.toList(), completed, scheduled, false, folder.name)) }
                launchSearch()
            }
        }
    }

    fun exportTournament(uri: Uri) = mutate {
        val summary = ui.value.tournament ?: return@mutate
        withContext(nativeWorker) {
            val folder = File(getApplication<Application>().filesDir, "tournaments/${summary.recordingDirectory}")
            val output = getApplication<Application>().contentResolver.openOutputStream(uri, "wt")
                ?: error("Could not export tournament")
            java.util.zip.ZipOutputStream(output).use { zip ->
                folder.listFiles().orEmpty().sortedBy { it.name }.forEach {
                    zip.putNextEntry(java.util.zip.ZipEntry(it.name))
                    it.inputStream().use { input -> input.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        }
        ui.update { it.copy(message = "Tournament SGFs exported") }
    }

    fun dismissMessage() = ui.update { it.copy(message = null) }

    private suspend fun refreshModels() {
        val models = withContext(nativeWorker) { storage.knownModels() }
        ui.update { it.copy(models = models) }
    }

    private suspend fun ensureEngine() {
        if (searchEngine?.isAlive == true) return
        clearStoppedEngine()
        val models = ui.value.models
        val target = models.firstOrNull { it.id == storage.selectedId && it.installed && it.supported }
            ?: models.firstOrNull { it.id == storage.bundledDefault && it.installed && it.supported }
            ?: error("No compatible model is installed")
        val backend = storage.backendFor(target.id).takeIf { it.available() } ?: Backend.AUTO
        try {
            openModel(target, backend, false)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val fallback = models.firstOrNull { it.id == "ultra-lite" && it.bundled && it.id != target.id }
                ?: throw error
            openModel(fallback, Backend.CPU, false)
            val context = getApplication<Application>()
            ui.update {
                it.copy(fallback = context.getString(R.string.startup_fallback, target.name, fallback.name))
            }
        }
    }

    private fun clearStoppedEngine() {
        if (searchEngine?.isAlive == true) return
        searchEngine = null
        if (ui.value.activeModel == null) return
        ui.update {
            it.copy(activeModel = null, activeBackend = "", device = "", engineModelVersion = 0, parameters = 0,
                analysisEnabled = false, evaluation = null, threads = 0, fallback = null)
        }
    }

    private fun combinedEngineStats(): LongArray? {
        val normal = engineProcess.stats()
        val vulkan = vulkanProcess.stats()
        if (normal == null) return vulkan
        if (vulkan == null) return normal
        return longArrayOf(normal[0] + vulkan[0], normal[1] + vulkan[1])
    }

    private suspend fun loadEngine(file: File, backend: Backend, seed: Long): Pair<EngineSession, String?> {
        storage.checkMemory(file)
        val onnx = file.name.endsWith(".onnx") || file.name.endsWith(".onnx.gz")
        if (backend != Backend.AUTO) {
            require(backend.available()) { "Selected backend is unavailable in this APK" }
            require(!onnx || backend == Backend.ONNX_CPU || backend == Backend.NPU) {
                "The selected backend requires original KataGo weights"
            }
            if (backend == Backend.GPU) {
                // Prefer the vendor driver. Do not touch clvk if it succeeds.
                val nativeFailure = try {
                    return engineProcess.open(Backend.OPENCL, file, seed) to null
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    error.message ?: "System OpenCL initialization failed"
                }
                try {
                    storage.checkMemory(file)
                    return vulkanProcess.open(Backend.VULKAN, file, seed) to
                        getApplication<Application>().getString(R.string.gpu_compat)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    throw IllegalStateException("System OpenCL: $nativeFailure\n\nVulkan: ${error.message}", error)
                }
            }
            val process = if (backend == Backend.VULKAN) vulkanProcess else engineProcess
            return process.open(backend, file, seed) to null
        }
        var failure: String? = null
        if (onnx && BuildConfig.HAS_QNN_RUNTIME) {
            try {
                return engineProcess.open(Backend.NPU, file, seed) to null
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                failure = error.message ?: "Qualcomm QNN HTP initialization failed"
            }
        }
        return engineProcess.open(if (onnx) Backend.ONNX_CPU else Backend.CPU, file, seed) to failure
    }

    private suspend fun openModel(model: Model, backend: Backend, updateDefault: Boolean) {
        require(backend.available()) { "Selected backend is unavailable in this APK" }
        val wasActive = ui.value.activeModel
        val oldRequest = ui.value.requestedBackend
        val info = withContext(nativeWorker) {
            val file = storage.materialize(model)
            searchEngine?.close()
            searchEngine = null
            try {
                val (engine, fallback) = loadEngine(file, backend, ui.value.settings.seed)
                searchEngine = engine
                val details = engine.call(command("info"))
                if (updateDefault) storage.setDefault(model, backend)
                details to fallback
            } catch (error: Exception) {
                searchEngine?.close()
                searchEngine = null
                if (error is CancellationException) throw error
                if (wasActive != null && error !is EngineProcessDied) runCatching {
                    searchEngine = loadEngine(storage.materialize(wasActive), oldRequest, ui.value.settings.seed).first
                }
                throw error
            }
        }
        ui.update {
            it.copy(activeModel = model, requestedBackend = backend, activeBackend = info.first.getString("backend"),
                device = info.first.optString("device"), engineModelVersion = info.first.optInt("version"),
                parameters = info.first.optLong("parameters"), fallback = info.second,
                evaluation = null, graph = emptyMap())
        }
    }

    private fun mutate(action: suspend () -> Unit) {
        if (mutation?.isActive == true) return
        stopSearch()
        ui.update { it.copy(busy = true, message = null) }
        mutation = viewModelScope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                clearStoppedEngine()
                ui.update {
                    val message = if (error is EngineProcessDied)
                        getApplication<Application>().getString(R.string.engine_stopped) + "\n\n" + error.message else error.message ?: "Operation failed"
                    it.copy(message = message)
                }
            } catch (error: LinkageError) {
                ui.update { it.copy(message = error.message ?: "Native backend unavailable") }
            } finally {
                ui.update { it.copy(busy = false) }
                launchSearch()
            }
        }
    }

    private fun stopSearch() {
        val old = generation++
        searchEngine?.cancel(old)
        opponent?.cancel(old)
        matchEngine?.cancel(old)
        search?.cancel()
        search = null
        ui.update { it.copy(running = false) }
    }

    private fun launchSearch() {
        val snapshot = ui.value
        val position = game ?: return
        val ai = started && snapshot.settings.mode.ai(snapshot.board.next)
        if (!foreground || snapshot.busy || snapshot.scoreMarking || snapshot.board.finished ||
            snapshot.thermal >= PowerManager.THERMAL_STATUS_SEVERE ||
            (ai && snapshot.aiPaused) || (!ai && (!snapshot.analysisEnabled || completedAnalysis == generation)) ||
            search?.isActive == true || searchEngine == null || (!ai && power.isPowerSaveMode)) return
        val token = generation
        search = viewModelScope.launch {
            ui.update { it.copy(running = true) }
            try {
                val result = withContext(nativeWorker) {
                    val current = if (ai && snapshot.settings.mode == GameMode.MODELS &&
                        snapshot.board.next.equals("W", true)) opponent ?: searchEngine else searchEngine
                    val engine = requireNotNull(current) { "Load an engine model first" }
                    val profile = snapshot.performance
                    val constrained = snapshot.thermal >= PowerManager.THERMAL_STATUS_MODERATE || power.isPowerSaveMode
                    val threads = if (constrained) min(profile.threads, 2) else profile.threads
                    val cap = if (constrained) profile.visits / 2 else profile.visits
                    val visits = if (ai) min(snapshot.settings.visits, cap) else cap
                    val time = if (ai) min(snapshot.settings.seconds, timeForMove(snapshot)) else profile.slice
                    engine.call(command("analyze", "position" to position, "generation" to token,
                        "visits" to visits, "seconds" to time, "threads" to threads,
                        "ownership" to snapshot.ownership, "fresh" to ai,
                        "secondary" to (ai && snapshot.board.next == "W" && current === searchEngine))) to threads
                }
                if (generation != token || result.first.optBoolean("cancelled")) return@launch
                val evaluation = result.first.toEvaluation(snapshot.board.size)
                ui.update {
                    it.copy(evaluation = evaluation, threads = result.second,
                        graph = it.graph + (snapshot.board.turn to evaluation))
                }
                if (ai) {
                    delay(80)
                    if (generation != token) return@launch
                    updatePosition("play", "point" to result.first.getInt("chosen"))
                    advanceClock()
                } else if (evaluation.visits >= (if (snapshot.thermal >= PowerManager.THERMAL_STATUS_MODERATE)
                        snapshot.performance.visits / 2 else snapshot.performance.visits)) {
                    completedAnalysis = token
                } else {
                    delay((100.0 - evaluation.elapsed * 1000.0).toLong().coerceAtLeast(0L))
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                clearStoppedEngine()
                ui.update {
                    val message = if (error is EngineProcessDied)
                        getApplication<Application>().getString(R.string.engine_stopped) + "\n\n" + error.message else error.message ?: "Search failed"
                    it.copy(analysisEnabled = false, aiPaused = ai, message = message)
                }
                return@launch
            } finally {
                if (generation == token) ui.update { it.copy(running = false) }
            }
            if (generation == token) {
                search = null
                launchSearch()
            }
        }
    }

    private fun requireBase() = requireNotNull(base) { "Rules engine has not initialized" }

    private suspend fun updatePosition(action: String, vararg fields: Pair<String, Any?>) {
        val position = game ?: return
        val board = withContext(nativeWorker) {
            requireBase().call(command(action, "position" to position, *fields))
        }
        display(board)
    }

    private fun display(result: JSONObject) {
        val position = result.getJSONObject("position")
        game = position
        val moves = position.getJSONArray("moves")
        val last = if (moves.length() == 0) -1 else moves.getJSONArray(moves.length() - 1).getInt(1)
        val size = position.getInt("size")
        ui.update { old ->
            old.copy(board = GameBoard(size, result.getJSONArray("stones").ints(),
                result.getJSONArray("numbers").ints(), result.getString("next").uppercase(Locale.ROOT),
                last, moves.length(), result.optInt("blackPrisoners"), result.optInt("whitePrisoners"),
                result.optBoolean("finished"), result.optString("winner").uppercase(Locale.ROOT),
                result.optDouble("whiteScore", 0.0), result.optBoolean("scored"), result.optBoolean("resignation")),
                evaluation = if (old.settings.mode == GameMode.REVIEW) old.graph[moves.length()] else null)
        }
    }

    private fun resetClocks(settings: GameSettings) {
        turnClocks = if (settings.mainSeconds > 0) List(2) {
            ClockReading(settings.mainSeconds * 1000L, settings.byoSeconds * 1000L, settings.byoPeriods)
        } else null
        clockHistory.clear()
        turnStart = SystemClock.elapsedRealtime()
    }

    private fun advanceClock() {
        val clocks = turnClocks ?: return
        val now = SystemClock.elapsedRealtime()
        val previous = if (ui.value.board.next == "W") 0 else 1
        val byo = ui.value.settings.byoSeconds * 1000L
        val left = clocks[previous].minus(now - turnStart, byo)
        clockHistory.add(clocks)
        turnClocks = clocks.mapIndexed { index, value -> if (index == previous) left.copy(byoMs = byo) else value }
        turnStart = now
        ui.update { it.copy(clocks = turnClocks) }
    }

    private fun tickClock() {
        val clocks = turnClocks ?: return
        if (!started || turnStart == 0L || ui.value.board.finished) return
        val current = if (ui.value.board.next == "B") 0 else 1
        val byo = ui.value.settings.byoSeconds * 1000L
        val active = clocks[current].minus(SystemClock.elapsedRealtime() - turnStart, byo)
        ui.update { it.copy(clocks = clocks.mapIndexed { i, clock -> if (i == current) active else clock }) }
        if (active.periods == 0 && mutation?.isActive != true) {
            mutate {
                updatePosition("resign")
                ui.update { it.copy(message = "Time expired") }
            }
        }
    }

    private fun timeForMove(snapshot: MobileUi): Double {
        val clocks = snapshot.clocks ?: return 900.0
        val clock = clocks[if (snapshot.board.next == "B") 0 else 1]
        return max(0.06, (clock.mainMs + clock.byoMs - 300) / 1000.0)
    }

    override fun onCleared() {
        power.removeThermalStatusListener(thermalListener)
        stopSearch()
        listOfNotNull(searchEngine, opponent, matchEngine).forEach { it.close() }
        base?.close()
        engineProcess.close()
        vulkanProcess.close()
        super.onCleared()
    }
}

internal fun JSONArray.ints() = List(length()) { getInt(it) }

internal fun JSONObject.toEvaluation(size: Int): Evaluation {
    val root = getJSONObject("rootInfo")
    val infos = getJSONArray("moveInfos")
    val candidates = List(min(infos.length(), 12)) { index ->
        val move = infos.getJSONObject(index)
        val name = move.getString("move")
        val pv = move.getJSONArray("pv")
        Candidate(parseCoordinate(name, size), name, move.optDouble("winrate", 0.5),
            move.optDouble("scoreLead", 0.0), move.optDouble("prior", 0.0), move.optInt("visits"),
            List(pv.length()) { pv.getString(it) })
    }
    val own = optJSONArray("ownership")
    val elapsed = getDouble("elapsedSeconds")
    val rows = getLong("newEvaluations")
    return Evaluation(root.getDouble("winrate"), root.getDouble("scoreLead"), root.getInt("visits"),
        getDouble("visitsPerSecond"), getDouble("evaluationsPerSecond"),
        (elapsed * 1000 / rows).takeIf { rows > 0 }, elapsed, candidates,
        if (own == null) emptyList() else List(own.length()) { own.getDouble(it) })
}

internal fun parseCoordinate(value: String, size: Int): Int {
    if (value.isEmpty() || value.equals("pass", true)) return -1
    val x = "ABCDEFGHJKLMNOPQRST".indexOf(value[0].uppercaseChar())
    val row = value.drop(1).toIntOrNull() ?: return -1
    if (x !in 0 until size || row !in 1..size) return -1
    return (size - row) * size + x
}
