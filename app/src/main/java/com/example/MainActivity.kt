package com.example

import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.example.ui.PrismApp
import com.example.ui.PrismViewModel
import com.example.ui.theme.PrismVrTheme

class MainActivity : ComponentActivity() {

    private val viewModel: PrismViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        requestHighestDisplayRefreshRate()
        setContent {
            PrismVrTheme {
                PrismApp(viewModel = viewModel)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        requestHighestDisplayRefreshRate()
        viewModel.refreshDisplayCapabilities()
        viewModel.refreshJoyCons()
    }

    private fun requestHighestDisplayRefreshRate() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        runCatching {
            val disp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display
            } else {
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay
            } ?: return

            val currentMode = disp.mode
            val sameResModes = disp.supportedModes.filter {
                currentMode == null ||
                    (it.physicalWidth == currentMode.physicalWidth &&
                        it.physicalHeight == currentMode.physicalHeight)
            }
            val maxRate = buildList {
                sameResModes.forEach { mode ->
                    add(mode.refreshRate)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        mode.alternativeRefreshRates.forEach { add(it) }
                    }
                }
            }.maxOrNull() ?: 120f

            val attrs = window.attributes
            // Always request preferredRefreshRate (essential for Samsung S23 Ultra LTPO 120Hz!)
            attrs.preferredRefreshRate = maxRate.coerceAtLeast(120f)
            // Only lock preferredDisplayModeId if a mode natively exposes >= 119Hz
            val nativeHighMode = sameResModes
                .filter { it.refreshRate >= maxRate - 1f }
                .maxByOrNull { it.refreshRate }
            if (nativeHighMode != null && nativeHighMode.refreshRate >= 90f) {
                attrs.preferredDisplayModeId = nativeHighMode.modeId
            }
            window.attributes = attrs
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (event != null && viewModel.joyConManager.onKeyEvent(event, viewModel.isVrActive.value)) {
            return true
        }
        // While phone is sealed inside Cardboard VR, Volume Up / Down recenters the floating screens
        if (viewModel.isVrActive.value &&
            (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)
        ) {
            viewModel.triggerRecenter()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (event != null && viewModel.joyConManager.onKeyEvent(event, viewModel.isVrActive.value)) {
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onGenericMotionEvent(event: android.view.MotionEvent?): Boolean {
        if (event != null && viewModel.joyConManager.onGenericMotionEvent(event)) {
            return true
        }
        return super.onGenericMotionEvent(event)
    }
}
