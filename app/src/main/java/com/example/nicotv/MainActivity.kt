package com.example.nicotv

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.example.nicotv.diag.Diag
import com.example.nicotv.ui.NicoTvRoot

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The account picker only on a fresh launch; a restore from saved state brings back its own back stack.
        setContent { NicoTvRoot(showPicker = savedInstanceState == null) }
    }

    override fun onStart() {
        super.onStart()
        Diag.log("ACTIVITY_START")
    }

    override fun onStop() {
        super.onStop()
        Diag.log("ACTIVITY_STOP", "finishing" to isFinishing)
    }
}
