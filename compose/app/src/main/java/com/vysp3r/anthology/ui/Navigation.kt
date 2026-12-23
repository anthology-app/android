package com.vysp3r.anthology.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.layout.onSizeChanged

/** Insets are applied here once; scrollable content remains above keyboard and fixed actions. */
@Composable
fun AppScreen(
    title: String,
    onBack: (() -> Unit)? = null,
    scrollContent: Boolean = true,
    actions: (@Composable ColumnScope.() -> Unit)? = null,
    scrollKey: Any? = title,
    headerActions: (@Composable RowScope.() -> Unit)? = null,
    contentMaxWidth: androidx.compose.ui.unit.Dp? = null,
    loading: Boolean = false,
    statusDetails: String? = null,
    scrollState: ScrollState? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    CompactStatusBar(dialogOnly = true)
    val savedScroll = rememberSaveable(scrollKey, saver = ScrollState.Saver) { ScrollState(0) }
    val scroll = scrollState ?: rememberScreenValue("app-scroll:$scrollKey") { savedScroll }
    val back = onBack?.let { rememberKeyboardFirstBack(it) }
    val reveal = rememberContentReveal(scrollKey)
    val directional = LocalAppLayout.current in setOf(AppLayout.Compact, AppLayout.Tv)
    var backProgress by remember(scrollKey) { mutableFloatStateOf(0f) }
    val reducedMotion = LocalReducedMotion.current
    if (back != null) {
        if (directional) BackHandler(onBack = back)
        else PredictiveBackHandler { events ->
            try {
                events.collect { backProgress = if (reducedMotion) 0f else it.progress }
                back()
            } finally { backProgress = 0f }
        }
    }
    val feedback = LocalActionFeedback.current
    val actionOwner = remember { Any() }
    var actionHeight by remember { mutableIntStateOf(0) }
    SideEffect { if (actions != null) feedback?.setActionInset(actionOwner, actionHeight) }
    DisposableEffect(feedback, actionOwner, actions != null) {
        onDispose { feedback?.removeActionInset(actionOwner) }
    }
    Surface(Modifier.fillMaxSize().graphicsLayer {
        translationX = size.width * .06f * backProgress
        alpha = 1f - .1f * backProgress
    }, color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().then(if (LocalAppLayout.current == AppLayout.Tv) Modifier.padding(horizontal=24.dp, vertical=12.dp) else Modifier), horizontalAlignment = Alignment.CenterHorizontally) {
            val compact = LocalAppLayout.current == AppLayout.Compact
            val tv = LocalAppLayout.current == AppLayout.Tv
            val wide = LocalAppLayout.current in setOf(AppLayout.Tablet, AppLayout.Tv)
            val maxWidth = contentMaxWidth ?: if (wide) 1440.dp else 720.dp
            AppPageHeader(title, Modifier.widthIn(max = maxWidth), back, loading, statusDetails, headerActions)
            Column(Modifier.weight(1f).graphicsLayer { alpha = reveal }.widthIn(max = maxWidth).fillMaxWidth().then(if (scrollContent) Modifier.verticalScroll(scroll) else Modifier).padding(horizontal = if (compact) 8.dp else 16.dp, vertical = if (compact || tv) 4.dp else 8.dp),
                verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp), content = content)
            if (actions != null) Column(Modifier.widthIn(max = minOf(maxWidth, 720.dp)).fillMaxWidth()
                .onSizeChanged { actionHeight = it.height }
                .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp), content = actions)
        }
    }
}

/** Home subpages and application screens share the same title, insets and actions. */
@Composable
fun AppPageHeader(title: String, modifier: Modifier = Modifier, onBack: (() -> Unit)? = null,
    loading: Boolean = false, statusDetails: String? = null,
    actions: (@Composable RowScope.() -> Unit)? = null) {
    val compact = LocalAppLayout.current == AppLayout.Compact
    val tv = LocalAppLayout.current == AppLayout.Tv
    Box(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = if (compact || tv) 48.dp else 64.dp)
            .padding(horizontal = if (compact) 8.dp else 16.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) AppHeaderAction("Back", Icons.AutoMirrored.Filled.ArrowBack, onClick = onBack)
            Text(title, Modifier.weight(1f).padding(vertical = 8.dp).semantics { heading() },
                style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                fontWeight = if (compact || tv) FontWeight.SemiBold else FontWeight.Normal, maxLines = if (compact) 1 else 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            ScreenStatusAction(statusDetails)
            actions?.invoke(this)
        }
        Box(Modifier.align(Alignment.BottomCenter)) { AppLoadingIndicator(loading) }
    }
}

data class AppDestination(val id: String, val label: String)

/** Callers own destination state; navigation never stops the authoritative media service. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppNavigation(
    destinations: List<AppDestination>,
    selectedId: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    pagedOnPhone: Boolean = false
) {
    val compact = LocalAppLayout.current == AppLayout.Compact || (pagedOnPhone && LocalAppLayout.current == AppLayout.Phone)
    if (compact) {
        val index = destinations.indexOfFirst { it.id == selectedId }.coerceAtLeast(0)
        Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onSelect(destinations[(index - 1 + destinations.size) % destinations.size].id) },
                enabled = destinations.isNotEmpty()) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous") }
            Text(destinations.getOrNull(index)?.label.orEmpty(), Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            IconButton(onClick = { onSelect(destinations[(index + 1) % destinations.size].id) },
                enabled = destinations.isNotEmpty()) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next") }
        }
    } else if (LocalAppLayout.current in setOf(AppLayout.Phone, AppLayout.Tablet) && destinations.isNotEmpty()) {
        val index = destinations.indexOfFirst { it.id == selectedId }.coerceAtLeast(0)
        ScrollableTabRow(selectedTabIndex = index, modifier = modifier.fillMaxWidth(),
            edgePadding = 0.dp, containerColor = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.primary) {
            destinations.forEach { destination ->
                Tab(selected = destination.id == selectedId, onClick = { onSelect(destination.id) },
                    text = { Text(destination.label, maxLines = 2) },
                    unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    } else {
        Row(modifier.fillMaxWidth().heightIn(min = 56.dp), horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically) {
            destinations.forEach { destination ->
                val active = destination.id == selectedId
                TextButton(onClick = { onSelect(destination.id) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { selected = active },
                    shape = MaterialTheme.shapes.small,
                    colors = ButtonDefaults.textButtonColors(
                        containerColor = if (active) MaterialTheme.colorScheme.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent,
                        contentColor = if (active) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface)) {
                    Text(destination.label)
                }
            }
        }
    }
}

data class MenuAction(val id: String, val label: String, val enabled: Boolean = true,
    val tone: ActionTone = ActionTone.Neutral, val group: String? = null,
    val selected: Boolean? = null, val priority: Int = 0, val invoke: () -> Unit)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdaptiveActionMenu(title: String, actions: List<MenuAction>, onDismiss: () -> Unit, choice: Boolean) {
    RestoreMenuOpenerOnDispose()
    // This menu may be composed inside AppScreen, whose screen-level BackHandler
    // must not consume Back while an inline choice/menu is open.
    BackHandler(onBack = onDismiss)
    val layout = LocalAppLayout.current
    val memory = rememberFocusMemory("menu-$title")
    val body: @Composable ColumnScope.() -> Unit = {
        Text(title, style = if (layout == AppLayout.Compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(vertical = if (layout == AppLayout.Compact) 4.dp else 8.dp).semantics { heading() })
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        if (actions.isEmpty()) Text("No actions available", style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(vertical = 8.dp))
        actions.forEachIndexed { index, action ->
            if (action.group != null && (index == 0 || actions[index - 1].group != action.group)) SectionHeading(action.group)
            FocusAction(action.label, onClick = { onDismiss(); action.invoke() }, enabled = action.enabled,
                memory = memory, focusId = action.id, tone = action.tone, selected = action.selected,
                trailingContent = if (action.selected == true) ({ Text("✓") }) else null,
                presentation = ActionPresentation.Row)
        }
        FocusAction("Cancel", onDismiss, memory = memory, focusId = "cancel")
    }
    if (choice && layout in setOf(AppLayout.Phone, AppLayout.Tablet)) {
        Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.widthIn(max = 480.dp).fillMaxWidth(.92f).heightIn(max = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp * .75f),
                shape = MaterialTheme.shapes.extraLarge) {
                Column(Modifier.imePadding().verticalScroll(rememberScrollState()).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp), content = body)
            }
        }
    } else if (layout in setOf(AppLayout.Phone, AppLayout.Tablet) && LocalReducedMotion.current) {
        val height = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp
        Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            val view = androidx.compose.ui.platform.LocalView.current
            DisposableEffect(view) {
                val window = (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
                window?.setGravity(android.view.Gravity.BOTTOM)
                window?.setWindowAnimations(0)
                onDispose { }
            }
            Surface(Modifier.fillMaxWidth().heightIn(max = height * .8f), shape = MaterialTheme.shapes.extraLarge) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp), content = body)
            }
        }
    } else if (layout in setOf(AppLayout.Phone, AppLayout.Tablet)) {
        ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp), content = body)
        }
    } else {
        val context = androidx.compose.ui.platform.LocalContext.current
        val configuration = androidx.compose.ui.platform.LocalConfiguration.current
        val density = androidx.compose.ui.platform.LocalDensity.current
        // Floating windows can report full display-height constraints while their
        // origin is below a system bar. Bound the scroll viewport to the actual
        // usable window so the final action is reachable on Android 16 landscape.
        val usableHeight = remember(context, configuration, density) {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val metrics = context.getSystemService(android.view.WindowManager::class.java).currentWindowMetrics
                val insets = metrics.windowInsets.getInsets(
                    android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                with(density) { (metrics.bounds.height() - insets.top - insets.bottom).coerceAtLeast(1).toDp() }
            } else configuration.screenHeightDp.dp
        }
        Dialog(onDismissRequest = onDismiss,
            properties = DialogProperties(usePlatformDefaultWidth = false)) {
            CompactStatusBar()
            Surface(Modifier.widthIn(max = if (layout == AppLayout.Tv) 640.dp else androidx.compose.ui.unit.Dp.Infinity).fillMaxWidth().heightIn(max = if (layout == AppLayout.Tv) usableHeight * .9f else usableHeight)
                .then(if (layout == AppLayout.Tv) Modifier else Modifier.fillMaxHeight())) {
                Column(Modifier.safeDrawingPadding().imePadding().verticalScroll(rememberScrollState())
                    .padding(if (layout == AppLayout.Compact) 8.dp else if (layout == AppLayout.Tv) 12.dp else 24.dp),
                    verticalArrangement = Arrangement.spacedBy(if (layout == AppLayout.Compact) 0.dp else if (layout == AppLayout.Tv) 4.dp else 8.dp), content = body)
            }
            RestoreDirectionalFocus(memory, actions.firstOrNull { it.enabled }?.id ?: "cancel", title)
        }
    }
}

/** Phone/tablet actions use a bounded bottom sheet; compact/TV retain directional dialogs. */
@Composable
fun AdaptiveActionMenu(title: String, actions: List<MenuAction>, onDismiss: () -> Unit) =
    AdaptiveActionMenu(title, actions, onDismiss, choice = false)

/** Independent scroll owners keep a selected item beside its source list on tablets. */
@Composable
fun AdaptiveListDetail(
    showDetail: Boolean,
    listScroll: ScrollState,
    detailScroll: ScrollState,
    minimumListWidth: androidx.compose.ui.unit.Dp = 240.dp,
    scrollList: Boolean = true,
    list: @Composable ColumnScope.() -> Unit,
    detail: @Composable ColumnScope.() -> Unit
) {
    val wide = LocalAppLayout.current in setOf(AppLayout.Tablet, AppLayout.Tv)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val split = wide && maxWidth / androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f) >= minimumListWidth + 340.dp
        val listWidth = (maxWidth * .38f).coerceIn(minimumListWidth, maxOf(minimumListWidth, 440.dp))
        if (split) Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Column(Modifier.width(listWidth).fillMaxHeight().then(if (scrollList) Modifier.verticalScroll(listScroll) else Modifier),
                verticalArrangement = Arrangement.spacedBy(4.dp), content = list)
            VerticalDivider()
            Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(detailScroll).padding(horizontal = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (showDetail) detail() else EmptyContent("Select an item", "Choose something from the list to view it here.")
            }
        } else Column(Modifier.fillMaxSize().then(if (showDetail || scrollList) Modifier.verticalScroll(if (showDetail) detailScroll else listScroll) else Modifier),
            verticalArrangement = Arrangement.spacedBy(8.dp), content = if (showDetail) detail else list)
    }
}

/** Spend TV width on content; enlarged text keeps a readable, scrollable single column. */
@Composable
fun TvContentColumns(
    includeTablet: Boolean = false,
    first: @Composable ColumnScope.() -> Unit,
    second: @Composable ColumnScope.() -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val split = (LocalAppLayout.current == AppLayout.Tv || (includeTablet && LocalAppLayout.current == AppLayout.Tablet)) &&
            maxWidth / androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f) >= 720.dp
        if (split) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp), content = first)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp), content = second)
        } else Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            first(); second()
        }
    }
}
