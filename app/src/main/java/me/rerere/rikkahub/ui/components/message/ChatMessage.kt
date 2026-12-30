package me.rerere.rikkahub.ui.components.message

import androidx.compose.foundation.basicMarquee
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.rikkahub.ui.components.ai.chatInputHaze
import me.rerere.rikkahub.data.datastore.effectiveBackgroundEffect
import me.rerere.rikkahub.data.datastore.BackgroundEffectType
import dev.chrisbanes.haze.HazeState
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.draw.drawBehind
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.animation.togetherWith
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.util.fastForEach
import androidx.compose.ui.util.fastForEachIndexed
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessageAnnotation
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.isEmptyUIMessage
import me.rerere.hugeicons.HugeIcons
import coil3.compose.AsyncImage
import me.rerere.hugeicons.stroke.ArrowDown01
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import me.rerere.ai.ui.ReplyPhase
import me.rerere.hugeicons.stroke.File02
import me.rerere.hugeicons.stroke.Files02
import me.rerere.hugeicons.stroke.MusicNote03
import me.rerere.hugeicons.stroke.Video01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.AssistantAffectScope
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.replaceRegexes
import me.rerere.rikkahub.ui.components.richtext.MarkdownBlock
import me.rerere.rikkahub.ui.components.richtext.SelectableContent
import me.rerere.rikkahub.ui.components.richtext.ZoomableAsyncImage
import me.rerere.rikkahub.ui.components.richtext.buildMarkdownPreviewHtml
import me.rerere.rikkahub.ui.components.ui.ChainOfThought
import me.rerere.rikkahub.ui.components.ui.Favicon
import me.rerere.rikkahub.ui.components.ui.FaviconRow
import me.rerere.rikkahub.ui.components.ui.effectSurfaceAlpha
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.modifier.shimmer
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalWorkspaceId
import me.rerere.rikkahub.ui.theme.LocalUiSlots
import me.rerere.rikkahub.ui.theme.LocalChatFontFamily
import me.rerere.rikkahub.ui.theme.LocalFullWidthComponents
import me.rerere.rikkahub.ui.theme.adaptiveCornerRadius
import me.rerere.rikkahub.ui.theme.adaptiveHorizontalPaddingValue
import me.rerere.rikkahub.ui.theme.adaptiveShape
import me.rerere.rikkahub.ui.theme.rememberChatFontFamily
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.utils.openUrl
import me.rerere.rikkahub.utils.toDp
import me.rerere.rikkahub.utils.urlDecode
import me.rerere.ui.charts.ChartCard
import me.rerere.ui.charts.ChartSpec
import me.rerere.ui.components.RikkaConfirmDialog
import me.rerere.ui.webview.WebViewContentCache
import java.util.Locale
import kotlin.math.abs
import kotlin.uuid.Uuid

// 一条消息内部各块（思考卡、正文气泡、附件、引用）之间的垂直间距。
// 这些块直接作为父 Column 的子项发射，缺了它卡片和气泡会像素级贴死。
private val MessageBlockGap = 4.dp

@Composable
fun ChatMessage(
    node: MessageNode,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    model: Model? = null,
    assistant: Assistant? = null,
    lastMessage: Boolean = false,
    // 与上一条消息同组（同角色连续）：气泡上沿收紧，头像/模型名只在组首出现
    joinedToPrevious: Boolean = false,
    // 与下一条消息同组：气泡下沿收紧
    joinedToNext: Boolean = false,
    onFork: () -> Unit,
    onRegenerate: () -> Unit,
    onEdit: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    onUpdate: (MessageNode) -> Unit,
    // 子代理回传通知的正文改写与删除：它不是用户气泡，编辑走自己的弹窗，不占聊天输入框。
    // 两个回调都不传时这条通知是只读的（子会话预览、提示词预览），长按不弹菜单
    onEditSubAgentNotice: ((UIMessage, String) -> Unit)? = null,
    onDeleteSubAgentNotice: (() -> Unit)? = null,
    isFavorite: Boolean = false,
    onToggleFavorite: (() -> Unit)? = null,
    onTranslate: ((UIMessage, Locale) -> Unit)? = null,
    onClearTranslation: (UIMessage) -> Unit = {},
    onToolApproval: ((toolCallId: String, approved: Boolean, reason: String) -> Unit)? = null,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)? = null,
    hazeState: HazeState? = null,
    conversationId: Uuid? = null,
) {
    val message = node.messages[node.selectIndex]
    if (message.isContextCheckpoint) {
        ChatMessageContextCheckpoint(
            message = message,
            onEdit = onEdit,
            onDelete = onDelete,
            modifier = modifier,
        )
        return
    }
    if (message.isSubAgentNotice) {
        ChatMessageSubAgentNotice(
            message = message,
            modifier = modifier,
            onEdit = onEditSubAgentNotice?.let { edit -> { text: String -> edit(message, text) } },
            onDelete = onDeleteSubAgentNotice,
        )
        return
    }
    // 助手消息在第一个 token 之前也可能只有 Notice，那时要走下面的流程才有加载状态和操作栏
    if (message.role == MessageRole.USER && message.isNoticeOnly) {
        ChatMessageNotices(
            message = message,
            // 回复失败时这是最后一个节点，没有助手消息可以点重新生成
            onRetry = onRegenerate.takeIf { lastMessage && !loading },
            onDelete = onDelete,
            modifier = modifier,
        )
        return
    }
    val settings = LocalSettings.current.displaySetting
    val chatFontFamily = LocalChatFontFamily.current ?: rememberChatFontFamily(settings)
    val textStyle = LocalTextStyle.current.copy(
        fontSize = LocalTextStyle.current.fontSize * settings.fontSizeRatio,
        lineHeight = LocalTextStyle.current.lineHeight * settings.fontSizeRatio,
        fontFamily = chatFontFamily
    )
    var showActionsSheet by remember { mutableStateOf(false) }
    var showSelectCopySheet by remember { mutableStateOf(false) }
    // 重新生成要确认一次；这个状态放在菜单外面，确认框不能挂在 Popup 里
    var showRegenerateConfirm by remember { mutableStateOf(false) }
    val hapticFeedback = LocalHapticFeedback.current
    // 用户消息不再在气泡下面常驻一排操作按钮：长按气泡把菜单拉起来，原来那排按钮都收进菜单。
    // 助手消息的按钮行保持不变。
    val onUserMessageLongClick: (() -> Unit)? = if (message.role == MessageRole.USER) {
        {
            hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
            showActionsSheet = true
        }
    } else {
        null
    }
    val navController = LocalNavController.current
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    // 用户消息的长按菜单贴着气泡原地开
    val inPlaceMenu = message.role == MessageRole.USER
    val onSelectAndCopy: () -> Unit = { showSelectCopySheet = true }
    val onWebViewPreview: () -> Unit = {
        val textContent = message.parts
            .filterIsInstance<UIMessagePart.Text>()
            .joinToString("\n\n") { it.text }
            .trim()
        if (textContent.isNotBlank()) {
            val htmlContent = buildMarkdownPreviewHtml(
                context = context,
                markdown = textContent,
                colorScheme = colorScheme
            )
            val contentId = WebViewContentCache.store(context.cacheDir, htmlContent)
            navController.navigate(Screen.WebView(contentId = contentId))
        }
    }
    // 原来挂在气泡下面的那排按钮，现在作为菜单顶部的一条胶囊，两条路径共用
    val userMenuQuickActions: (@Composable () -> Unit) = {
        UserMessageMenuQuickActions(
            message = message,
            node = node,
            onRegenerateRequest = {
                // 先收菜单再问：确认框弹在 Popup 上面时，落点算「点到菜单外」，
                // 菜单会连同框一起被关掉，那一下点击也就丢了
                showActionsSheet = false
                showRegenerateConfirm = true
            },
            onUpdate = onUpdate,
        )
    }
    // 菜单作为气泡的子节点渲染，锚点就是气泡本身
    val userMessageMenu: (@Composable () -> Unit)? = if (inPlaceMenu) {
        {
            if (showActionsSheet) {
                UserMessageActionsMenu(
                    message = message,
                    model = model,
                    onEdit = onEdit,
                    onDelete = onDelete,
                    onShare = onShare,
                    onFork = onFork,
                    onSelectAndCopy = onSelectAndCopy,
                    isFavorite = isFavorite,
                    onToggleFavorite = onToggleFavorite,
                    onWebViewPreview = onWebViewPreview,
                    quickActions = userMenuQuickActions,
                    onDismissRequest = { showActionsSheet = false },
                )
            }
        }
    } else {
        null
    }
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = if (message.role == MessageRole.USER) {
            Alignment.End
        } else {
            Alignment.Start
        },
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        // 同组后续消息不再重复头像/模型名，否则气泡之间会被头像行顶开，接不到一起。
        // 想让每条消息都显示头像，把 joinedToPrevious 从这个判断里去掉即可。
        val showMessageHeader = !message.parts.isEmptyUIMessage() && !joinedToPrevious
        if (showMessageHeader) {
            Row(
                modifier = Modifier
                    .fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                ChatMessageAssistantAvatar(
                    message = message,
                    model = model,
                    assistant = assistant,
                    loading = loading,
                    modifier = Modifier.weight(1f)
                )
                ChatMessageUserAvatar(
                    message = message,
                    avatar = settings.userAvatar,
                    nickname = settings.userNickname,
                    modifier = Modifier.weight(1f)
                )
            }
        }
        val appSettings = LocalSettings.current
        val translation = message.translation
        var showTranslationPage by remember(message.id) { mutableStateOf(false) }
        var translating by remember(message.id) { mutableStateOf(false) }
        // 只有本次会话里从“无译文”变成“有译文”时才自动翻到译文页；
        // 从别的页面回来时消息本身就带着译文，应该留在原文
        var previousTranslation by remember(message.id) { mutableStateOf(translation) }
        LaunchedEffect(translation) {
            if (translation != null && translation != previousTranslation) {
                translating = false
                showTranslationPage = true
            }
            previousTranslation = translation
        }
        // 只负责查看已有译文，不靠横滑触发翻译。
        // 必须用 draggable(Horizontal)：detectDragGestures 会先吃掉触摸阈值事件，
        // 纵向滑动被它抢走后列表就滚不动了（译文消息划不动的根因）。
        var swipeX by remember(message.id) { mutableFloatStateOf(0f) }
        val triggerDistance = with(LocalDensity.current) { 96.dp.toPx() }
        val swipeModifier = if (translation == null) {
            Modifier
        } else {
            Modifier.draggable(
                orientation = Orientation.Horizontal,
                state = rememberDraggableState { delta -> swipeX += delta },
                onDragStarted = { swipeX = 0f },
                onDragStopped = {
                    if (abs(swipeX) >= triggerDistance) {
                        showTranslationPage = swipeX < 0
                    }
                },
            )
        }
        CompositionLocalProvider(
            LocalTextStyle provides textStyle,
            LocalWorkspaceId provides assistant?.primaryWorkspaceId?.toString(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(swipeModifier)
            ) {
                AnimatedContent(
                    targetState = showTranslationPage && translation != null,
                    transitionSpec = {
                        if (targetState) {
                            (slideInHorizontally { it } + fadeIn()) togetherWith
                                (slideOutHorizontally { -it } + fadeOut())
                        } else {
                            (slideInHorizontally { -it } + fadeIn()) togetherWith
                                (slideOutHorizontally { it } + fadeOut())
                        }
                    },
                    label = "messageTranslationPage",
                ) { translated ->
                    if (translated && translation != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp)
                        ) {
                            MarkdownBlock(
                                content = translation,
                                onClickCitation = {},
                            )
                        }
                    } else {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(MessageBlockGap),
                            horizontalAlignment = if (message.role == MessageRole.USER) {
                                Alignment.End
                            } else {
                                Alignment.Start
                            },
                        ) {
                            MessagePartsBlock(
                                messageKey = "${node.id}:${message.id}",
                                assistant = assistant,
                                role = message.role,
                                phase = message.replyPhase,
                                parts = message.parts,
                                annotations = message.annotations,
                                loading = loading,
                                model = model,
                                onToolApproval = onToolApproval,
                                onToolAnswer = onToolAnswer,
                                onUserMessageClick = if (message.role == MessageRole.USER) onEdit else null,
                                onUserMessageLongClick = onUserMessageLongClick,
                                userMessageMenu = userMessageMenu,
                                hazeState = hazeState,
                                joinedToPrevious = joinedToPrevious,
                                joinedToNext = joinedToNext,
                            )
                        }
                    }
                }
            }
            if (translation != null || translating) {
            Text(
                text = stringResource(
                    when {
                        translating -> R.string.chat_message_translation_translating
                        showTranslationPage -> R.string.chat_message_translation_show_original
                        else -> R.string.chat_message_translation_show_translation
                    }
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clickable {
                        when {
                            translation != null -> showTranslationPage = !showTranslationPage
                            onTranslate != null && !translating -> {
                                translating = true
                                onTranslate(
                                    message,
                                    Locale.forLanguageTag(appSettings.translateTargetLanguage),
                                )
                            }
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 2.dp),
            )
            }
        }

        val showActions = if (lastMessage) {
            !loading
        } else {
            message.parts.isEmptyUIMessage().not()
        }
        // 普通气泡里的用户消息把操作收进长按菜单，气泡下面不再挂按钮
        val showActionRow = showActions && message.role != MessageRole.USER

        val motionScheme = MaterialTheme.motionScheme
        AnimatedVisibility(
            visible = showActionRow,
            enter = slideInVertically(motionScheme.defaultSpatialSpec()) { it / 2 } +
                fadeIn(motionScheme.defaultEffectsSpec()),
            exit = slideOutVertically(motionScheme.fastSpatialSpec()) { it / 2 } +
                fadeOut(motionScheme.fastEffectsSpec())
        ) {
            Column(
                modifier = Modifier.animateContentSize()
            ) {
                ChatMessageActionButtons(
                    message = message,
                    onRegenerate = onRegenerate,
                    node = node,
                    onUpdate = onUpdate,
                    onOpenActionSheet = {
                        showActionsSheet = true
                    },
                    onTranslate = onTranslate,
                    onClearTranslation = onClearTranslation
                )
            }
        }

        // 横屏三栏时「本轮改动」收进右侧栏，消息下面不再重复挂一行
        if (!(lastMessage && LocalTurnChangesInSidePanel.current)) {
            EditedFilesList(
                parts = message.parts,
                assistant = assistant,
                conversationId = conversationId,
                isLastMessage = lastMessage,
            )
        }

        ProvideTextStyle(textStyle) {
            ChatMessageNerdLine(message = message)
        }

    }
    // 用户消息的菜单在气泡里原地弹，这里只剩助手消息的底部弹窗
    if (showActionsSheet && !inPlaceMenu) {
        ChatMessageActionsSheet(
            message = message,
            onEdit = onEdit,
            onDelete = onDelete,
            onShare = onShare,
            onFork = onFork,
            model = model,
            onSelectAndCopy = onSelectAndCopy,
            isFavorite = isFavorite,
            onToggleFavorite = onToggleFavorite,
            onWebViewPreview = onWebViewPreview,
            quickActions = if (message.role == MessageRole.USER) userMenuQuickActions else null,
            onDismissRequest = {
                showActionsSheet = false
            }
        )
    }

    RikkaConfirmDialog(
        show = showRegenerateConfirm,
        title = stringResource(R.string.regenerate),
        confirmText = stringResource(R.string.confirm),
        dismissText = stringResource(R.string.cancel),
        onConfirm = {
            showRegenerateConfirm = false
            onRegenerate()
        },
        onDismiss = { showRegenerateConfirm = false },
        text = { Text(stringResource(R.string.regenerate_confirm_message)) },
    )

    if (showSelectCopySheet) {
        ChatMessageCopySheet(
            message = message,
            hazeState = hazeState,
            onDismissRequest = {
                showSelectCopySheet = false
            }
        )
    }
}

// 最后一段正文之前的步骤整体折叠时显示的开关
@Composable
private fun EarlierStepsToggle(
    summary: StepSummary,
    phase: ReplyPhase,
    collapsed: Boolean,
    onToggle: (() -> Unit)?,
) {
    val service = summary.calling(phase, collapsed)?.let { flow ->
        key(flow) { flow.collectAsStateWithLifecycle().value }
    }
    val title = if (service != null) stringResource(R.string.steps_calling) else when (summary.title(phase)) {
        StepTitle.Answer -> stringResource(R.string.steps_answer)
        StepTitle.Approval -> stringResource(R.string.steps_approval)
        StepTitle.Tool -> if (summary.label == null) stringResource(R.string.steps_tool)
            else stringResource(R.string.steps_named, "\u2066${summary.label}\u2069")
        StepTitle.Parallel -> stringResource(R.string.steps_parallel, summary.running)
        StepTitle.Typing -> stringResource(R.string.steps_typing)
        StepTitle.Active -> stringResource(R.string.steps_active)
        StepTitle.Done -> stringResource(R.string.steps_done, summary.steps)
        StepTitle.Stopped -> stringResource(R.string.steps_stopped)
        StepTitle.Failed -> stringResource(R.string.steps_failed)
        StepTitle.History -> if (summary.steps > 0) stringResource(R.string.steps_history, summary.steps)
            else stringResource(R.string.steps_details)
    }
    val control = if (onToggle == null) Modifier else {
        val action = stringResource(if (collapsed) R.string.chat_message_expand_content else R.string.chat_message_collapse_content)
        val state = stringResource(if (collapsed) R.string.steps_closed else R.string.steps_open)
        Modifier.semantics { stateDescription = state }
            .clickable(role = Role.Button, onClickLabel = action, onClick = onToggle)
    }
    Row(
        modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).then(control)
            .heightIn(min = 48.dp).padding(vertical = 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (onToggle != null) {
            // Compose observes the system duration scale; no height transition on token changes.
            val angle by animateFloatAsState(if (collapsed) 0f else 180f, tween(140), label = "steps")
            Icon(HugeIcons.ArrowDown01, null, Modifier.size(18.dp).rotate(angle),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            text = title,
            modifier = if (service == null) Modifier.weight(1f) else Modifier,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (service != null) key(service) {
            val scale = rememberCoroutineScope().coroutineContext[androidx.compose.ui.MotionDurationScale]
            val moving = !LocalSettings.current.displaySetting.disableAnimations &&
                (scale?.scaleFactor ?: 1f) > 0f && LocalWindowInfo.current.isWindowFocused &&
                android.animation.ValueAnimator.areAnimatorsEnabled()
            // basicMarquee measures the unwrapped name and only runs when it exceeds its slot.
            Text(
                text = "\u2066$service\u2069",
                modifier = Modifier.weight(1f).then(
                    if (moving) Modifier.basicMarquee(iterations = Int.MAX_VALUE, velocity = 22.dp)
                    else Modifier
                ),
                softWrap = false,
                maxLines = 1,
                overflow = if (moving) TextOverflow.Clip else TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// 思考链折叠时默认保留的尾部步骤数
private const val COLLAPSED_VISIBLE_STEPS = 2

@Composable
private fun MessagePartsBlock(
    messageKey: String,
    phase: ReplyPhase,
    assistant: Assistant?,
    role: MessageRole,
    model: Model?,
    parts: List<UIMessagePart>,
    annotations: List<UIMessageAnnotation>,
    loading: Boolean,
    onToolApproval: ((toolCallId: String, approved: Boolean, reason: String) -> Unit)? = null,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)? = null,
    onUserMessageClick: (() -> Unit)? = null,
    onUserMessageLongClick: (() -> Unit)? = null,
    userMessageMenu: (@Composable () -> Unit)? = null,
    hazeState: HazeState? = null,
    joinedToPrevious: Boolean = false,
    joinedToNext: Boolean = false,
) {
    val context = LocalContext.current
    // 消息输出HapticFeedback
    val hapticFeedback = LocalHapticFeedback.current
    val settings = LocalSettings.current
    val partsState by rememberUpdatedState(parts)

    val handleClickCitation: (String) -> Unit = remember {
        handler@{ citationId ->
            partsState.forEach { part ->
                if (part is UIMessagePart.Tool && part.toolName == "search_web" && part.isExecuted) {
                    val outputText = part.output.filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text }
                    val items =
                        runCatching { JsonInstant.parseToJsonElement(outputText).jsonObject["items"]?.jsonArray }.getOrNull()
                            ?: return@forEach
                    items.forEach { item ->
                        val id = item.jsonObject["id"]?.jsonPrimitive?.content ?: return@forEach
                        val url = item.jsonObject["url"]?.jsonPrimitive?.content ?: return@forEach
                        if (citationId == id) {
                            context.openUrl(url)
                            return@handler
                        }
                    }
                }
            }
        }
    }
    // 生成时的触感按「新起一行」触发：不设时间窗，也不跟着每个 chunk 抖一次
    LaunchedEffect(loading, settings.displaySetting.enableMessageGenerationHapticEffect) {
        if (!loading || !settings.displaySetting.enableMessageGenerationHapticEffect) return@LaunchedEffect
        fun lineCount(parts: List<UIMessagePart>): Int = parts.sumOf { part ->
            (part as? UIMessagePart.Text)?.text?.count { it == '\n' } ?: 0
        }
        var lastLines = lineCount(partsState)
        snapshotFlow { lineCount(partsState) }.collect { lines ->
            if (lines > lastLines) {
                hapticFeedback.performHapticFeedback(HapticFeedbackType.KeyboardTap)
            }
            lastLines = lines
        }
    }

    // 用户消息里的图片/文件统一收进气泡里的矩形卡片，文本再长也不会把它们挤没
    if (role == MessageRole.USER) {
        UserMessageContent(
            parts = parts,
            assistant = assistant,
            onClick = onUserMessageClick,
            onLongClick = onUserMessageLongClick,
            menu = userMessageMenu,
            onClickCitation = handleClickCitation,
            hazeState = hazeState,
            joinedToPrevious = joinedToPrevious,
            joinedToNext = joinedToNext,
        )
        return
    }

    // Cache the stable prefix including approval checks and chart parsing. Never key expansion by tokens.
    val body = (parts.lastOrNull() as? UIMessagePart.Text)?.takeIf { it.text.isNotBlank() }
    val prefix = if (body == null) parts else parts.subList(0, parts.lastIndex)
    val blocks = remember(prefix) { prefix.groupMessageParts() }
    val summary = remember(blocks) { blocks.stepSummary() }
    val hidden = remember(blocks, body != null, role) {
        when {
            role != MessageRole.ASSISTANT || summary.pending -> 0
            body != null || blocks.none { it is MessagePartBlock.ContentBlock } -> blocks.size
            else -> blocks.indexOfLast { it is MessagePartBlock.ContentBlock &&
                (it.part as? UIMessagePart.Text)?.text?.isNotBlank() == true }.coerceAtLeast(0)
        }
    }
    var expanded by rememberSaveable(messageKey) { mutableStateOf(false) }
    if (role == MessageRole.ASSISTANT && (hidden > 0 || summary.pending || summary.steps > 0)) {
        EarlierStepsToggle(summary, phase, !expanded, if (hidden > 0) ({ expanded = !expanded }) else null)
    }
    val start = if (expanded) 0 else hidden
    val end = blocks.size + if (body == null) 0 else 1
    for (index in start until end) {
        val block = if (index < blocks.size) blocks[index]
            else MessagePartBlock.ContentBlock(checkNotNull(body), parts.lastIndex)
        when (block) {
            is MessagePartBlock.ThinkingBlock -> {
                if (block.steps.isNotEmpty()) {
                    // 等待审批的工具不能折叠起来，否则用户看不到审批按钮，这一轮会一直卡在等待审批
                    val firstPendingIndex = remember(block.steps) {
                        block.steps.indexOfFirst { it is ThinkingStep.ToolStep && it.tool.isPending }
                    }
                    val collapsedVisibleCount = if (expanded && index < hidden) {
                        block.steps.size
                    } else if (firstPendingIndex == -1) {
                        COLLAPSED_VISIBLE_STEPS
                    } else {
                        maxOf(COLLAPSED_VISIBLE_STEPS, block.steps.size - firstPendingIndex)
                    }
                    val chainEffect = settings.displaySetting.effectiveBackgroundEffect
                    val chainShape = adaptiveShape(20.dp)
                    val chainBaseColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    // 有源时着色交给 chatInputHaze；没有源时自己留一层半透明底，避免整块透明
                    val chainHasEffect = chainEffect != BackgroundEffectType.OFF && hazeState != null
                    ChainOfThought(
                        modifier = Modifier
                            .then(if (loading) Modifier else Modifier.animateContentSize())
                            .then(
                                if (chainHasEffect) {
                                    Modifier
                                        .clip(chainShape)
                                        .chatInputHaze(
                                            hazeState = hazeState,
                                            displaySetting = settings.displaySetting,
                                            containerColor = chainBaseColor,
                                            shape = chainShape,
                                        )
                                } else {
                                    Modifier
                                }
                            ),
                        steps = block.steps,
                        collapsedVisibleCount = collapsedVisibleCount,
                        border = if (chainEffect == BackgroundEffectType.BLUR) {
                            BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        } else {
                            null
                        },
                        cardColors = CardDefaults.cardColors(
                            containerColor = if (chainHasEffect) {
                                Color.Transparent
                            } else {
                                chainBaseColor.copy(
                                    alpha = if (chainEffect == BackgroundEffectType.OFF) {
                                        settings.displaySetting.bubbleOpacity
                                    } else {
                                        settings.displaySetting.effectSurfaceAlpha
                                    },
                                )
                            },
                        ),
                    ) { step ->
                        when (step) {
                            is ThinkingStep.ReasoningStep -> {
                                key(step.reasoning.createdAt) {
                                    ChatMessageReasoningStep(
                                        reasoning = step.reasoning,
                                        model = model,
                                        assistant = assistant,
                                    )
                                }
                            }

                            is ThinkingStep.ToolStep -> {
                                key(step.tool.toolCallId.ifBlank { step.hashCode().toString() }) {
                                    ChatMessageToolStep(
                                        messageKey = messageKey,
                                        tool = step.tool,
                                        loading = (phase == ReplyPhase.Active || phase == ReplyPhase.Parallel) &&
                                            step.tool.isExecutingStep(),
                                        assistant = assistant,
                                        onToolApproval = onToolApproval,
                                        onToolAnswer = onToolAnswer,
                                    )
                                }
                            }

                            is ThinkingStep.ServerToolStep -> {
                                key(step.tool.toolCallId.ifBlank { step.hashCode().toString() }) {
                                    ChatMessageServerToolStep(tool = step.tool, live = phase == ReplyPhase.Active)
                                }
                            }

                            is ThinkingStep.NoticeStep -> ChatMessageNoticeStep(notice = step.notice)
                        }
                    }
                }
            }

            is MessagePartBlock.ChartBlock -> key(block.index) {
                val spec = remember(block.tool.input) { ChartSpec.fromJson(block.tool.inputAsJson()) }
                spec?.let { ChartCard(spec = it) }
            }

            is MessagePartBlock.ContentBlock -> key(block.index) {
                when (val part = block.part) {
                    is UIMessagePart.Text -> {
                        // 只有正在生成的最后一段文字可能停在没写完的语法上
                        val streamingText = loading && block.index == parts.lastIndex
                        // 正则替换只取决于正文和助手配置：本帧没有变化的旧消息不必再扫一遍全文
                        val renderedText = remember(part.text, assistant?.regexes) {
                            part.text.replaceRegexes(assistant, AssistantAffectScope.ASSISTANT, visual = true)
                        }
                        if (remember(renderedText) { needsTextReader(renderedText) }) {
                            LargeTextCard(renderedText, part.text, streamingText)
                        } else {
                            SelectableContent {
                                if (settings.displaySetting.showAssistantBubble) {
                                    ChatMessageBubble(
                                        role = role,
                                        color = LocalUiSlots.current.aiBubble.copy(alpha = settings.displaySetting.bubbleOpacity),
                                        hazeState = hazeState,
                                        joinedToPrevious = joinedToPrevious,
                                        joinedToNext = joinedToNext,
                                        modifier = if (streamingText) Modifier else Modifier.animateContentSize(),
                                    ) {
                                        MarkdownBlock(
                                            content = renderedText,
                                            streaming = streamingText,
                                            onClickCitation = handleClickCitation,
                                        )
                                    }
                                } else {
                                    MarkdownBlock(
                                        content = renderedText,
                                        streaming = streamingText,
                                        onClickCitation = handleClickCitation,
                                        modifier = if (streamingText) {
                                            Modifier
                                        } else {
                                            Modifier.animateContentSize()
                                        }
                                    )
                                }
                            }
                        }
                    }

                    is UIMessagePart.Video -> {
                        ChatMessageMediaTile(
                            icon = HugeIcons.Video01,
                            onClick = { context.openLocalFile(part.url) },
                        )
                    }

                    is UIMessagePart.Audio -> {
                        ChatMessageMediaTile(
                            icon = HugeIcons.MusicNote03,
                            onClick = { context.openLocalFile(part.url) },
                        )
                    }

                    is UIMessagePart.Image -> {
                        val isImageLoading =
                            part.url.isBlank() || part.url.matches(Regex("^data:image/[^;]*;base64,\\s*$"))
                        if (isImageLoading) {
                            Box(
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(MaterialTheme.shapes.large)
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .shimmer(isLoading = true)
                            )
                        } else {
                            ZoomableAsyncImage(
                                model = part.url,
                                contentDescription = null,
                                modifier = Modifier
                                    .clip(MaterialTheme.shapes.large)
                                    .height(72.dp)
                            )
                        }
                    }

                    is UIMessagePart.Document -> {
                        ChatMessageFileChip(
                            text = part.fileName,
                            onClick = { context.openLocalFile(part.url) },
                            icon = {
                                when (part.mime) {
                                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> {
                                        Icon(
                                            painter = painterResource(R.drawable.docx),
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }

                                    "application/pdf" -> {
                                        Icon(
                                            painter = painterResource(R.drawable.pdf),
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }

                                    else -> {
                                        Icon(
                                            imageVector = HugeIcons.File02,
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            },
                        )
                    }

                    else -> {
                        // Skip unknown part types (e.g., deprecated ToolCall, ToolResult, Search)
                    }
                }
            }
        }
    }

    // Annotations (always rendered at the end)
    if (annotations.isNotEmpty()) {
        ChatMessageCitations(annotations = annotations)
    }
}

private const val USER_MESSAGE_COLLAPSED_LINES = 3

@Composable
private fun CollapsibleUserMessageText(
    text: String,
    assistant: Assistant?,
    onClickCitation: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val displayText = remember(text, assistant?.regexes) {
        text.replaceRegexes(assistant, AssistantAffectScope.USER, visual = true)
    }
    if (remember(displayText) { needsTextReader(displayText) }) {
        LargeTextCard(displayText, text, false)
        return
    }
    val explicitLineCount = remember(text) { text.trimEnd().lineSequence().count() }
    var expanded by remember(text) { mutableStateOf(false) }
    var measuredOverflow by remember(text) { mutableStateOf(false) }
    val lineHeight = LocalTextStyle.current.lineHeight.toDp()
    val collapsedHeight = (if (lineHeight.value > 0f) lineHeight else 20.dp) *
        USER_MESSAGE_COLLAPSED_LINES.toFloat()
    val collapsedHeightPx = with(LocalDensity.current) { collapsedHeight.toPx() }
    val collapsible = explicitLineCount > USER_MESSAGE_COLLAPSED_LINES || measuredOverflow
    val clipped = collapsible && !expanded

    Column(modifier = modifier) {
        Box(
            modifier = Modifier
                .then(
                    if (clipped) {
                        Modifier
                            .heightIn(max = collapsedHeight)
                            .clipToBounds()
                    } else {
                        Modifier
                    }
                )
                .onSizeChanged { size ->
                    if (!measuredOverflow && size.height > collapsedHeightPx) {
                        measuredOverflow = true
                    }
                }
        ) {
            MarkdownBlock(
                content = displayText,
                onClickCitation = onClickCitation,
            )
        }
        if (collapsible) {
            Text(
                text = stringResource(
                    if (expanded) {
                        R.string.chat_message_collapse_content
                    } else {
                        R.string.chat_message_expand_content
                    }
                ),
                style = MaterialTheme.typography.labelSmall,
                color = LocalContentColor.current.copy(alpha = 0.7f),
                modifier = Modifier
                    .align(Alignment.End)
                    .clip(MaterialTheme.shapes.small)
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
    }
}

// Conservative experiment budget in physical pixels, not a device capability claim.
internal fun bubbleLayerFits(width: Int, height: Int): Boolean =
    width in 1..4096 && height in 1..4096 && width.toLong() * height <= 4_194_304L

// A measured lazy item can be taller than any packed finite Constraints value.
internal fun bubbleDecorationConstraints(width: Int, height: Int): Constraints? =
    if (bubbleLayerFits(width, height)) Constraints.fixed(width, height) else null

private val BubbleCorner = 24.dp
private val BubbleTailCorner = 6.dp
private val BubblePressedCorner = 12.dp

// 同组相邻气泡接缝处的圆角：上一条的下圆角与下一条的上圆角都收成这个值，两条气泡看着是连着的
private val BubbleJoinedCorner = 8.dp

/**
 * 消息气泡：大圆角，靠头像一侧的顶角收紧；可点击时按下其余圆角也跟着收紧。
 * 与同组相邻气泡相接的那条边统一收成 [BubbleJoinedCorner]，看上去是一条连线。
 */
@Composable
private fun ChatMessageBubble(
    role: MessageRole,
    color: Color,
    hazeState: HazeState? = null,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    popup: (@Composable () -> Unit)? = null,
    joinedToPrevious: Boolean = false,
    joinedToNext: Boolean = false,
    content: @Composable () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressProgress by animatePressProgress(interactionSource)
    val fullWidth = LocalFullWidthComponents.current
    val radius = adaptiveCornerRadius(LocalSettings.current.displaySetting.uiCornerRadius.dp)
    val corner = lerp(radius, minOf(radius, BubblePressedCorner), pressProgress)
    val tail = minOf(BubbleTailCorner, radius * 0.25f)
    // 接缝那一侧不能再留小尾巴，否则两条气泡之间会露一个豁口
    val join = minOf(BubbleJoinedCorner, corner)
    val shape = if (role == MessageRole.USER) {
        RoundedCornerShape(
            topStart = if (joinedToPrevious) join else corner,
            topEnd = if (joinedToPrevious) join else tail,
            bottomEnd = if (joinedToNext) join else corner,
            bottomStart = if (joinedToNext) join else corner,
        )
    } else {
        RoundedCornerShape(
            topStart = if (joinedToPrevious) join else tail,
            topEnd = if (joinedToPrevious) join else corner,
            bottomEnd = if (joinedToNext) join else corner,
            bottomStart = if (joinedToNext) join else corner,
        )
    }
    val displaySetting = LocalSettings.current.displaySetting
    val effect = displaySetting.effectiveBackgroundEffect
    val useEffect = hazeState != null && effect != BackgroundEffectType.OFF
    val hazeModifier = if (useEffect && hazeState != null) {
        Modifier.chatInputHaze(
            hazeState = hazeState,
            displaySetting = displaySetting,
            containerColor = color,
            shape = shape,
        )
    } else {
        Modifier
    }
    val contentColor = contentColorFor(color)
    Layout(
        modifier = modifier
            // 全宽模式下气泡不再按内容收缩，左右边缘对齐父容器
            .then(if (fullWidth) Modifier.fillMaxWidth() else Modifier)
            // Clip pixels only. Never clip the input subtree to the blur layer.
            .clipDrawing(shape)
            .drawBehind {
                if (!useEffect || !bubbleLayerFits(size.width.toInt(), size.height.toInt())) {
                    drawRect(color)
                }
            }
            .then(
                // 长按（用户消息的操作菜单）和点击（编辑）共用同一个交互源，
                // 按下时圆角收缩的反馈对两种手势都在
                if (onClick != null || onLongClick != null) {
                    Modifier.combinedClickable(
                        interactionSource = interactionSource,
                        indication = ripple(),
                        onLongClickLabel = onLongClickLabel,
                        onLongClick = onLongClick,
                        onClick = { onClick?.invoke() },
                    )
                } else {
                    Modifier
                },
            ),
        content = {
            Box {
                Box(Modifier.padding(10.dp)) {
                    CompositionLocalProvider(LocalContentColor provides contentColor) { content() }
                }
                popup?.invoke()
            }
            if (useEffect) {
                Box(
                    modifier = hazeModifier.then(
                        if (effect == BackgroundEffectType.BLUR) Modifier.border(
                            width = 1.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                            shape = shape,
                        ) else Modifier,
                    ),
                ) {}
            }
        },
    ) { children, constraints ->
        val body = children.first().measure(constraints)
        // Do not ask Box to match a potentially million-pixel message. Check the budget
        // BEFORE packing the decoration constraints, including in the lookahead pass.
        val background = children.getOrNull(1)?.let { layer ->
            bubbleDecorationConstraints(body.width, body.height)?.let { layer.measure(it) }
        }
        layout(body.width, body.height) {
            background?.place(0, 0)
            body.place(0, 0)
        }
    }
}

/**
 * 只裁剪绘制内容，不像 [clip] 那样把形状设成图层轮廓。
 *
 * 四个角半径不同时图层轮廓是 Path，Compose 判断触摸点是否落在轮廓内时用 Path 求交，
 * 坐标超过 8192px 后 float 精度不够，求交结果为空，长消息下半部分（例如展开的长代码块）就收不到触摸了。
 */
private fun Modifier.clipDrawing(shape: Shape): Modifier = drawWithCache {
    val path = Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@drawWithCache)) }
    onDrawWithContent {
        clipPath(path) { this@onDrawWithContent.drawContent() }
    }
}

@Composable
private fun ChatMessageCitations(annotations: List<UIMessageAnnotation>) {
    var expand by remember { mutableStateOf(false) }
    val urls = remember(annotations) {
        annotations.map { annotation ->
            when (annotation) {
                is UIMessageAnnotation.UrlCitation -> annotation.url
            }
        }
    }
    Column(
        modifier = Modifier.animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec()),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ChatMessageFileChip(
            text = stringResource(R.string.citations_count, annotations.size),
            onClick = { expand = !expand },
            color = LocalUiSlots.current.aiBubble,
            icon = { FaviconRow(urls = urls, size = 18.dp) },
        )
        if (expand) {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                ProvideTextStyle(
                    MaterialTheme.typography.labelMedium.copy(
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        annotations.fastForEachIndexed { index, annotation ->
                            when (annotation) {
                                is UIMessageAnnotation.UrlCitation -> {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Favicon(annotation.url, modifier = Modifier.size(20.dp))
                                        Text(
                                            text = buildAnnotatedString {
                                                append("${index + 1}. ")
                                                withLink(LinkAnnotation.Url(annotation.url)) {
                                                    append(annotation.title.urlDecode())
                                                }
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 用户消息：附件和文本放在同一个气泡里，附件用和输入框预览一样的矩形卡片。
 * 超过三个时只画前三个，第三个后面标出还剩几个。
 */
@Composable
private fun UserMessageContent(
    parts: List<UIMessagePart>,
    assistant: Assistant?,
    onClick: (() -> Unit)?,
    onLongClick: (() -> Unit)?,
    menu: (@Composable () -> Unit)?,
    onClickCitation: (String) -> Unit,
    hazeState: HazeState?,
    joinedToPrevious: Boolean = false,
    joinedToNext: Boolean = false,
) {
    val settings = LocalSettings.current.displaySetting
    val attachments = remember(parts) {
        parts.filter {
            it is UIMessagePart.Image ||
                it is UIMessagePart.Document ||
                it is UIMessagePart.Video ||
                it is UIMessagePart.Audio
        }
    }
    val texts = remember(parts) {
        parts.filterIsInstance<UIMessagePart.Text>().filter { it.text.isNotBlank() }
    }
    if (attachments.isEmpty() && texts.isEmpty()) return

    ChatMessageBubble(
        role = MessageRole.USER,
        color = LocalUiSlots.current.userBubble.copy(alpha = settings.bubbleOpacity),
        hazeState = hazeState,
        joinedToPrevious = joinedToPrevious,
        joinedToNext = joinedToNext,
        onClick = { onClick?.invoke() },
        onLongClick = onLongClick,
        onLongClickLabel = stringResource(R.string.chat_message_long_press_actions),
        popup = menu,
        modifier = Modifier
            .padding(start = adaptiveHorizontalPaddingValue(24.dp))
            .animateContentSize(),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (attachments.isNotEmpty()) {
                // 卡片自带点击，会先把 down 事件消费掉，气泡外层就收不到长按了；
                // 长按一并挂在卡片上，点图片消息也能拉出菜单
                UserAttachmentTiles(attachments = attachments, onLongClick = onLongClick)
            }
            texts.forEach { text ->
                CollapsibleUserMessageText(
                    text = text.text,
                    assistant = assistant,
                    onClickCitation = onClickCitation,
                )
            }
        }
    }
}

@Composable
private fun UserAttachmentTiles(
    attachments: List<UIMessagePart>,
    onLongClick: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val visible = attachments.take(3)
    val hiddenCount = (attachments.size - visible.size).coerceAtLeast(0)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        visible.forEachIndexed { index, part ->
            val more = if (index == visible.lastIndex) hiddenCount else 0
            UserAttachmentTile(
                part = part,
                moreCount = more,
                onClick = {
                    val url = when (part) {
                        is UIMessagePart.Image -> part.url
                        is UIMessagePart.Document -> part.url
                        is UIMessagePart.Video -> part.url
                        is UIMessagePart.Audio -> part.url
                        else -> null
                    }
                    if (!url.isNullOrBlank()) context.openLocalFile(url)
                },
                onLongClick = onLongClick,
            )
        }
    }
}

@Composable
private fun UserAttachmentTile(
    part: UIMessagePart,
    moreCount: Int,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val partUrl = when (part) {
        is UIMessagePart.Image -> part.url
        is UIMessagePart.Document -> part.url
        is UIMessagePart.Video -> part.url
        is UIMessagePart.Audio -> part.url
        else -> ""
    }
    val title = when (part) {
        is UIMessagePart.Document -> part.fileName.ifBlank { partUrl.substringAfterLast('/') }
        else -> partUrl.substringAfterLast('/').ifBlank {
            when (part) {
                is UIMessagePart.Image -> "image"
                is UIMessagePart.Video -> "video"
                is UIMessagePart.Audio -> "audio"
                else -> "file"
            }
        }
    }
    Surface(
        // 用带 onClick 的 Surface 时它自带 48dp 最小触控尺寸，换成分开挂手势后要自己补回来
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .combinedClickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onLongClick = onLongClick,
                onClick = onClick,
            ),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
    ) {
        Row(
            modifier = Modifier
                .height(44.dp)
                .padding(start = 8.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                when (part) {
                    is UIMessagePart.Image -> AsyncImage(
                        model = part.url,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )

                    is UIMessagePart.Video -> Icon(HugeIcons.Video01, null, Modifier.size(18.dp))
                    is UIMessagePart.Audio -> Icon(HugeIcons.MusicNote03, null, Modifier.size(18.dp))
                    else -> Icon(HugeIcons.Files02, null, Modifier.size(18.dp))
                }
                if (moreCount > 0) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.55f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "+$moreCount",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.SansSerif,
                            ),
                            color = Color.White,
                        )
                    }
                }
            }
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 180.dp),
            )
        }
    }
}
