package com.example

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Color
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import studio.dxr.pluginstudio.playback.DxrPlaybackService
import studio.dxr.pluginstudio.ui.DxrStudioApp
import studio.dxr.pluginstudio.ui.theme.DxrStudioTheme
import studio.dxr.pluginstudio.viewmodel.StudioViewModel

class MainActivity : ComponentActivity() {

    private val studioViewModel: StudioViewModel by viewModels()
    private var isServiceBound = false

    private val playbackServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            isServiceBound = true
            (service as? DxrPlaybackService.LocalBinder)?.getService()?.syncTransportStateNow()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            isServiceBound = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        setContent {
            DxrStudioTheme {
                DxrStudioApp(viewModel = studioViewModel)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val serviceIntent = Intent(this, DxrPlaybackService::class.java)
        try {
            isServiceBound = bindService(serviceIntent, playbackServiceConnection, Context.BIND_AUTO_CREATE)
        } catch (_: Exception) {
            isServiceBound = false
        }
    }

    override fun onResume() {
        super.onResume()
        studioViewModel.onAppResumed()
    }

    override fun onPause() {
        super.onPause()
        studioViewModel.onAppPaused()
    }

    override fun onStop() {
        if (isServiceBound) {
            try {
                unbindService(playbackServiceConnection)
            } catch (_: Exception) {
            }
            isServiceBound = false
        }
        super.onStop()
    }
}
