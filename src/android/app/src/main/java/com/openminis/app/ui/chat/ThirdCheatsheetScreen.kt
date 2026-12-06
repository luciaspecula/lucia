package com.openminis.app.ui.chat

import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/**
 * The «Third» protocol cheatsheet, shipped in assets so it opens offline and
 * always matches the version the agent knows. Plain monospace-ish text: it is
 * a reference card, not an article.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThirdCheatsheetScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val text = remember { loadCheatsheet(ctx) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Протокол «Треть»") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                    }
                },
            )
        },
    ) { pad ->
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier
                .fillMaxSize()
                .padding(pad)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        )
    }
}

private fun loadCheatsheet(ctx: Context): String = runCatching {
    ctx.assets.open("lucia/third-cheatsheet.md").bufferedReader().use { it.readText() }
}.getOrElse { "Шпаргалка не найдена в сборке (assets/lucia/third-cheatsheet.md)." }
