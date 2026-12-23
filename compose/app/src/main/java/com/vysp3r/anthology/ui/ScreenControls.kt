package com.vysp3r.anthology.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp

@Composable
fun AppSearchField(value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier,
    label: String = "Search", singleLine: Boolean = true, onSearch: (() -> Unit)? = null) {
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val touch = LocalAppLayout.current in setOf(AppLayout.Phone, AppLayout.Tablet)
    NativeTextField(value, onValueChange, modifier = modifier.fillMaxWidth().semantics {
        // Preserve the field name for accessibility after its placeholder disappears.
        if (touch && value.isNotEmpty()) text = AnnotatedString(label)
    }, label = if (touch) null else ({ Text(label) }),
        placeholder = if (touch) ({ Text(label) }) else null, singleLine = singleLine,
        shape = MaterialTheme.shapes.extraLarge,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { onSearch?.invoke(); keyboard?.hide() }),
        onDirectionalSubmit = onSearch,
        leadingIcon = { Icon(Icons.Default.Search, null) },
        trailingIcon = if (value.isEmpty()) null else {{
            IconButton(onClick = { onValueChange("") }, modifier = Modifier.size(48.dp).directionalFocusTarget()) { Icon(Icons.Default.Close, "Clear search", Modifier.size(24.dp)) }
        }},
        colors = OutlinedTextFieldDefaults.colors(
            unfocusedBorderColor = if (touch) androidx.compose.ui.graphics.Color.Transparent else MaterialTheme.colorScheme.outline,
            focusedBorderColor = MaterialTheme.colorScheme.primary,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
}

/** A small, stable action bar keeps list content ahead of secondary operations. */
@Composable
fun AppActionBar(actions: List<MenuAction>, memory: FocusMemory? = null, inline: Boolean = false) {
    var more by remember { mutableStateOf(false) }
    val ordered = actions.sortedWith(compareBy<MenuAction> { if (it.tone == ActionTone.Primary) 0 else 1 }
        .thenByDescending { it.priority })
    val compact = LocalAppLayout.current == AppLayout.Compact
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val measurer = androidx.compose.ui.text.rememberTextMeasurer()
        val density = androidx.compose.ui.platform.LocalDensity.current
        val style = MaterialTheme.typography.labelLarge
        fun fits(labels: List<String>): Boolean {
            if (labels.isEmpty()) return true
            val available = with(density) { ((maxWidth - 8.dp * (labels.size - 1)) / labels.size - if (inline) 36.dp else if (compact) 16.dp else 50.dp).roundToPx() }
            return available >= with(density) { 32.dp.roundToPx() } && labels.all {
                it.split(Regex("\\s+")).all { word -> measurer.measure(word, style, softWrap=false).size.width <= available } &&
                !measurer.measure(it, style, maxLines=2,
                    constraints=androidx.compose.ui.unit.Constraints(maxWidth=available)).hasVisualOverflow
            }
        }
        val maximumDirect = if (LocalAppLayout.current == AppLayout.Tv) {
            if (actions.size > 4) 3 else actions.size
        } else if (actions.size > 3) { if (compact) 1 else 2 } else actions.size
        val directCount = (maximumDirect downTo 0).first { count ->
            count == 0 || fits(ordered.take(count).map { it.label } + if (count < ordered.size) listOf("More") else emptyList())
        }.coerceAtLeast(if (ordered.firstOrNull()?.tone == ActionTone.Primary) 1 else 0)
        val visible = ordered.take(directCount)
        val hidden = ordered.drop(directCount)
        val labels = visible.map { it.label } + if (hidden.isNotEmpty()) listOf("More") else emptyList()
        val stacked = !fits(labels)
        val controls: @Composable (Modifier) -> Unit = { modifier ->
            visible.forEach { action ->
                FocusAction(action.label, action.invoke, enabled = action.enabled, modifier = modifier,
                    memory = memory, focusId = action.id, tone = action.tone,
                    contentPadding = PaddingValues(horizontal = if (compact) 8.dp else 4.dp, vertical = if (compact) 4.dp else 8.dp), centerLabel = true,
                    selected = action.selected, labelMaxLines=2,
                    trailingContent = if (inline && action.id in setOf("folder", "filter", "filters", "view", "reading-filter")) ({
                        Icon(Icons.Default.ArrowDropDown, null, Modifier.size(18.dp))
                    }) else null,
                    stackedIcon = false,
                    presentation = if (inline) ActionPresentation.Filter else ActionPresentation.Toolbar,
                    leadingIcon = if (compact || inline) null else {{ Icon(actionIcon(action.id), null, Modifier.size(22.dp)) }})
            }
            if (hidden.isNotEmpty()) FocusAction("More", { more = true }, modifier = modifier,
                memory = memory, focusId = "action-bar-more",
                contentPadding = PaddingValues(horizontal = if (compact) 8.dp else 4.dp, vertical = if (compact) 4.dp else 8.dp), centerLabel = true,
                stackedIcon = false, presentation = ActionPresentation.Toolbar,
                leadingIcon = if (compact || inline) null else {{ Icon(Icons.Default.MoreHoriz, null, Modifier.size(22.dp)) }})
        }
        Surface(color = if(inline) androidx.compose.ui.graphics.Color.Transparent else MaterialTheme.colorScheme.surfaceContainer,
            shape = if (compact || inline) MaterialTheme.shapes.small else MaterialTheme.shapes.extraLarge) {
            Column {
                if (stacked) Column { controls(Modifier.fillMaxWidth()) }
                else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) { controls(Modifier.weight(1f)) }
            }
        }
        if (more) AdaptiveActionMenu("More actions", hidden, { more = false })
    }
}

@Composable
fun ChoiceAction(label: String, value: String, choices: List<MenuAction>, enabled: Boolean = true, memory: FocusMemory? = null) {
    var open by remember { mutableStateOf(false) }
    FocusAction("$label: $value", { open = true }, enabled = enabled, focusId = label, memory = memory,
        trailingContent = { Icon(Icons.Default.ArrowDropDown, contentDescription = null) })
    if (open) AdaptiveActionMenu(label, choices.map { it.copy(selected = it.selected ?: (it.label == value)) }, { open = false }, choice = true)
}

/** One directional target, with a discoverable secondary action for touch users. */
@Composable
fun AppItemRow(label: String, onClick: () -> Unit, supportingText: String? = null,
    enabled: Boolean = true, onActions: (() -> Unit)? = null, memory: FocusMemory? = null, focusId: String = label,
    leadingIcon: (@Composable () -> Unit)? = null, showLeadingInCompact: Boolean = false, selected: Boolean = false,
    showActionsButton: Boolean = true, statusText: String? = null, actionLabel: String = "Show actions",
    headlineContent: (@Composable () -> Unit)? = null, supportingContent: (@Composable () -> Unit)? = null,
    directionalActionsButton: Boolean = false) {
    Surface(color = androidx.compose.ui.graphics.Color.Transparent, shape = MaterialTheme.shapes.medium) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        FocusAction(label, onClick, enabled = enabled, supportingText = supportingText, onHeldSelect = onActions, selected = selected,
            heldSelectLabel = actionLabel, headlineContent = headlineContent, supportingContent = supportingContent, statusText = statusText,
            trailingContent = if ((LocalFlip.current || directionalActionsButton) && showActionsButton && onActions != null) ({}) else null,
            leadingIcon = if (LocalAppLayout.current == AppLayout.Compact && !showLeadingInCompact) null else leadingIcon,
            modifier = Modifier.weight(1f), memory = memory, focusId = focusId,
            contentPadding = if (LocalAppLayout.current == AppLayout.Compact) PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                else PaddingValues(horizontal = 16.dp, vertical = if (LocalAppLayout.current == AppLayout.Tv) 8.dp else 12.dp),
            labelMaxLines = 2, supportingMaxLines = if (LocalAppLayout.current == AppLayout.Compact) 1 else 2, showSupportingInCompact = true)
        if (showActionsButton && onActions != null && (directionalActionsButton || LocalFlip.current || LocalAppLayout.current in setOf(AppLayout.Phone, AppLayout.Tablet))) {
            IconButton(onClick = onActions, enabled = enabled) {
                Icon(Icons.Default.MoreVert, contentDescription = "Actions for $label")
            }
        }
    }
    }
}

@Composable
fun ItemEmblem(label: String = "", icon: ImageVector? = null) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium) {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            if (icon != null) Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
            else Text(label.trim().take(1).uppercase(), style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
fun ContentPanel(content: @Composable ColumnScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = if (LocalAppLayout.current in setOf(AppLayout.Phone, AppLayout.Tablet)) MaterialTheme.shapes.extraLarge else MaterialTheme.shapes.large) {
        Column(Modifier.fillMaxWidth().padding(if (LocalAppLayout.current == AppLayout.Compact) 8.dp else if (LocalAppLayout.current == AppLayout.Tv) 12.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(if (LocalAppLayout.current == AppLayout.Compact) 4.dp else 8.dp), content = content)
    }
}

/** Read-only details use labels and values, never disabled form fields or unlabeled text. */
@Composable
fun DetailField(label: String, value: String) {
    if (value.isBlank()) return
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
fun FeatureIntro(title: String, description: String, icon: ImageVector) {
    if (LocalAppLayout.current == AppLayout.Compact) Text(title, style = MaterialTheme.typography.titleMedium)
    else if (LocalAppLayout.current == AppLayout.Tv) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else ContentPanel {
        ItemEmblem(icon = icon)
        Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun actionIcon(id: String): ImageVector = when (id.substringBefore('-')) {
    "refresh" -> Icons.Default.Refresh
    "play" -> Icons.Default.PlayArrow
    "shuffle" -> Icons.Default.Shuffle
    "subscriptions" -> Icons.Default.RssFeed
    "new", "add", "create", "compose" -> Icons.Default.Add
    "edit" -> Icons.Default.Edit
    "reply" -> Icons.Default.Reply
    "filter", "filters", "tools", "options", "reading" -> Icons.Default.Tune
    "folder" -> Icons.Default.FolderOpen
    "password" -> Icons.Default.Key
    "username" -> Icons.Default.Person
    "lock" -> Icons.Default.Lock
    "url", "website" -> Icons.AutoMirrored.Filled.OpenInNew
    "android", "web" -> Icons.Default.AutoFixHigh
    "previous" -> Icons.Default.ChevronLeft
    "next" -> Icons.Default.ChevronRight
    "today", "calendar" -> Icons.Default.CalendarMonth
    "unread" -> Icons.Default.MarkEmailUnread
    "archive" -> Icons.Default.Archive
    "call" -> Icons.Default.Call
    "sms" -> Icons.Default.Message
    "select" -> Icons.Default.Checklist
    "threads" -> Icons.Default.Forum
    "read" -> Icons.Default.DoneAll
    "view", "history" -> Icons.Default.History
    "clear", "delete", "remove" -> Icons.Default.DeleteOutline
    "current", "configured" -> Icons.Default.LocationOn
    "save", "export" -> Icons.Default.SaveAlt
    "apply" -> Icons.Default.Check
    "cancel" -> Icons.Default.Close
    "search" -> Icons.Default.Search
    else -> Icons.Default.MoreHoriz
}

@Composable
fun SectionHeading(label: String) {
    Text(label, style = if(LocalAppLayout.current == AppLayout.Compact) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium, fontWeight=FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(start = if (LocalAppLayout.current == AppLayout.Compact) 8.dp else 16.dp, top = if (LocalAppLayout.current in setOf(AppLayout.Compact, AppLayout.Tv)) 6.dp else 12.dp, bottom = 4.dp).semantics { heading() })
}

@Composable
fun EmptyContent(title: String, description: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
    val compact = LocalAppLayout.current == AppLayout.Compact
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.shapes.large)
        .padding(if (compact || LocalAppLayout.current == AppLayout.Tv) 12.dp else 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!compact && LocalAppLayout.current != AppLayout.Tv) Icon(Icons.Default.Inbox, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (actionLabel != null && onAction != null) TextButton(onClick = onAction) { Text(actionLabel) }
    }
}

/** Short, directly visible filters using the same focus/selection control as other app choices. */
@Composable
fun AppFilterBar(choices: List<Pair<String,String>>, selected: String, enabled: Boolean = true, onSelect: (String)->Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = LocalAppLayout.current == AppLayout.Compact
        val measurer = androidx.compose.ui.text.rememberTextMeasurer()
        val density = androidx.compose.ui.platform.LocalDensity.current
        val available = with(density) { ((maxWidth - 4.dp * (choices.size - 1).coerceAtLeast(0)) / choices.size.coerceAtLeast(1) - 16.dp).roundToPx() }
        val fits = choices.all { measurer.measure(it.second, MaterialTheme.typography.labelLarge, softWrap = false).size.width <= available }
        if (!fits) ChoiceAction("Filter", choices.firstOrNull { it.first == selected }?.second ?: "All",
            choices.map { (id, label) -> MenuAction(id, label, enabled) { onSelect(id) } }, enabled)
        else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            choices.forEach { (id,label) -> FocusAction(label,{onSelect(id)},modifier=Modifier.weight(1f),enabled=enabled,selected=id==selected,
                centerLabel=true,contentPadding=PaddingValues(horizontal=4.dp,vertical=if (compact) 4.dp else 8.dp),labelMaxLines=2) }
        }
    }
}

/** Predictable 48-dp header actions with the same keyboard/menu focus behavior. */
@Composable
fun AppHeaderAction(label: String, icon: ImageVector, enabled: Boolean = true, onClick: () -> Unit) {
    if (LocalAppLayout.current == AppLayout.Tv) {
        TextButton(onClick=onClick, enabled=enabled,
            modifier=Modifier.heightIn(min=56.dp).widthIn(max=240.dp).directionalFocusTarget().semantics { contentDescription=label }) {
            Icon(icon, null, Modifier.size(24.dp))
            Spacer(Modifier.width(8.dp))
            Text(label, maxLines=2, overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    } else IconButton(onClick=onClick, enabled=enabled, modifier=Modifier.size(48.dp).directionalFocusTarget()) {
        Icon(icon, label, Modifier.size(24.dp))
    }
}

/** Drawn over existing chrome by AppScreen; idle indicators occupy no space. */
@Composable
fun AppLoadingIndicator(loading: Boolean, label: String = "Loading") {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(loading) {
        if (loading) { kotlinx.coroutines.delay(180); visible = true } else visible = false
    }
    if (!loading || !visible) return
    Box(Modifier.fillMaxWidth().height(4.dp)) {
        if(loading && visible) {
            if(LocalReducedMotion.current) HorizontalDivider(thickness=4.dp, color=MaterialTheme.colorScheme.primary,
                modifier=Modifier.semantics { contentDescription=label; liveRegion=androidx.compose.ui.semantics.LiveRegionMode.Polite })
            else LinearProgressIndicator(Modifier.fillMaxWidth().semantics { contentDescription=label })
        }
    }
}

/** Static first-load placeholders only; existing content remains visible during refresh. */
@Composable
fun InitialContentPlaceholder() {
    Column(Modifier.fillMaxWidth().semantics { contentDescription = "Loading content" },
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        repeat(if (LocalAppLayout.current == AppLayout.Compact) 2 else 3) {
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.fillMaxWidth(.65f).height(16.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.shapes.small))
                Box(Modifier.fillMaxWidth(.9f).height(12.dp).background(MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.shapes.small))
            }
        }
    }
}
