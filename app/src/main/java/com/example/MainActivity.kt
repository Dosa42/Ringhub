package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.data.ai.configureAppCheck
import com.example.state.RingHubViewModel
import com.example.ui.agent.AskRingBottomSheet
import com.example.ui.console.ConsoleScreen
import com.example.ui.files.FileHubScreen
import com.example.ui.macros.MacrosScreen
import com.example.ui.ring.RingDashboardScreen
import com.example.ui.routes.RoutesSettingsScreen
import com.example.ui.theme.EmeraldOnline
import com.example.ui.theme.RingHubTheme

enum class RingTab(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    RING("ring_dashboard", R.string.nav_ring, Icons.Rounded.Hub, Icons.Outlined.Hub),
    FILES("file_hub", R.string.nav_files, Icons.Rounded.Folder, Icons.Outlined.Folder),
    MACROS("macro_deck", R.string.nav_macros, Icons.Rounded.Bolt, Icons.Outlined.Bolt),
    CONSOLE("console_mcp", R.string.nav_console, Icons.Rounded.Terminal, Icons.Outlined.Terminal),
    ROUTES("routes_settings", R.string.nav_routes, Icons.Rounded.Route, Icons.Outlined.Route)
}

class MainActivity : ComponentActivity() {
    private val viewModel: RingHubViewModel by viewModels {
        RingHubViewModel.Factory((application as RingHubApp).container)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureAppCheck(this, intent)
        enableEdgeToEdge()

        val networkMonitor = (application as RingHubApp).container.networkMonitor

        setContent {
            val config by viewModel.config.collectAsStateWithLifecycle()
            val dashboard by viewModel.dashboard.collectAsStateWithLifecycle()
            val files by viewModel.files.collectAsStateWithLifecycle()
            val transfers by viewModel.transfers.collectAsStateWithLifecycle()
            val macros by viewModel.macros.collectAsStateWithLifecycle()
            val macroDeck by viewModel.macroDeck.collectAsStateWithLifecycle()
            val console by viewModel.console.collectAsStateWithLifecycle()
            val agent by viewModel.agent.collectAsStateWithLifecycle()
            val anthropicApiKey by viewModel.anthropicApiKey.collectAsStateWithLifecycle()
            val nvidiaApiKey by viewModel.nvidiaApiKey.collectAsStateWithLifecycle()
            val history by viewModel.shellHistory.collectAsStateWithLifecycle()
            val safTreeUri by viewModel.safTreeUri.collectAsStateWithLifecycle()
            val toastMessage by viewModel.toastMessage.collectAsStateWithLifecycle()
            val wsPtyStatus by viewModel.wsPtyStatus.collectAsStateWithLifecycle()
            val wsPtyOutput by viewModel.wsPtyOutput.collectAsStateWithLifecycle()
            val wsPtyError by viewModel.wsPtyError.collectAsStateWithLifecycle()
            val wsPtyActiveEndpoint by viewModel.wsPtyActiveEndpoint.collectAsStateWithLifecycle()

            val lifecycleOwner = LocalLifecycleOwner.current
            DisposableEffect(lifecycleOwner) {
                networkMonitor.start()
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        viewModel.refreshRing(silent = true)
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose {
                    lifecycleOwner.lifecycle.removeObserver(observer)
                    networkMonitor.stop()
                }
            }

            val snackbarHostState = remember { SnackbarHostState() }
            LaunchedEffect(toastMessage) {
                toastMessage?.let { msg ->
                    snackbarHostState.showSnackbar(msg)
                    viewModel.clearToast()
                }
            }

            val navController = rememberNavController()
            val navigateToTab: (RingTab) -> Unit = { targetTab ->
                navController.navigate(targetTab.route) {
                    popUpTo(navController.graph.findStartDestination().id) {
                        saveState = true
                    }
                    launchSingleTop = true
                    restoreState = true
                }
            }

            RingHubTheme(
                amoledMode = config.amoledDarkMode,
                darkTheme = config.useDarkTheme
            ) {
                RingHubNavShell(
                    navController = navController,
                    snackbarHostState = snackbarHostState,
                    onSelectTab = navigateToTab,
                    content = { tab, modifier ->
                        when (tab) {
                            RingTab.RING -> RingDashboardScreen(
                                state = dashboard,
                                config = config,
                                onRefresh = { viewModel.refreshRing(silent = false) },
                                onOverrideRoute = viewModel::setRouteOverride,
                                onReconnectAdb = viewModel::reconnectS23AdbFromPc,
                                onReconcileA8 = viewModel::reconcileA8Ring,
                                onControlPcService = viewModel::controlPcService,
                                onTailscaleServe = viewModel::setTailscaleServe,
                                onControlNgrok = viewModel::controlNgrokAgent,
                                onControlA8Daemon = viewModel::controlA8Daemon,
                                onOpenAskRing = { viewModel.openAskRingSheet() },
                                onOpenSshInPty = { host ->
                                    viewModel.launchSshInPty(host)
                                    navigateToTab(RingTab.CONSOLE)
                                },
                                modifier = modifier
                            )
                            RingTab.FILES -> FileHubScreen(
                                state = files,
                                transfers = transfers,
                                config = config,
                                safTreeUri = safTreeUri,
                                onSelectNode = viewModel::selectFileNode,
                                onLoadPath = viewModel::loadDirectory,
                                onNavigateUp = viewModel::navigateUp,
                                onSetSafTree = viewModel::setSafTreeUri,
                                onOpenEditor = viewModel::openFileEditor,
                                onEditorTextChange = viewModel::updateEditorContent,
                                onSaveEditor = viewModel::saveEditorFile,
                                onCloseEditor = viewModel::closeFileEditor,
                                onInspectChecksums = viewModel::inspectChecksums,
                                onCloseChecksums = viewModel::closeChecksumDialog,
                                onDelete = viewModel::deleteFile,
                                onRename = viewModel::renameFile,
                                onCreateFolder = viewModel::createFolder,
                                onTransfer = viewModel::transferFile,
                                onPullAndShare = viewModel::pullAndShare,
                                onUploadUri = viewModel::uploadUriToTarget,
                                onCancelTransfer = viewModel::cancelTransfer,
                                onRetryTransfer = viewModel::retryTransfer,
                                onClearFinishedTransfers = viewModel::clearFinishedTransfers,
                                onOpenAskRing = { viewModel.openAskRingSheet() },
                                modifier = modifier
                            )
                            RingTab.MACROS -> MacrosScreen(
                                macros = macros,
                                deckState = macroDeck,
                                config = config,
                                onRunMacro = viewModel::runMacro,
                                onSaveMacro = viewModel::saveCustomMacro,
                                onDeleteMacro = viewModel::deleteMacro,
                                onDismissDrawer = viewModel::dismissMacroDrawer,
                                onWritePcClipboard = viewModel::writePcClipboard,
                                onOpenAskRing = { viewModel.openAskRingSheet() },
                                modifier = modifier
                            )
                            RingTab.CONSOLE -> ConsoleScreen(
                                state = console,
                                agentState = agent,
                                config = config,
                                activeWebPtyUrl = viewModel.activeWebPtyUrl(),
                                activeMcpUrl = viewModel.currentMcpServerUrl(),
                                shellHistory = history,
                                wsPtyStatus = wsPtyStatus,
                                wsPtyOutput = wsPtyOutput,
                                wsPtyError = wsPtyError,
                                wsPtyActiveEndpoint = wsPtyActiveEndpoint,
                                anthropicKeyConfigured = anthropicApiKey.isNotBlank(),
                                onSelectMode = viewModel::setConsoleMode,
                                onSelectAgentBackend = viewModel::selectAgentBackend,
                                onSelectNvidiaModel = viewModel::selectNvidiaModel,
                                onRefreshNvidiaModels = viewModel::refreshNvidiaModels,
                                onSelectClaudeModel = viewModel::selectClaudeApiModel,
                                onRefreshClaudeModels = viewModel::refreshClaudeModels,
                                onRefreshClaudeOAuth = viewModel::refreshClaudeOAuthToken,
                                onSyncClaudeOAuthToPc = viewModel::syncClaudeOAuthToPc,
                                onOpenRoutesSettings = { navigateToTab(RingTab.ROUTES) },
                                onRefreshClaudeAuth = viewModel::refreshClaudeAuth,
                                onLaunchClaudeSignIn = {
                                    viewModel.launchCommandInWebPty("claude auth login\n")
                                },
                                onSendAgentPrompt = viewModel::sendAgentMessage,
                                onStopAgentRun = viewModel::stopAgentRun,
                                onClearAgentChat = viewModel::clearAgentChat,
                                onSelectWebPtyEngine = viewModel::selectWebPtyEngine,
                                onSelectWebPtyEndpoint = viewModel::selectWebPtyEndpoint,
                                onSelectPtyHost = viewModel::selectPtyHost,
                                onRefreshPtyHosts = viewModel::refreshPtyHosts,
                                onClearPendingWebPtyCommand = viewModel::clearPendingWebPtyCommand,
                                onConnectWsPty = viewModel::connectWsPty,
                                onDisconnectWsPty = viewModel::disconnectWsPty,
                                onSendWsPtyInput = viewModel::sendWsPtyInput,
                                onClearWsPtyOutput = viewModel::clearWsPtyOutput,
                                onSelectShellTarget = viewModel::setShellTarget,
                                onRunShell = viewModel::runShellCommand,
                                onClearHistory = viewModel::clearShellHistory,
                                onSelectMcpServer = viewModel::setMcpServer,
                                onFetchMcpTools = viewModel::fetchMcpTools,
                                onSelectMcpTool = viewModel::selectMcpTool,
                                onCallMcpTool = viewModel::callMcpTool,
                                modifier = modifier
                            )
                            RingTab.ROUTES -> RoutesSettingsScreen(
                                config = config,
                                anthropicApiKey = anthropicApiKey,
                                nvidiaApiKey = nvidiaApiKey,
                                claudeOAuth = agent.claudeOAuth,
                                claudeModels = agent.claudeModels,
                                loadingClaudeModels = agent.loadingClaudeModels,
                                claudeModelsError = agent.claudeModelsError,
                                nvidiaKeyConfigured = agent.nvidiaKeyConfigured,
                                nvidiaKeySourceLabel = agent.nvidiaKeySourceLabel,
                                nvidiaModels = agent.nvidiaModels,
                                loadingNvidiaModels = agent.loadingNvidiaModels,
                                appCheckDiagnostics = agent.appCheck,
                                onUpdateConfig = viewModel::updateConfig,
                                onSaveAnthropicApiKey = viewModel::saveAnthropicApiKey,
                                onSaveNvidiaApiKey = viewModel::saveNvidiaApiKey,
                                onSelectClaudeModel = viewModel::selectClaudeApiModel,
                                onRefreshClaudeModels = viewModel::refreshClaudeModels,
                                onImportClaudeOAuthJson = viewModel::importClaudeOAuthJson,
                                onReloadClaudeOAuthFromSecrets = viewModel::reloadClaudeOAuthFromSecrets,
                                onRefreshClaudeOAuthToken = viewModel::refreshClaudeOAuthToken,
                                onSyncClaudeOAuthToPc = viewModel::syncClaudeOAuthToPc,
                                onPullClaudeOAuthFromPc = viewModel::pullClaudeOAuthFromPc,
                                onClearClaudeOAuthSession = viewModel::clearClaudeOAuthSession,
                                onSelectNvidiaModel = viewModel::selectNvidiaModel,
                                onRefreshNvidiaModels = viewModel::refreshNvidiaModels,
                                onMoveRoutePriority = viewModel::moveRoutePriority,
                                onUpdateRouteEntry = viewModel::updateRouteEntry,
                                onAddCustomEndpoint = viewModel::addCustomEndpoint,
                                onRemoveCustomEndpoint = viewModel::removeCustomEndpoint,
                                onExportJson = viewModel::exportConfigJson,
                                onImportJson = viewModel::importConfigJson,
                                onResetDefaults = viewModel::resetConfigDefaults,
                                modifier = modifier
                            )
                        }
                    }
                )

                if (agent.askSheetVisible) {
                    AskRingBottomSheet(
                        state = agent,
                        anthropicKeyConfigured = anthropicApiKey.isNotBlank(),
                        onDismiss = viewModel::dismissAskRingSheet,
                        onOpenFullConsole = {
                            viewModel.dismissAskRingSheet()
                            viewModel.setConsoleMode(0)
                            navigateToTab(RingTab.CONSOLE)
                        },
                        onSelectBackend = viewModel::selectAgentBackend,
                        onSelectNvidiaModel = viewModel::selectNvidiaModel,
                        onRefreshNvidiaModels = viewModel::refreshNvidiaModels,
                        onSelectClaudeModel = viewModel::selectClaudeApiModel,
                        onRefreshClaudeModels = viewModel::refreshClaudeModels,
                        onRefreshClaudeOAuth = viewModel::refreshClaudeOAuthToken,
                        onSyncClaudeOAuthToPc = viewModel::syncClaudeOAuthToPc,
                        onOpenRoutesSettings = {
                            viewModel.dismissAskRingSheet()
                            navigateToTab(RingTab.ROUTES)
                        },
                        onRefreshClaudeAuth = viewModel::refreshClaudeAuth,
                        onLaunchClaudeSignIn = {
                            viewModel.dismissAskRingSheet()
                            viewModel.launchCommandInWebPty("claude auth login\n")
                            navigateToTab(RingTab.CONSOLE)
                        },
                        onSendPrompt = viewModel::sendAgentMessage,
                        onStopRun = viewModel::stopAgentRun,
                        onClearChat = viewModel::clearAgentChat
                    )
                }
            }
        }
    }
}

@Composable
private fun RingHubNavShell(
    navController: NavHostController,
    snackbarHostState: SnackbarHostState,
    onSelectTab: (RingTab) -> Unit,
    content: @Composable (RingTab, Modifier) -> Unit
) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                tonalElevation = 2.dp,
                windowInsets = WindowInsets.navigationBars
            ) {
                RingTab.entries.forEach { tab ->
                    val selected = currentDestination?.hierarchy?.any { it.route == tab.route } == true
                    val label = stringResource(tab.labelRes)
                    NavigationBarItem(
                        selected = selected,
                        onClick = { onSelectTab(tab) },
                        icon = {
                            Icon(
                                imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                contentDescription = label
                            )
                        },
                        label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = EmeraldOnline,
                            selectedTextColor = EmeraldOnline,
                            indicatorColor = EmeraldOnline.copy(alpha = 0.16f),
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                        ),
                        modifier = Modifier.testTag("nav_${tab.name.lowercase()}")
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            NavHost(
                navController = navController,
                startDestination = RingTab.RING.route,
                modifier = Modifier.fillMaxSize()
            ) {
                RingTab.entries.forEach { tab ->
                    composable(tab.route) {
                        content(tab, Modifier.fillMaxSize())
                    }
                }
            }
        }
    }
}
