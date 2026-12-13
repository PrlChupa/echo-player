package dev.echo.player

import android.Manifest
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.util.UnstableApi
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import dev.echo.player.data.Playlist
import dev.echo.player.data.Track
import dev.echo.player.ui.AppIcons
import dev.echo.player.ui.CollectionScreen
import dev.echo.player.ui.CollectionViewModel
import dev.echo.player.ui.ConfirmDialog
import dev.echo.player.ui.EchoTheme
import dev.echo.player.ui.FullPlayer
import dev.echo.player.ui.Ink
import dev.echo.player.ui.LaunchIntro
import dev.echo.player.ui.ListenScreen
import dev.echo.player.ui.LocalBottomInset
import dev.echo.player.ui.LocalHaze
import dev.echo.player.ui.MiniPlayer
import dev.echo.player.ui.Motion
import dev.echo.player.ui.NameDialog
import dev.echo.player.ui.PlayerViewModel
import dev.echo.player.ui.PlaylistActions
import dev.echo.player.ui.PlaylistPicker
import dev.echo.player.ui.SearchScreen
import dev.echo.player.ui.SearchViewModel
import dev.echo.player.ui.TrackActions
import dev.echo.player.ui.glass
import dev.echo.player.ui.rememberPlayerSheetState
import dev.echo.player.ui.tappable
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private var showWaveHint = true

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        Journal.log("экран: открыт${if (savedInstanceState != null) " (восстановлен)" else ""}")
        // "Моя волна" explains itself on the first few launches; after that it's known.
        val prefs = getSharedPreferences("echo", MODE_PRIVATE)
        val launches = prefs.getInt("launches", 0) + if (savedInstanceState == null) 1 else 0
        if (savedInstanceState == null) prefs.edit().putInt("launches", launches).apply()
        showWaveHint = launches <= WAVE_HINT_LAUNCHES
        // The last word on "Back": when nothing inside Echo wants it (we're on "Слушать" with the
        // player closed), Echo goes to the background instead of closing its screen, so the
        // player stays connected and the music keeps playing. Handlers added later in Compose
        // (player, playlist, tabs) come first.
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                Journal.log("назад: Echo уходит в фон")
                moveTaskToBack(true)
            }
        })
        setContent {
            EchoTheme { AppRoot(showWaveHint = showWaveHint) }
        }
    }

    override fun onDestroy() {
        Journal.log("экран: закрыт${if (isFinishing) " (завершён)" else " (пересоздаётся)"}")
        super.onDestroy()
    }

    /** The phone may kill the app any time after it leaves the screen: save now, not in 0.5 s. */
    @androidx.annotation.OptIn(UnstableApi::class)
    override fun onStop() {
        super.onStop()
        Journal.log("экран: скрыт")
        // Off the main thread: leaving the app must stay instant.
        val library = (application as EchoApp).library
        Thread { library.flush() }.start()
    }
}

private enum class Tab(val label: String, val icon: ImageVector) {
    Listen("Слушать", AppIcons.Wave),
    Search("Поиск", AppIcons.Search),
    Mine("Моё", AppIcons.Library),
}

/** Something to name: a new playlist (optionally starting with a track) or an existing one. */
private sealed interface Naming {
    data class New(val track: Track?) : Naming
    data class Rename(val playlist: Playlist) : Naming
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun AppRoot(
    showWaveHint: Boolean,
    search: SearchViewModel = viewModel(),
    player: PlayerViewModel = viewModel(),
    collection: CollectionViewModel = viewModel(),
) {
    val ps by player.state.collectAsStateWithLifecycle()
    val favorites by collection.favorites.collectAsStateWithLifecycle()
    val playlists by collection.playlists.collectAsStateWithLifecycle()
    val downloads by collection.downloads.collectAsStateWithLifecycle()
    val stats by collection.stats.collectAsStateWithLifecycle()
    val favoriteIds = remember(favorites) { favorites.map { it.id }.toSet() }

    var tab by rememberSaveable { mutableIntStateOf(Tab.Listen.ordinal) }
    val sheet = rememberPlayerSheetState()
    val haze = rememberHazeState()

    var hud by remember { mutableStateOf<Pair<Long, String>?>(null) }
    val say = { text: String -> hud = System.nanoTime() to text }

    var picking by remember { mutableStateOf<Track?>(null) }
    var naming by remember { mutableStateOf<Naming?>(null) }
    var deleting by remember { mutableStateOf<Playlist?>(null) }

    val actions = remember {
        TrackActions(
            playNext = { player.playNext(it); say("Сыграет следующим") },
            addToQueue = { player.addToQueue(it); say("В очереди") },
            toggleFavorite = {
                val was = collection.favorites.value.any { f -> f.id == it.id }
                collection.toggleFavorite(it)
                say(if (was) "Убрано из избранного" else "В избранном")
            },
            addToPlaylist = { picking = it },
            download = { collection.download(it); say("Скачиваю") },
            removeDownload = { collection.removeDownload(it.id); say("Загрузка удалена") },
        )
    }
    val playlistActions = remember {
        PlaylistActions(
            create = { naming = Naming.New(null) },
            rename = { naming = Naming.Rename(it) },
            delete = { deleting = it },
            removeTrack = { p, t -> collection.removeFromPlaylist(p.id, t.id) },
            move = { p, from, to -> collection.moveInPlaylist(p.id, from, to) },
        )
    }
    val onDownloadAll = { tracks: List<Track> ->
        val started = collection.downloadAll(tracks)
        say(if (started > 0) "Скачиваю: ${started}" else "Всё уже скачано")
    }

    RequestNotificationPermission()
    val context = androidx.compose.ui.platform.LocalContext.current
    var exitReport by remember { mutableStateOf(ExitReport.consume(context)) }
    var journal by remember { mutableStateOf<String?>(null) }
    var intro by rememberSaveable { mutableStateOf(true) }
    AskToRunUnrestricted(playing = ps.isPlaying)
    LaunchedEffect(ps.current == null) { if (ps.current == null) sheet.close() }
    // "Back" steps out one level at a time, like other music apps: the player closes first,
    // then any other tab returns to "Слушать", and only from there Echo goes to the background
    // (moved back, not closed, so the music and the screen state stay as they were).
    BackHandler(enabled = !sheet.isOpen && tab != Tab.Listen.ordinal) {
        Journal.log("назад: вкладка ${Tab.entries[tab].label} → Слушать")
        tab = Tab.Listen.ordinal
    }
    BackHandler(enabled = sheet.isOpen) {
        Journal.log("назад: сворачиваю плеер")
        sheet.close()
    }

    val density = LocalDensity.current
    val navBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val chromeHeight = 64.dp + 8.dp + (if (ps.current != null) 64.dp + 8.dp else 0.dp)
    val bottomInset by animateDpAsState(chromeHeight + navBar + 8.dp, Motion.smooth(), label = "inset")

    CompositionLocalProvider(LocalHaze provides haze, LocalBottomInset provides bottomInset) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Ink.Black)
                .onSizeChanged { sheet.heightPx = it.height.toFloat().coerceAtLeast(1f) },
        ) {
            // The sheet's spring overshoots a little past "closed" and "open"; everything drawn
            // from it stays within 0..1 (a negative corner radius crashes Compose).
            val openness = { (1f - sheet.offset.value).coerceIn(0f, 1f) }

            // Content. Steps back, like a card, while the player covers it.
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val p = openness()
                        val scale = 1f - 0.07f * p
                        scaleX = scale
                        scaleY = scale
                        translationY = 16.dp.toPx() * p
                        shape = RoundedCornerShape(28.dp * p)
                        clip = p > 0f
                    },
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .hazeSource(haze)
                        .background(Ink.Black)
                        .statusBarsPadding(),
                ) {
                    AnimatedContent(
                        targetState = tab,
                        transitionSpec = {
                            (fadeIn(Motion.smooth()) + scaleIn(Motion.smooth(), initialScale = 0.985f)) togetherWith
                                fadeOut(Motion.quick())
                        },
                        label = "tab",
                    ) { t ->
                        when (Tab.entries[t]) {
                            Tab.Listen -> ListenScreen(
                                player = ps,
                                favorites = favorites,
                                stats = stats,
                                onStartWave = { player.startWave(onEmpty = say) },
                                onTogglePlay = player::togglePlay,
                                onPlay = { tracks, i -> player.playAll(tracks, i) },
                                onOpenJournal = { journal = Journal.read().lines().takeLast(150).joinToString("\n") },
                                showWaveHint = showWaveHint,
                            )
                            Tab.Search -> SearchScreen(
                                vm = search,
                                player = ps,
                                favoriteIds = favoriteIds,
                                downloads = downloads,
                                actions = actions,
                                onPlay = { tracks, i -> player.playAll(tracks, i) },
                            )
                            Tab.Mine -> CollectionScreen(
                                player = ps,
                                favorites = favorites,
                                playlists = playlists,
                                downloads = downloads,
                                actions = actions,
                                playlistActions = playlistActions,
                                onPlay = { tracks, i, shuffle -> player.playAll(tracks, i, shuffle) },
                                onDownloadAll = onDownloadAll,
                                onMoveFavorite = collection::moveFavorite,
                            )
                        }
                    }
                }
                // Scroll edge: content fades out under the status bar instead of a hard line.
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 12.dp)
                        .background(Brush.verticalGradient(listOf(Ink.Black, Ink.Black.copy(alpha = 0.85f), Color.Transparent))),
                )
                // Dim as the player rises.
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = openness() * 0.6f }.background(Color.Black))
            }

            // Floating glass chrome.
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .graphicsLayer {
                        val p = openness()
                        alpha = 1f - p
                        translationY = 24.dp.toPx() * p
                    }
                    .navigationBarsPadding()
                    .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
            ) {
                AnimatedVisibility(
                    visible = ps.current != null,
                    enter = slideInVertically(Motion.sheet()) { it } + fadeIn(Motion.smooth()),
                    exit = slideOutVertically(Motion.smooth()) { it } + fadeOut(Motion.quick()),
                ) {
                    Column {
                        MiniPlayer(ps, player, sheet)
                        Spacer(Modifier.height(8.dp))
                    }
                }
                TabBar(selected = tab, onSelect = { tab = it })
            }

            if (ps.current != null && sheet.visible) {
                val id = ps.current?.mediaId
                FullPlayer(
                    s = ps,
                    vm = player,
                    sheet = sheet,
                    favorite = id in favoriteIds,
                    download = id?.let(downloads::get),
                    actions = actions,
                )
            }

            Hud(
                hud,
                solid = sheet.isOpen,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = if (sheet.isOpen) navBar + 120.dp else bottomInset + 4.dp),
            )

            // Once per launch: the Echo mark pulses, then dissolves into the app.
            if (intro) LaunchIntro(onDone = { intro = false })
        }
    }

    picking?.let { track ->
        PlaylistPicker(
            track = track,
            playlists = playlists,
            onPick = { playlist ->
                picking = null
                val added = collection.addToPlaylist(playlist.id, track)
                say(if (added) "Добавлено в «${playlist.name}»" else "Уже в «${playlist.name}»")
            },
            onCreate = {
                picking = null
                naming = Naming.New(track)
            },
            onDismiss = { picking = null },
        )
    }

    when (val n = naming) {
        is Naming.New -> NameDialog(
            title = "Новый плейлист",
            initial = "",
            confirm = "Создать",
            onConfirm = { name ->
                collection.createPlaylist(name, listOfNotNull(n.track))
                naming = null
                say(if (n.track != null) "Плейлист создан, трек добавлен" else "Плейлист создан")
            },
            onDismiss = { naming = null },
        )
        is Naming.Rename -> NameDialog(
            title = "Название плейлиста",
            initial = n.playlist.name,
            confirm = "Готово",
            onConfirm = { name -> collection.renamePlaylist(n.playlist.id, name); naming = null },
            onDismiss = { naming = null },
        )
        null -> Unit
    }

    exitReport?.let { report ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { exitReport = null },
            containerColor = Ink.SurfaceHigh,
            shape = RoundedCornerShape(20.dp),
            title = { Text("Echo закрылась в прошлый раз", color = Ink.Text, style = MaterialTheme.typography.titleLarge) },
            text = {
                Text(
                    report,
                    color = Ink.TextSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .height(280.dp)
                        .verticalScroll(androidx.compose.foundation.rememberScrollState()),
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Echo", report))
                    exitReport = null
                    say("Скопировано")
                }) { Text("Скопировать", color = Ink.Text, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { exitReport = null }) {
                    Text("Закрыть", color = Ink.TextSecondary)
                }
            },
        )
    }

    journal?.let { text ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { journal = null },
            containerColor = Ink.SurfaceHigh,
            shape = RoundedCornerShape(20.dp),
            title = { Text("Журнал", color = Ink.Text, style = MaterialTheme.typography.titleLarge) },
            text = {
                Text(
                    text.ifBlank { "Пока пусто" },
                    color = Ink.TextSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .height(360.dp)
                        .verticalScroll(androidx.compose.foundation.rememberScrollState(Int.MAX_VALUE)),
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Echo", text))
                    journal = null
                    say("Скопировано")
                }) { Text("Скопировать", color = Ink.Text, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { Journal.clear(); journal = null; say("Журнал очищен") }) {
                    Text("Очистить", color = Ink.TextSecondary)
                }
            },
        )
    }

    deleting?.let { playlist ->
        ConfirmDialog(
            text = "Удалить «${playlist.name}»? Треки останутся в избранном и загрузках",
            confirm = "Удалить",
            onConfirm = {
                collection.deletePlaylist(playlist.id)
                deleting = null
                say("Плейлист удалён")
            },
            onDismiss = { deleting = null },
        )
    }
}

/** Glass capsule with a thumb that springs to the selected tab. */
@Composable
private fun TabBar(selected: Int, onSelect: (Int) -> Unit) {
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .height(64.dp)
            .glass(RoundedCornerShape(32.dp))
            .padding(4.dp),
    ) {
        val width = maxWidth / Tab.entries.size
        val x by animateDpAsState(width * selected, Motion.sheet(), label = "tabThumb")
        Box(
            Modifier
                .offset(x = x)
                .width(width)
                .fillMaxHeight()
                .clip(RoundedCornerShape(28.dp))
                .background(Color.White.copy(alpha = 0.11f)),
        )
        Row(Modifier.fillMaxSize()) {
            Tab.entries.forEach { t ->
                val active = t.ordinal == selected
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .tappable(pressed = 0.9f) { onSelect(t.ordinal) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                ) {
                    Icon(t.icon, null, Modifier.size(22.dp), tint = if (active) Ink.Text else Ink.TextSecondary)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        t.label,
                        fontSize = 11.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (active) Ink.Text else Ink.TextSecondary,
                    )
                }
            }
        }
    }
}

/** Short confirmation in glass, instead of a system toast. */
@Composable
private fun Hud(message: Pair<Long, String>?, solid: Boolean, modifier: Modifier = Modifier) {
    var shown by remember { mutableStateOf<Pair<Long, String>?>(null) }
    LaunchedEffect(message) {
        if (message == null) return@LaunchedEffect
        shown = message
        delay(1800)
        shown = null
    }
    AnimatedVisibility(
        visible = shown != null,
        enter = fadeIn(Motion.smooth()) + scaleIn(Motion.lively(), initialScale = 0.9f),
        exit = fadeOut(Motion.smooth()) + scaleOut(Motion.smooth(), targetScale = 0.95f),
        modifier = modifier,
    ) {
        var text by remember { mutableStateOf("") }
        shown?.let { text = it.second }
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = Ink.Text,
            modifier = Modifier
                .then(
                    if (solid) Modifier.clip(RoundedCornerShape(50)).background(Ink.SurfaceHighest)
                    else Modifier.glass(RoundedCornerShape(50))
                )
                .padding(horizontal = 18.dp, vertical = 10.dp),
        )
    }
}

/** Android 13+ asks before an app may show the playback notification. */
@Composable
private fun RequestNotificationPermission() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }
}

/**
 * Phones like Xiaomi kill background apps on "clear all" unless the app is exempt from
 * battery optimization. Asks once, the first time music actually plays.
 */
@Composable
private fun AskToRunUnrestricted(playing: Boolean) {
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(playing) {
        if (!playing) return@LaunchedEffect
        val power = context.getSystemService(android.os.PowerManager::class.java) ?: return@LaunchedEffect
        if (power.isIgnoringBatteryOptimizations(context.packageName)) return@LaunchedEffect
        val prefs = context.getSharedPreferences("echo", android.content.Context.MODE_PRIVATE)
        if (prefs.getBoolean("askedBattery", false)) return@LaunchedEffect
        prefs.edit().putBoolean("askedBattery", true).apply()
        runCatching {
            context.startActivity(
                android.content.Intent(
                    android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    android.net.Uri.parse("package:${context.packageName}"),
                ),
            )
        }
    }
}

/** How many launches show the line explaining "Моя волна". */
private const val WAVE_HINT_LAUNCHES = 6
