package me.rerere.rikkahub.ui.hooks

import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.SharedTransitionDefaults
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateDp
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import me.rerere.rikkahub.data.datastore.AnimationSpeed
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.ui.context.LocalSharedTransitionScope
import me.rerere.rikkahub.ui.pages.mediacreation.mediaCreationHeroKey
import me.rerere.rikkahub.ui.theme.LocalAnimationSpeed
import me.rerere.rikkahub.ui.theme.rememberSpatialSpec
import me.rerere.rikkahub.ui.theme.adaptiveCornerRadius

/** 源条目侧的圆角。页面到位后收到 0，退场时再长回这个值。 */
val HeroSourceCorner = 20.dp

/** 抽屉底部头像 → 设置页顶部头像，同一张图飞过去。 */
const val DrawerSettingsAvatarKey = "drawer_settings_avatar"

/**
 * 抽屉 ↔ 设置页头像的飞行曲线，故意做得很硬。
 *
 * 转场里那个跟着飞的层是按时间插值的，它每帧只把「目标当前坐标」当终点，不会硬贴上去。
 * 返回设置页时如果用户顺手把抽屉滑回去，目标会快速移出屏幕，默认那条软弹簧追不上，
 * 看起来就是头像落在后面。stiffness 拉高、damping 拉满，基本贴着目标走。
 */
@Composable
fun rememberDrawerAvatarBoundsTransform(): BoundsTransform {
    val motionScheme = MaterialTheme.motionScheme
    val speed = LocalAnimationSpeed.current
    return remember(motionScheme, speed) {
        // 显式标一层 BoundsTransform：remember 的返回值推断不出 lambda 的参数类型，
        // 直接写在 remember 里会报 Cannot infer type for implicit value parameter 'it'
        val transform: BoundsTransform = { _, _ ->
            when (speed) {
                // SYSTEM 走 motionScheme：关掉动效时它已经是 snap，这条自动跟着关
                AnimationSpeed.SYSTEM -> motionScheme.defaultSpatialSpec()
                AnimationSpeed.FAST -> spring<Rect>(dampingRatio = 1f, stiffness = 1800f)
                AnimationSpeed.GENTLE -> spring<Rect>(dampingRatio = 1f, stiffness = 700f)
            }
        }
        transform
    }
}

@Composable
fun Modifier.heroAnimation(
    key: Any,
    boundsTransform: BoundsTransform = SharedTransitionDefaults.BoundsTransform,
): Modifier {
    val sharedTransitionScope = LocalSharedTransitionScope.current
    val animatedVisibilityScope = LocalNavAnimatedContentScope.current
    return with(sharedTransitionScope) {
        this@heroAnimation.sharedElement(
            sharedContentState = rememberSharedContentState(key),
            animatedVisibilityScope = animatedVisibilityScope,
            boundsTransform = boundsTransform,
        )
    }
}

/**
 * 容器变换：同一个 key 的两个容器（比如列表项和它打开的整页）在页面切换时互相展开、收回，内容交叉淡入淡出。
 * 两边都按宽度缩放、顶部对齐，不会在动画的每一帧重新测量整页。
 */
@Composable
fun Modifier.heroContainer(
    key: Any,
    shape: Shape,
): Modifier {
    val sharedTransitionScope = LocalSharedTransitionScope.current
    val animatedVisibilityScope = LocalNavAnimatedContentScope.current
    return with(sharedTransitionScope) {
        this@heroContainer.sharedBounds(
            sharedContentState = rememberSharedContentState(key),
            animatedVisibilityScope = animatedVisibilityScope,
            resizeMode = SharedTransitionScope.ResizeMode.scaleToBounds(ContentScale.FillWidth, Alignment.TopCenter),
            clipInOverlayDuringTransition = OverlayClip(shape),
        )
    }
}

/**
 * 目标页面侧的容器变换：把整页包进去，它就从源条目（同一个 [heroKey]）展开，返回时收回条目里。
 *
 * 圆角跟着进出场做：进场时从源条目的圆角收到直角，退场时再长回去，和 [heroSource] 那一侧对上。
 * 页面自己不再播平移/景深，转场只留淡入淡出（见 RouteActivity 的 transitionSpec）。
 */
@Composable
fun HeroPage(
    heroKey: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    // 全宽组件模式下条目是直角，页面起始形状得跟着它，否则展开的第一帧会对不上
    val sourceCorner = adaptiveCornerRadius(HeroSourceCorner)
    // 圆角也用同一档速度，关掉动效时它是 snap，不会留一段 300ms 的收角
    val cornerSpec = rememberSpatialSpec<Dp>()
    val corner by LocalNavAnimatedContentScope.current.transition.animateDp(
        transitionSpec = { cornerSpec },
        label = "heroPageCorner",
    ) { state ->
        if (state == EnterExitState.Visible) 0.dp else sourceCorner
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            // 弹簧会过冲，负半径会让 RoundedCornerShape 直接抛异常
            .heroContainer(heroKey, RoundedCornerShape(corner.coerceAtLeast(0.dp))),
    ) {
        content()
    }
}

/** 源条目侧：和 [HeroPage] 成对使用，shape 要和条目自身的圆角一致。 */
@Composable
fun Modifier.heroSource(
    screen: Screen,
    shape: Shape? = null,
): Modifier = heroContainer(
    screen.heroKey(),
    shape ?: RoundedCornerShape(adaptiveCornerRadius(HeroSourceCorner)),
)

/**
 * 这个页面是不是由某个条目展开进来的。
 *
 * true 的走容器变换（转场只留淡入淡出，位移由 sharedBounds 演）；
 * false 的没有源条目，转场改成从下方滑入 / 向下滑出，比纯淡出更有方向感。
 *
 * 加新的 heroSource 入口时记得在这里补一条：漏了会和容器变换叠在一起，两层位移打架。
 */
fun Screen.usesHeroTransition(): Boolean = when (this) {
    is Screen.AssistantDetail, is Screen.AssistantBasic, is Screen.AssistantPrompt,
    is Screen.AssistantInjections, is Screen.AssistantMemory, is Screen.AssistantMcp,
    is Screen.AssistantLocalTool, is Screen.AssistantHeartbeat, is Screen.AssistantRequest,
    is Screen.MemoryFile, is Screen.SkillDetail, is Screen.WorkspaceDetail,
    -> true

    Screen.SettingPreferences, Screen.Assistant, Screen.Extensions,
    Screen.SettingModels, Screen.SettingProvider, Screen.SettingSearch, Screen.SettingSpeech,
    Screen.SettingMedia, Screen.SettingMcp, Screen.SettingWeb, Screen.Backup,
    Screen.SettingFiles, Screen.SettingAbout, Screen.SettingDonate, Screen.Log,
    Screen.SettingTheme, Screen.SettingPalette,
    -> true

    is Screen.SettingProviderDetail, is Screen.SettingMcpDetail,
    is Screen.SettingMediaProviderDetail, is Screen.SettingSearchDetail,
    -> true

    // 只有从模型卡片进来（带 modelId）才有源条目；「+」新建那一路没有，走滑入
    is Screen.ModelEditor -> modelId != null

    Screen.QuickMessages, Screen.Prompts, Screen.Skills, Screen.Workspaces,
    -> true

    // 会话列表自己的容器变换挂在页面内部（SessionItem -> MediaCreationPage）
    is Screen.MediaCreation -> true

    else -> false
}

/**
 * 每个 Screen 一个稳定 key：源条目和目标页面各算一次，两边必须完全一致。
 *
 * 新增 Screen 时这里会编译不过，正好逼着补一条——key 撞车会让两个页面的容器变换互相串台。
 */
fun Screen.heroKey(): String = when (this) {
    is Screen.Chat -> "hero_chat_$id"
    is Screen.ShareHandler -> "hero_share_handler"
    Screen.History -> "hero_history"
    Screen.Favorite -> "hero_favorite"
    Screen.Assistant -> "hero_assistant"
    is Screen.AssistantDetail -> "hero_assistant_detail_$id"
    is Screen.AssistantBasic -> "hero_assistant_basic_$id"
    is Screen.AssistantPrompt -> "hero_assistant_prompt_$id"
    is Screen.AssistantMemory -> "hero_assistant_memory_$id"
    is Screen.MemoryFile -> "hero_memory_file_${memoryId}_${path.orEmpty()}"
    is Screen.AssistantRequest -> "hero_assistant_request_$id"
    is Screen.AssistantHeartbeat -> "hero_assistant_heartbeat_$id"
    is Screen.AssistantMcp -> "hero_assistant_mcp_$id"
    is Screen.AssistantLocalTool -> "hero_assistant_local_tool_$id"
    is Screen.AssistantInjections -> "hero_assistant_injections_$id"
    Screen.Translator -> "hero_translator"
    Screen.Setting -> "hero_setting"
    Screen.Backup -> "hero_backup"
    Screen.ImageGen -> "hero_image_gen"
    Screen.MediaCreationSessions -> "hero_media_creation_sessions"
    // 会话列表那侧用的就是 mediaCreationHeroKey，这里保持一致，免得同一对元素两个 key
    is Screen.MediaCreation -> mediaCreationHeroKey(id)
    is Screen.WebView -> "hero_webview_${contentId}_$url"
    Screen.SettingTheme -> "hero_setting_theme"
    Screen.SettingPalette -> "hero_setting_palette"
    Screen.SettingPreferences -> "hero_setting_preferences"
    Screen.SettingPreferencesTheme -> "hero_setting_preferences_theme"
    Screen.SettingPreferencesNotification -> "hero_setting_preferences_notification"
    Screen.SettingPreferencesGeneral -> "hero_setting_preferences_general"
    Screen.SettingPreferencesUI -> "hero_setting_preferences_ui"
    Screen.SettingTaskRipple -> "hero_setting_task_ripple"
    Screen.SettingPreferencesNetwork -> "hero_setting_preferences_network"
    Screen.SettingProvider -> "hero_setting_provider"
    is Screen.SettingProviderDetail -> "hero_setting_provider_detail_$providerId"
    Screen.SettingModels -> "hero_setting_models"
    is Screen.ModelEditor -> "hero_model_editor_${providerId}_${modelId.orEmpty()}"
    Screen.SettingAbout -> "hero_setting_about"
    Screen.SettingSearch -> "hero_setting_search"
    is Screen.SettingSearchDetail -> "hero_setting_search_detail_$serviceId"
    Screen.SettingSpeech -> "hero_setting_speech"
    Screen.SettingMedia -> "hero_setting_media"
    is Screen.SettingMediaProviderDetail -> "hero_setting_media_provider_detail_$providerId"
    Screen.SettingMcp -> "hero_setting_mcp"
    is Screen.SettingMcpDetail -> "hero_setting_mcp_detail_$serverId"
    Screen.SettingDonate -> "hero_setting_donate"
    Screen.SettingFiles -> "hero_setting_files"
    Screen.SettingWeb -> "hero_setting_web"
    Screen.Debug -> "hero_debug"
    Screen.Log -> "hero_log"
    Screen.Extensions -> "hero_extensions"
    Screen.QuickMessages -> "hero_quick_messages"
    Screen.Prompts -> "hero_prompts"
    Screen.Skills -> "hero_skills"
    Screen.Workspaces -> "hero_workspaces"
    is Screen.WorkspaceDetail -> "hero_workspace_detail_$id"
    is Screen.WorkspaceTerminal -> "hero_workspace_terminal_$id"
    is Screen.WorkspaceSshEditor -> "hero_workspace_ssh_editor_${id.orEmpty()}"
    is Screen.WorkspaceFileEditor -> "hero_workspace_file_editor_${id}_${area}_$path"
    is Screen.SkillDetail -> "hero_skill_detail_$skillName"
    Screen.MessageSearch -> "hero_message_search"
    Screen.Stats -> "hero_stats"
}
