package io.github.gaong5247.katago

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlin.math.abs

class MainActivity : ComponentActivity() {
    private val viewModel: GameViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MobileApp(viewModel) }
    }
    override fun onStart() {
        super.onStart()
        viewModel.onForeground(true)
    }
    override fun onStop() {
        viewModel.onForeground(false)
        super.onStop()
    }
}

private val Light = lightColorScheme(
    primary = Color(0xff226859), onPrimary = Color(0xfff9fffc),
    primaryContainer = Color(0xffd7eee5), onPrimaryContainer = Color(0xff183c34),
    background = Color(0xfff3f1e9), surface = Color(0xfffbfaf5),
    onBackground = Color(0xff232820), onSurface = Color(0xff242820),
    outlineVariant = Color(0xffd8dad1),
)
private val Dark = darkColorScheme(
    primary = Color(0xff8ad2bb), onPrimary = Color(0xff103c31),
    primaryContainer = Color(0xff234c41), onPrimaryContainer = Color(0xffd4f4e8),
    background = Color(0xff141b19), surface = Color(0xff202922),
    onBackground = Color(0xffeaf0e8), onSurface = Color(0xffeaf0e8),
    outlineVariant = Color(0xff3e4d44),
)

private enum class Page { Board, Models, Engine, Tournament }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MobileApp(viewModel: GameViewModel) {
    val ui by viewModel.state.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableStateOf(Page.Board) }
    var darkMode by rememberSaveable { mutableStateOf("system") }
    var showNumbers by rememberSaveable { mutableStateOf(false) }
    var confirm by rememberSaveable { mutableStateOf(true) }
    var showSetup by rememberSaveable { mutableStateOf(false) }
    val openSgf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) { viewModel.loadSgf(it); page = Page.Board }
    }
    val saveSgf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-go-sgf")) {
        if (it != null) viewModel.saveSgf(it)
    }
    val importModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) viewModel.importModel(it)
    }
    val exportTournament = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) {
        if (it != null) viewModel.exportTournament(it)
    }

    val dark = darkMode == "dark" || (darkMode == "system" && isSystemInDarkTheme())
    MaterialTheme(colorScheme = if (dark) Dark else Light) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 16.dp)) {
                Row(Modifier.padding(top = 10.dp, bottom = 4.dp).fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("KataGo Mobile", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                        Text(if (ui.activeBackend.isBlank()) stringResource(R.string.offline) else ui.activeBackend,
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                    if (ui.busy || ui.running) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                    }
                    TextButton(onClick = { showSetup = true }, enabled = !ui.busy) {
                        Text(stringResource(R.string.new_game))
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    for ((entry, label) in listOf(Page.Board to R.string.board, Page.Models to R.string.models,
                            Page.Engine to R.string.engine, Page.Tournament to R.string.tournament)) {
                        FilterChip(selected = page == entry, onClick = { page = entry },
                            label = { Text(stringResource(label)) })
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 5.dp))
                when (page) {
                    Page.Board -> BoardPage(ui, viewModel, showNumbers, confirm,
                        { openSgf.launch(arrayOf("*/*")) }, { saveSgf.launch("katago-game.sgf") })
                    Page.Models -> ModelPage(ui, viewModel) { importModel.launch(arrayOf("*/*")) }
                    Page.Engine -> EnginePage(ui, viewModel, darkMode, { darkMode = it },
                        showNumbers, { showNumbers = it }, confirm, { confirm = it })
                    Page.Tournament -> TournamentPage(ui, viewModel) { exportTournament.launch("katago-tournament.zip") }
                }
            }
        }
        if (showSetup) NewGameDialog(ui, { showSetup = false }) {
            viewModel.start(it)
            showSetup = false
            page = Page.Board
        }
        ui.message?.let {
            AlertDialog(onDismissRequest = viewModel::dismissMessage, text = {
                SelectionContainer { Text(it, Modifier.verticalScroll(rememberScrollState())) }
            },
                confirmButton = { TextButton(onClick = viewModel::dismissMessage) { Text(stringResource(R.string.ok)) } })
        }
    }
}

@Composable
private fun BoardPage(
    ui: MobileUi, viewModel: GameViewModel, showNumbers: Boolean, confirm: Boolean,
    load: () -> Unit, save: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val split = maxWidth > 720.dp || (maxWidth > 510.dp && maxHeight < 470.dp)
        val boardWidth = minOf(maxWidth * 0.55f, (maxHeight - 32.dp).coerceAtLeast(180.dp))
        if (split) {
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                Column(Modifier.width(boardWidth).verticalScroll(rememberScrollState())) {
                    BoardPane(ui, viewModel, showNumbers, confirm)
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    GameControls(ui, viewModel, load, save)
                    AnalysisCard(ui)
                }
            }
        } else {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                BoardPane(ui, viewModel, showNumbers, confirm)
                GameControls(ui, viewModel, load, save)
                AnalysisCard(ui)
                Spacer(Modifier.height(4.dp))
            }
        }
    }
}

@Composable
private fun BoardPane(ui: MobileUi, viewModel: GameViewModel, showNumbers: Boolean, confirm: Boolean) {
    val board = ui.board
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        val result = when {
            !board.finished -> stringResource(if (board.next == "B") R.string.black_to_play else R.string.white_to_play)
            board.winner.isEmpty() -> stringResource(R.string.draw)
            board.resignation -> "${board.winner}+R"
            else -> "${board.winner}+${abs(board.whiteScore)}"
        }
        Text(result, style = MaterialTheme.typography.titleSmall)
        Text("×${board.size}  ·  #${board.turn}   ◉ ${board.blackPrisoners}  ○ ${board.whitePrisoners}",
            style = MaterialTheme.typography.labelMedium)
    }
    GoBoard(board, ui.evaluation, showNumbers, confirm, ui.scoreMarking, ui.deadStones, viewModel::play,
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)))
    ui.clocks?.let { clocks ->
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("● ${clocks[0].label()}")
            Text("○ ${clocks[1].label()}")
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GameControls(ui: MobileUi, viewModel: GameViewModel, load: () -> Unit, save: () -> Unit) {
    var confirmResign by remember { mutableStateOf(false) }
    val board = ui.board
    val human = !ui.settings.mode.ai(board.next)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        if (ui.scoreMarking) {
            Button(onClick = viewModel::score, enabled = !ui.busy) { Text(stringResource(R.string.confirm_score)) }
            TextButton(onClick = viewModel::cancelScoring) { Text(stringResource(R.string.cancel)) }
            Text(stringResource(R.string.mark_dead), style = MaterialTheme.typography.bodySmall)
        } else {
            if (human) {
                Button(onClick = { viewModel.setAnalysis(!ui.analysisEnabled) }, enabled = !ui.busy && !board.finished) {
                    Text(stringResource(if (ui.analysisEnabled) R.string.pause else R.string.analyze))
                }
            } else {
                Button(onClick = viewModel::pauseAi, enabled = !ui.busy && !board.finished) {
                    Text(stringResource(if (ui.aiPaused) R.string.start else R.string.pause))
                }
            }
            CompactButton(R.string.pass, !ui.busy && human && !board.finished) { viewModel.play(-1) }
            CompactButton(R.string.undo, !ui.busy && board.turn > 0) { viewModel.undo() }
            CompactButton(R.string.score, !ui.busy && !board.resignation) { viewModel.score() }
            CompactButton(R.string.resign, !ui.busy && human && !board.finished) { confirmResign = true }
            CompactButton(R.string.open_sgf, !ui.busy, load)
            CompactButton(R.string.save_sgf, !ui.busy, save)
        }
    }
    if (ui.settings.mode == GameMode.REVIEW) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton(onClick = { viewModel.jump(0) }, enabled = board.turn > 0 && !ui.busy) { Text("≪") }
            TextButton(onClick = { viewModel.jump(board.turn - 1) }, enabled = board.turn > 0 && !ui.busy) { Text("‹") }
            Text("${board.turn} / ${ui.possibleReviewTurns}")
            TextButton(onClick = { viewModel.jump(board.turn + 1) },
                enabled = board.turn < ui.possibleReviewTurns && !ui.busy) { Text("›") }
            TextButton(onClick = { viewModel.jump(ui.possibleReviewTurns) },
                enabled = board.turn < ui.possibleReviewTurns && !ui.busy) { Text("≫") }
        }
    }
    if (confirmResign) AlertDialog(onDismissRequest = { confirmResign = false },
        text = { Text(stringResource(R.string.resign)) },
        confirmButton = { TextButton(onClick = { confirmResign = false; viewModel.resign() }) {
            Text(stringResource(R.string.ok))
        } },
        dismissButton = { TextButton(onClick = { confirmResign = false }) { Text(stringResource(R.string.cancel)) } })
}

@Composable
private fun CompactButton(label: Int, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled, contentPadding = PaddingValues(horizontal = 12.dp)) {
        Text(stringResource(label), maxLines = 1)
    }
}

@Composable
private fun AnalysisCard(ui: MobileUi) {
    var score by rememberSaveable { mutableStateOf(false) }
    var expanded by remember(ui.board.turn) { mutableStateOf<Candidate?>(null) }
    val evaluation = ui.evaluation
    if (evaluation == null && ui.graph.isEmpty()) return
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            evaluation?.let { result ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("● ${number((1 - result.whiteWin) * 100)}%")
                    Text("○ ${number(result.whiteWin * 100)}%")
                    Text(if (result.whiteScore >= 0) "W+${number(result.whiteScore)}" else "B+${number(-result.whiteScore)}",
                        color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                }
                LinearProgressIndicator(progress = { (1 - result.whiteWin).toFloat().coerceIn(0f, 1f) },
                    Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.primary)
                Text("${result.visits} visits  ·  ${number(result.visitsPerSecond)} visits/s  ·  ${number(result.evalsPerSecond)} NN/s",
                    style = MaterialTheme.typography.labelMedium)
                val previous = ui.graph[ui.board.turn - 1]
                if (previous != null && ui.board.turn > 0) {
                    val forBlack = ui.board.next == "W"
                    val decrease = (if (forBlack) 1 else -1) * (result.whiteWin - previous.whiteWin) * 100
                    if (decrease >= 5) Text("−${number(decrease)} pp  ·  " +
                        stringResource(if (decrease >= 15) R.string.blunder else R.string.mistake),
                        color = MaterialTheme.colorScheme.error)
                }
                result.candidates.take(6).forEachIndexed { index, candidate ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { expanded = if (expanded == candidate) null else candidate }) {
                            Text("${index + 1}  ${candidate.name}", fontWeight = FontWeight.Bold)
                        }
                        Text("W ${number(candidate.rateWhite * 100)}%   P ${number(candidate.policy * 100)}%   N ${candidate.visits}",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                expanded?.let { Text(it.pv.joinToString(" → "), style = MaterialTheme.typography.bodySmall) }
            }
            if (ui.graph.size > 1) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !score, onClick = { score = false }, label = { Text(stringResource(R.string.win_rate)) })
                    FilterChip(selected = score, onClick = { score = true }, label = { Text(stringResource(R.string.lead)) })
                }
                EvaluationChart(ui.graph, score, Modifier.fillMaxWidth().height(68.dp))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelPage(ui: MobileUi, viewModel: GameViewModel, importModel: () -> Unit) {
    var filter by rememberSaveable { mutableStateOf("") }
    var options by remember { mutableStateOf<Model?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(9.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            CompactButton(R.string.import_model, !ui.busy, importModel)
            CompactButton(R.string.check_updates, !ui.busy, viewModel::checkUpdates)
        }
        OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.search_models)) }, singleLine = true)
        for (model in ui.models.filter { "${it.name} ${it.profile}".contains(filter, true) }) {
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(
                containerColor = if (model.id == ui.activeModel?.id) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Column(Modifier.padding(12.dp)) {
                    Text(model.profile.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary)
                    Text(model.name, style = MaterialTheme.typography.titleSmall)
                    Text(listOf(model.architecture.ifBlank { model.filename.substringAfter('.') },
                        "${number(model.bytes / 1048576.0)} MiB", model.elo).filter { it.isNotBlank() }.joinToString("  ·  "),
                        style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (!model.installed) CompactButton(R.string.download, !ui.busy) { viewModel.download(model) }
                        else {
                            CompactButton(R.string.load_model, !ui.busy && model.supported) { options = model }
                            if (!model.bundled && model.id != ui.activeModel?.id) CompactButton(R.string.delete, !ui.busy) {
                                viewModel.delete(model)
                            }
                            if (!model.supported) Text(stringResource(R.string.incompatible), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
    options?.let { model ->
        AlertDialog(onDismissRequest = { options = null }, title = { Text(model.name) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("SHA-256 ${model.sha256}", style = MaterialTheme.typography.bodySmall)
                    for (backend in Backend.entries.filter { it.available() }) {
                        OutlinedButton(onClick = { viewModel.switchModel(model, backend); options = null }) {
                            Text(backend.label)
                        }
                    }
                }
            }, confirmButton = { TextButton(onClick = { options = null }) { Text(stringResource(R.string.cancel)) } })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EnginePage(ui: MobileUi, viewModel: GameViewModel, theme: String, setTheme: (String) -> Unit,
                       numbers: Boolean, setNumbers: (Boolean) -> Unit, confirm: Boolean, setConfirm: (Boolean) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.performance), style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Performance.entries.forEach { profile ->
                FilterChip(selected = ui.performance == profile, onClick = { viewModel.setPerformance(profile) },
                    label = { Text(profile.name) })
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            FilterChip(selected = ui.ownership, onClick = { viewModel.setOwnership(!ui.ownership) },
                label = { Text(stringResource(R.string.ownership)) })
            FilterChip(selected = numbers, onClick = { setNumbers(!numbers) }, label = { Text(stringResource(R.string.move_numbers)) })
            FilterChip(selected = confirm, onClick = { setConfirm(!confirm) }, label = { Text(stringResource(R.string.confirm_move)) })
        }
        Choice(stringResource(R.string.theme), theme, listOf("system", "light", "dark"), { it }, setTheme)
        HorizontalDivider()
        Readout("Backend", ui.activeBackend.ifBlank { "—" })
        Readout("Device", ui.device.ifBlank { "—" })
        ui.fallback?.let { Readout(stringResource(R.string.fallback), it) }
        Readout("Network", ui.activeModel?.name ?: "—")
        Readout("Network format / parameters", "${ui.engineModelVersion} / ${ui.parameters}")
        Readout("Network file", ui.activeModel?.let { "${number(it.bytes / 1048576.0)} MiB" } ?: "—")
        Readout("Process PSS", "${ui.memoryMiB} MiB")
        Readout("Process CPU / search threads", "${ui.cpuPercent?.let(::number) ?: "—"}% / ${ui.threads}")
        Readout("Thermal status", ui.thermal.toString())
        Readout("Battery", "${ui.battery ?: "—"}%${if (ui.powerSave) " · Eco" else ""}")
        Readout("GPU / NPU utilization", stringResource(R.string.unavailable))
        ui.evaluation?.let {
            Readout("Search duration", "${number(it.elapsed * 1000)} ms")
            Readout("Search wall time / NN row", it.averageEvaluationMs?.let { ms -> "${number(ms)} ms" } ?: "—")
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CompactButton(R.string.clear_cache, !ui.busy, viewModel::clearCache)
            listOf(60, 300, 900).forEach { duration ->
                OutlinedButton(enabled = !ui.busy && ui.models.any { it.installed && it.supported },
                    onClick = { viewModel.benchmark(duration) }) { Text("${duration / 60} min") }
            }
        }
        ui.benchmark?.let { result ->
            Text("${result.backend} · ${result.model}", fontWeight = FontWeight.Bold)
            result.rows.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun Readout(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TournamentPage(ui: MobileUi, viewModel: GameViewModel, export: () -> Unit) {
    var selected by remember { mutableStateOf(emptyList<String>()) }
    var format by rememberSaveable { mutableStateOf(TournamentFormat.RoundRobin) }
    var games by rememberSaveable { mutableStateOf("2") }
    var moves by rememberSaveable { mutableStateOf("250") }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Choice(stringResource(R.string.tournament), format, TournamentFormat.entries,
            { if (it == TournamentFormat.RoundRobin) "Round Robin" else "Gauntlet" }, { format = it })
        FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            ui.models.filter { it.installed && it.supported }.forEach {
                FilterChip(selected = it.id in selected, onClick = {
                    selected = if (it.id in selected) selected - it.id else selected + it.id
                }, label = { Text(it.profile.takeIf { name -> name != "imported" } ?: it.name, maxLines = 1, overflow = TextOverflow.Ellipsis) })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(games, { games = it }, Modifier.weight(1f),
                label = { Text(stringResource(R.string.games_per_pair)) }, singleLine = true)
            OutlinedTextField(moves, { moves = it }, Modifier.weight(1f),
                label = { Text(stringResource(R.string.max_moves)) }, singleLine = true)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = selected.size >= 2 && !ui.busy && (games.toIntOrNull() ?: -1) in 1..40 && (moves.toIntOrNull() ?: -1) in 10..1000,
                onClick = {
                    val models = selected.mapNotNull { id -> ui.models.find { it.id == id } }
                    viewModel.tournament(TournamentPlan(models, format, games.toInt(), moves.toInt()))
                }) { Text(stringResource(R.string.start)) }
            CompactButton(R.string.pause, ui.tournament?.running == true, viewModel::stopTournament)
            CompactButton(R.string.export_sgf, ui.tournament?.running == false && !ui.busy, export)
        }
        ui.tournament?.let { report ->
            Text("${report.completed} / ${report.scheduled}", style = MaterialTheme.typography.titleMedium)
            for (row in report.rows) {
                Text(row.name, fontWeight = FontWeight.SemiBold)
                Text("W ${row.wins}  L ${row.losses}  D ${row.draws}  ·  ${stringResource(R.string.unfinished)} ${row.unfinished}")
                val interval = row.interval()?.let { (low, high) -> "${number(low * 100)}–${number(high * 100)}%" } ?: "—"
                Text("95% CI $interval  ·  Elo ${row.estimatedElo?.let(::number) ?: "—"}  ·  " +
                    "${row.secondsPerMove?.let(::number) ?: "—"} s/move  ·  ${row.visitsPerSecond?.let(::number) ?: "—"} visits/s",
                    style = MaterialTheme.typography.bodySmall)
                HorizontalDivider()
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NewGameDialog(ui: MobileUi, dismiss: () -> Unit, create: (GameSettings) -> Unit) {
    val old = ui.settings
    var size by remember { mutableStateOf(old.size) }
    var mode by remember { mutableStateOf(old.mode.takeIf { it != GameMode.REVIEW } ?: GameMode.ANALYSIS) }
    var rules by remember { mutableStateOf(old.rules) }
    var komi by remember { mutableStateOf(old.komi.toString()) }
    var handicap by remember { mutableStateOf(old.handicap) }
    var visits by remember { mutableStateOf(old.visits.toString()) }
    var seconds by remember { mutableStateOf(old.seconds.toString()) }
    var time by remember { mutableStateOf((old.mainSeconds / 60).toString()) }
    var byo by remember { mutableStateOf(old.byoSeconds.toString()) }
    var periods by remember { mutableStateOf(old.byoPeriods.toString()) }
    var seed by remember { mutableStateOf(old.seed.toString()) }
    var modelB by remember { mutableStateOf(old.modelB ?: "") }
    var backendB by remember { mutableStateOf(old.modelBBackend) }
    val value = komi.toDoubleOrNull()
    val valid = value != null && value in -400.0..400.0 && (value * 2) % 1 == 0.0 &&
        (visits.toIntOrNull() ?: -1) in 1..1_000_000 && (seconds.toDoubleOrNull() ?: -1.0) in 0.05..900.0 &&
        (time.toIntOrNull() ?: -1) in 0..600 && (byo.toIntOrNull() ?: -1) in 1..600 && (periods.toIntOrNull() ?: -1) in 1..20 &&
        seed.toLongOrNull() != null && (mode != GameMode.MODELS || modelB.isNotBlank())
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.new_game)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(9, 13, 19).forEach {
                        FilterChip(selected = it == size, onClick = { size = it }, label = { Text("$it × $it") })
                    }
                }
                Choice(stringResource(R.string.mode), mode, GameMode.entries.filter { it != GameMode.REVIEW }, { it.label }, { mode = it })
                Choice(stringResource(R.string.rules), rules, listOf("korean", "japanese", "chinese"),
                    { it.replaceFirstChar(Char::uppercaseChar) }, { rules = it })
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(komi, { komi = it }, Modifier.weight(1f), label = { Text(stringResource(R.string.komi)) }, singleLine = true)
                    Choice(stringResource(R.string.handicap), handicap, listOf(0) + (2..9), Int::toString, { handicap = it })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(visits, { visits = it }, Modifier.weight(1f), label = { Text("Visits") }, singleLine = true)
                    OutlinedTextField(seconds, { seconds = it }, Modifier.weight(1f), label = { Text(stringResource(R.string.seconds)) }, singleLine = true)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(time, { time = it }, Modifier.weight(1f), label = { Text(stringResource(R.string.main_minutes)) }, singleLine = true)
                    OutlinedTextField(byo, { byo = it }, Modifier.weight(1f), label = { Text(stringResource(R.string.byo_yomi)) }, singleLine = true)
                    OutlinedTextField(periods, { periods = it }, Modifier.weight(1f), label = { Text(stringResource(R.string.periods)) }, singleLine = true)
                }
                OutlinedTextField(seed, { seed = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.seed)) }, singleLine = true)
                if (mode == GameMode.MODELS) {
                    val models = ui.models.filter { it.installed && it.supported }
                    Choice("White", modelB, models.map { it.id }, { id -> models.find { it.id == id }?.profile ?: "—" }, { modelB = it })
                    Choice("White backend", backendB, Backend.entries.filter { it.available() },
                        { it.label }, { backendB = it })
                }
            }
        },
        confirmButton = { TextButton(enabled = valid, onClick = {
            create(GameSettings(size, rules, value!!, handicap, mode, visits.toInt(), seconds.toDouble(),
                time.toInt() * 60, byo.toInt(), periods.toInt(), seed.toLong(), modelB.ifBlank { null }, backendB))
        }) { Text(stringResource(R.string.start)) } },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.cancel)) } })
}

@Composable
private fun <T> Choice(title: String, value: T, options: List<T>, label: (T) -> String, set: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text("$title · ${label(value)}") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { DropdownMenuItem(text = { Text(label(it)) }, onClick = { set(it); open = false }) }
        }
    }
}

private fun number(value: Double) = "%.1f".format(Locale.ROOT, value)
