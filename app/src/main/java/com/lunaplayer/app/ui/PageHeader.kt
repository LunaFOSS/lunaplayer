package com.lunaplayer.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Shared title rhythm for destinations inside the app's inset-aware content area. */
@Composable
internal fun PageHeader(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    backDescription: String = "Back",
    parentTitle: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val landscape = isLandscapeWindow()
    Row(modifier.fillMaxWidth().padding(start = if (onBack == null) 20.dp else 4.dp,
        end = 8.dp, top = if (landscape) 0.dp else 8.dp, bottom = if (landscape) 0.dp else 4.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, backDescription) }
        Column(Modifier.weight(1f)) {
            if (parentTitle != null) Text(parentTitle, style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary)
            Text(title, style = when {
                landscape -> MaterialTheme.typography.titleLarge
                parentTitle == null -> MaterialTheme.typography.headlineLarge
                else -> MaterialTheme.typography.headlineSmall
            },
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        actions()
    }
}
