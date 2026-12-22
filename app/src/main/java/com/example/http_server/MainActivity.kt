package com.example.http_server

import android.Manifest
import android.content.ActivityNotFoundException
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.http_server.ui.FolderScreen
import com.example.http_server.ui.HomeScreen
import com.example.http_server.ui.LogScreen
import com.example.http_server.ui.ServerViewModel
import com.example.http_server.ui.SettingsScreen
import com.example.http_server.ui.theme.AppTheme
import com.example.http_server.util.PermissionUtils

class MainActivity : ComponentActivity() {

    private val viewModel: ServerViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val clear = SystemBarStyle.dark(Color.TRANSPARENT)
        enableEdgeToEdge(clear, clear)
        setContent { AppTheme { AppRoot(viewModel) } }
    }
}

@Composable
private fun AppRoot(viewModel: ServerViewModel) {
    val context = LocalContext.current

    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose { }
    }

    val allFiles = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { viewModel.refresh() }
    val readFiles = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { viewModel.refresh() }
    val allowFiles: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            PermissionUtils.allFilesAccessIntents(context).any {
                try { allFiles.launch(it); true } catch (_: ActivityNotFoundException) { false }
            }
        } else {
            readFiles.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    // The server also runs without its notification, so either answer starts it
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { viewModel.start() }
    val start: () -> Unit = {
        if (PermissionUtils.hasNotificationPermission(context)) viewModel.start()
        else notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    val nav = rememberNavController()
    val back: () -> Unit = { nav.popBackStack() }
    NavHost(nav, startDestination = "home", modifier = Modifier.fillMaxSize()) {
        composable("home") {
            HomeScreen(
                viewModel,
                onAllowFiles = allowFiles,
                onStart = start,
                onChooseFolder = { nav.navigate("folder") { launchSingleTop = true } },
                onOpenSettings = { nav.navigate("settings") { launchSingleTop = true } },
            )
        }
        composable("settings") {
            SettingsScreen(
                viewModel,
                onAllowFiles = allowFiles,
                onChooseFolder = { nav.navigate("folder") { launchSingleTop = true } },
                onOpenLog = { nav.navigate("log") { launchSingleTop = true } },
                onBack = back,
            )
        }
        composable("folder") {
            FolderScreen(viewModel.rootPath.value, onChoose = { viewModel.setRootPath(it); back() }, onBack = back)
        }
        composable("log") { LogScreen(viewModel, back) }
    }
}
