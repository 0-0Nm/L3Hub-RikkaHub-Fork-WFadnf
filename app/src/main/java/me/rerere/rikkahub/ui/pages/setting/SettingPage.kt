package me.rerere.rikkahub.ui.pages.setting

import android.content.ActivityNotFoundException
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import me.rerere.rikkahub.ui.hooks.STOP_GUARD_KEY
import me.rerere.rikkahub.ui.hooks.SUGGESTION_GUARD_KEY
import me.rerere.rikkahub.ui.hooks.rememberSharedPreferenceBoolean
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import me.rerere.rikkahub.data.agentlab.LocalReview
import me.rerere.rikkahub.data.agentlab.ReadOwner
import me.rerere.rikkahub.data.agentlab.AlbpProbe
import me.rerere.rikkahub.data.agentlab.FirstPair
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.AiMagic
import me.rerere.hugeicons.stroke.Alert01
import me.rerere.hugeicons.stroke.Book01
import me.rerere.hugeicons.stroke.Book03
import me.rerere.hugeicons.stroke.Bookshelf01
import me.rerere.hugeicons.stroke.Brain02
import me.rerere.hugeicons.stroke.Clapping01
import me.rerere.hugeicons.stroke.Database02
import me.rerere.hugeicons.stroke.GlobalSearch
import me.rerere.hugeicons.stroke.Image02
import me.rerere.hugeicons.stroke.ImageUpload
import me.rerere.hugeicons.stroke.LookTop
import me.rerere.hugeicons.stroke.McpServer
import me.rerere.hugeicons.stroke.Megaphone01
import me.rerere.hugeicons.stroke.Moon02
import me.rerere.hugeicons.stroke.Package
import me.rerere.hugeicons.stroke.ServerStack01
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.hugeicons.stroke.Link01
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.hugeicons.stroke.Share04
import me.rerere.hugeicons.stroke.SmartPhone01
import me.rerere.hugeicons.stroke.Sun01
import me.rerere.hugeicons.stroke.Tiktok
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.UiStyle
import me.rerere.rikkahub.data.datastore.isNotConfigured
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceButtons
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceLabel
import me.rerere.rikkahub.ui.components.ui.UIAvatar
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.components.ui.shadow.Button
import me.rerere.rikkahub.ui.components.ui.permission.LocalNetworkPermissionCard
import me.rerere.rikkahub.ui.components.ui.permission.NotificationPermissionCard
import me.rerere.rikkahub.ui.components.ui.permission.rememberLocalNetworkPermissionState
import me.rerere.rikkahub.ui.components.ui.permission.rememberNotificationPermissionState
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.hooks.rememberDrawerAvatarBoundsTransform
import me.rerere.rikkahub.ui.hooks.DrawerSettingsAvatarKey
import me.rerere.rikkahub.ui.hooks.heroAnimation
import me.rerere.rikkahub.ui.hooks.rememberColorMode
import me.rerere.rikkahub.ui.terminal.IconButton
import me.rerere.rikkahub.ui.terminal.TextButton
import me.rerere.rikkahub.ui.terminal.TopAppBar
import me.rerere.rikkahub.ui.theme.ColorMode
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.joinQQGroup
import me.rerere.rikkahub.utils.openUrl
import me.rerere.rikkahub.utils.plus
import me.rerere.rikkahub.utils.writeClipboardText
import me.rerere.ui.components.AnimatedAlertDialog
import me.rerere.ui.icons.DiscordIcon
import me.rerere.ui.icons.TencentQQIcon
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject

@Composable
fun SettingPage(vm: SettingVM = koinViewModel()) {
    val navController = LocalNavController.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val filesManager: FilesManager = koinInject()
    val localNetworkPermission = rememberLocalNetworkPermissionState()
    val notificationPermission = rememberNotificationPermissionState()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val probeContext = LocalContext.current.applicationContext
    val connection by ReadOwner.state.collectAsStateWithLifecycle()
    val review by LocalReview.state.collectAsStateWithLifecycle()
    var reviewing by remember { mutableStateOf(false) }
    val inspection = androidx.compose.ui.platform.LocalInspectionMode.current
    var recovery by remember(review, connection, reviewing) { mutableStateOf<Pair<Int, LocalReview.Consent>?>(null) }
    var reviewIndex by remember { mutableStateOf(-1) }
    val offer = review.workspace
    var migrate by remember(review, reviewing) { mutableStateOf(false) }
    var verdict by remember(review, reviewing) { mutableStateOf<Boolean?>(null) }
    val ask = recovery
    if (reviewing && ask != null) {
        val (index, consent) = ask
        val run = consent.target.row.run
        AnimatedAlertDialog(
            onDismissRequest = { recovery = null },
            title = { Text("确认手动恢复绑定？") },
            text = { Text("任务 ${run?.attempt?.task}\n会话 ${run?.scope?.owner?.conversation}\n第 ${run?.taskGeneration} 代。仅本次连接核对原事务；可能封口未提交操作、登记新尝试并转移全部允许恢复的授权与申请，旧绑定将失效。不审批、不启动模型。") },
            confirmButton = { TextButton(onClick = {
                recovery = null
                if (!inspection) LocalReview.confirm(review, index, consent)
            }) { Text("确认核对并恢复一次") } },
            dismissButton = { TextButton(onClick = { recovery = null }) { Text("取消") } },
        )
    } else if (reviewing && offer != null && reviewIndex in review.waiting) {
        val answer = verdict
        AnimatedAlertDialog(
            onDismissRequest = { LocalReview.refresh() },
            title = { Text(when (answer) { true -> "确认批准一次？"; false -> "确认拒绝？"; null -> "本人工作区申请" }) },
            text = {
                Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                    Text(offer.summary())
                    if (answer == null) {
                        if (offer.canMove) {
                            androidx.compose.material3.Checkbox(checked = migrate, onCheckedChange = { migrate = it })
                            Text("我同意向当前归属授权，并允许后续符合条件的迁移")
                        }
                        TextButton(onClick = { verdict = false }) { Text("拒绝申请…") }
                    } else Text(if (!answer) "拒绝后不发权，不回退旧实例。" else if (migrate) "允许迁移授权" else "仅限当前绑定，禁止迁移")
                }
            },
            confirmButton = { TextButton(enabled = answer == false || !offer.moved || migrate, onClick = {
                if (answer == null) verdict = true
                else if (!inspection) {
                    val choice = LocalReview.UserChoice.from(review, answer, answer && migrate)
                    if (choice == null) LocalReview.refresh() else LocalReview.workspace(review, reviewIndex, choice)
                }
            }) { Text(if (answer == null) "批准…" else if (answer) "确认批准" else "确认拒绝") } },
            dismissButton = { TextButton(onClick = { LocalReview.refresh() }) { Text("不提交") } },
        )
    } else if (reviewing) {
        AnimatedAlertDialog(
            onDismissRequest = { reviewing = false },
            title = { Text("AgentLab · 本机恢复记录") },
            text = {
                Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(review.summary)
                    Text("逐条核对。无双向认证租约不发送。本人申请核实后可能转为本机等待，不审批、不恢复执行。绑定只读核对不封口、不登记、不迁移。手动接续另需确认，每连接每任务限一次；异常断线后由 Lab 核验旧连接隔离，证据不足暂停。自动迁移和模型续跑关闭。")
                    review.result?.let { Text(it) }
                    review.catalog?.let { snapshot ->
                        var label by remember(snapshot) { mutableStateOf(snapshot.display()) }
                        androidx.compose.runtime.LaunchedEffect(snapshot) {
                            while (true) { kotlinx.coroutines.delay(250); label = snapshot.display() }
                        }
                        Text(label)
                    }
                    val displayed = review
                    displayed.lines.forEachIndexed { index, line ->
                        Text("${index + 1}. 本机 · $line")
                        if (index in displayed.waiting) {
                            TextButton(enabled = connection.active, onClick = {
                                if (!inspection) {
                                    reviewIndex = index
                                    LocalReview.workspace(displayed, index)
                                }
                            }) { Text("核对本人申请 / 审批回执 · READY 刷新目录") }
                        }
                        if (index in displayed.recovery) {
                            TextButton(enabled = connection.active, onClick = {
                                if (!inspection) recovery = LocalReview.Consent.issue(displayed, index)?.let { index to it }
                            }) { Text(if (connection.active) "手动接续（可能迁移）" else "请先开启在线连接") }
                        }
                        TextButton(onClick = { if (!inspection) LocalReview.checkPeer(displayed, index) }) {
                            Text("只读核对第 ${index + 1} 条")
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { if (!inspection) LocalReview.refresh() }) { Text("刷新") } },
            dismissButton = { TextButton(onClick = { reviewing = false }) { Text("关闭") } },
        )
    }
    var capabilityLabel by remember { mutableStateOf("仅已有配对 · E2.1 双向验签后读取一次能力快照，不授权、不发票、不启动模型") }
    var checkingLab by remember { mutableStateOf(false) }
    var labResult by remember { mutableStateOf("点击只读检查，不配对、不授权") }
    var pairing by remember { mutableStateOf(false) }
    var prompt by remember { mutableStateOf<FirstPair.View?>(null) }
    var pairLabel by remember { mutableStateOf("首次配对须手动确认。已配对后可自动反向核验身份，业务保持关闭") }
    prompt?.let { page ->
        val digest = page.digest
        AnimatedAlertDialog(
            onDismissRequest = { prompt = null },
            title = { Text("配对与身份核对 · AgentLab") },
            text = { Text("目标：lab.agent.local\n" + if (digest == null)
                "无记录时发起配对，已配对时发起新挑战并核对代次。此项不验反向回执；双向核验请用只读能力检查。仅核对实例，不授予工程权限，不启动模型。"
                else "${page.label}\n摘要：${digest.take(16)}\n请核对两端目标与摘要。先在 AgentLab 本机确认，完全一致才继续。配对不授予工程权限。") },
            confirmButton = {
                TextButton(onClick = {
                    if (!checkingLab && !pairing && prompt === page) {
                        pairing = true
                        pairLabel = "本次核对未完成，业务关闭"
                        prompt = null
                        scope.launch {
                            try {
                                val result = AlbpProbe.pair(probeContext, digest)
                                pairLabel = result.label
                                prompt = result.takeIf { it.digest != null }
                            } finally {
                                pairing = false
                            }
                        }
                    }
                }) { Text(if (digest == null) "发起或核对" else "已核对，确认配对") }
            },
            dismissButton = { TextButton(onClick = { prompt = null }) { Text("取消") } },
        )
    }
    var relayOptions by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    if (relayOptions) me.rerere.rikkahub.ui.pages.chat.RelayOptions { relayOptions = false }
    val showProviderWarning = settings.isNotConfigured()
    val showLocalNetworkPermission = localNetworkPermission?.allRequiredPermissionsGranted == false
    val showNotificationPermission = notificationPermission?.allRequiredPermissionsGranted == false
    // The profile and visible permission/warning cards precede the actual section headings.
    val firstSectionIndex = 1 + listOf(
        showProviderWarning,
        showLocalNetworkPermission,
        showNotificationPermission,
    ).count { it }
    val sections = listOf(
        "generalSettings" to R.string.setting_page_general_settings,
        "modelServices" to R.string.setting_page_model_and_services,
        "dataSettings" to R.string.setting_page_data_settings,
        "aboutSettings" to R.string.setting_page_about,
    ).mapIndexed { index, (key, titleRes) ->
        SettingsTocEntry(key, titleRes, firstSectionIndex + index)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(text = stringResource(R.string.settings))
                },
                navigationIcon = {
                    BackButton()
                },
                colors = CustomColors.topBarColors
            )
        },
        floatingActionButton = {
            SettingsTableOfContents(
                entries = sections,
                onSelect = { section ->
                    scope.launch { listState.animateScrollToItem(section.itemIndex) }
                },
            )
        },
        containerColor = CustomColors.topBarColors.containerColor
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            // Leave room for the compact trigger when the last section is reached.
            contentPadding = innerPadding + PaddingValues(
                start = 16.dp, end = 16.dp, top = 8.dp, bottom = 80.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item("profile") {
                val nickname = settings.displaySetting.userNickname.ifBlank {
                    stringResource(R.string.user_default_name)
                }
                var showNicknameDialog by remember { mutableStateOf(false) }
                var nicknameDraft by remember(settings.displaySetting.userNickname) {
                    mutableStateOf(settings.displaySetting.userNickname)
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    UIAvatar(
                        name = nickname,
                        value = settings.displaySetting.userAvatar,
                        avatarSize = 88.dp,
                        // 和抽屉底部那张头像是同一个 key，页面切换时互相飞过去
                        modifier = Modifier.heroAnimation(
                            key = DrawerSettingsAvatarKey,
                            boundsTransform = rememberDrawerAvatarBoundsTransform(),
                        ),
                        onUpdate = { avatar ->
                            vm.updateSettings {
                                it.copy(displaySetting = it.displaySetting.copy(userAvatar = avatar))
                            }
                        },
                    )
                    Text(
                        text = nickname,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable {
                                nicknameDraft = settings.displaySetting.userNickname
                                showNicknameDialog = true
                            }
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
                if (showNicknameDialog) {
                    AnimatedAlertDialog(
                        onDismissRequest = { showNicknameDialog = false },
                        title = { Text(stringResource(R.string.chat_page_edit_nickname)) },
                        text = {
                            OutlinedTextField(
                                value = nicknameDraft,
                                onValueChange = { nicknameDraft = it },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                placeholder = { Text(stringResource(R.string.chat_page_nickname_placeholder)) },
                            )
                        },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    vm.updateSettings {
                                        it.copy(
                                            displaySetting = it.displaySetting.copy(
                                                userNickname = nicknameDraft.trim()
                                            )
                                        )
                                    }
                                    showNicknameDialog = false
                                }
                            ) {
                                Text(stringResource(R.string.chat_page_save))
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showNicknameDialog = false }) {
                                Text(stringResource(R.string.chat_page_cancel))
                            }
                        },
                    )
                }
            }

            if (showProviderWarning) {
                item {
                    ProviderConfigWarningCard(
                        onClick = { navController.navigate(Screen.SettingProvider) }
                    )
                }
            }

            if (showLocalNetworkPermission) {
                item("localNetworkPermission") {
                    LocalNetworkPermissionCard(permissionState = localNetworkPermission)
                }
            }

            if (showNotificationPermission) {
                item("notificationPermission") {
                    NotificationPermissionCard(permissionState = notificationPermission)
                }
            }

            item(sections[0].key) {
                var colorMode by rememberColorMode()
                var guardStop by rememberSharedPreferenceBoolean(STOP_GUARD_KEY, true)
                var guardSuggestion by rememberSharedPreferenceBoolean(SUGGESTION_GUARD_KEY, true)
                val containerColor = MaterialTheme.colorScheme.primaryContainer
                val contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                CardGroup(
                    title = { Text(stringResource(sections[0].titleRes)) },
                ) {
                    formItem {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            CardGroupIcon(colorMode.icon(), containerColor = containerColor, contentColor = contentColor)
                            Text(stringResource(R.string.setting_page_color_mode))
                        }
                        ConnectedChoiceButtons(
                            options = ColorMode.entries,
                            selected = colorMode,
                            onSelect = {
                                colorMode = it
                                navController.navigate(Screen.Setting) {
                                    popUpTo(Screen.Setting) {
                                        inclusive = true
                                    }
                                }
                            },
                        ) { mode, selected ->
                            ConnectedChoiceLabel(
                                text = when (mode) {
                                    ColorMode.SYSTEM -> stringResource(R.string.setting_page_color_mode_system)
                                    ColorMode.LIGHT -> stringResource(R.string.setting_page_color_mode_light)
                                    ColorMode.DARK -> stringResource(R.string.setting_page_color_mode_dark)
                                },
                                selected = selected,
                                icon = mode.icon(),
                            )
                        }
                    }
                    formItem {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            CardGroupIcon(HugeIcons.Sparkles, containerColor = containerColor, contentColor = contentColor)
                            Text(stringResource(R.string.setting_page_ui_style))
                        }
                        ConnectedChoiceButtons(
                            options = UiStyle.entries,
                            selected = settings.displaySetting.uiStyle,
                            onSelect = { style ->
                                vm.updateSettings { latest ->
                                    latest.copy(displaySetting = latest.displaySetting.copy(uiStyle = style))
                                }
                            },
                        ) { style, selected ->
                            ConnectedChoiceLabel(
                                text = when (style) {
                                    UiStyle.NATIVE -> stringResource(R.string.setting_page_ui_style_native)
                                    UiStyle.MIUIX -> stringResource(R.string.setting_page_ui_style_miuix)
                                },
                                selected = selected,
                                icon = when (style) {
                                    UiStyle.NATIVE -> HugeIcons.SmartPhone01
                                    UiStyle.MIUIX -> HugeIcons.Sparkles
                                },
                            )
                        }
                    }
                    item(
                        onClick = { navController.navigate(Screen.SettingPreferences) },
                        heroScreen = Screen.SettingPreferences,
                        leadingContent = { CardGroupIcon(HugeIcons.Settings03, containerColor = containerColor, contentColor = contentColor) },
                        supportingContent = { Text(stringResource(R.string.setting_page_preferences_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_page_preferences)) },
                    )
                    switchItem(
                        checked = guardStop,
                        onCheckedChange = { guardStop = it },
                        headlineContent = { Text("停止生成防误触") },
                        supportingContent = { Text("聊天页停止本轮生成前先确认") },
                    )
                    switchItem(
                        checked = guardSuggestion,
                        onCheckedChange = { guardSuggestion = it },
                        headlineContent = { Text("建议回复防误触") },
                        supportingContent = { Text("输入区有内容时，先选择追加或替换文字") },
                    )
                    item(
                        onClick = { navController.navigate(Screen.Assistant) },
                        heroScreen = Screen.Assistant,
                        leadingContent = { CardGroupIcon(HugeIcons.LookTop, containerColor = containerColor, contentColor = contentColor) },
                        supportingContent = { Text(stringResource(R.string.setting_page_assistant_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_page_assistant)) },
                    )
                    item(
                        onClick = { navController.navigate(Screen.Extensions) },
                        heroScreen = Screen.Extensions,
                        leadingContent = { CardGroupIcon(HugeIcons.Package, containerColor = containerColor, contentColor = contentColor) },
                        supportingContent = { Text(stringResource(R.string.setting_page_extensions_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_page_extensions)) },
                    )
                }
            }

            item(sections[1].key) {
                val containerColor = MaterialTheme.colorScheme.tertiaryContainer
                val contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                CardGroup(
                    title = { Text(stringResource(sections[1].titleRes)) },
                ) {
                    item(
                        onClick = {
                            if (!checkingLab && !pairing) {
                                checkingLab = true
                                scope.launch {
                                    try {
                                        labResult = AlbpProbe.check(probeContext).label
                                    } finally {
                                        checkingLab = false
                                    }
                                }
                            }
                        },
                        leadingContent = { CardGroupIcon(HugeIcons.Link01, containerColor = containerColor, contentColor = contentColor) },
                        headlineContent = { Text("AgentLab · 连接检查") },
                        supportingContent = {
                            Text(if (checkingLab) "正在检查签名、服务与协议…" else labResult)
                        },
                    )
                    item(
                        onClick = {
                            if (!inspection) {
                                LocalReview.refresh()
                                reviewing = true
                            }
                        },
                        leadingContent = { CardGroupIcon(HugeIcons.Link01, containerColor = containerColor, contentColor = contentColor) },
                        headlineContent = { Text("AgentLab · 本机待办与手动恢复核对") },
                        supportingContent = { Text(review.summary) },
                    )
                    item(
                        onClick = { if (!checkingLab && !pairing) prompt = FirstPair.View("") },
                        leadingContent = { CardGroupIcon(HugeIcons.Link01, containerColor = containerColor, contentColor = contentColor) },
                        headlineContent = { Text("AgentLab · 配对 / 签名身份核对") },
                        supportingContent = { Text(if (pairing) "正在核对…" else pairLabel) },
                    )
                    item(
                        onClick = {
                            if (!checkingLab && !pairing && prompt == null) {
                                checkingLab = true
                                capabilityLabel = "正在验证本次连接及反向回执，业务关闭"
                                scope.launch {
                                    try {
                                        capabilityLabel = AlbpProbe.capabilities(probeContext).label
                                    } finally {
                                        checkingLab = false
                                    }
                                }
                            }
                        },
                        leadingContent = { CardGroupIcon(HugeIcons.Link01, containerColor = containerColor, contentColor = contentColor) },
                        headlineContent = { Text("AgentLab · 只读能力检查") },
                        supportingContent = { Text(capabilityLabel) },
                    )
                    item(
                        onClick = {
                            if (!inspection && (connection.active || (!checkingLab && !pairing && prompt == null)))
                                ReadOwner.toggle(probeContext, connection)
                        },
                        leadingContent = { CardGroupIcon(HugeIcons.Link01, containerColor = containerColor, contentColor = contentColor) },
                        headlineContent = { Text(if (connection.active) "AgentLab · 断开在线连接" else "AgentLab · 开启在线连接") },
                        supportingContent = { Text(connection.label) },
                    )
                    item(
                        onClick = { relayOptions = true },
                        leadingContent = { CardGroupIcon(HugeIcons.Link01, containerColor = containerColor, contentColor = contentColor) },
                        headlineContent = { Text("会话接力") },
                        supportingContent = { Text("接力方式与上下文提醒") },
                    )
                    item(
                        onClick = { navController.navigate(Screen.SettingModels) },
                        heroScreen = Screen.SettingModels,
                        leadingContent = { CardGroupIcon(HugeIcons.AiMagic, containerColor = containerColor, contentColor = contentColor) },
                        supportingContent = { Text(stringResource(R.string.setting_page_default_model_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_page_default_model)) },
                    )
                    item(
                        onClick = { navController.navigate(Screen.SettingProvider) },
                        heroScreen = Screen.SettingProvider,
                        leadingContent = { CardGroupIcon(HugeIcons.Brain02, containerColor = containerColor, contentColor = contentColor) },
                        supportingContent = { Text(stringResource(R.string.setting_page_providers_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_page_providers)) },
                    )
                    item(
                        onClick = { navController.navigate(Screen.SettingSearch) },
                        heroScreen = Screen.SettingSearch,
                        leadingContent = { CardGroupIcon(HugeIcons.GlobalSearch, containerColor = containerColor, contentColor = contentColor) },
                        supportingContent = { Text(stringResource(R.string.setting_page_search_service_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_page_search_service)) },
                    )
                    item(
                        onClick = { navController.navigate(Screen.SettingSpeech) },
                        heroScreen = Screen.SettingSpeech,
                        leadingContent = { CardGroupIcon(HugeIcons.Megaphone01, containerColor = containerColor, contentColor = contentColor) },
                        supportingContent = { Text(stringResource(R.string.setting_page_tts_service_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_page_tts_service)) },
                    )
                    item(
                        onClick = { navController.navigate(Screen.SettingMedia) },
                        heroScreen = Screen.SettingMedia,
                        leadingContent = { CardGroupIcon(HugeIcons.Image02, containerColor = containerColor, contentColor = contentColor) },
                        supportingContent = { Text(stringResource(R.string.setting_page_media_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_page_media)) },
                    )
                    item(
                        onClick = { navController.navigate(Screen.SettingMcp) },
                        heroScreen = Screen.SettingMcp,
                        leadingContent = { CardGroupIcon(HugeIcons.McpServer, containerColor = containerColor, contentColor = contentColor) },
                        supportingContent = { Text(stringResource(R.string.setting_page_mcp_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_page_mcp)) },
                    )
                    item(
                        onClick = { navController.navigate(Screen.SettingWeb) },
                        heroScreen = Screen.SettingWeb,
                        leadingContent = { CardGroupIcon(HugeIcons.ServerStack01, containerColor = containerColor, contentColor = contentColor) },
                        supportingContent = { Text(stringResource(R.string.setting_page_web_server_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_page_web_server)) },
                    )
                }
            }

            item(sections[2].key) {
                val storageState by produceState(-1 to 0L) {
                    value = filesManager.countChatFiles()
                }
                val containerColor = MaterialTheme.colorScheme.secondaryContainer
                val contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                CardGroup(
                    title = { Text(stringResource(sections[2].titleRes)) },
                ) {
                    item(
                        onClick = { navController.navigate(Screen.Backup) },
                        heroScreen = Screen.Backup,
                        leadingContent = { CardGroupIcon(HugeIcons.Database02, containerColor = containerColor, contentColor = contentColor) },
                        supportingContent = { Text(stringResource(R.string.setting_page_data_backup_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_page_data_backup)) },
                    )
                    item(
                        onClick = { navController.navigate(Screen.SettingFiles) },
                        heroScreen = Screen.SettingFiles,
                        leadingContent = { CardGroupIcon(HugeIcons.ImageUpload, containerColor = containerColor, contentColor = contentColor) },
                        supportingContent = {
                            if (storageState.first == -1) {
                                Text(stringResource(R.string.calculating))
                            } else {
                                Text(
                                    stringResource(
                                        R.string.setting_page_chat_storage_desc,
                                        storageState.first,
                                        storageState.second / 1024 / 1024.0
                                    )
                                )
                            }
                        },
                        headlineContent = { Text(stringResource(R.string.setting_page_chat_storage)) },
                    )
                }
            }

            item(sections[3].key) {
                val context = LocalContext.current
                val shareText = stringResource(R.string.setting_page_share_text)
                val share = stringResource(R.string.setting_page_share)
                val noShareApp = stringResource(R.string.setting_page_no_share_app)
                val containerColor = MaterialTheme.colorScheme.primaryContainer
                val contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                CardGroup(
                    title = { Text(stringResource(sections[3].titleRes)) },
                ) {
                    item(
                        onClick = { navController.navigate(Screen.SettingAbout) },
                        heroScreen = Screen.SettingAbout,
                        leadingContent = { CardGroupIcon(HugeIcons.Clapping01, containerColor = containerColor, contentColor = contentColor) },
                        supportingContent = { Text(stringResource(R.string.setting_page_about_desc)) },
                        trailingContent = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                var showQQGroupSheet by remember { mutableStateOf(false) }
                                IconButton(
                                    onClick = { showQQGroupSheet = true }
                                ) {
                                    Icon(
                                        imageVector = TencentQQIcon,
                                        contentDescription = "QQ",
                                        tint = MaterialTheme.colorScheme.secondary
                                    )
                                }
                                if (showQQGroupSheet) {
                                    QQGroupBottomSheet(
                                        onDismiss = { showQQGroupSheet = false }
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        context.openUrl("https://discord.gg/9weBqxe5c4")
                                    }
                                ) {
                                    Icon(
                                        imageVector = DiscordIcon,
                                        contentDescription = "Discord",
                                        tint = MaterialTheme.colorScheme.secondary
                                    )
                                }
                            }
                        },
                        headlineContent = { Text(stringResource(R.string.setting_page_about)) },
                    )
                    item(
                        onClick = {
                            val docUrl = if (java.util.Locale.getDefault().language == "zh") {
                                "https://docs.rikka-ai.com/zh/introduction"
                            } else {
                                "https://docs.rikka-ai.com/introduction"
                            }
                            context.openUrl(docUrl)
                        },
                        leadingContent = { CardGroupIcon(HugeIcons.Book01, containerColor = containerColor, contentColor = contentColor) },
                        supportingContent = { Text(stringResource(R.string.setting_page_documentation_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_page_documentation)) },
                    )
                    item(
                        onClick = { navController.navigate(Screen.Log) },
                        heroScreen = Screen.Log,
                        leadingContent = { CardGroupIcon(HugeIcons.Bookshelf01, containerColor = containerColor, contentColor = contentColor) },
                        supportingContent = { Text(stringResource(R.string.setting_page_request_logs_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_page_request_logs)) },
                    )
                    item(
                        onClick = {
                            val intent = Intent(Intent.ACTION_SEND)
                            intent.type = "text/plain"
                            intent.putExtra(Intent.EXTRA_TEXT, shareText)
                            try {
                                context.startActivity(Intent.createChooser(intent, share))
                            } catch (e: ActivityNotFoundException) {
                                Toast.makeText(context, noShareApp, Toast.LENGTH_SHORT).show()
                            }
                        },
                        leadingContent = { CardGroupIcon(HugeIcons.Share04, containerColor = containerColor, contentColor = contentColor) },
                        supportingContent = { Text(stringResource(R.string.setting_page_share_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_page_share)) },
                    )
                }
            }
        }
    }
}

private fun ColorMode.icon(): ImageVector = when (this) {
    ColorMode.SYSTEM -> HugeIcons.SmartPhone01
    ColorMode.LIGHT -> HugeIcons.Sun01
    ColorMode.DARK -> HugeIcons.Moon02
}

@Composable
private fun ProviderConfigWarningCard(onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .background(MaterialTheme.colorScheme.error, MaterialShapes.Cookie9Sided.toShape()),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = HugeIcons.Alert01,
                        contentDescription = null,
                        modifier = Modifier.size(28.dp),
                        tint = MaterialTheme.colorScheme.onError,
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.setting_page_config_api_title),
                        style = MaterialTheme.typography.titleMediumEmphasized,
                    )
                    Text(
                        text = stringResource(R.string.setting_page_config_api_desc),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            Button(
                onClick = onClick,
                modifier = Modifier.align(Alignment.End),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
            ) {
                Text(stringResource(R.string.setting_page_config))
            }
        }
    }
}

private data class QQGroup(
    val name: String,
    val key: String? = null,
    val number: String? = null,
    val icon: ImageVector = TencentQQIcon,
)

private val QQ_GROUPS = listOf(
    QQGroup("RikkaHub 一群", "4POE46u9e_zoy1TkNfWdCvueR9CKFJdk"),
    QQGroup("RikkaHub 二群", "Qsm0whzbPsm1UyNpR683ulLyMZ2Pqrw0"),
    QQGroup("RikkaHub 三群", "Qc9oP-9tXioZeQEvEvI2_owWtBAIx3lS"),
    QQGroup("抖音一群", number = "569655479852", icon = HugeIcons.Tiktok),
)

@Composable
private fun QQGroupBottomSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            QQ_GROUPS.forEach { group ->
                ListItem(
                    onClick = {
                        if (group.number != null) {
                            context.writeClipboardText(group.number)
                            Toast.makeText(context, "群号已复制", Toast.LENGTH_SHORT).show()
                        } else {
                            context.joinQQGroup(group.key)
                        }
                        onDismiss()
                    },
                    supportingContent = group.number?.let { number ->
                        { Text(number) }
                    },
                    leadingContent = {
                        Icon(
                            imageVector = group.icon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary
                        )
                    },
                ) {
                    Text(group.name)
                }
            }
        }
    }
}
