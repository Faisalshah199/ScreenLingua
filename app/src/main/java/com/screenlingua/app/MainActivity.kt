package com.screenlingua.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.screenlingua.app.ui.MainViewModel
import com.screenlingua.app.ui.ScreenLinguaSettingsScreen
import com.screenlingua.app.ui.theme.ScreenLinguaTheme

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ScreenLinguaTheme {
                ScreenLinguaSettingsScreen(viewModel = viewModel)
            }
        }
    }
}
