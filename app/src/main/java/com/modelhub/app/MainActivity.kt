package com.modelhub.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.modelhub.app.ui.chat.ChatLoadState
import com.modelhub.app.ui.chat.ChatScreen
import com.modelhub.app.ui.chat.ChatViewModel
import com.modelhub.app.ui.detail.ModelDetailScreen
import com.modelhub.app.ui.detail.ModelDetailViewModel
import com.modelhub.app.ui.discover.DiscoverScreen
import com.modelhub.app.ui.discover.DiscoverViewModel
import com.modelhub.app.ui.downloads.DownloadsScreen
import com.modelhub.app.ui.downloads.DownloadsViewModel
import com.modelhub.app.ui.library.LibraryScreen
import com.modelhub.app.ui.library.LibraryViewModel
import com.modelhub.app.ui.onboarding.OnboardingScreen
import com.modelhub.app.ui.settings.SettingsScreen
import com.modelhub.app.ui.settings.SettingsViewModel
import com.modelhub.app.ui.theme.ModelHubTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File

object Routes {
    const val CHAT_TAB = "chat"
    const val DISCOVER = "discover"
    const val LIBRARY = "library"
    const val DOWNLOADS = "downloads"
    const val SETTINGS = "settings"
    const val YOUR_PHONE = "your-phone"
    const val DEBUG_GALLERY = "debug-gallery"
    const val DETAIL = "detail/{modelId}"
    private const val DETAIL_ARG = "modelId"

    fun detail(modelId: String): String =
        "detail/${Uri.encode(modelId)}"

    const val CHAT = "chat/{path}"
    private const val CHAT_ARG = "path"

    fun chat(relativePath: String): String =
        "chat/${Uri.encode(relativePath)}"

    fun cloudChat(modelId: String): String =
        "chat/${Uri.encode("cloud:$modelId")}"

    fun modelIdFrom(backStackEntry: androidx.navigation.NavBackStackEntry): String =
        Uri.decode(backStackEntry.arguments?.getString(DETAIL_ARG) ?: "")

    fun chatPathFrom(backStackEntry: androidx.navigation.NavBackStackEntry): String =
        Uri.decode(backStackEntry.arguments?.getString(CHAT_ARG) ?: "")
}

/** The four tabs (brief §6): Chat | Discover | My models | Settings. */
private data class TopTab(val route: String, val label: String, val icon: ImageVector)

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            ModelHubAppRoot()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelHubAppRoot() {
    val container = com.modelhub.app.ui.appContainer()
    val scope = rememberCoroutineScope()

    // Theme reacts immediately when the user changes it in Settings
    // (brief §7.16: System default; Material You is an explicit opt-in).
    val settingsData by container.settings.settings.collectAsStateWithLifecycle(
        initialValue = com.modelhub.app.data.storage.AppSettingsData(),
    )
    ModelHubTheme(themeMode = settingsData.themeMode, matchWallpaper = settingsData.matchWallpaper) {
        ModelHubAppContent(container)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelHubAppContent(container: com.modelhub.app.di.AppContainer) {
    val scope = rememberCoroutineScope()

    // First-run onboarding (brief §6): one flag in settings. null = still reading.
    var onboarded by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(Unit) {
        onboarded = container.settings.settings.first().onboardingDone
    }
    if (onboarded == null) return
    if (!onboarded!!) {
        OnboardingScreen(
            onDone = {
                onboarded = true
                scope.launch { container.settings.setOnboardingDone() }
            },
        )
        return
    }

    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    // One ChatViewModel for the whole app: the Chat tab and chat opened from a
    // model share the same loaded model and conversation (brief §6).
    val chatVm: ChatViewModel = viewModel(factory = ChatViewModel.factory(container))

    // Ask for notification permission (Android 13+) so download progress is visible.
    val context = androidx.compose.ui.platform.LocalContext.current
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val tabs = listOf(
        TopTab(Routes.CHAT_TAB, "Chat", Icons.Filled.Chat),
        TopTab(Routes.DISCOVER, "Discover", Icons.Filled.Explore),
        TopTab(Routes.LIBRARY, "My models", Icons.Filled.Storage),
        TopTab(Routes.SETTINGS, "Settings", Icons.Filled.Settings),
    )
    val topLevelRoutes = tabs.map { it.route }.toSet()

    BoxWithConstraints {
        val wide = maxWidth >= 600.dp
        Scaffold(
            bottomBar = {
                if (!wide && currentRoute in topLevelRoutes) {
                    NavigationBar {
                        tabs.forEach { tab ->
                            NavigationBarItem(
                                selected = currentRoute == tab.route,
                                onClick = { navController.navigateTopLevel(tab.route) },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text(tab.label) },
                            )
                        }
                    }
                }
            },
        ) { padding ->
            Row(modifier = Modifier.padding(padding)) {
                if (wide && currentRoute in topLevelRoutes) {
                    NavigationRail {
                        tabs.forEach { tab ->
                            NavigationRailItem(
                                selected = currentRoute == tab.route,
                                onClick = { navController.navigateTopLevel(tab.route) },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text(tab.label) },
                            )
                        }
                    }
                }
                NavHost(
                    navController = navController,
                    startDestination = Routes.DISCOVER,
                    modifier = Modifier.weight(1f),
                ) {
                    composable(Routes.CHAT_TAB) {
                        ChatScreen(
                            viewModel = chatVm,
                            onBack = { navController.popBackStack() },
                        )
                    }
                    composable(Routes.DISCOVER) {
                        val vm: DiscoverViewModel = viewModel(factory = DiscoverViewModel.factory(container))
                        DiscoverScreen(
                            viewModel = vm,
                            onOpenModel = { modelId -> navController.navigate(Routes.detail(modelId)) },
                        )
                    }
                    composable(
                        route = Routes.DETAIL,
                        arguments = listOf(navArgument("modelId") { type = NavType.StringType }),
                    ) { entry ->
                        val modelId = Routes.modelIdFrom(entry)
                        val vm: ModelDetailViewModel = viewModel(
                            factory = ModelDetailViewModel.factory(
                                container.hfRepository,
                                container.downloadRepository,
                                container.cloudStore,
                                { container.deviceProfile() },
                                modelId,
                            ),
                        )
                        ModelDetailScreen(
                            viewModel = vm,
                            container = container,
                            onBack = { navController.popBackStack() },
                            onOpenChat = { relativePath -> navController.navigate(Routes.chat(relativePath)) },
                            onOpenCloudChat = { modelId -> navController.navigate(Routes.cloudChat(modelId)) },
                            onOpenSettings = { navController.navigateTopLevel(Routes.SETTINGS) },
                        )
                    }
                    composable(Routes.LIBRARY) {
                        val vm: LibraryViewModel = viewModel(factory = LibraryViewModel.factory(container))
                        LibraryScreen(
                            viewModel = vm,
                            onOpenChat = { relativePath -> navController.navigate(Routes.chat(relativePath)) },
                            onBrowseModels = { navController.navigateTopLevel(Routes.DISCOVER) },
                            onOpenDownloads = { navController.navigateTopLevel(Routes.DOWNLOADS) },
                        )
                    }
                    composable(Routes.DOWNLOADS) {
                        val vm: DownloadsViewModel = viewModel(factory = DownloadsViewModel.factory(container.downloadRepository))
                        DownloadsScreen(
                            viewModel = vm,
                            onBrowseModels = { navController.navigateTopLevel(Routes.DISCOVER) },
                            onOpenChat = { relativePath -> navController.navigate(Routes.chat(relativePath)) },
                        )
                    }
                    composable(Routes.SETTINGS) {
                        val vm: SettingsViewModel = viewModel(factory = SettingsViewModel.factory(container))
                        SettingsScreen(
                            viewModel = vm,
                            onOpenYourPhone = { navController.navigate(Routes.YOUR_PHONE) },
                            onOpenGallery = { navController.navigate(Routes.DEBUG_GALLERY) },
                        )
                    }
                    composable(Routes.DEBUG_GALLERY) {
                        com.modelhub.app.ui.gallery.DebugGalleryScreen(
                            onBack = { navController.popBackStack() },
                        )
                    }
                    composable(Routes.YOUR_PHONE) {
                        val vm: SettingsViewModel = viewModel(factory = SettingsViewModel.factory(container))
                        com.modelhub.app.ui.phone.YourPhoneScreen(
                            device = vm.device,
                            modelsUsedBytes = vm.modelsUsedBytes,
                        )
                    }
                    composable(
                        route = Routes.CHAT,
                        arguments = listOf(navArgument("path") { type = NavType.StringType }),
                    ) { entry ->
                        val relativePath = Routes.chatPathFrom(entry)
                        LaunchedEffect(relativePath) {
                            if (relativePath.startsWith("cloud:")) {
                                chatVm.startCloud(relativePath.removePrefix("cloud:"))
                            } else {
                                chatVm.loadModel(File(container.modelsDir, relativePath))
                            }
                        }
                        ChatScreen(
                            viewModel = chatVm,
                            onBack = { navController.popBackStack() },
                        )
                    }
                }
            }
        }
    }
}

private fun NavHostController.navigateTopLevel(route: String) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}
