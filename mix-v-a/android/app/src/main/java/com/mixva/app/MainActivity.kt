package com.mixva.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.mixva.app.ui.nav.AppNav
import com.mixva.app.ui.theme.MixVaTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MixVaTheme { AppNav() } }
    }
}
