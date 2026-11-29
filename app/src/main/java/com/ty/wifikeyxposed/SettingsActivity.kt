package com.ty.wifikeyxposed

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChildCare
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.android.material.color.DynamicColors
import io.github.libxposed.service.XposedService
import java.util.concurrent.Executors

private const val TARGET_PACKAGE = "com.snda.wifilocating"
private const val TAG = "WiFiKeySettings"
// 覆盖 LSPosed LSPosedModuleService 的 400ms 临时白名单等待 + 最多 2 次 1000ms Provider 重试窗口
private const val CONNECT_TIMEOUT_MS = 4000L
private val prefsWriteExecutor = Executors.newSingleThreadExecutor()

private data class ToggleSpec(
    val groupId: String,
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val requiresRestart: Boolean = false,
    val warning: Boolean = false
)

private val CORE_ITEMS = listOf(
    ToggleSpec(
        groupId = FeatureGroups.ID_REMOVE_ADS,
        title = "全面去广告",
        subtitle = "拦截开屏、广告横幅、VIP 红包与浮球，并深度阻断广告聚合 SDK 与首页广告预加载（含 SDK/首页引擎拦截，需重启宿主完整生效）",
        icon = Icons.Default.Block,
        requiresRestart = true
    ),
    ToggleSpec(
        groupId = FeatureGroups.ID_UNLOCK_VIP,
        title = "解锁本地会员",
        subtitle = "解锁本地会员状态校验，并隐藏「我的」页会员横幅与徽标",
        icon = Icons.Default.Star
    ),
    ToggleSpec(
        groupId = FeatureGroups.ID_BLOCK_UPDATE,
        title = "禁止应用更新",
        subtitle = "屏蔽自动/手动更新检测与「发现新版本」红点",
        icon = Icons.Default.SystemUpdate
    ),
    ToggleSpec(
        groupId = FeatureGroups.ID_BYPASS_CONNECT_GUIDES,
        title = "跳过连接引导",
        subtitle = "连接 WiFi 时跳过快捷磁贴与悬浮窗权限引导弹窗",
        icon = Icons.Default.Layers
    )
)

private val TAB_ITEMS = listOf(
    ToggleSpec(
        groupId = FeatureGroups.ID_TABS_ENTERTAINMENT,
        title = "娱乐与消费",
        subtitle = "隐藏视频、电影、游戏、福利/赚钱、商城",
        icon = Icons.Default.Movie,
        requiresRestart = true
    ),
    ToggleSpec(
        groupId = FeatureGroups.ID_TABS_SOCIAL,
        title = "社交与资讯",
        subtitle = "隐藏发现/附近、消息/聊天、逛逛、资讯/网页，并跳过对应 RN 包更新",
        icon = Icons.Default.Explore,
        requiresRestart = true
    ),
    ToggleSpec(
        groupId = FeatureGroups.ID_TABS_SERVICES,
        title = "AI 与扩展服务",
        subtitle = "隐藏 DeepSeek AI、AI 连接、安全守护、公交出行",
        icon = Icons.Default.Psychology,
        requiresRestart = true
    )
)

private val HOME_ITEMS = listOf(
    ToggleSpec(
        groupId = FeatureGroups.ID_HOME_CLEAN_SPEED,
        title = "清理与加速",
        subtitle = "隐藏垃圾清理、手机加速、降温、文件碎片与立即加速按钮",
        icon = Icons.Default.CleaningServices
    ),
    ToggleSpec(
        groupId = FeatureGroups.ID_HOME_NETWORK_TOOLS,
        title = "网络辅助工具",
        subtitle = "隐藏网络测速、网络加速、安全检测",
        icon = Icons.Default.NetworkCheck
    ),
    ToggleSpec(
        groupId = FeatureGroups.ID_HOME_PROMO_TOOLS,
        title = "娱乐与引流",
        subtitle = "隐藏快看、免费小说、游戏中心、抖音优惠券、好友消息、更多；全部工具与去广告均开启时将直接跳过 RN 金刚区引擎加载（重启生效）",
        icon = Icons.Default.Apps
    )
)

// 兼容性修复(ID_FIX_NATIVE_BRIDGE): 默认关闭, Android 17 (16KB 内存页) 专用, 仅当目标应用无法打开时才需开启
private val ADVANCED_ITEMS = listOf(
    ToggleSpec(
        groupId = FeatureGroups.ID_REMOVE_CLOUD_CONTROL,
        title = "去除云控系统",
        subtitle = "屏蔽远程策略、广告云控与 RN 新首页远端探测",
        icon = Icons.Default.CloudOff,
        requiresRestart = true
    ),
    ToggleSpec(
        groupId = FeatureGroups.ID_LITE_TEENAGER,
        title = "精简版青少年模式",
        subtitle = "启用宿主内置精简逻辑并屏蔽时长限制",
        icon = Icons.Default.ChildCare,
        requiresRestart = true
    ),
    ToggleSpec(
        groupId = FeatureGroups.ID_PROTECT_WIFI_CONFIG,
        title = "WiFi 配置防静默清理",
        subtitle = "[实验性] 拦截连接前清除、先删后加与失败后清理",
        icon = Icons.Default.Wifi,
        requiresRestart = true,
        warning = true
    ),
    ToggleSpec(
        groupId = FeatureGroups.ID_BYPASS_ANTI_TAMPER,
        title = "绕过防篡改检测",
        subtitle = "屏蔽宿主 native 完整性校验",
        icon = Icons.Default.Security,
        requiresRestart = true
    ),
    ToggleSpec(
        groupId = FeatureGroups.ID_FIX_NATIVE_BRIDGE,
        title = "修复启动崩溃 (Android 17)",
        subtitle = "16KB 内存页设备无法打开宿主时开启，无原生库时短路兜底（建议强行停止宿主以重启子进程）",
        icon = Icons.Default.Build,
        requiresRestart = true
    )
)

class SettingsActivity : ComponentActivity(), ModuleApp.ServiceStateListener {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var serviceState by mutableStateOf(ModuleApp.serviceState)
    private var activeService by mutableStateOf(ModuleApp.service)
    private var remotePrefs by mutableStateOf<SharedPreferences?>(null)
    private var remoteSupported by mutableStateOf(false)
    private var isInScope by mutableStateOf<Boolean?>(null)
    private var serviceError by mutableStateOf(ModuleApp.lastError)
    private var connectTimedOut by mutableStateOf(false)

    private val timeoutRunnable = Runnable {
        if (serviceState == ModuleApp.ServiceState.CONNECTING) {
            connectTimedOut = true
            Log.w(TAG, "Timed out waiting for XposedService binder after ${CONNECT_TIMEOUT_MS}ms")
        }
    }

    private fun scheduleConnectTimeoutIfNeeded() {
        mainHandler.removeCallbacks(timeoutRunnable)
        if (serviceState == ModuleApp.ServiceState.CONNECTING && !connectTimedOut) {
            mainHandler.postDelayed(timeoutRunnable, CONNECT_TIMEOUT_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DynamicColors.applyToActivityIfAvailable(this)
        enableEdgeToEdge()

        onServiceStateChanged(ModuleApp.serviceState, ModuleApp.service, ModuleApp.lastError)

        setContent {
            AppTheme {
                SettingsScreen(
                    serviceState = serviceState,
                    service = activeService,
                    prefs = remotePrefs,
                    remoteSupported = remoteSupported,
                    isInScope = isInScope,
                    serviceError = serviceError,
                    connectTimedOut = connectTimedOut,
                    onRefreshScope = { refreshScopeFromService() },
                    onReloadPrefs = { reloadRemotePrefsFromService() },
                    onRunOnMain = { mainHandler.post(it) },
                    onScheduleLaunchTarget = {
                        mainHandler.removeCallbacks(launchTargetRunnable)
                        mainHandler.postDelayed(launchTargetRunnable, 1500)
                    },
                    onBack = { finish() }
                )
            }
        }
    }

    private val launchTargetRunnable = Runnable {
        try {
            val launchIntent = Intent().apply {
                component = ComponentName(TARGET_PACKAGE, "com.wifitutu.ui.launcher.LauncherActivity")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            }
            startActivity(launchIntent)
        } catch (_: Exception) {
            val fallback = packageManager.getLaunchIntentForPackage(TARGET_PACKAGE)
            if (fallback != null) {
                try {
                    startActivity(fallback)
                    return@Runnable
                } catch (_: Exception) {
                }
            }
            Toast.makeText(this, "未能自动拉起 WiFi 万能钥匙，请手动打开", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onStart() {
        super.onStart()
        ModuleApp.addServiceStateListener(this, notifyImmediately = true)
        scheduleConnectTimeoutIfNeeded()
    }

    override fun onStop() {
        mainHandler.removeCallbacks(timeoutRunnable)
        ModuleApp.removeServiceStateListener(this)
        super.onStop()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        ModuleApp.removeServiceStateListener(this)
        super.onDestroy()
    }

    override fun onServiceStateChanged(state: ModuleApp.ServiceState, service: XposedService?, error: String?) {
        serviceState = state
        activeService = service
        if (state == ModuleApp.ServiceState.CONNECTED && service != null) {
            connectTimedOut = false
            mainHandler.removeCallbacks(timeoutRunnable)
            val supportsRemote = (service.frameworkProperties and XposedService.PROP_CAP_REMOTE) != 0L
            remoteSupported = supportsRemote
            if (supportsRemote) {
                try {
                    remotePrefs = service.getRemotePreferences("settings")
                    serviceError = null
                } catch (e: Exception) {
                    remotePrefs = null
                    serviceError = "读取远程配置失败: ${e.message ?: e.javaClass.simpleName}"
                }
            } else {
                remotePrefs = null
                serviceError = "当前框架不支持远程配置 (PROP_CAP_REMOTE 未启用)"
            }
            refreshScopeFromService(service)
        } else if (state == ModuleApp.ServiceState.UNAVAILABLE) {
            connectTimedOut = false
            mainHandler.removeCallbacks(timeoutRunnable)
            remotePrefs = null
            remoteSupported = false
            isInScope = null
            serviceError = error ?: "未连接到 LSPosed 服务，请在管理器中激活模块后重试"
        } else {
            remotePrefs = null
            remoteSupported = false
            isInScope = null
            serviceError = null
            scheduleConnectTimeoutIfNeeded()
        }
    }

    private fun refreshScopeFromService(service: XposedService? = activeService) {
        if (service == null) {
            isInScope = null
            return
        }
        isInScope = try {
            TARGET_PACKAGE in service.scope
        } catch (_: Exception) {
            null
        }
    }

    private fun reloadRemotePrefsFromService(): Boolean {
        val svc = activeService ?: return false
        if (!remoteSupported) return false
        return try {
            val refreshed = svc.getRemotePreferences("settings")
            val replaced = refreshed !== remotePrefs
            remotePrefs = refreshed
            replaced
        } catch (e: Exception) {
            Log.w(TAG, "Failed to reload remote preferences", e)
            false
        }
    }
}

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val darkTheme = isSystemInDarkTheme()
    val colorScheme = when {
        DynamicColors.isDynamicColorAvailable() -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = colorScheme, content = content)
}

private fun snapshotGroupStates(prefs: SharedPreferences?): Map<String, Boolean> {
    val raw: Map<String, *> = prefs?.all ?: emptyMap<String, Any>()
    return FeatureGroups.allGroups().associate { group ->
        group.id to FeatureGroups.isEnabled(raw, group.id)
    }
}

private fun isHomeToolsFullyDisabled(states: Map<String, Boolean>): Boolean =
    states[FeatureGroups.ID_REMOVE_ADS] == true
        && states[FeatureGroups.ID_HOME_CLEAN_SPEED] == true
        && states[FeatureGroups.ID_HOME_NETWORK_TOOLS] == true
        && states[FeatureGroups.ID_HOME_PROMO_TOOLS] == true

private fun commitGroupEnabled(
    context: Context,
    prefs: SharedPreferences?,
    groupId: String,
    value: Boolean,
    onRunOnMain: (Runnable) -> Unit,
    onResult: (Boolean, String?) -> Unit
) {
    if (prefs == null) {
        Toast.makeText(context, "未连接远程配置，无法保存", Toast.LENGTH_SHORT).show()
        onResult(false, "未连接远程配置")
        return
    }
    val keys = FeatureGroups.writeKeysFor(groupId)
    prefsWriteExecutor.execute {
        var success = false
        var errorMsg: String? = null
        try {
            val editor = prefs.edit()
            for (k in keys) {
                editor.putBoolean(k, value)
            }
            success = editor.commit()
            if (!success) {
                errorMsg = "框架未确认写入"
            }
        } catch (e: Exception) {
            errorMsg = e.message ?: "IPC 异常"
        }
        onRunOnMain(Runnable { onResult(success, errorMsg) })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    serviceState: ModuleApp.ServiceState,
    service: XposedService?,
    prefs: SharedPreferences?,
    remoteSupported: Boolean,
    isInScope: Boolean?,
    serviceError: String?,
    connectTimedOut: Boolean,
    onRefreshScope: () -> Unit,
    onReloadPrefs: () -> Boolean,
    onRunOnMain: (Runnable) -> Unit,
    onScheduleLaunchTarget: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val packageManager = context.packageManager
    val launcher = ComponentName(context.packageName, "${context.packageName}.LauncherActivity")
    var hideLauncherIcon by remember(launcher) {
        mutableStateOf(packageManager.getComponentEnabledSetting(launcher) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED)
    }

    var tick by remember { mutableIntStateOf(0) }
    DisposableEffect(prefs) {
        if (prefs == null) {
            onDispose { }
        } else {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
                onRunOnMain(Runnable { tick++ })
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }
    }

    val controlsEnabled = prefs != null
    var groupStates by remember(prefs, tick) { mutableStateOf(snapshotGroupStates(prefs)) }
    var expandAdvanced by remember { mutableStateOf(false) }
    var needsRestartHint by remember { mutableStateOf(false) }
    var scopeRequestPending by remember { mutableStateOf(false) }

    val updateToggle: (ToggleSpec, Boolean) -> Unit = { spec, checked ->
        val prev = groupStates
        val next = prev + (spec.groupId to checked)
        val toggledFullHomeTools = isHomeToolsFullyDisabled(prev) != isHomeToolsFullyDisabled(next)
        groupStates = next
        commitGroupEnabled(context, prefs, spec.groupId, checked, onRunOnMain) { ok, err ->
            if (ok) {
                if (spec.requiresRestart || toggledFullHomeTools) {
                    needsRestartHint = true
                }
            } else {
                if (!onReloadPrefs()) {
                    groupStates = prev
                }
                Toast.makeText(context, "配置保存失败: ${err ?: "IPC 异常"}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = { Text("WiFi万能钥匙增强", fontWeight = FontWeight.SemiBold) },
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp, shadowElevation = 4.dp) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Text(
                        text = if (needsRestartHint) {
                            "已修改需重启生效的配置，点击下方按钮重启宿主"
                        } else {
                            "修改底栏或高级项后重启目标应用生效；未加载模块请先强行停止宿主"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (needsRestartHint) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    Button(
                        onClick = {
                            // 排在串行配置写入队列之后发送重启广播，避免配置未落盘即重启宿主。
                            prefsWriteExecutor.execute {
                                onRunOnMain(Runnable {
                                    val intent = Intent("com.ty.wifikeyxposed.ACTION_RESTART").apply {
                                        setPackage(TARGET_PACKAGE)
                                    }
                                    context.sendBroadcast(intent)
                                    needsRestartHint = false
                                    Toast.makeText(context, "已发送重启指令，正在打开 WiFi 万能钥匙...", Toast.LENGTH_SHORT).show()
                                    onScheduleLaunchTarget()
                                })
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Icon(Icons.Default.Bolt, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("重启 WiFi 万能钥匙", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .padding(innerPadding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // ─── 服务与作用域状态卡（区分连接、配置存储与目标进程生效） ───
            StatusBannerCard(
                serviceState = serviceState,
                service = service,
                prefs = prefs,
                remoteSupported = remoteSupported,
                isInScope = isInScope,
                serviceError = serviceError,
                connectTimedOut = connectTimedOut,
                scopeRequestPending = scopeRequestPending,
                onRequestScope = {
                    val activeSvc = service ?: return@StatusBannerCard
                    scopeRequestPending = true
                    try {
                        activeSvc.requestScope(listOf(TARGET_PACKAGE), object : XposedService.OnScopeEventListener {
                            override fun onScopeRequestApproved(approved: List<String>) {
                                onRunOnMain(Runnable {
                                    scopeRequestPending = false
                                    onRefreshScope()
                                    Toast.makeText(context, "已重新同步作用域状态", Toast.LENGTH_SHORT).show()
                                })
                            }

                            override fun onScopeRequestFailed(message: String) {
                                onRunOnMain(Runnable {
                                    scopeRequestPending = false
                                    onRefreshScope()
                                    Toast.makeText(context, "申请作用域失败: $message", Toast.LENGTH_SHORT).show()
                                })
                            }
                        })
                    } catch (e: Exception) {
                        scopeRequestPending = false
                        onRefreshScope()
                        Toast.makeText(context, "申请作用域异常: ${e.message ?: "服务不可用"}", Toast.LENGTH_SHORT).show()
                    }
                }
            )

            // ─── 核心净化 ───
            ToggleGroupSection(
                title = "核心净化",
                badge = "部分需重启",
                items = CORE_ITEMS,
                groupStates = groupStates,
                enabled = controlsEnabled,
                onToggle = updateToggle
            )

            // ─── 底栏精简 ───
            ToggleGroupSection(
                title = "底栏精简",
                badge = "需重启宿主",
                subtitle = "始终保留「首页/连接」与「我的」，其余按用途精简",
                items = TAB_ITEMS,
                groupStates = groupStates,
                enabled = controlsEnabled,
                onToggle = updateToggle
            )

            // ─── 首页组件精简 ───
            ToggleGroupSection(
                title = "首页组件精简",
                badge = "返回首页生效",
                subtitle = "工具项全隐藏时自动收起首页空工具区",
                items = HOME_ITEMS,
                groupStates = groupStates,
                enabled = controlsEnabled,
                onToggle = updateToggle
            )

            // ─── 高级与兼容（默认折叠） ───
            AdvancedSectionCard(
                expanded = expandAdvanced,
                onToggleExpand = { expandAdvanced = !expandAdvanced },
                items = ADVANCED_ITEMS,
                groupStates = groupStates,
                controlsEnabled = controlsEnabled,
                onToggleItem = updateToggle,
                hideLauncherIcon = hideLauncherIcon,
                onToggleHideLauncher = { hidden ->
                    try {
                        packageManager.setComponentEnabledSetting(
                            launcher,
                            if (hidden) PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                            else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                            PackageManager.DONT_KILL_APP
                        )
                        hideLauncherIcon = hidden
                    } catch (e: Exception) {
                        Toast.makeText(context, "修改桌面图标失败: ${e.message ?: "权限受限"}", Toast.LENGTH_SHORT).show()
                    }
                }
            )
        }
    }
}

@Composable
private fun StatusBannerCard(
    serviceState: ModuleApp.ServiceState,
    service: XposedService?,
    prefs: SharedPreferences?,
    remoteSupported: Boolean,
    isInScope: Boolean?,
    serviceError: String?,
    connectTimedOut: Boolean,
    scopeRequestPending: Boolean,
    onRequestScope: () -> Unit
) {
    val isConnectedReady =
        serviceState == ModuleApp.ServiceState.CONNECTED && remoteSupported && prefs != null && isInScope == true
    val isWaitingConnect = serviceState == ModuleApp.ServiceState.CONNECTING && !connectTimedOut

    val cardBgColor = when {
        isConnectedReady -> MaterialTheme.colorScheme.secondaryContainer
        isWaitingConnect -> MaterialTheme.colorScheme.surfaceVariant
        else -> MaterialTheme.colorScheme.errorContainer
    }
    val cardContentColor = when {
        isConnectedReady -> MaterialTheme.colorScheme.onSecondaryContainer
        isWaitingConnect -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.onErrorContainer
    }

    val statusTitle = when {
        isWaitingConnect -> "正在连接 LSPosed 服务..."
        serviceState == ModuleApp.ServiceState.CONNECTING && connectTimedOut -> "框架状态：未连接（等待超时）"
        serviceState != ModuleApp.ServiceState.CONNECTED -> "框架状态：未连接"
        !remoteSupported || prefs == null -> "框架状态：已连接（远程配置不可用）"
        isInScope == false -> "框架状态：已连接（目标应用未在作用域）"
        isInScope == true && service != null -> "框架已连接 · ${service.frameworkName} ${service.frameworkVersion}"
        isInScope == true -> "框架状态：已连接并已授权作用域"
        else -> "框架状态：已连接（作用域状态未知）"
    }

    val detail = when {
        isWaitingConnect -> "正在等待 LSPosed 推送服务绑定，连接就绪后自动启用远程配置开关"
        serviceError != null -> serviceError
        serviceState == ModuleApp.ServiceState.CONNECTING && connectTimedOut ->
            "等待 LSPosed 推送服务超时。请确认已在 LSPosed 中启用本模块；若刚通过覆盖安装更新模块（尤其多用户/双开设备），请强行停止本应用后重新打开，或在 LSPosed 中重新开关模块 / 重启设备。"
        isConnectedReady && service != null ->
            "API ${service.apiVersion} · 作用域已授权 · 仅确认写入远程配置，实效请以宿主为准"
        service != null ->
            "${service.frameworkName} ${service.frameworkVersion} (API ${service.apiVersion}) · 请检查作用域与远程配置能力"
        else -> "当前无法读写远程配置"
    }

    Surface(
        color = cardBgColor,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (isWaitingConnect) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = cardContentColor,
                        modifier = Modifier.size(16.dp)
                    )
                } else if (isConnectedReady) {
                    Icon(
                        Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = cardContentColor,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Text(
                    text = statusTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = cardContentColor
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = cardContentColor.copy(alpha = 0.88f)
            )
            if (serviceState == ModuleApp.ServiceState.CONNECTED && service != null && isInScope == false) {
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    enabled = !scopeRequestPending,
                    onClick = onRequestScope,
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(if (scopeRequestPending) "等待授权..." else "申请添加作用域 ($TARGET_PACKAGE)")
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, badge: String, subtitle: String? = null) {
    Column(modifier = Modifier.padding(horizontal = 4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                shape = RoundedCornerShape(8.dp)
            ) {
                Text(
                    text = badge,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }
        if (subtitle != null) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ToggleGroupSection(
    title: String,
    badge: String,
    subtitle: String? = null,
    items: List<ToggleSpec>,
    groupStates: Map<String, Boolean>,
    enabled: Boolean,
    onToggle: (ToggleSpec, Boolean) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader(title = title, badge = badge, subtitle = subtitle)
        ElevatedCard(
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(vertical = 4.dp)) {
                items.forEachIndexed { index, spec ->
                    if (index > 0) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )
                    }
                    SettingItem(
                        title = spec.title,
                        subtitle = spec.subtitle,
                        icon = spec.icon,
                        checked = groupStates[spec.groupId] ?: false,
                        enabled = enabled,
                        warningSubtitle = spec.warning,
                        onCheckedChange = { checked -> onToggle(spec, checked) }
                    )
                }
            }
        }
    }
}

@Composable
private fun AdvancedSectionCard(
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    items: List<ToggleSpec>,
    groupStates: Map<String, Boolean>,
    controlsEnabled: Boolean,
    onToggleItem: (ToggleSpec, Boolean) -> Unit,
    hideLauncherIcon: Boolean,
    onToggleHideLauncher: (Boolean) -> Unit
) {
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 240),
        label = "advanced_chevron"
    )
    ElevatedCard(
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleExpand() }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "高级与兼容",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = "${items.size + 1} 项",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "云控、青少年模式、WiFi 实验防护、防篡改、Android 17 兼容与桌面图标",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "收起" else "展开",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.graphicsLayer { rotationZ = rotation }
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(animationSpec = tween(260)),
                exit = shrinkVertically(animationSpec = tween(220))
            ) {
                Column(modifier = Modifier.padding(bottom = 4.dp)) {
                    items.forEach { spec ->
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )
                        SettingItem(
                            title = spec.title,
                            subtitle = spec.subtitle,
                            icon = spec.icon,
                            checked = groupStates[spec.groupId] ?: false,
                            enabled = controlsEnabled,
                            warningSubtitle = spec.warning,
                            onCheckedChange = { checked -> onToggleItem(spec, checked) }
                        )
                    }
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                    )
                    SettingItem(
                        title = "隐藏桌面图标",
                        subtitle = "隐藏桌面图标，仍可从 LSPosed 管理器或宿主「我的」页打开",
                        icon = Icons.Default.Home,
                        checked = hideLauncherIcon,
                        enabled = true,
                        onCheckedChange = onToggleHideLauncher
                    )
                }
            }
        }
    }
}

@Composable
fun SettingItem(
    title: String,
    subtitle: String,
    icon: ImageVector,
    checked: Boolean,
    enabled: Boolean = true,
    warningSubtitle: Boolean = false,
    onCheckedChange: (Boolean) -> Unit
) {
    ListItem(
        headlineContent = { Text(title, fontWeight = FontWeight.Medium) },
        supportingContent = {
            Text(
                text = subtitle,
                fontSize = 12.sp,
                color = if (warningSubtitle) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        },
        leadingContent = {
            Icon(
                icon,
                contentDescription = null,
                tint = if (warningSubtitle) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
            )
        },
        trailingContent = {
            Switch(checked = checked, enabled = enabled, onCheckedChange = onCheckedChange)
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
}
