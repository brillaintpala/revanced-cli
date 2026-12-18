package app.revanced.eduplayer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.sp

/**
 * Navigation host. Phase C replaces this with the full
 * Home / Search / Player / Library / Downloads / AI-Settings graph.
 */
@Composable
fun AppNavHost() {
    Scaffold { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "ReVanced Edu Player",
                fontSize = 20.sp,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
