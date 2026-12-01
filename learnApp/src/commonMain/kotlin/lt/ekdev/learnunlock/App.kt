package lt.ekdev.learnunlock

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** Shared entry point for Android and iOS. */
@Composable
fun App() {
    MaterialTheme {
        Box(Modifier.fillMaxSize())
    }
}
