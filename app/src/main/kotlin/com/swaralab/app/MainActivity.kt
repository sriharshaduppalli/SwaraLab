package com.swaralab.app

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.swaralab.app.nav.SwaraLabNav
import com.swaralab.app.play.PlayAppUpdateController

class MainActivity : ComponentActivity() {
    private lateinit var playUpdateController: PlayAppUpdateController

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        playUpdateController = PlayAppUpdateController(this).also { it.register() }
        val graph = (application as SwaraLabApplication).graph
        var ready = false
        splash.setKeepOnScreenCondition { !ready }
        setContent {
            ready = true
            SwaraLabNav(graph)
        }
    }

    override fun onResume() {
        super.onResume()
        playUpdateController.onResume()
    }

    override fun onDestroy() {
        playUpdateController.unregister()
        super.onDestroy()
    }
}
