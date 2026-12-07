package com.example.nicotv

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.example.nicotv.diag.Diag
import com.example.nicotv.ui.NicoTvRoot

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { NicoTvRoot() }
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
