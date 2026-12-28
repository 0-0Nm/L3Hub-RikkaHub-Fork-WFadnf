package me.rerere.rikkahub

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.currentWindowDpSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import coil3.ImageLoader
import coil3.compose.setSingletonImageLoaderFactory
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.network.cachecontrol.CacheControlCacheStrategy
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import coil3.svg.SvgDecoder
import me.rerere.rikkahub.ui.components.ui.ColumnResizeHandle
import me.rerere.rikkahub.utils.AppLanguage
import me.rerere.rikkahub.utils.getActivity
import me.rerere.ui.toast.Toaster
import me.rerere.ui.toast.rememberToasterState
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import me.rerere.rikkahub.data.datastore.AppLockStateStore
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.db.DatabaseMigrationTracker
import me.rerere.rikkahub.data.db.MigrationState
import me.rerere.rikkahub.data.event.AppEvent
import me.rerere.rikkahub.data.event.AppEventBus
import me.rerere.rikkahub.data.repository.MediaCreationRepository
import me.rerere.rikkahub.service.MediaCreationForegroundService
import me.rerere.rikkahub.ui.activity.AppLockActivity
import me.rerere.rikkahub.ui.activity.AppLockScreen
import me.rerere.rikkahub.ui.activity.SafeModeActivity
import me.rerere.rikkahub.ui.activity.activityOrientation
import me.rerere.rikkahub.ui.components.ui.TTSController
import me.rerere.rikkahub.ui.context.LocalASRState
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalSharedTransitionScope
import me.rerere.rikkahub.ui.context.LocalTTSState
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.context.Navigator
import me.rerere.rikkahub.ui.hooks.HeroPage
import me.rerere.rikkahub.ui.hooks.heroKey
import me.rerere.rikkahub.ui.hooks.usesHeroTransition
import me.rerere.rikkahub.ui.hooks.readBooleanPreference
import me.rerere.rikkahub.ui.hooks.readStringPreference
import me.rerere.rikkahub.ui.hooks.rememberCustomAsrState
import me.rerere.rikkahub.ui.hooks.rememberCustomTtsState
import me.rerere.rikkahub.ui.hooks.rememberNavInputGuardDecorator
import me.rerere.rikkahub.ui.pages.assistant.AssistantPage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantBasicPage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantDetailPage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantExtensionsPage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantLocalToolPage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantMcpPage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantHeartbeatPage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantMemoryPage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantPromptPage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantRequestPage
import me.rerere.rikkahub.ui.pages.backup.BackupPage
import me.rerere.rikkahub.ui.pages.chat.ChatPage
import me.rerere.rikkahub.ui.pages.debug.DebugPage
import me.rerere.rikkahub.ui.pages.extensions.ExtensionsPage
import me.rerere.rikkahub.ui.pages.extensions.PromptPage
import me.rerere.rikkahub.ui.pages.extensions.QuickMessagesPage
import me.rerere.rikkahub.ui.pages.extensions.skills.SkillDetailPage
import me.rerere.rikkahub.ui.pages.memory.MemoryFilePage
import me.rerere.rikkahub.ui.pages.extensions.skills.SkillsPage
import me.rerere.rikkahub.ui.pages.extensions.workspace.WorkspacePage
import me.rerere.rikkahub.ui.pages.extensions.workspace.WorkspaceDetailPage
import me.rerere.rikkahub.ui.pages.extensions.workspace.WorkspaceFileEditorPage
import me.rerere.rikkahub.ui.pages.extensions.workspace.WorkspaceSshEditorPage
import me.rerere.rikkahub.ui.pages.extensions.workspace.WorkspaceTerminalPage
import me.rerere.workspace.WorkspaceStorageArea
import me.rerere.rikkahub.ui.pages.favorite.FavoritePage
import me.rerere.rikkahub.ui.pages.history.HistoryPage
import me.rerere.rikkahub.ui.pages.imggen.ImageGenPage
import me.rerere.rikkahub.ui.pages.log.LogPage
import me.rerere.rikkahub.ui.pages.mediacreation.MediaCreationPage
import me.rerere.rikkahub.ui.pages.mediacreation.MediaCreationSessionsPage
import me.rerere.rikkahub.ui.pages.search.SearchPage
import me.rerere.rikkahub.ui.pages.setting.SettingAboutPage
import me.rerere.rikkahub.ui.pages.setting.SettingPreferencesPage
import me.rerere.rikkahub.ui.pages.setting.SettingPreferencesThemePage
import me.rerere.rikkahub.ui.pages.setting.SettingPreferencesNotificationPage
import me.rerere.rikkahub.ui.pages.setting.SettingPreferencesGeneralPage
import me.rerere.rikkahub.ui.pages.setting.SettingPalettePage
import me.rerere.rikkahub.ui.pages.setting.SettingPreferencesNetworkPage
import me.rerere.rikkahub.ui.pages.setting.SettingPreferencesUIPage
import me.rerere.rikkahub.ui.pages.setting.TaskRippleSettingsPage
import me.rerere.rikkahub.ui.pages.setting.SettingThemePage
import me.rerere.rikkahub.ui.pages.setting.SettingDonatePage
import me.rerere.rikkahub.ui.pages.setting.SettingFilesPage
import me.rerere.rikkahub.ui.pages.setting.SettingMcpDetailPage
import me.rerere.rikkahub.ui.pages.setting.SettingMcpPage
import me.rerere.rikkahub.ui.pages.setting.SettingModelPage
import me.rerere.rikkahub.ui.pages.setting.SettingRail
import me.rerere.rikkahub.ui.pages.setting.isSettingBoard
import me.rerere.rikkahub.ui.pages.setting.isSettingSectionPage
import me.rerere.rikkahub.ui.pages.setting.SettingPage
import me.rerere.rikkahub.ui.pages.setting.ModelEditorPage
import me.rerere.rikkahub.ui.pages.setting.SettingProviderDetailPage
import me.rerere.rikkahub.ui.pages.setting.SettingProviderPage
import me.rerere.rikkahub.ui.pages.setting.SettingSearchDetailPage
import me.rerere.rikkahub.ui.pages.setting.SettingSearchPage
import me.rerere.rikkahub.ui.pages.setting.SettingMediaPage
import me.rerere.rikkahub.ui.pages.setting.SettingMediaProviderDetailPage
import me.rerere.rikkahub.ui.pages.setting.SettingSpeechPage
import me.rerere.rikkahub.ui.pages.setting.SettingWebPage
import me.rerere.rikkahub.ui.pages.share.handler.ShareHandlerPage
import me.rerere.rikkahub.ui.pages.stats.StatsPage
import me.rerere.rikkahub.ui.pages.translator.TranslatorPage
import me.rerere.rikkahub.ui.pages.webview.WebViewPage
import me.rerere.rikkahub.ui.theme.LocalButtonShadow
import me.rerere.rikkahub.ui.theme.rememberSpatialSpec
import me.rerere.rikkahub.ui.theme.RikkahubTheme
import me.rerere.rikkahub.utils.CrashHandler
import me.rerere.rikkahub.utils.openUsageAccessSettings
import okhttp3.OkHttpClient
import org.koin.android.ext.android.inject
import org.koin.compose.koinInject
import kotlin.uuid.Uuid

private const val TAG = "RouteActivity"
private const val ACTION_TRANSLATE = "me.rerere.rikkahub.action.TRANSLATE"
private const val ACTION_MEDIA_CREATION = "me.rerere.rikkahub.action.MEDIA_CREATION"
private const val EXTRA_CONVERSATION_ID = "conversationId"

/** 打开指定会话的聊天页 */
fun conversationIntent(context: Context, conversationId: String): Intent =
    Intent(context, RouteActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        putExtra(EXTRA_CONVERSATION_ID, conversationId)
    }

class RouteActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    private val okHttpClient by inject<OkHttpClient>()
    private val settingsStore by inject<SettingsStore>()
    private val appLockState by lazy { AppLockStateStore(this) }
    private val mediaCreationRepository by inject<MediaCreationRepository>()
    private var navStack: MutableList<NavKey>? = null
    private val pendingIntents = ArrayDeque<Intent>()

    // Volume key listener registry — last registered handler wins
    internal val volumeKeyListeners = mutableListOf<(isVolumeUp: Boolean) -> Boolean>()

    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val isVolumeUp = when (event.keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> true
                KeyEvent.KEYCODE_VOLUME_DOWN -> false
                else -> return super.dispatchKeyEvent(event)
            }
            if (volumeKeyListeners.lastOrNull()?.invoke(isVolumeUp) == true) return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        disableNavigationBarContrast()
        super.onCreate(savedInstanceState)
        if (CrashHandler.hasCrashed(this)) {
            startActivity(Intent(this, SafeModeActivity::class.java))
            finish()
            return
        }
        if (savedInstanceState == null) {
            handleIntent(intent)
        }
        setContent {
            RikkahubTheme {
                setSingletonImageLoaderFactory { context ->
                    ImageLoader.Builder(context)
                        .crossfade(true)
                        .components {
                            add(
                                OkHttpNetworkFetcherFactory(
                                    callFactory = { okHttpClient },
                                    cacheStrategy = { CacheControlCacheStrategy() },
                                )
                            )
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                                add(AnimatedImageDecoder.Factory())
                            } else {
                                add(GifDecoder.Factory())
                            }
                            add(SvgDecoder.Factory(scaleToDensity = true))
                        }
                        .build()
                }
                var locked by remember { mutableStateOf(appLockState.shouldLock()) }
                val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()
                if (!locked && !settings.init && !androidx.compose.ui.platform.LocalInspectionMode.current) {
                    val appScope = koinInject<AppScope>()
                    val chats = koinInject<me.rerere.rikkahub.data.repository.ConversationRepository>()
                    LaunchedEffect(Unit) {
                        me.rerere.rikkahub.data.agentlab.LocalReview.start(applicationContext, appScope, settingsStore, chats) {
                            me.rerere.rikkahub.data.agentlab.ReadOwner.current()
                        }
                    }
                }
                val awaitingSettings = settings.init && !locked && appLockState.leftAt != 0L

                // 显示模式：竖屏 / 横屏 / 自动 / 跟随系统。改动即时生效；
                // 大屏机型上系统会忽略固定方向，见 DisplayModeOrientation.kt
                LaunchedEffect(settings.displaySetting.displayMode) {
                    requestedOrientation = settings.displaySetting.displayMode.activityOrientation
                }

                fun launchLockActivity() {
                    if (isFinishing || isDestroyed) return
                    startActivity(
                        Intent(this@RouteActivity, AppLockActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
                            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    )
                }

                fun evaluateLock() {
                    val current = settingsStore.settingsFlow.value
                    if (current.init) return
                    if (!current.appLockEnabled) {
                        if (appLockState.locked || appLockState.pendingLockAt != 0L || appLockState.leftAt != 0L) {
                            appLockState.clear()
                        }
                        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                        locked = false
                        return
                    }
                    if (appLockState.locked) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                        locked = true
                        return
                    }
                    val deadline = appLockState.lockDeadline(current.appLockTimeoutMinutes)
                    if (deadline > 0L && System.currentTimeMillis() >= deadline) {
                        appLockState.markLocked()
                        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                        locked = true
                    } else {
                        if (appLockState.pendingLockAt != 0L || appLockState.leftAt != 0L) {
                            appLockState.clearPending()
                        }
                        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                        locked = false
                    }
                }

                val lifecycleOwner = LocalLifecycleOwner.current
                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        when (event) {
                            Lifecycle.Event.ON_STOP -> {
                                val current = settingsStore.settingsFlow.value
                                if (!current.init && current.appLockEnabled) {
                                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                                }
                                if (!appLockState.locked) {
                                    if (current.init) {
                                        appLockState.markLeft(null)
                                    } else if (current.appLockEnabled) {
                                        appLockState.markLeft(current.appLockTimeoutMinutes)
                                    }
                                }
                            }

                            Lifecycle.Event.ON_START -> evaluateLock()
                            else -> Unit
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }

                LaunchedEffect(settings.init, settings.appLockEnabled) {
                    evaluateLock()
                }

                LaunchedEffect(locked) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        setRecentsScreenshotEnabled(!locked)
                    }
                    if (locked) launchLockActivity()
                }

                if (awaitingSettings) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background)
                    )
                } else {
                    Box(
                        modifier = if (locked) {
                            Modifier
                                .fillMaxSize()
                                .clearAndSetSemantics {}
                        } else {
                            Modifier.fillMaxSize()
                        },
                    ) {
                        AppRoutes()
                        if (!locked) me.rerere.rikkahub.ui.pages.backup.BackupTaskHost()
                    }
                }
                if (locked) {
                    Dialog(
                        onDismissRequest = {},
                        properties = DialogProperties(
                            usePlatformDefaultWidth = false,
                            dismissOnBackPress = false,
                            dismissOnClickOutside = false,
                            decorFitsSystemWindows = false,
                        ),
                    ) {
                        AppLockScreen(onUnlock = ::launchLockActivity)
                    }
                }
            }
        }
    }

    private fun disableNavigationBarContrast() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent) {
        val backStack = navStack ?: run {
            // Compose 尚未创建导航栈，待就绪后处理。
            pendingIntents.addLast(intent)
            return
        }
        val destination = when (intent.action) {
            ACTION_TRANSLATE -> Screen.Translator
            ACTION_MEDIA_CREATION -> {
                openNewMediaCreation(backStack)
                null
            }
            Intent.ACTION_SEND -> Screen.ShareHandler(
                text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty(),
                streamUri = intent.getStringExtra(Intent.EXTRA_STREAM),
            )
            Intent.ACTION_PROCESS_TEXT -> Screen.ShareHandler(
                text = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString().orEmpty(),
            )
            else -> mediaCreationDestination(intent)
                ?: intent.getStringExtra(EXTRA_CONVERSATION_ID)?.let { Screen.Chat(it) }
        }
        if (destination != null && backStack.lastOrNull() != destination) {
            backStack.add(destination)
        }
    }

    // 快捷方式没有指定会话，打开一个空会话
    private fun openNewMediaCreation(backStack: MutableList<NavKey>) {
        lifecycleScope.launch {
            val destination = Screen.MediaCreation(mediaCreationRepository.newSession().id.toString())
            if (backStack.lastOrNull() != destination) backStack.add(destination)
        }
    }

    // 媒体创作的通知带着会话 ID，点击后直接打开那个会话
    private fun mediaCreationDestination(intent: Intent): Screen? {
        val sessionId = intent.getStringExtra(MediaCreationForegroundService.EXTRA_MEDIA_SESSION_ID) ?: return null
        return runCatching { Uuid.parse(sessionId) }.getOrNull()?.let { Screen.MediaCreation(it.toString()) }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Composable
    fun AppRoutes() {
        val toastState = rememberToasterState()
        val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()
        val tts = rememberCustomTtsState()
        val asr = rememberCustomAsrState()
        val eventBus = koinInject<AppEventBus>()
        LaunchedEffect(tts) {
            eventBus.events.collect { event ->
                when (event) {
                    is AppEvent.Speak -> tts.speak(event.text)
                    is AppEvent.OpenUsageAccessSettings -> this@RouteActivity.openUsageAccessSettings()
                    is AppEvent.ChatGenerationUpdate -> Unit // 由 ChatNotificationManager 消费
                    is AppEvent.ChatGenerationStatus -> Unit // 由 ChatNotificationManager 消费
                    is AppEvent.ChatGenerationEnded -> Unit // 由 ChatNotificationManager 消费
                }
            }
        }
        val migrationState by DatabaseMigrationTracker.state.collectAsStateWithLifecycle()

        val startScreen = Screen.Chat(
            id = if (readBooleanPreference("create_new_conversation_on_start", true)) {
                Uuid.random().toString()
            } else {
                readStringPreference(
                    "lastConversationId",
                    Uuid.random().toString()
                ) ?: Uuid.random().toString()
            }
        )

        val backStack = rememberNavBackStack(startScreen)
        SideEffect {
            navStack = backStack
            while (pendingIntents.isNotEmpty()) {
                handleIntent(pendingIntents.removeFirst())
            }
        }

        SharedTransitionLayout {
            // 每次重组新建一个 Navigator 会把防抖窗口和栈操作的节流全清掉，
            // 而且 Local 的值一直在变，读它的页面会跟着整片重组
            val navigator = remember(backStack) { Navigator(backStack) }
            CompositionLocalProvider(
                LocalNavController provides navigator,
                LocalSharedTransitionScope provides this,
                LocalSettings provides settings,
                LocalButtonShadow provides settings.displaySetting.buttonShadow,
                LocalToaster provides toastState,
                LocalTTSState provides tts,
                LocalASRState provides asr,
            ) {
                TTSController()
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .semantics { testTagsAsResourceId = true }
                        .background(MaterialTheme.colorScheme.background)
                ) {
                    // 页面滑入/滑出用 expressive 的空间曲线（有加速有减速），
                    // 默认那个弹簧偏匀速，看起来像线性
                    val pageSlideSpec = rememberSpatialSpec<IntOffset>()
                    val navController = LocalNavController.current
                    // 横屏的设置分区：左列常驻一级选项，右列放具体页面。
                    // 栏本身不参与转场，NavDisplay 一直待在同一个槽位里，进出设置不会重建。
                    val windowDpSize = currentWindowDpSize()
                    val landscape = windowDpSize.width > windowDpSize.height
                    val currentScreen = backStack.lastOrNull() as? Screen
                    // 扩展管理页现在也算设置页，但从聊天抽屉直接进来时栈里没有分区页，
                    // 这时只显示单页，不凭空挂一条没有选中的左栏
                    val hasSectionPage = backStack.any { it is Screen && it.isSettingSectionPage() }
                    val showSettingRail = landscape &&
                        windowDpSize.width >= 700.dp &&
                        currentScreen?.isSettingBoard() == true &&
                        hasSectionPage
                    // 横屏收起状态栏：顶栏贴到屏幕顶边，竖向空间全给内容
                    HideStatusBarInLandscape(landscape)
                    // 左栏用宽度动画进出：离开设置时右栏是平滑变宽，不是整块跳一下
                    val settingRailWidth by animateDpAsState(
                        targetValue = if (showSettingRail) 224.dp else 0.dp,
                        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                        label = "settingRailWidth",
                    )
                    // 设置三列：中列停在分区页，页内下钻的详情页挂到右列
                    val backStackSnapshot = backStack.toList()
                    val sectionIndex = backStackSnapshot.indexOfLast { it is Screen && it.isSettingSectionPage() }
                    val splitSettingColumns = showSettingRail &&
                        sectionIndex >= 0 && sectionIndex < backStackSnapshot.lastIndex
                    val middleStack = if (splitSettingColumns) {
                        backStackSnapshot.subList(0, sectionIndex + 1).toList()
                    } else {
                        backStackSnapshot
                    }
                    val rightStack = if (splitSettingColumns) {
                        backStackSnapshot.subList(sectionIndex + 1, backStackSnapshot.size).toList()
                    } else {
                        emptyList()
                    }
                    // 中列 / 右列的分割比例，拖分隔条改；默认中列窄一点，详情页宽一点
                    var settingSplit by rememberSaveable { mutableStateOf(0.42f) }
                    val settingContentWidth = (windowDpSize.width - 224.dp).coerceAtLeast(1.dp)
                    // 右列展开 / 收起：宽度比例做动画，关闭时这段宽度平滑还给中列。
                    // 拖动时切回 snap，手柄不能落后于手指
                    var rightColumnResizing by remember { mutableStateOf(false) }
                    val rightColumnFraction by animateFloatAsState(
                        targetValue = if (splitSettingColumns) 1f - settingSplit else 0f,
                        animationSpec = if (rightColumnResizing) {
                            snap()
                        } else {
                            MaterialTheme.motionScheme.defaultSpatialSpec()
                        },
                        label = "settingRightColumn",
                    )
                    // 收起动画进行时右列栈已经空了，用最后一次的内容把这一段演完
                    var lastRightStack by remember { mutableStateOf(emptyList<NavKey>()) }
                    LaunchedEffect(rightStack) {
                        if (rightStack.isNotEmpty()) lastRightStack = rightStack
                    }
                    val shownRightStack = if (rightStack.isNotEmpty()) rightStack else lastRightStack

                    // 导航条目只构造一份，中列和右列的两个 NavDisplay 共用
                    val navEntries = entryProvider {
                            // 转场交给 display 级的 transitionSpec：抽屉点进来的会话要按 enterFromTop
                            // 从对应一侧落下，entry 级 metadata 会把整套 spec 盖掉
                            entry<Screen.Chat> { key ->
                                ChatPage(
                                    id = Uuid.parse(key.id),
                                    text = key.text,
                                    files = key.files.map { it.toUri() },
                                    nodeId = key.nodeId?.let { Uuid.parse(it) }
                                )
                            }

                            heroEntry<Screen.ShareHandler> { key ->
                                ShareHandlerPage(
                                    text = key.text,
                                    image = key.streamUri
                                )
                            }

                            heroEntry<Screen.History> {
                                HistoryPage()
                            }

                            heroEntry<Screen.Favorite> {
                                FavoritePage()
                            }

                            heroEntry<Screen.Assistant> {
                                AssistantPage()
                            }

                            heroEntry<Screen.AssistantDetail> { key ->
                                AssistantDetailPage(key.id)
                            }

                            heroEntry<Screen.AssistantBasic> { key ->
                                AssistantBasicPage(key.id)
                            }

                            heroEntry<Screen.AssistantPrompt> { key ->
                                AssistantPromptPage(key.id)
                            }

                            heroEntry<Screen.AssistantMemory> { key ->
                                AssistantMemoryPage(key.id)
                            }

                            heroEntry<Screen.MemoryFile> { key ->
                                MemoryFilePage(memoryId = key.memoryId, path = key.path)
                            }

                            heroEntry<Screen.AssistantRequest> { key ->
                                AssistantRequestPage(key.id)
                            }

                            heroEntry<Screen.AssistantHeartbeat> { key ->
                                AssistantHeartbeatPage(key.id)
                            }

                            heroEntry<Screen.AssistantMcp> { key ->
                                AssistantMcpPage(key.id)
                            }

                            heroEntry<Screen.AssistantLocalTool> { key ->
                                AssistantLocalToolPage(key.id)
                            }

                            heroEntry<Screen.AssistantInjections> { key ->
                                AssistantExtensionsPage(key.id)
                            }

                            heroEntry<Screen.Translator> {
                                TranslatorPage()
                            }

                            // 切换配色时会 popUpTo 原地重进，同一个 heroKey 新旧两页同时在组合里，这页不套容器变换
                            entry<Screen.Setting> {
                                SettingPage()
                            }

                            heroEntry<Screen.Backup> {
                                BackupPage()
                            }

                            heroEntry<Screen.ImageGen> {
                                ImageGenPage()
                            }

                            heroEntry<Screen.MediaCreationSessions> {
                                MediaCreationSessionsPage()
                            }

                            // 从会话列表展开（容器变换），页面本身只做淡入淡出，避免和平移打架
                            entry<Screen.MediaCreation>(
                                metadata = NavDisplay.transitionSpec { fadeIn() togetherWith fadeOut() }
                                    + NavDisplay.popTransitionSpec { fadeIn() togetherWith fadeOut() }
                                    + NavDisplay.predictivePopTransitionSpec { fadeIn() togetherWith fadeOut() }
                            ) { key ->
                                MediaCreationPage(key.id)
                            }

                            heroEntry<Screen.WebView> { key ->
                                WebViewPage(key.url, key.contentId)
                            }

                            heroEntry<Screen.SettingTheme> {
                                SettingThemePage()
                            }

                            heroEntry<Screen.SettingPalette> {
                                SettingPalettePage()
                            }

                            heroEntry<Screen.SettingPreferences> {
                                SettingPreferencesPage()
                            }

                            heroEntry<Screen.SettingPreferencesTheme> {
                                SettingPreferencesThemePage()
                            }

                            heroEntry<Screen.SettingPreferencesNotification> {
                                SettingPreferencesNotificationPage()
                            }

                            heroEntry<Screen.SettingPreferencesGeneral> {
                                SettingPreferencesGeneralPage()
                            }

                            heroEntry<Screen.SettingPreferencesUI> {
                                SettingPreferencesUIPage()
                            }

                            heroEntry<Screen.SettingTaskRipple> {
                                TaskRippleSettingsPage()
                            }

                            heroEntry<Screen.SettingPreferencesNetwork> {
                                SettingPreferencesNetworkPage()
                            }

                            heroEntry<Screen.SettingProvider> {
                                SettingProviderPage()
                            }

                            heroEntry<Screen.SettingProviderDetail> { key ->
                                SettingProviderDetailPage(id = Uuid.parse(key.providerId))
                            }

                            heroEntry<Screen.SettingModels> {
                                SettingModelPage()
                            }

                            heroEntry<Screen.ModelEditor> { key ->
                                ModelEditorPage(
                                    providerId = Uuid.parse(key.providerId),
                                    modelId = key.modelId,
                                )
                            }

                            heroEntry<Screen.SettingAbout> {
                                SettingAboutPage()
                            }

                            heroEntry<Screen.SettingSearch> {
                                SettingSearchPage()
                            }

                            heroEntry<Screen.SettingSearchDetail> { key ->
                                val id = Uuid.parse(key.serviceId)
                                SettingSearchDetailPage(id)
                            }

                            heroEntry<Screen.SettingSpeech> {
                                SettingSpeechPage()
                            }

                            heroEntry<Screen.SettingMedia> {
                                SettingMediaPage()
                            }

                            heroEntry<Screen.SettingMediaProviderDetail> { key ->
                                SettingMediaProviderDetailPage(id = Uuid.parse(key.providerId))
                            }

                            heroEntry<Screen.SettingMcp> {
                                SettingMcpPage()
                            }

                            heroEntry<Screen.SettingMcpDetail> { key ->
                                SettingMcpDetailPage(id = Uuid.parse(key.serverId))
                            }

                            heroEntry<Screen.SettingDonate> {
                                SettingDonatePage()
                            }

                            heroEntry<Screen.SettingFiles> {
                                SettingFilesPage()
                            }

                            heroEntry<Screen.SettingWeb> {
                                SettingWebPage()
                            }

                            heroEntry<Screen.Debug> {
                                DebugPage()
                            }

                            heroEntry<Screen.Log> {
                                LogPage()
                            }

                            heroEntry<Screen.Extensions> {
                                ExtensionsPage()
                            }

                            heroEntry<Screen.QuickMessages> {
                                QuickMessagesPage()
                            }

                            heroEntry<Screen.Prompts> {
                                PromptPage()
                            }

                            heroEntry<Screen.Skills> {
                                SkillsPage()
                            }

                            heroEntry<Screen.Workspaces> {
                                WorkspacePage()
                            }

                            heroEntry<Screen.WorkspaceDetail> { key ->
                                WorkspaceDetailPage(key.id)
                            }

                            heroEntry<Screen.WorkspaceTerminal> { key ->
                                WorkspaceTerminalPage(key.id)
                            }

                            heroEntry<Screen.WorkspaceSshEditor> { key ->
                                WorkspaceSshEditorPage(key.id)
                            }

                            heroEntry<Screen.WorkspaceFileEditor> { key ->
                                WorkspaceFileEditorPage(
                                    id = key.id,
                                    area = WorkspaceStorageArea.valueOf(key.area),
                                    path = key.path,
                                )
                            }

                            heroEntry<Screen.SkillDetail> { key ->
                                SkillDetailPage(skillName = key.skillName)
                            }

                            heroEntry<Screen.MessageSearch> {
                                SearchPage()
                            }

                            heroEntry<Screen.Stats> {
                                StatsPage()
                            }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            // 横屏的挖孔在侧边：整块内容让开它，insets 被消费后子页面里的顶栏
                            // 不会再各自让一遍（否则三栏里中列会离左栏多出一段刘海宽的空当）
                            .then(
                                if (landscape) {
                                    Modifier.windowInsetsPadding(
                                        WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal),
                                    )
                                } else {
                                    Modifier
                                },
                            ),
                    ) {
                    if (settingRailWidth > 0.dp) {
                        Box(
                            modifier = Modifier
                                .width(settingRailWidth)
                                .fillMaxHeight()
                                .clipToBounds(),
                        ) {
                            SettingRail(
                                current = currentScreen,
                                // 换分区时把上一分区的详情页收掉，返回只回到设置首页
                                onNavigate = { target ->
                                    navController.navigate(target) {
                                        popUpTo(Screen.Setting)
                                        launchSingleTop = true
                                    }
                                },
                            )
                        }
                    }
                    // 设置中列不再随右列变宽被压缩：宽度固定成「右列最窄时」的宽度，
                    // 右列更宽时从右边盖上来，列表不会跟着来回重排
                    BoxWithConstraints(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    ) {
                        val contentWidth = maxWidth
                        val minRightFraction = 0.34f
                        val middleTargetWidth = if (splitSettingColumns) {
                            contentWidth * (1f - minRightFraction)
                        } else {
                            contentWidth
                        }
                        val middleColumnWidth by animateDpAsState(
                            targetValue = middleTargetWidth,
                            animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                            label = "settingMiddleWidth",
                        )
                        val rightColumnWidth = (contentWidth * rightColumnFraction)
                            .coerceIn(1.dp, contentWidth)

                    NavDisplay(
                        backStack = middleStack,
                        entryDecorators = listOf(
                            rememberSaveableStateHolderNavEntryDecorator(),
                            rememberViewModelStoreNavEntryDecorator(),
                            // 转场期间离场页仍然组合着、也仍然吃点击（nav3 1.2.0 的已知问题）。
                            // 这一层把它的输入吞掉，不会再误触已经离场那一页的按钮
                            rememberNavInputGuardDecorator<NavKey>(),
                        ),
                        modifier = Modifier
                            .width(middleColumnWidth)
                            .fillMaxHeight(),
                        // 同一帧内连续两次返回时 NavDisplay 的返回状态还没更新，会多回调一次，不加判断会把栈弹空
                        // 走 Navigator 而不是直接改 backStack：系统返回键也得过防抖，
                        // 不然连按两下会一次退两层
                        onBack = { navController.popBackStack() },
                        // 有源条目的页面：位移交给容器变换去演，这里只留淡入淡出，免得两层动画打架
                        // 没有源条目的页面（抽屉、聊天流里的入口）：从下方滑入、向下滑出，比纯淡出更有方向感
                        transitionSpec = {
                            val target = targetState as? Screen
                            val enterFromTop = (target as? Screen.Chat)?.enterFromTop
                            when {
                                // 侧边栏点进来的会话：抽屉先收回去，会话页再从点击项那一侧落下来
                                enterFromTop != null ->
                                    (slideInVertically(animationSpec = pageSlideSpec) { if (enterFromTop) -it else it } + fadeIn()) togetherWith fadeOut()

                                target?.usesHeroTransition() == true -> fadeIn() togetherWith fadeOut()
                                else -> (slideInVertically(animationSpec = pageSlideSpec) { it } + fadeIn()) togetherWith fadeOut()
                            }
                        },
                        popTransitionSpec = {
                            val initial = initialState as? Screen
                            val enterFromTop = (initial as? Screen.Chat)?.enterFromTop
                            when {
                                // 从上方落进来的会话，返回时要原路上去，不然方向不闭环
                                enterFromTop != null -> fadeIn() togetherWith (slideOutVertically(
                                    animationSpec = pageSlideSpec,
                                ) { if (enterFromTop) -it else it } + fadeOut())

                                initial?.usesHeroTransition() == true -> fadeIn() togetherWith fadeOut()
                                else -> fadeIn() togetherWith (slideOutVertically(animationSpec = pageSlideSpec) { it } + fadeOut())
                            }
                        },
                        predictivePopTransitionSpec = {
                            val initial = initialState as? Screen
                            val enterFromTop = (initial as? Screen.Chat)?.enterFromTop
                            when {
                                // 从上方落进来的会话，返回时要原路上去，不然方向不闭环
                                enterFromTop != null -> fadeIn() togetherWith (slideOutVertically(
                                    animationSpec = pageSlideSpec,
                                ) { if (enterFromTop) -it else it } + fadeOut())

                                initial?.usesHeroTransition() == true -> fadeIn() togetherWith fadeOut()
                                else -> fadeIn() togetherWith (slideOutVertically(animationSpec = pageSlideSpec) { it } + fadeOut())
                            }
                        },
                        entryProvider = navEntries,
                    )

                    // 右列：只放设置页里的下钻页，进出用淡入淡出；宽度超出中列留出的那部分时，
                    // 从右边盖住中列，而不是把中列压窄
                    if (rightColumnFraction > 0.001f) {
                        Row(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .width(rightColumnWidth)
                                .fillMaxHeight(),
                        ) {
                        ColumnResizeHandle(
                            onDrag = { delta ->
                                settingSplit = (settingSplit + delta.value / settingContentWidth.value)
                                    .coerceIn(0.28f, 0.66f)
                            },
                            onDragStart = { rightColumnResizing = true },
                            onDragEnd = { rightColumnResizing = false },
                        )
                        NavDisplay(
                            backStack = shownRightStack,
                            entryDecorators = listOf(
                                rememberSaveableStateHolderNavEntryDecorator(),
                                rememberViewModelStoreNavEntryDecorator(),
                                rememberNavInputGuardDecorator<NavKey>(),
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            onBack = { navController.popBackStack() },
                            transitionSpec = { fadeIn() togetherWith fadeOut() },
                            popTransitionSpec = { fadeIn() togetherWith fadeOut() },
                            predictivePopTransitionSpec = { fadeIn() togetherWith fadeOut() },
                            entryProvider = navEntries,
                        )
                        }
                    }
                    }
                    }
                    if (BuildConfig.DEBUG) {
                        Text(
                            text = "[开发模式]",
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 4.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
                        )
                    }
                    AnimatedVisibility(
                        visible = migrationState is MigrationState.Migrating,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        val state = migrationState as? MigrationState.Migrating
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.95f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(16.dp)
                            ) {
                                CircularProgressIndicator()
                                Text(
                                    text = stringResource(R.string.db_migrating),
                                    style = MaterialTheme.typography.bodyLarge
                                )
                                if (state != null) {
                                    Text(
                                        text = "v${state.from} → v${state.to}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                    Toaster(
                        state = toastState,
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                }
            }
        }
    }
}

/**
 * 带容器变换的 entry：页面从触发它的条目展开，返回时收回条目里。
 * 条目那一侧用 Modifier.heroSource(同一个 Screen)，两边靠 heroKey() 对上。
 */
private inline fun <reified K : Screen> EntryProviderScope<NavKey>.heroEntry(
    noinline content: @Composable (K) -> Unit,
) {
    entry<K> { key ->
        HeroPage(key.heroKey()) {
            content(key)
        }
    }
}

/**
 * 横屏隐藏状态栏，让页面顶栏直接贴到屏幕顶边；回到竖屏再显示出来。
 *
 * 判据用窗口尺寸而不是 Configuration：Activity 的 configChanges 含 orientation，转屏不重建，
 * 只能听测量结果。onResume 再补一次，转屏发生在后台时回来也能对上。
 */
@Composable
private fun HideStatusBarInLandscape(landscape: Boolean) {
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val controller = remember(view) {
        view.context.getActivity()?.let { WindowCompat.getInsetsController(it.window, view) }
    }
    DisposableEffect(controller, lifecycleOwner, landscape) {
        val applyBars = {
            val bars = controller
            if (bars != null) {
                if (landscape) {
                    bars.systemBarsBehavior =
                        WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    bars.hide(WindowInsetsCompat.Type.statusBars())
                } else {
                    bars.show(WindowInsetsCompat.Type.statusBars())
                }
            }
        }
        applyBars()
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) applyBars()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
}

sealed interface Screen : NavKey {
    @Serializable
    data class Chat(
        val id: String,
        val text: String? = null,
        val files: List<String> = emptyList(),
        val nodeId: String? = null,
        // 从侧边栏点进来时记下点击项在列表的上半还是下半，转场据此决定从上方还是下方落进来；
        // 其它入口（新会话、收藏、搜索）留 null，走默认转场
        val enterFromTop: Boolean? = null,
    ) : Screen

    @Serializable
    data class ShareHandler(val text: String, val streamUri: String? = null) : Screen

    @Serializable
    data object History : Screen

    @Serializable
    data object Favorite : Screen

    @Serializable
    data object Assistant : Screen

    @Serializable
    data class AssistantDetail(val id: String) : Screen

    @Serializable
    data class AssistantBasic(val id: String) : Screen

    @Serializable
    data class AssistantPrompt(val id: String) : Screen

    @Serializable
    data class AssistantMemory(val id: String) : Screen

    /** 记忆库 [memoryId] 里的一个文件，[path] 为 null 时新建 */
    @Serializable
    data class MemoryFile(val memoryId: String, val path: String? = null) : Screen

    @Serializable
    data class AssistantRequest(val id: String) : Screen

    @Serializable
    data class AssistantHeartbeat(val id: String) : Screen

    @Serializable
    data class AssistantMcp(val id: String) : Screen

    @Serializable
    data class AssistantLocalTool(val id: String) : Screen

    @Serializable
    data class AssistantInjections(val id: String) : Screen

    @Serializable
    data object Translator : Screen

    @Serializable
    data object Setting : Screen

    @Serializable
    data object Backup : Screen

    @Serializable
    data object ImageGen : Screen

    @Serializable
    data object MediaCreationSessions : Screen

    @Serializable
    data class MediaCreation(val id: String) : Screen

    @Serializable
    data class WebView(val url: String = "", val contentId: String = "") : Screen

    @Serializable
    data object SettingTheme : Screen

    @Serializable
    data object SettingPalette : Screen

    @Serializable
    data object SettingPreferences : Screen

    @Serializable
    data object SettingPreferencesTheme : Screen

    @Serializable
    data object SettingPreferencesNotification : Screen

    @Serializable
    data object SettingPreferencesGeneral : Screen

    @Serializable
    data object SettingPreferencesUI : Screen

    @Serializable
    data object SettingTaskRipple : Screen

    @Serializable
    data object SettingPreferencesNetwork : Screen

    @Serializable
    data object SettingProvider : Screen

    @Serializable
    data class SettingProviderDetail(val providerId: String) : Screen

    @Serializable
    data object SettingModels : Screen

    /** 模型编辑页：modelId 为 null 时是新建 */
    @Serializable
    data class ModelEditor(val providerId: String, val modelId: String? = null) : Screen

    @Serializable
    data object SettingAbout : Screen

    @Serializable
    data object SettingSearch : Screen

    @Serializable
    data class SettingSearchDetail(val serviceId: String) : Screen

    @Serializable
    data object SettingSpeech : Screen

    @Serializable
    data object SettingMedia : Screen

    @Serializable
    data class SettingMediaProviderDetail(val providerId: String) : Screen

    @Serializable
    data object SettingMcp : Screen

    @Serializable
    data class SettingMcpDetail(val serverId: String) : Screen

    @Serializable
    data object SettingDonate : Screen

    @Serializable
    data object SettingFiles : Screen

    @Serializable
    data object SettingWeb : Screen

    @Serializable
    data object Debug : Screen

    @Serializable
    data object Log : Screen

    @Serializable
    data object Extensions : Screen

    @Serializable
    data object QuickMessages : Screen

    @Serializable
    data object Prompts : Screen

    @Serializable
    data object Skills : Screen

    @Serializable
    data object Workspaces : Screen

    @Serializable
    data class WorkspaceDetail(val id: String) : Screen

    @Serializable
    data class WorkspaceTerminal(val id: String) : Screen

    /** [id] 为 null 时新建 */
    @Serializable
    data class WorkspaceSshEditor(val id: String? = null) : Screen

    @Serializable
    data class WorkspaceFileEditor(val id: String, val area: String, val path: String) : Screen

    @Serializable
    data class SkillDetail(val skillName: String) : Screen

    @Serializable
    data object MessageSearch : Screen

    @Serializable
    data object Stats : Screen
}
