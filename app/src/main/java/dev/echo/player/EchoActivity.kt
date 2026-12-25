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
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.util.UnstableApi
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import dev.echo.player.data.Playlist
import dev.echo.player.data.Track
import dev.echo.player.data.artistToOpen
import dev.echo.player.ui.AppIcons
import dev.echo.player.ui.ArtistPages
import dev.echo.player.ui.CollectionScreen
import dev.echo.player.ui.CollectionViewModel
import dev.echo.player.ui.ConfirmDialog
import dev.echo.player.ui.EchoTheme
import dev.echo.player.ui.FullPlayer
import dev.echo.player.ui.Ink
import dev.echo.player.ui.LaunchIntro
import dev.echo.player.ui.ProfileScreen
import dev.echo.player.ui.RecapScreen
import dev.echo.player.ui.ReportScreen
import dev.echo.player.ui.S
import dev.echo.player.ui.LookSettings
import dev.echo.player.ui.PlayerSettings
import dev.echo.player.ui.SettingsScreen
import dev.echo.player.ui.SettingsSection
import dev.echo.player.ui.SoundSettings
import dev.echo.player.ui.ListenScreen
import dev.echo.player.ui.MixScreen
import dev.echo.player.ui.LocalBottomInset
import dev.echo.player.ui.Backdrop
import dev.echo.player.ui.CoversScenes
import dev.echo.player.ui.PlayerCoversScenes
import dev.echo.player.ui.SceneClock
import dev.echo.player.ui.SceneLayer
import dev.echo.player.ui.LocalHaze
import dev.echo.player.ui.CapsuleButton
import dev.echo.player.ui.EchoDialog
import dev.echo.player.ui.behindDialogs
import dev.echo.player.ui.LocalDialogs
import dev.echo.player.ui.DialogLayer
import dev.echo.player.ui.DialogHost
import dev.echo.player.ui.MiniPlayer
import dev.echo.player.ui.Motion
import dev.echo.player.ui.NameDialog
import dev.echo.player.ui.ImportDialog
import dev.echo.player.ui.ImportLinkRow
import dev.echo.player.ui.ImportViewModel
import dev.echo.player.data.ImportLink
import dev.echo.player.ui.PlayerViewModel
import dev.echo.player.ui.PlaylistActions
import dev.echo.player.ui.PlaylistPicker
import dev.echo.player.ui.SearchScreen
import dev.echo.player.ui.SearchViewModel
import dev.echo.player.ui.TrackActions
import dev.echo.player.ui.Trail
import dev.echo.player.ui.glass
import dev.echo.player.ui.rememberPlayerSheetState
import dev.echo.player.ui.tappable
import kotlinx.coroutines.delay

/**
 * The one screen of Echo. The phone opens it through one of the names in the manifest, each with an icon
 * of its own (see LauncherIcon.kt); the first of them is still called MainActivity.
 */
class EchoActivity : ComponentActivity() {
    private var showWaveHint = true

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        Journal.log("экран: открыт${if (savedInstanceState != null) " (восстановлен)" else ""}")
        // "My wave" explains itself on the first few launches; after that it's known.
        val prefs = getSharedPreferences("echo", MODE_PRIVATE)
        val launches = prefs.getInt("launches", 0) + if (savedInstanceState == null) 1 else 0
        if (savedInstanceState == null) prefs.edit().putInt("launches", launches).apply()
        showWaveHint = launches <= WAVE_HINT_LAUNCHES
        // Opened by the browser coming back from a sign-in. Not again when the screen is only
        // recreated: the same intent comes back with it, and its code was already used.
        if (savedInstanceState == null) signInFrom(intent)
        // The last word on "Back": when nothing inside Echo wants it (we're on "Listen" with the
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
            EchoTheme {
                // Dark icons on the light theme's white status bar, light ones on black.
                val light = Ink.palette.light
                LaunchedEffect(light) {
                    val bars = if (light) SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                    else SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
                }
                // What shows for a moment where nothing is drawn yet, like behind a turning screen.
                val palette = Ink.palette
                LaunchedEffect(palette) {
                    window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(palette.background.toArgb()))
                }
                // The next launch opens in this theme from the first moment.
                val theme = Ink.mode
                LaunchedEffect(theme) { LaunchScreen.follow(this@EchoActivity, theme) }
                AppRoot(showWaveHint = showWaveHint)
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        signInFrom(intent)
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    private fun signInFrom(intent: android.content.Intent?) {
        val uri = intent?.dataString ?: return
        if ((application as EchoApp).login.handle(uri)) Journal.log("вход: вернулись из браузера")
    }

    override fun onDestroy() {
        Journal.log("экран: закрыт${if (isFinishing) " (завершён)" else " (пересоздаётся)"}")
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        Updates.visible.value = true
    }

    /** The phone may kill the app any time after it leaves the screen: save now, not in 0.5 s. */
    @androidx.annotation.OptIn(UnstableApi::class)
    override fun onStop() {
        super.onStop()
        Updates.visible.value = false
        Journal.log("экран: скрыт")
        // Off the main thread: leaving the app must stay instant.
        val library = (application as EchoApp).library
        // The icon too: some launchers blink or close an app whose icon changes while it is open.
        val icon = if (isChangingConfigurations) null else LauncherIcon.wanted
        Thread {
            library.flush()
            if (icon != null) LauncherIcon.show(applicationContext, icon)
        }.start()
    }
}

private enum class Tab(val icon: ImageVector) {
    Listen(AppIcons.Wave),
    Search(AppIcons.Search),
    Mine(AppIcons.Library);

    val label: String
        get() = when (this) {
            Listen -> S.listen
            Search -> S.navSearch
            Mine -> S.navMine
        }
}

/** A page over the tabs; deeper pages come later in the list. */
private enum class Page { Profile, Recap, Settings, Look, Player, Sound, Report }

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
    imports: ImportViewModel = viewModel(),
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
    val dialogs = remember { DialogHost() }

    var hud by remember { mutableStateOf<Pair<Long, String>?>(null) }
    val say = { text: String -> hud = System.nanoTime() to text }

    var picking by remember { mutableStateOf<Track?>(null) }
    var naming by remember { mutableStateOf<Naming?>(null) }
    var deleting by remember { mutableStateOf<Playlist?>(null) }
    // The playlist open on "Library": here, so a finished import can open what it made.
    var openPlaylist by rememberSaveable { mutableStateOf<String?>(null) }
    // The mix open on "Listen", by its place in the row.
    var openMix by rememberSaveable { mutableStateOf<Int?>(null) }
    // Artist and album pages opened from one another, over whichever tab is selected.
    var trail by rememberSaveable(stateSaver = Trail.Saver) { mutableStateOf(Trail()) }
    val importStep by imports.importer.step.collectAsStateWithLifecycle()

    var page by rememberSaveable { mutableStateOf<Page?>(null) }
    val actions = remember {
        TrackActions(
            playNext = { player.playNext(it); say(S.willPlayNext) },
            addToQueue = { player.addToQueue(it); say(S.addedToQueue) },
            toggleFavorite = {
                val was = collection.favorites.value.any { f -> f.id == it.id }
                collection.toggleFavorite(it)
                say(if (was) S.removedFavorite else S.inFavorites)
            },
            addToPlaylist = { picking = it },
            download = { collection.download(it); say(S.downloading) },
            removeDownload = { collection.removeDownload(it.id); say(S.downloadRemoved) },
            startWave = { player.startWaveFrom(it, onEmpty = say); say(S.trackWave(it.title)) },
            // The recap's rows have this menu too, and its page would cover the artist's.
            goToArtist = { sheet.close(); page = null; trail = trail.artist(artistToOpen(it)) },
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
        say(if (started > 0) S.downloadingN(started) else S.allDownloaded)
    }

    RequestNotificationPermission()
    // New versions are looked for only while Echo is on screen, not from the background.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) { Updates.runChecks() }
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val app = context.applicationContext as EchoApp
    var exitReport by remember { mutableStateOf(ExitReport.consume(context)) }
    // Pages pushed over everything: your profile, settings, and the problem report reached from there.
    var reportCrash by rememberSaveable { mutableStateOf<String?>(null) }
    var intro by rememberSaveable { mutableStateOf(true) }
    AskToRunUnrestricted(playing = ps.isPlaying)
    // Back from the browser with a sign-in: its outcome shows in the profile, where the account lives.
    val loginStep by app.login.step.collectAsStateWithLifecycle()
    LaunchedEffect(loginStep) { if (loginStep is dev.echo.player.sync.Login.Step.Finishing) page = Page.Profile }
    LaunchedEffect(ps.current == null) { if (ps.current == null) sheet.close() }
    // "Back" steps out one level at a time, like other music apps: the player closes first,
    // then any other tab returns to "Listen", and only from there Echo goes to the background
    // (moved back, not closed, so the music and the screen state stay as they were).
    BackHandler(enabled = !sheet.isOpen && tab != Tab.Listen.ordinal) {
        Journal.log("назад: вкладка ${Tab.entries[tab].label} → Слушать")
        tab = Tab.Listen.ordinal
    }

    val density = LocalDensity.current
    val navBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val chromeHeight = 64.dp + 8.dp + (if (ps.current != null) 64.dp + 8.dp else 0.dp)
    val bottomInset by animateDpAsState(chromeHeight + navBar + 8.dp, Motion.smooth(), label = "inset")

    SceneClock(dialog = dialogs.isOpen)
    CompositionLocalProvider(LocalHaze provides haze, LocalBottomInset provides bottomInset, LocalDialogs provides dialogs) {
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .behindDialogs(dialogs)
                    .background(Ink.Background)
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
                            .background(Ink.Background),
                    ) {
                        // Your own picture or the theme's scene: under the tabs and inside the glass's source,
                        // so the mini-player and the tab bar blur it like the rest.
                        Backdrop(SceneLayer.Tabs)
                        Box(Modifier.fillMaxSize().statusBarsPadding()) {
                            AnimatedContent(
                                targetState = tab,
                                transitionSpec = {
                                    (fadeIn(Motion.smooth()) + scaleIn(Motion.smooth(), initialScale = 0.985f)) togetherWith
                                        fadeOut(Motion.quick())
                                },
                                label = "tab",
                            ) { t ->
                                when (Tab.entries[t]) {
                                    Tab.Listen -> AnimatedContent(
                                        targetState = openMix,
                                        transitionSpec = {
                                            if (targetState != null) {
                                                (slideInHorizontally(Motion.smooth()) { it } + fadeIn(Motion.quick())) togetherWith
                                                    (slideOutHorizontally(Motion.smooth()) { -it / 4 } + fadeOut(Motion.quick()))
                                            } else {
                                                (slideInHorizontally(Motion.smooth()) { -it / 4 } + fadeIn(Motion.quick())) togetherWith
                                                    (slideOutHorizontally(Motion.smooth()) { it } + fadeOut(Motion.quick()))
                                            }
                                        },
                                        label = "mix",
                                    ) { mix ->
                                        if (mix != null) {
                                            BackHandler(enabled = !sheet.isOpen) {
                                                Journal.log("назад: закрываю микс")
                                                openMix = null
                                            }
                                            MixScreen(
                                                index = mix,
                                                store = app.mixes,
                                                player = ps,
                                                favorites = favorites,
                                                downloads = downloads,
                                                actions = actions,
                                                onBack = { openMix = null },
                                                onPlay = { tracks, i, shuffle -> player.playAll(tracks, i, shuffle) },
                                            )
                                        } else {
                                            ListenScreen(
                                                player = ps,
                                                favorites = favorites,
                                                stats = stats,
                                                onStartWave = { player.startWave(onEmpty = say) },
                                                onTogglePlay = player::togglePlay,
                                                onPlay = { tracks, i -> player.playAll(tracks, i) },
                                                onOpenSettings = { page = Page.Settings },
                                                onOpenProfile = { page = Page.Profile },
                                                showWaveHint = showWaveHint,
                                                mixes = app.mixes,
                                                onOpenMix = { openMix = it },
                                            )
                                        }
                                    }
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
                                        openId = openPlaylist,
                                        onOpenChange = { openPlaylist = it },
                                    )
                                }
                            }
                        }
                        ArtistPages(
                            trail = trail,
                            onTrail = { trail = it },
                            backEnabled = !sheet.isOpen,
                            player = player,
                            playingId = ps.current?.mediaId,
                            playing = ps.isPlaying,
                            favoriteIds = favoriteIds,
                            downloads = downloads,
                            actions = actions,
                            say = say,
                        )
                    }
                    // Scroll edge: content fades out under the status bar instead of a hard line.
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 12.dp)
                            .background(Brush.verticalGradient(listOf(Ink.Background, Ink.Background.copy(alpha = 0.85f), Color.Transparent))),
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
                    TabBar(selected = tab, onSelect = { trail = Trail(); tab = it })
                }

                if (ps.current != null && sheet.visible) {
                    PlayerCoversScenes(sheet)
                    // Added as the player shows, so it comes before the handlers of the pages under it.
                    BackHandler(enabled = sheet.isOpen) {
                        Journal.log("назад: сворачиваю плеер")
                        sheet.close()
                    }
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

                AnimatedContent(
                    targetState = page,
                    transitionSpec = {
                        val deeper = (targetState?.ordinal ?: -1) > (initialState?.ordinal ?: -1)
                        if (deeper) {
                            (slideInHorizontally(Motion.smooth()) { it } + fadeIn(Motion.quick())) togetherWith
                                (slideOutHorizontally(Motion.smooth()) { -it / 4 } + fadeOut(Motion.quick()))
                        } else {
                            (slideInHorizontally(Motion.smooth()) { -it / 4 } + fadeIn(Motion.quick())) togetherWith
                                (slideOutHorizontally(Motion.smooth()) { it } + fadeOut(Motion.quick()))
                        }
                    },
                    label = "page",
                ) { shown ->
                    if (shown != null) CoversScenes(SceneLayer.Page)
                    when (shown) {
                        Page.Profile -> ProfileScreen(
                            onBack = { page = null },
                            stats = stats,
                            cloud = app.cloud,
                            login = app.login,
                            onRecap = { page = Page.Recap },
                        )
                        Page.Recap -> RecapScreen(
                            months = app.library.months.collectAsStateWithLifecycle().value,
                            player = ps,
                            favorites = favorites,
                            downloads = downloads,
                            actions = actions,
                            onBack = { page = Page.Profile },
                            onPlay = { tracks, i -> player.playAll(tracks, i) },
                            // The artist's page lies over the tabs, under this one.
                            onArtist = { page = null; trail = trail.artist(artistToOpen(Track("", "", it, 0, null))) },
                        )
                        Page.Settings -> SettingsScreen(
                            onBack = { page = null },
                            onOpen = {
                                page = when (it) {
                                    SettingsSection.Look -> Page.Look
                                    SettingsSection.Player -> Page.Player
                                    SettingsSection.Sound -> Page.Sound
                                    SettingsSection.Report -> { reportCrash = null; Page.Report }
                                }
                            },
                        )
                        Page.Look -> LookSettings(onBack = { page = Page.Settings })
                        Page.Player -> PlayerSettings(onBack = { page = Page.Settings })
                        Page.Sound -> SoundSettings(onBack = { page = Page.Settings })
                        Page.Report -> ReportScreen(
                            // Opened from the crash window or the footer, it goes back to where it came from.
                            onBack = { page = if (reportCrash != null) null else Page.Settings },
                            playerError = ps.error,
                            crash = reportCrash,
                            say = say,
                        )
                        null -> Unit
                    }
                }
                if (page != null) {
                    Hud(hud, solid = true, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = navBar + 24.dp))
                }

                // Once per launch: the Echo mark pulses, then dissolves into the app.
                if (intro) LaunchIntro(onDone = { intro = false })
            }
            // Dialogs float over all of it as glass, the app blurred behind them.
            DialogLayer(dialogs)
        }

        // Dialogs are asked for here but drawn by the layer above.
        picking?.let { track ->
            PlaylistPicker(
                track = track,
                playlists = playlists,
                onPick = { playlist ->
                    picking = null
                    val added = collection.addToPlaylist(playlist.id, track)
                    say(if (added) S.addedTo(playlist.name) else S.alreadyIn(playlist.name))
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
                title = S.newPlaylist,
                initial = "",
                confirm = S.create,
                onConfirm = { name ->
                    naming = null
                    // A Spotify or Yandex Music link pasted as the name: they meant to import it.
                    if (n.track == null && ImportLink.parse(name) != null) {
                        imports.importer.start(name.trim())
                    } else {
                        collection.createPlaylist(name, listOfNotNull(n.track))
                        say(if (n.track != null) S.playlistCreatedWithTrack else S.playlistCreated)
                    }
                },
                onDismiss = { naming = null },
                // Only for an empty playlist: one made around a track has nothing to import.
                extra = if (n.track == null) ({ ImportLinkRow { naming = null; imports.importer.open() } }) else null,
            )
            is Naming.Rename -> NameDialog(
                title = S.rename,
                initial = n.playlist.name,
                confirm = S.save,
                onConfirm = { name -> collection.renamePlaylist(n.playlist.id, name); naming = null },
                onDismiss = { naming = null },
            )
            null -> Unit
        }

        ImportDialog(
            step = importStep,
            onStart = imports.importer::start,
            onOpen = { id ->
                imports.importer.close()
                sheet.close()
                trail = Trail()
                tab = Tab.Mine.ordinal
                openPlaylist = id
            },
            onClose = imports.importer::close,
        )

        exitReport?.let { report ->
            EchoDialog(
                title = S.echoClosed,
                onDismiss = { exitReport = null },
                buttons = {
                    CapsuleButton(S.close, null, primary = false) { exitReport = null }
                    // Straight to the report, the crash already in it.
                    CapsuleButton(S.reportProblem, null, primary = true) {
                        reportCrash = report
                        exitReport = null
                        page = Page.Report
                    }
                },
            ) {
                Text(
                    report,
                    color = Ink.TextSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .heightIn(max = 280.dp)
                        .verticalScroll(androidx.compose.foundation.rememberScrollState()),
                )
            }
        }

        deleting?.let { playlist ->
            ConfirmDialog(
                title = S.deleteQuestion(playlist.name),
                text = S.tracksStay,
                confirm = S.delete,
                danger = true,
                onConfirm = {
                    collection.deletePlaylist(playlist.id)
                    deleting = null
                    say(S.playlistDeleted)
                },
                onDismiss = { deleting = null },
            )
        }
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
                .background(Ink.Text.copy(alpha = 0.1f)),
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
            // A long track title in it stays a capsule of one or two lines.
            maxLines = 2,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier
                .padding(horizontal = 24.dp)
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

/** How many launches show the line explaining "My wave". */
private const val WAVE_HINT_LAUNCHES = 6
