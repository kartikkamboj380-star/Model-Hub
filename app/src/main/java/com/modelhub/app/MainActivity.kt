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
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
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
import com.modelhub.app.ui.settings.SettingsScreen
import com.modelhub.app.ui.settings.SettingsViewModel
import com.modelhub.app.ui.theme.ModelHubTheme
import java.io.File

object Routes {
    const val DISCOVER = "discover"
    const val DETAIL = "detail/{modelId}"
    private const val DETAIL_ARG = "modelId"

    fun detail(modelId: String): String =
        "detail/${Uri.encode(modelId)}"

    const val LIBRARY = "library"
    const val DOWNLOADS = "downloads"
    const val SETTINGS = "settings"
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

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            ModelHubTheme {
                ModelHubAppRoot()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelHubAppRoot() {
    val container = com.modelhub.app.ui.appContainer()
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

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

    val topLevelRoutes = setOf(Routes.DISCOVER, Routes.LIBRARY, Routes.DOWNLOADS, Routes.SETTINGS)

    Scaffold(
        bottomBar = {
            if (currentRoute in topLevelRoutes) {
                NavigationBar {
                    NavigationBarItem(
                        selected = currentRoute == Routes.DISCOVER,
                        onClick = { navController.navigateTopLevel(navController, Routes.DISCOVER) },
                        icon = { Icon(Icons.Filled.Home, contentDescription = "Discover") },
                        label = { Text("Discover") },
                    )
                    NavigationBarItem(
                        selected = currentRoute == Routes.LIBRARY,
                        onClick = { navController.navigateTopLevel(navController, Routes.LIBRARY) },
                        icon = { Icon(Icons.Filled.Storage, contentDescription = "My models") },
                        label = { Text("My models") },
                    )
                    NavigationBarItem(
                        selected = currentRoute == Routes.DOWNLOADS,
                        onClick = { navController.navigateTopLevel(navController, Routes.DOWNLOADS) },
                        icon = { Icon(Icons.Filled.Download, contentDescription = "Downloads") },
                        label = { Text("Downloads") },
                    )
                    NavigationBarItem(
                        selected = currentRoute == Routes.SETTINGS,
                        onClick = { navController.navigateTopLevel(navController, Routes.SETTINGS) },
                        icon = { Icon(Icons.Filled.Settings, contentDescription = "Settings") },
                        label = { Text("Settings") },
                    )
                }
            }
        }
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = Routes.DISCOVER,
            modifier = Modifier.padding(padding),
        ) {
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
                    onOpenSettings = { navController.navigateTopLevel(navController, Routes.SETTINGS) },
                )
            }
            composable(Routes.LIBRARY) {
                val vm: LibraryViewModel = viewModel(factory = LibraryViewModel.factory(container))
                LibraryScreen(
                    viewModel = vm,
                    onOpenChat = { relativePath -> navController.navigate(Routes.chat(relativePath)) },
                    onBrowseModels = { navController.navigateTopLevel(navController, Routes.DISCOVER) },
                )
            }
            composable(Routes.DOWNLOADS) {
                val vm: DownloadsViewModel = viewModel(factory = DownloadsViewModel.factory(container.downloadRepository))
                DownloadsScreen(
                    viewModel = vm,
                    onBrowseModels = { navController.navigateTopLevel(navController, Routes.DISCOVER) },
                    onOpenChat = { relativePath -> navController.navigate(Routes.chat(relativePath)) },
                )
            }
            composable(Routes.SETTINGS) {
                val vm: SettingsViewModel = viewModel(factory = SettingsViewModel.factory(container))
                SettingsScreen(viewModel = vm)
            }
            composable(
                route = Routes.CHAT,
                arguments = listOf(navArgument("path") { type = NavType.StringType }),
            ) { entry ->
                val relativePath = Routes.chatPathFrom(entry)
                val vm: ChatViewModel = viewModel(factory = ChatViewModel.factory(container))
                LaunchedEffect(relativePath) {
                    if (relativePath.startsWith("cloud:")) {
                        vm.startCloud(relativePath.removePrefix("cloud:"))
                    } else {
                        vm.loadModel(File(container.modelsDir, relativePath))
                    }
                }
                ChatScreen(
                    viewModel = vm,
                    onBack = { navController.popBackStack() },
                )
            }
        }
    }
}

private fun NavHostController.navigateTopLevel(navController: NavHostController, route: String) {
    navController.navigate(route) {
        popUpTo(navController.graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}
