package com.example

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import studio.dxr.pluginstudio.ui.DxrStudioApp
import studio.dxr.pluginstudio.ui.theme.DxrStudioTheme
import studio.dxr.pluginstudio.viewmodel.StudioViewModel

class MainActivity : ComponentActivity() {

    private val studioViewModel: StudioViewModel by viewModels()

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

    override fun onResume() {
        super.onResume()
        studioViewModel.onAppResumed()
    }

    override fun onPause() {
        super.onPause()
        studioViewModel.onAppPaused()
    }
}
