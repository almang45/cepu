package org.coepoe.app.cepu

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import org.coepoe.app.cepu.ui.CepuScreen

class MainActivity : ComponentActivity() {
    // Permissions are granted in system settings, so the UI re-reads them on every return.
    private var resumes by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { CepuScreen(application as CepuApp, resumes) }
    }

    override fun onResume() {
        super.onResume()
        resumes++
    }
}
