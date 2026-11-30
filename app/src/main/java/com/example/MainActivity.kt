package com.example

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.os.LocaleList
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.data.local.LanguagePreference
import com.example.data.local.UserPreferences
import com.example.data.local.UserPreferencesStore
import com.example.data.repository.StudioRepository
import com.example.ui.screens.AudioImportScreen
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.ExportScreen
import com.example.ui.screens.FirstTimeGuideDialog
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.StudioEditorScreen
import com.example.ui.theme.SonicForgeTheme
import com.example.ui.theme.ThemePreference
import com.example.ui.viewmodel.DashboardViewModel
import com.example.ui.viewmodel.StudioEditorViewModel
import kotlinx.coroutines.launch
import java.util.Locale

private const val LOCAL_STUDIO_OWNER_ID = "local_studio"
private const val ROUTE_DASHBOARD = "dashboard"
private const val ROUTE_IMPORT = "import"
private const val ROUTE_EDITOR = "editor/{projectId}"
private const val ROUTE_EXPORT = "export"
private const val ROUTE_SETTINGS = "settings"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val baseContext = this@MainActivity
            val prefsStore = remember { UserPreferencesStore(applicationContext) }
            val prefs by prefsStore.preferences.collectAsStateWithLifecycle(initialValue = UserPreferences())
            val systemDark = isSystemInDarkTheme()
            val useDark = when (prefs.theme) {
                ThemePreference.SYSTEM -> systemDark
                ThemePreference.DARK -> true
                ThemePreference.LIGHT -> false
            }

            LaunchedEffect(useDark) {
                val barStyle = if (useDark) {
                    SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                } else {
                    SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle
                )
            }

            val baseConfig = LocalConfiguration.current
            val localizedTuple = remember(prefs.language, baseConfig) {
                buildLocalizedContext(baseContext, baseConfig, prefs.language)
            }

            CompositionLocalProvider(
                LocalContext provides localizedTuple.first,
                LocalConfiguration provides localizedTuple.second
            ) {
                SonicForgeTheme(preference = prefs.theme) {
                    SonicForgeAppRoot(
                        prefs = prefs,
                        prefsStore = prefsStore
                    )
                }
            }
        }
    }
}

private fun buildLocalizedContext(
    activityContext: Context,
    baseConfig: Configuration,
    language: LanguagePreference
): Pair<Context, Configuration> {
    if (language == LanguagePreference.SYSTEM) {
        return activityContext to baseConfig
    }
    val locale = if (language == LanguagePreference.INDONESIAN) Locale.forLanguageTag("in") else Locale.ENGLISH
    val config = Configuration(baseConfig).apply {
        setLocale(locale)
        setLocales(LocaleList(locale))
    }
    val resContext = activityContext.createConfigurationContext(config)
    val wrapper = object : ContextWrapper(activityContext) {
        override fun getResources(): Resources = resContext.resources
    }
    return wrapper to config
}

@Composable
private fun SonicForgeAppRoot(
    prefs: UserPreferences,
    prefsStore: UserPreferencesStore
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val repository = remember { StudioRepository(appContext) }

    val dashboardVm: DashboardViewModel = viewModel(
        key = "dashboard_local",
        factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                DashboardViewModel(repository, LOCAL_STUDIO_OWNER_ID) as T
        }
    )

    val editorVm: StudioEditorViewModel = viewModel(
        key = "editor_local",
        factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                StudioEditorViewModel(appContext, repository, LOCAL_STUDIO_OWNER_ID) as T
        }
    )

    OfflineStudioScaffold(
        prefs = prefs,
        prefsStore = prefsStore,
        dashboardVm = dashboardVm,
        editorVm = editorVm
    )
}

@Composable
private fun OfflineStudioScaffold(
    prefs: UserPreferences,
    prefsStore: UserPreferencesStore,
    dashboardVm: DashboardViewModel,
    editorVm: StudioEditorViewModel
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route ?: ROUTE_DASHBOARD

    val projects by dashboardVm.projects.collectAsStateWithLifecycle()
    val localCacheBytes by dashboardVm.localCacheBytes.collectAsStateWithLifecycle()
    val importState by editorVm.importState.collectAsStateWithLifecycle()

    val reducedMotionActive = remember {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
    }

    var replayOnboardingDialog by remember { mutableStateOf(false) }

    if (!prefs.onboardingCompleted || replayOnboardingDialog) {
        FirstTimeGuideDialog(
            onDismiss = {
                replayOnboardingDialog = false
                if (!prefs.onboardingCompleted) {
                    scope.launch { prefsStore.setOnboardingCompleted(true) }
                }
            }
        )
    }

    val showPrimaryNav = currentRoute == ROUTE_DASHBOARD || currentRoute == ROUTE_IMPORT || currentRoute == ROUTE_SETTINGS

    val navItems = listOf(
        Triple(ROUTE_DASHBOARD, R.string.nav_projects, Icons.Filled.Folder),
        Triple(ROUTE_IMPORT, R.string.nav_import, Icons.Filled.AddCircle),
        Triple(ROUTE_SETTINGS, R.string.nav_settings, Icons.Filled.Settings)
    )

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 600.dp

        Scaffold(
            bottomBar = {
                if (showPrimaryNav && !useNavRail) {
                    NavigationBar {
                        navItems.forEach { (route, labelRes, icon) ->
                            NavigationBarItem(
                                selected = currentRoute == route,
                                onClick = {
                                    navController.navigate(route) {
                                        popUpTo(ROUTE_DASHBOARD) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = { Icon(icon, contentDescription = stringResource(labelRes)) },
                                label = { Text(stringResource(labelRes)) },
                                modifier = Modifier.testTag("nav_$route")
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
                    .consumeWindowInsets(innerPadding)
            ) {
                if (showPrimaryNav && useNavRail) {
                    NavigationRail {
                        navItems.forEach { (route, labelRes, icon) ->
                            NavigationRailItem(
                                selected = currentRoute == route,
                                onClick = {
                                    navController.navigate(route) {
                                        popUpTo(ROUTE_DASHBOARD) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = { Icon(icon, contentDescription = stringResource(labelRes)) },
                                label = { Text(stringResource(labelRes)) },
                                modifier = Modifier.testTag("rail_$route")
                            )
                        }
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = ROUTE_DASHBOARD,
                    modifier = Modifier.weight(1f)
                ) {
                    composable(ROUTE_DASHBOARD) {
                        DashboardScreen(
                            projects = projects,
                            onCreateNewProject = {
                                editorVm.resetImportState()
                                navController.navigate(ROUTE_IMPORT)
                            },
                            onOpenProject = { proj ->
                                navController.navigate("editor/${proj.id}")
                            },
                            onRenameProject = dashboardVm::renameProject,
                            onDuplicateProject = dashboardVm::duplicateProject,
                            onDeleteProject = { proj -> dashboardVm.deleteProject(proj.id) },
                            onOpenSettings = {
                                navController.navigate(ROUTE_SETTINGS) {
                                    popUpTo(ROUTE_DASHBOARD) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            }
                        )
                    }

                    composable(ROUTE_IMPORT) {
                        AudioImportScreen(
                            importState = importState,
                            onStartImport = { uri, title, reduced ->
                                editorVm.startAudioImport(
                                    uri = uri,
                                    customTitle = title,
                                    reducedMotionActive = reduced,
                                    preferences = prefs
                                )
                            },
                            onStartImportWithVideoBackdrop = { uri, title, reduced, useVideoBackdrop ->
                                editorVm.startAudioImport(
                                    uri = uri,
                                    customTitle = title,
                                    reducedMotionActive = reduced,
                                    preferences = prefs,
                                    useVideoAsBackdrop = useVideoBackdrop
                                )
                            },
                            onCancelImport = editorVm::cancelAudioImport,
                            onOpenCreatedProject = { projectId ->
                                editorVm.resetImportState()
                                navController.navigate("editor/$projectId") {
                                    popUpTo(ROUTE_DASHBOARD)
                                }
                            },
                            onReset = editorVm::resetImportState
                        )
                    }

                    composable(
                        route = ROUTE_EDITOR,
                        arguments = listOf(navArgument("projectId") { type = NavType.StringType })
                    ) { entry ->
                        val projectId = entry.arguments?.getString("projectId") ?: return@composable
                        LaunchedEffect(projectId) {
                            editorVm.openProject(
                                projectId = projectId,
                                reducedMotionActive = reducedMotionActive,
                                defaultSafeAreaOverlay = prefs.defaultSafeAreaOverlay
                            )
                        }
                        StudioEditorScreen(
                            viewModel = editorVm,
                            onBack = { navController.popBackStack() },
                            onOpenExport = { navController.navigate(ROUTE_EXPORT) }
                        )
                    }

                    composable(ROUTE_EXPORT) {
                        ExportScreen(
                            viewModel = editorVm,
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable(ROUTE_SETTINGS) {
                        LaunchedEffect(Unit) { dashboardVm.refreshLocalCacheBytes() }
                        SettingsScreen(
                            preferences = prefs,
                            onSelectTheme = { t -> scope.launch { prefsStore.setTheme(t) } },
                            onSelectLanguage = { l -> scope.launch { prefsStore.setLanguage(l) } },
                            onLatencyOffsetChange = { ms -> scope.launch { prefsStore.setLatencyOffsetMs(ms) } },
                            onFlashLimiterDefaultChange = { en -> scope.launch { prefsStore.setDefaultFlashLimiterEnabled(en) } },
                            onSafeAreaDefaultChange = { en -> scope.launch { prefsStore.setDefaultSafeAreaOverlay(en) } },
                            onDefaultExportPresetChange = { p -> scope.launch { prefsStore.setDefaultExportPreset(p) } },
                            localCacheBytes = localCacheBytes,
                            onClearLocalCache = dashboardVm::clearLocalCache,
                            onReplayOnboarding = { replayOnboardingDialog = true },
                            showBackButton = false
                        )
                    }
                }
            }
        }
    }
}
