package com.lunaplayer.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class LicenseParagraph(val text: String, val heading: Boolean)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LunaLicenses(onBack: () -> Unit) {
    val assets = LocalContext.current.assets
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var finding by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    fun endSearch() {
        finding = false
        query = ""
    }
    BackHandler { if (finding) endSearch() else onBack() }
    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
            if (finding) {
                val focus = remember { FocusRequester() }
                OutlinedTextField(query, { query = it }, Modifier.weight(1f).focusRequester(focus).testTag("findField"),
                    singleLine = true, placeholder = { Text("Find") })
                LaunchedEffect(Unit) { focus.requestFocus() }
                IconButton(onClick = { endSearch() }) { Icon(Icons.Outlined.Close, "Close find") }
            } else {
                Text("Open source licenses", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconButton(onClick = { finding = true }) { Icon(Icons.Outlined.Search, "Find") }
            }
        }
        PrimaryTabRow(selectedTabIndex = tab) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Third-party notices") })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("App license") })
        }
        key(tab) {
            val appLicense = tab == 1
            val paragraphs by produceState<List<LicenseParagraph>?>(null, assets) {
                value = withContext(Dispatchers.IO) {
                    try {
                        val paths = if (appLicense) listOf("luna-license.txt") else
                            listOf("third-party-notices.txt") + assets.list("licenses").orEmpty().sorted().map { "licenses/$it" }
                        paths.flatMap { path ->
                            assets.open(path).bufferedReader().use { it.readText() }
                                .replace("\r\n", "\n").trim().split(Regex("\n\\s*\n"))
                                .mapIndexed { index, raw ->
                                    LicenseParagraph(raw.trimIndent().removePrefix("# "), index == 0 || raw.startsWith("# "))
                                }
                        }
                    } catch (_: IOException) {
                        emptyList()
                    }
                }
            }
            val all = paragraphs
            val term = query.trim()
            val matches = remember(all, term) {
                if (term.isEmpty()) all else all?.filter { it.text.contains(term, ignoreCase = true) }
            }
            when {
                all == null || matches == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                all.isEmpty() -> Text("Could not read licenses", Modifier.padding(20.dp))
                matches.isEmpty() -> Text("No matches", Modifier.padding(20.dp))
                else -> key(term) {
                    LazyColumn(Modifier.fillMaxSize().testTag("licenses-list"), contentPadding = PaddingValues(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(matches) { paragraph ->
                            val colors = MaterialTheme.colorScheme
                            val text = buildAnnotatedString {
                                append(paragraph.text)
                                if (term.isNotEmpty()) {
                                    var at = paragraph.text.indexOf(term, ignoreCase = true)
                                    while (at >= 0) {
                                        addStyle(SpanStyle(color = colors.onPrimaryContainer, background = colors.primaryContainer),
                                            at, at + term.length)
                                        at = paragraph.text.indexOf(term, at + term.length, ignoreCase = true)
                                    }
                                }
                            }
                            SelectionContainer {
                                if (paragraph.heading) Text(text, Modifier.semantics { heading() },
                                    style = MaterialTheme.typography.titleMedium, color = colors.primary)
                                else Text(text, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        }
    }
}
