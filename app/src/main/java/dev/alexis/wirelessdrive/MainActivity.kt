package dev.alexis.wirelessdrive

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dev.alexis.wirelessdrive.data.SavedProfileManager
import dev.alexis.wirelessdrive.data.ClusterManager
import dev.alexis.wirelessdrive.ui.cluster.ClusterScreen
import dev.alexis.wirelessdrive.ui.cluster.ClusterViewModel
import dev.alexis.wirelessdrive.ui.home.GalleryScreen
import dev.alexis.wirelessdrive.ui.home.GalleryViewModel
import dev.alexis.wirelessdrive.ui.login.LoginScreen
import dev.alexis.wirelessdrive.ui.login.LoginViewModel
import dev.alexis.wirelessdrive.ui.theme.WirelessDriveTheme
import dev.alexis.wirelessdrive.ui.upload.UploadScreen
import dev.alexis.wirelessdrive.ui.upload.UploadViewModel
import dev.alexis.wirelessdrive.ui.viewer.MediaViewerScreen
import dev.alexis.wirelessdrive.ui.viewer.MediaViewerViewModel
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private lateinit var insetsController: WindowInsetsControllerCompat

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, false)

        insetsController = WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

            hide(WindowInsetsCompat.Type.systemBars())
        }

        setContent {
            WirelessDriveTheme(darkTheme = true) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    WirelessDriveApp()
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)

        if (hasFocus) {
            insetsController.hide(WindowInsetsCompat.Type.systemBars())
        }
    }
}

@Composable
fun WirelessDriveApp() {
    val application = LocalContext.current.applicationContext as WirelessDriveApplication
    val container = application.container
    val navController: NavHostController = rememberNavController()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    val startDestination =
        if (container.tokenManager.isLoggedIn()) "gallery" else "login"

    // Single, app-wide reaction to "the session just became invalid" --
    // any ViewModel anywhere can report an auth failure to
    // container.sessionManager, and it lands here regardless of which
    // screen the user was on, clearing the whole back stack and dropping
    // them on the login screen.
    LaunchedEffect(container.sessionManager) {
        container.sessionManager.sessionExpired.collect {
            navController.navigate("login") {
                popUpTo(navController.graph.id) { inclusive = true }
                launchSingleTop = true
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures {
                    val activity = context as? ComponentActivity
                    activity?.window?.let { window ->
                        WindowCompat.getInsetsController(window, window.decorView)
                            .hide(WindowInsetsCompat.Type.systemBars())
                    }
                }
            }
    ) {
        NavHost(
            navController = navController,
            startDestination = startDestination
        ) {
            composable("login") {
                val viewModel: LoginViewModel = viewModel(
                    factory = viewModelFactory {
                        initializer {
                            LoginViewModel(
                                container.apiService,
                                container.tokenManager,
                                SavedProfileManager(context.applicationContext),
                                container.serverConfigManager,
                                container.clusterManager
                            )
                        }
                    }
                )

                LoginScreen(
                    viewModel = viewModel,
                    onLoginSuccess = {
                        navController.navigate("gallery") {
                            popUpTo("login") { inclusive = true }
                        }
                    }
                )
            }

            composable("gallery") {
                val viewModel: GalleryViewModel = viewModel(
                    factory = viewModelFactory {
                        initializer {
                            GalleryViewModel(
                                container.apiService,
                                container.sessionManager,
                                container.clusterManager,
                                application
                            )
                        }
                    }
                )

                GalleryScreen(
                    viewModel = viewModel,
                    onMediaClick = { media ->
                        if (media.type == "other" || media.type == "others") {
                            return@GalleryScreen
                        }
                        navController.navigate(
                            "viewer/${media.id}/${media.serverId ?: ClusterManager.MASTER_ID}"
                        )
                    },
                    onUploadClick = {
                        navController.navigate("upload")
                    },
                    onClusterClick = {
                        navController.navigate("cluster")
                    },
                    onLogoutClick = {
                        scope.launch {
                            container.sessionManager.logout()
                        }
                    }
                )
            }

            composable("cluster") {
                val viewModel: ClusterViewModel = viewModel(
                    factory = viewModelFactory {
                        initializer {
                            ClusterViewModel(
                                container.apiService,
                                container.clusterManager,
                                container.sessionManager,
                                SavedProfileManager(context.applicationContext)
                            )
                        }
                    }
                )
                ClusterScreen(
                    viewModel = viewModel,
                    onBackClick = { navController.popBackStack() }
                )
            }

            composable("upload") {
                val viewModel: UploadViewModel = viewModel(
                    factory = viewModelFactory {
                        initializer {
                            UploadViewModel(
                                container.apiService,
                                context.contentResolver,
                                application
                            )
                        }
                    }
                )

                UploadScreen(
                    viewModel = viewModel,
                    onUploadFinished = {
                        navController.popBackStack()
                    },
                    onBackClick = {
                        navController.popBackStack()
                    }
                )
            }

            composable(
                route = "viewer/{mediaId}/{serverId}",
                arguments = listOf(
                    navArgument("mediaId") {
                        type = NavType.StringType
                    },
                    navArgument("serverId") {
                        type = NavType.StringType
                    }
                )
            ) { backStackEntry ->

                val mediaId = backStackEntry.arguments?.getString("mediaId")
                val serverId = backStackEntry.arguments?.getString("serverId")

                if (mediaId != null && serverId != null) {
                    val viewModel: MediaViewerViewModel = viewModel(
                        factory = viewModelFactory {
                            initializer {
                                MediaViewerViewModel(
                                    container.apiService,
                                    container.tokenManager,
                                    container.sessionManager,
                                    container.clusterManager,
                                    context.cacheDir,
                                    mediaId,
                                    serverId
                                )
                            }
                        }
                    )

                    MediaViewerScreen(
                        viewModel = viewModel,
                        onBackClick = {
                            navController.popBackStack()
                        }
                    )
                }
            }
        }
    }
}