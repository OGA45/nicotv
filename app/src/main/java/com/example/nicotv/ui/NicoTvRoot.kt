package com.example.nicotv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import com.example.nicotv.ui.nav.NicoNavGraph
import com.example.nicotv.ui.theme.NicoTvTheme

@Composable
fun NicoTvRoot(showPicker: Boolean) {
    NicoTvTheme {
        // Text outside a tv-material Surface falls back to LocalContentColor (black by default),
        // which is unreadable on the dark background — provide onBackground app-wide.
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                NicoNavGraph(showPicker)
            }
        }
    }
}
