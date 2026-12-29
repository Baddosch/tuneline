package com.example

import android.content.pm.ActivityInfo
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Radio
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.HostViewModel
import com.example.ui.components.EmbeddedBrowserScreen
import com.example.ui.screens.PlaylistsScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.StageScreen
import com.example.ui.theme.TuneLineTheme

enum class HostTab(
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val tag: String
) {
    STAGE(R.string.nav_stage, Icons.Rounded.Radio, Icons.Outlined.Radio, "nav_tab_stage"),
    PLAY(R.string.nav_play, Icons.Rounded.Language, Icons.Outlined.Language, "nav_tab_play"),
    PLAYLISTS(R.string.nav_playlists, Icons.Rounded.LibraryMusic, Icons.Outlined.LibraryMusic, "nav_tab_playlists"),
    SETTINGS(R.string.nav_settings, Icons.Rounded.Tune, Icons.Outlined.Tune, "nav_tab_settings")
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            TuneLineTheme {
                TuneLineApp(
                    onKeepScreenOnChanged = { keepOn ->
                        if (keepOn) {
                            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        } else {
                            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        }
                    },
                    onBrowserDisplayModeChanged = { forceLandscape, immersiveFullscreen ->
                        val targetOrientation = if (forceLandscape) {
                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        } else {
                            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                        }
                        if (requestedOrientation != targetOrientation) {
                            requestedOrientation = targetOrientation
                        }
                        val controller = WindowCompat.getInsetsController(window, window.decorView)
                        controller.systemBarsBehavior =
                            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                        if (immersiveFullscreen) {
                            controller.hide(WindowInsetsCompat.Type.systemBars())
                        } else {
                            controller.show(WindowInsetsCompat.Type.systemBars())
                        }
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TuneLineApp(
    onKeepScreenOnChanged: (Boolean) -> Unit,
    onBrowserDisplayModeChanged: (forceLandscape: Boolean, immersiveFullscreen: Boolean) -> Unit,
    viewModel: HostViewModel = viewModel()
) {
    val gameState by viewModel.gameState.collectAsStateWithLifecycle()
    val serverStatus by viewModel.serverStatus.collectAsStateWithLifecycle()
    val audioState by viewModel.audioState.collectAsStateWithLifecycle()
    val decks by viewModel.decks.collectAsStateWithLifecycle()
    val importProgress by viewModel.importProgress.collectAsStateWithLifecycle()
    val toastMessage by viewModel.toastMessage.collectAsStateWithLifecycle()

    var currentTab by rememberSaveable { mutableStateOf(HostTab.STAGE) }
    var isEmbeddedFullscreen by rememberSaveable { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    // Automatically rotate to landscape when using the embedded browser tab,
    // and enter true immersive fullscreen when requested — without intermediate resets on toggle.
    val inEmbeddedPlay = currentTab == HostTab.PLAY
    val activeFullscreen = inEmbeddedPlay && isEmbeddedFullscreen

    val shouldKeepAwake = (gameState.settings.keepScreenOn && serverStatus.isRunning) || activeFullscreen
    DisposableEffect(shouldKeepAwake) {
        onKeepScreenOnChanged(shouldKeepAwake)
        onDispose { onKeepScreenOnChanged(false) }
    }

    LaunchedEffect(inEmbeddedPlay, activeFullscreen) {
        onBrowserDisplayModeChanged(inEmbeddedPlay, activeFullscreen)
    }
    DisposableEffect(Unit) {
        onDispose {
            onBrowserDisplayModeChanged(false, false)
        }
    }

    LaunchedEffect(toastMessage) {
        val msg = toastMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearToast()
    }

    // Navigate back to Stage tab from secondary tabs on system back press (unless exiting fullscreen)
    BackHandler(enabled = currentTab != HostTab.STAGE && !activeFullscreen) {
        currentTab = HostTab.STAGE
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = if (activeFullscreen) WindowInsets(0, 0, 0, 0) else WindowInsets.safeDrawing,
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                if (!activeFullscreen && !inEmbeddedPlay) {
                    TopAppBar(
                        title = {
                            Text(
                                text = when (currentTab) {
                                    HostTab.STAGE -> "TuneLine Host"
                                    HostTab.PLAY -> "TuneLine Mitspielen"
                                    HostTab.PLAYLISTS -> "Musik-Playlists"
                                    HostTab.SETTINGS -> "Spielregeln"
                                },
                                style = MaterialTheme.typography.headlineMedium
                            )
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.background,
                            titleContentColor = MaterialTheme.colorScheme.onBackground
                        )
                    )
                }
            },
            bottomBar = {
                if (!useRail && !activeFullscreen) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        HostTab.entries.forEach { tab ->
                            val selected = tab == currentTab
                            NavigationBarItem(
                                selected = selected,
                                onClick = {
                                    if (tab != HostTab.PLAY) isEmbeddedFullscreen = false
                                    currentTab = tab
                                },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.labelRes)
                                    )
                                },
                                label = { Text(stringResource(tab.labelRes)) },
                                modifier = Modifier.testTag(tab.tag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail && !activeFullscreen) {
                    NavigationRail(containerColor = MaterialTheme.colorScheme.surface) {
                        HostTab.entries.forEach { tab ->
                            val selected = tab == currentTab
                            NavigationRailItem(
                                selected = selected,
                                onClick = {
                                    if (tab != HostTab.PLAY) isEmbeddedFullscreen = false
                                    currentTab = tab
                                },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.labelRes)
                                    )
                                },
                                label = { Text(stringResource(tab.labelRes)) },
                                modifier = Modifier.testTag(tab.tag)
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                    when (currentTab) {
                        HostTab.STAGE -> StageScreen(
                            gameState = gameState,
                            nextTurnPreview = viewModel.gameEngine.getNextTurnPreview(gameState),
                            serverStatus = serverStatus,
                            audioState = audioState,
                            onToggleServer = viewModel::toggleServer,
                            onRefreshNetwork = viewModel::refreshNetwork,
                            onOpenLocalBrowser = {
                                currentTab = HostTab.PLAY
                                isEmbeddedFullscreen = true
                            },
                            onSelectGameMode = viewModel::setGameMode,
                            onStartGame = viewModel::startGame,
                            onRestartGame = viewModel::restartGame,
                            onTogglePlayPause = viewModel::togglePlayPause,
                            onReplaySnippet = viewModel::replaySnippet,
                            onSkipSong = viewModel::skipCurrentSong,
                            onToggleTitleBonus = viewModel::toggleTitleBonus,
                            onToggleArtistBonus = viewModel::toggleArtistBonus,
                            onNextTurn = viewModel::nextTurn,
                            onReturnToLobby = viewModel::returnToLobby,
                            onRemovePlayer = viewModel::removePlayer,
                            onShowMessage = viewModel::showToast
                        )
                        HostTab.PLAY -> EmbeddedBrowserScreen(
                            url = serverStatus.localUrl,
                            isServerRunning = serverStatus.isRunning,
                            isFullscreen = activeFullscreen,
                            onToggleFullscreen = { isEmbeddedFullscreen = !isEmbeddedFullscreen },
                            onStartServer = viewModel::toggleServer
                        )
                        HostTab.PLAYLISTS -> PlaylistsScreen(
                            decks = decks,
                            activeDeckId = gameState.activeDeckId,
                            gamePhase = gameState.phase,
                            importProgress = importProgress,
                            onSelectDeck = viewModel::selectDeck,
                            onImportUrl = viewModel::importPlaylistUrl,
                            onImportCsvOrText = viewModel::importCsvOrTextPlaylist,
                            onClearImportStatus = viewModel::clearImportStatus,
                            onDeleteCustomDeck = viewModel::deleteCustomDeck,
                            onUpdateSongYear = viewModel::updateSongYear
                        )
                        HostTab.SETTINGS -> SettingsScreen(
                            settings = gameState.settings,
                            filteredSongCount = gameState.totalSongsInDeck,
                            onUpdateSettings = viewModel::updateSettings
                        )
                    }
                }
            }
        }
    }
}
