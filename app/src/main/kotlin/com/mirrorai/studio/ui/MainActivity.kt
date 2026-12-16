package com.mirrorai.studio.ui

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mirrorai.studio.relay.RelayService

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent {
            MirrorTheme {
                val ui by vm.ui.collectAsStateWithLifecycle()
                val relay by RelayService.status.collectAsStateWithLifecycle()
                BackHandler(enabled = ui.screen == Screen.FRAMES || ui.screen == Screen.SETTINGS) { vm.go(Screen.RELAY) }
                when (ui.screen) {
                    Screen.SIGN_IN -> SignInScreen(ui, vm)
                    Screen.WEDDINGS -> WeddingsScreen(ui, vm)
                    Screen.RELAY -> RelayScreen(ui, relay, vm,
                        onStart = { RelayService.start(this) }, onStop = { RelayService.stop(this) })
                    Screen.FRAMES -> FramesScreen(ui, vm)
                    Screen.SETTINGS -> SettingsScreen(ui, vm)
                }
            }
        }
    }
}
