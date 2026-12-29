@file:OptIn(ExperimentalMaterial3Api::class)

package com.sonneto.naitoolandroid

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import android.Manifest
import android.os.Build
import android.app.NotificationManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource

class MainActivity : ComponentActivity() {
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        sharedImage(intent)?.let { (application as NaiApp).studio.incoming = it }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val vm = (application as NaiApp).studio
        if (savedInstanceState == null) sharedImage(intent)?.let { vm.incoming = it }
        val firstUse = getSharedPreferences("welcome", MODE_PRIVATE)
        val firstInstall = packageManager.getPackageInfo(packageName, 0).let { it.firstInstallTime == it.lastUpdateTime }
        if (!firstInstall) firstUse.edit().putBoolean("done", true).apply()
        val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) vm.notices.trySend("未开启通知，后台进度可在生成页查看")
        }
        setContent {
            LaunchedEffect(vm.accounts.isNotEmpty()) {
                val prefs = getSharedPreferences("settings", MODE_PRIVATE)
                if (Build.VERSION.SDK_INT >= 33 && vm.accounts.isNotEmpty() &&
                    !getSystemService(NotificationManager::class.java).areNotificationsEnabled() &&
                    !prefs.getBoolean("notificationAsked", false)) {
                    prefs.edit().putBoolean("notificationAsked", true).apply()
                    permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            StudioTheme(vm.preferences) {
                Generator(vm)
                var welcome by rememberSaveable { mutableStateOf(!firstUse.getBoolean("done",false)) }
                if (vm.ready && welcome) HelpSheet(vm, true) {
                    firstUse.edit().putBoolean("done", true).apply()
                    welcome = false
                }
            }
        }
    }
}

@Composable fun StudioTheme(preferences: Preferences? = null, content: @Composable () -> Unit) {
    val dark = darkColorScheme(
        primary = Color(0xFFC4B5FF), onPrimary = Color(0xFF30245C),
        primaryContainer = Color(0xFF49397C), onPrimaryContainer = Color(0xFFE9DFFF),
        secondary = Color(0xFF89DBD2), secondaryContainer = Color(0xFF254947),
        onSecondaryContainer = Color(0xFFA8F2E6), background = Color(0xFF101016),
        surface = Color(0xFF14141C), surfaceContainer = Color(0xFF1D1D28),
        surfaceContainerHigh = Color(0xFF282836), surfaceContainerHighest = Color(0xFF30303F),
        surfaceVariant = Color(0xFF343444), onSurfaceVariant = Color(0xFFCAC6D8),
        outlineVariant = Color(0xFF464455), outline = Color(0xFF918DA3))
    val light = lightColorScheme(
        primary = Color(0xFF5F49A7), onPrimary = Color.White,
        primaryContainer = Color(0xFFE9DFFF), onPrimaryContainer = Color(0xFF372268),
        secondary = Color(0xFF006A62), secondaryContainer = Color(0xFFC2F2E9),
        onSecondaryContainer = Color(0xFF074842), background = Color(0xFFF5F3FA),
        surface = Color(0xFFFCF9FF), surfaceContainer = Color.White,
        surfaceContainerHigh = Color(0xFFF3F0FA), surfaceContainerHighest = Color(0xFFEAE6F5),
        onSurfaceVariant = Color(0xFF59566C), outlineVariant = Color(0xFFDBD6E9))
    val darkMode = (preferences?.appearance ?: Appearance.SYSTEM).isDark(isSystemInDarkTheme())
    val context = androidx.compose.ui.platform.LocalContext.current
    val scheme = if (Build.VERSION.SDK_INT >= 31 && preferences?.dynamic == true) {
        if (darkMode) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else if (darkMode) dark else light
    val view = androidx.compose.ui.platform.LocalView.current
    SideEffect {
        (context as? ComponentActivity)?.window?.let { window ->
            androidx.core.view.WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !darkMode
                isAppearanceLightNavigationBars = !darkMode
            }
        }
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

val colors @Composable get() = MaterialTheme.colorScheme
val shape = RoundedCornerShape(22.dp)
val fieldShape = RoundedCornerShape(14.dp)

@Composable fun Section(content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = shape, color = colors.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable fun Heading(icon: ImageVector, title: String, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = colors.primary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(title, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
        Spacer(Modifier.weight(1f))
        actions()
    }
}

@Composable fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
}

@Composable fun Sheet(title: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                IconButton(close) { Icon(Icons.Rounded.Close, localized("关闭")) }
            }
            content()
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable fun Generator(vm: Studio) {
    LaunchedEffect(vm) {
        if (vm.wildcards.names.isEmpty()) vm.wildcards.reload()
    }
    vm.incoming?.let { ReceiveImage(vm, it) }
    if (vm.duplicate) AlertDialog({ vm.resolveDuplicate(false) }, title = { Text(localized("固定种子与上次请求重复")) },
        text = { Text(localized("生成参数和上次发送的内容完全相同。此次尚未发送，可改用随机种子继续。")) },
        confirmButton = { TextButton({ vm.resolveDuplicate(true) }) { Text(localized("随机种子并生成")) } },
        dismissButton = { TextButton({ vm.resolveDuplicate(false) }) { Text(localized("取消")) } })
    var inGallery by rememberSaveable { mutableStateOf(false) }
    if (vm.inspector.visible) {
        InspectorScreen(vm) { inGallery = false }
        return
    }
    if (vm.post.visible) {
        PostScreen(vm)
        return
    }
    if (vm.redraw.visible) {
        RedrawScreen(vm)
        return
    }
    if (vm.upscale.visible) {
        UpscaleScreen(vm)
        return
    }
    if (inGallery) {
        AlbumScreen(vm) { inGallery = false }
        return
    }
    val o = vm.options
    val q = vm.quota
    var panel by remember { mutableStateOf<PanelRequest?>(null) }
    panel?.let { request ->
        PanelDialog(vm, request) { panel = null }
    }
    var sheet by rememberSaveable { mutableStateOf("") }
    val scroll = rememberScrollState()
    val focus = LocalFocusManager.current
    val snack = remember { SnackbarHostState() }
    var newest by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(vm) { for (s in vm.notices) snack.showSnackbar(s) }
    LaunchedEffect(vm.lastGenerated) {
        val id = vm.lastGenerated
        if (id != null && newest != id && vm.preferences.autoScroll) {
            focus.clearFocus()
            scroll.animateScrollTo(0)
        }
        newest = id
    }
    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource(R.drawable.app_icon), null, Modifier.size(34.dp).clip(RoundedCornerShape(11.dp)))
                Spacer(Modifier.width(10.dp))
                if (vm.working) {
                    Box(Modifier.weight(1f)) {
                        FilledTonalButton({
                            focus.clearFocus()
                            panel = PanelRequest(vm.generationId)
                        }, contentPadding = PaddingValues(horizontal = 14.dp)) {
                            Icon(Icons.Rounded.Bedtime, null, Modifier.size(18.dp))
                            Text(localized(" 伪息屏"))
                        }
                    }
                } else BoxWithConstraints(Modifier.weight(1f)) {
                    val width = maxWidth.value / androidx.compose.ui.platform.LocalDensity.current.fontScale
                    val title = when {
                        width >= 219f -> "NAI Utility Tool Android"
                        width >= 143f -> "NAI Utility Tool"
                        width >= 83f -> "NAI Tool"
                        else -> "NAI"
                    }
                    Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
                Surface(onClick = { sheet = if (vm.network.custom) "network" else if (vm.accounts.isEmpty()) "accounts" else "quota" },
                    enabled = vm.ready, shape = RoundedCornerShape(50), color = colors.surfaceContainer) {
                    Row(Modifier.padding(horizontal = 12.dp).heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        if (vm.network.custom) {
                            Text(localized("自定义接口"), color = colors.primary)
                        } else if (vm.accounts.isEmpty()) {
                            Icon(Icons.Rounded.Key, null, Modifier.size(18.dp), tint = colors.primary)
                            Text(localized("接入 API"), fontSize = 14.sp, color = colors.primary, fontWeight = FontWeight.Medium)
                        } else {
                            Icon(Icons.Rounded.Diamond, localized("Anlas 总额"), Modifier.size(16.dp), tint = colors.primary)
                            Text(q.points.pretty(), fontSize = 13.sp)
                            Text("V5", color = colors.secondary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Text(q.percent.pretty() + "%", fontSize = 13.sp)
                            Icon(Icons.Rounded.ExpandMore, localized("查看额度"), Modifier.size(16.dp))
                        }
                    }
                }
                IconButton({ focus.clearFocus(); sheet = "settings" }) {
                    Icon(Icons.Rounded.Settings, localized("设置"))
                }
            }
        },
        bottomBar = {
            Surface(color = colors.surfaceContainer, shadowElevation = 5.dp) {
                Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    val progress = vm.autoProgress
                    if (progress != null) AutomationBar(progress, vm::stopAutomation)
                    else Row(Modifier.widthIn(max = 680.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        FilledTonalIconButton({ sheet = "advanced" }, Modifier.size(52.dp), enabled = vm.ready, shape = fieldShape) {
                            Icon(Icons.Rounded.Tune, localized("高级参数"))
                        }
                        Spacer(Modifier.width(8.dp))
                        FilledTonalIconButton({ focus.clearFocus(); sheet = "tools" }, Modifier.size(52.dp),
                            enabled = vm.ready && (!vm.working || vm.upscale.running), shape = fieldShape) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(Icons.Rounded.Construction, null, Modifier.size(19.dp))
                                Text(localized("工具"), fontSize = 11.sp, lineHeight = 15.sp)
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Button(onClick = {
                            focus.clearFocus()
                            if (vm.upscale.running) vm.upscale.open()
                            else if (!vm.hasGenerationKey) sheet = if (vm.network.custom) "network" else "accounts" else vm.generate()
                        }, enabled = vm.upscale.running || vm.ready && !vm.working && !vm.checking && !vm.importing,
                            modifier = Modifier.weight(1f).height(52.dp), contentPadding = PaddingValues(horizontal = 6.dp), shape = RoundedCornerShape(18.dp)) {
                            if (vm.working || vm.checking || vm.importing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            else Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(20.dp))
                            Spacer(Modifier.width(10.dp))
                            Text(when {
                                vm.upscale.running -> localized("查看超分")
                                vm.working -> localized("正在生成…")
                                vm.checking -> localized("正在查询额度…")
                                vm.importing -> localized("正在导入…")
                                else -> localized("生成图片")
                            }, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                            if (!vm.working && !vm.checking && (q.cost ?: 0) > 0) {
                                Spacer(Modifier.width(12.dp))
                                Icon(Icons.Rounded.Diamond, localized("预计消耗"), Modifier.size(15.dp))
                                Text(" ${q.cost}", fontSize = 14.sp)
                            }
                        }
                        if (!vm.working && !vm.checking && !vm.importing && vm.hasGenerationKey) {
                            IconButton({ focus.clearFocus(); sheet = "quick" }, Modifier.width(38.dp)) {
                                Icon(Icons.Rounded.ExpandMore, localized("快捷连发 1 至 6 张"))
                            }
                        }
                    }
                }
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).imePadding(), contentAlignment = Alignment.TopCenter) {
            if (vm.ready) Column(Modifier.widthIn(max = 680.dp).fillMaxWidth().verticalScroll(scroll)
                .padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Gallery(vm) { focus.clearFocus(); inGallery = true }
                Prompts(vm)
                Section {
                    Dimensions(o, vm::updateControls)
                    if (vm.protection.enabled && vm.protection.dimensions) Hint(localized("额度保护已开启，超限时会自动缩短另一边。"))
                    HorizontalDivider(color = colors.outlineVariant)
                    Seed(o, vm::update)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        val last = vm.viewable.filter { it.enlargedBy == null }.maxByOrNull { it.date }?.options?.seed
                        TextButton({ if (last != null) vm.update(o.copy(seed = last)) }, enabled = last != null) { Text(localized("上次种子")) }
                        Spacer(Modifier.weight(1f))
                        OutlinedButton({ sheet = "quick" }, enabled = !vm.working && !vm.checking && !vm.importing) { Text(localized("快捷连发")) }
                    }
                    Toggle(localized("多样化  (Variety+)"), o.variety) { vm.update(o.copy(variety = it)) }
                    OutlinedButton({ sheet = "advanced" }, Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = fieldShape) {
                        Icon(Icons.Rounded.Tune, null, Modifier.size(19.dp))
                        Text(localized("  高级参数"))
                        Spacer(Modifier.weight(1f))
                        Hint("${o.steps} 步  ·  CFG ${o.scale / 10.0}")
                        Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp))
                    }
                }
            }
        }
    }
    val close = { sheet = "" }
    when (sheet) {
        "network" -> NetworkSheet(vm, close)
        "quick" -> QuickRunSheet(vm, close) { sheet = "accounts" }
        "settings" -> SettingsSheet(vm, close)
        "accounts" -> AccountSheet(vm, close)
        "quota" -> QuotaSheet(vm, close) { sheet = "accounts" }
        "advanced" -> Advanced(o, vm::updateControls, close, vm.protection)
        "tools" -> ToolsSheet(vm, close, preview = {
            close()
            panel = PanelRequest(null)
        }) { sheet = "automation" }
        "automation" -> AutomationSheet(vm, close)
    }
}
