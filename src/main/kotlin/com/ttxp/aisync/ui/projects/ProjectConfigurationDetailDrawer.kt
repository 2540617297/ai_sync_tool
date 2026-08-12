package com.ttxp.aisync.ui.projects

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ttxp.aisync.domain.DiscoveredArtifact
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.EffectiveArtifactGroup
import com.ttxp.aisync.domain.EffectiveArtifactRelation
import com.ttxp.aisync.domain.EffectiveArtifactState
import com.ttxp.aisync.domain.RegisteredProject
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserConfigurationArtifact
import com.ttxp.aisync.domain.UserConfigurationArtifactGroup
import com.ttxp.aisync.ui.components.sha256DisplayColor
import java.awt.Cursor
import java.util.Locale

/** 项目配置抽屉初始宽度，为两级路径、Hash 和识别依据保留足够阅读空间。 */
internal val ProjectConfigurationDrawerDefaultWidth: Dp = 520.dp

/** 首次打开抽屉占页面约四分之三高度，同时保留左上方项目上下文。 */
private const val ProjectConfigurationDrawerDefaultHeightFraction = 0.74f

/** 最小宽度保证标题、状态和底部操作不会互相挤压。 */
private val ProjectConfigurationDrawerMinimumWidth: Dp = 360.dp

/** 最大宽度避免抽屉完全覆盖左侧环境与项目树。 */
private val ProjectConfigurationDrawerMaximumWidth: Dp = 860.dp

/** 最小高度保证标题、一个来源卡片和底部操作仍可使用。 */
private val ProjectConfigurationDrawerMinimumHeight: Dp = 340.dp

/** 左边缘水平拖动命中区；视觉边框保持 1dp。 */
private val ProjectConfigurationDrawerHorizontalHandleWidth: Dp = 10.dp

/** 上边缘垂直拖动命中区；抽屉底边保持固定。 */
private val ProjectConfigurationDrawerVerticalHandleHeight: Dp = 10.dp

/** 左上角双轴缩放命中区。 */
private val ProjectConfigurationDrawerCornerHandleSize: Dp = 16.dp

/** 抽屉与来源卡片的统一边框色。 */
private val ProjectConfigurationDrawerBorder = Color(0xFFDDE3EC)

/**
 * 项目页统一配置详情抽屉的选择目标。
 *
 * 用户环境列表已经把同名 Skill/MCP 聚合为 [UserArtifact]；项目全部配置表使用
 * [EffectiveGroup]。两者共用同一抽屉，同时保留逐工具关系和全部物理来源供用户核对。
 */
internal sealed interface ProjectConfigurationDrawerTarget {
    /** 用户环境中的一个逻辑 Skill、MCP 或独立 Rule，包含全部用户级物理来源。 */
    data class UserArtifact(val group: UserConfigurationArtifactGroup) : ProjectConfigurationDrawerTarget

    /** 当前项目上下文中的逻辑配置汇总，内部保留全部逐工具生效关系。 */
    data class EffectiveGroup(val group: EffectiveArtifactGroup) : ProjectConfigurationDrawerTarget
}

/**
 * 从页面右下角覆盖展示统一配置详情。
 *
 * 抽屉恢复旧项目制品详情中的路径、Hash、识别依据、元数据和“同步制品库”，并补充用户级来源、
 * 项目级来源、覆盖/同时加载结论。来源正文不在抽屉中直接修改；打开目录交给应用服务做边界校验，
 * “同步制品库”仍只是导航请求。“补齐用户级”只打开独立确认框，实际写入由用户级执行服务完成。
 *
 * @param target 当前抽屉目标。
 * @param project 当前选中项目；用户环境目标或项目已移除时可为空。
 * @param onDismiss 关闭抽屉的纯状态回调。
 * @param onOpenUserSource 打开用户级来源目录的受控回调。
 * @param onOpenProjectSource 打开项目级来源目录的受控回调。
 * @param onSyncUserArtifact 打开用户级跨工具补齐确认框；只对独立用户 Skill/MCP 目标开放。
 * @param onSyncProjectSource 使用现有项目制品导航到制品库的回调。
 * @param onHorizontalDrag 左边缘水平拖动像素位移，向右为正。
 * @param onVerticalDrag 上边缘垂直拖动像素位移，向下为正。
 * @param onDiagonalDrag 左上角双轴拖动像素位移。
 * @param modifier 父页面提供的右下角尺寸和对齐约束。
 */
@Composable
internal fun ProjectConfigurationDetailDrawer(
    target: ProjectConfigurationDrawerTarget,
    project: RegisteredProject?,
    onDismiss: () -> Unit,
    onOpenUserSource: (UserConfigurationArtifact) -> Unit,
    onOpenProjectSource: (DiscoveredArtifact) -> Unit,
    onSyncUserArtifact: (UserConfigurationArtifactGroup) -> Unit,
    onSyncProjectSource: (DiscoveredArtifact) -> Unit,
    onHorizontalDrag: (Float) -> Unit,
    onVerticalDrag: (Float) -> Unit,
    onDiagonalDrag: (Float, Float) -> Unit,
    modifier: Modifier,
) {
    val effectiveGroup = (target as? ProjectConfigurationDrawerTarget.EffectiveGroup)?.group
    val relations = effectiveGroup?.relations.orEmpty()
    val standaloneUserGroup = (target as? ProjectConfigurationDrawerTarget.UserArtifact)?.group
    val userSources = effectiveGroup?.userSources ?: standaloneUserGroup?.sources.orEmpty()
    val projectSources = effectiveGroup?.projectSources.orEmpty()
    val title = effectiveGroup?.name ?: standaloneUserGroup?.name
        ?: error("项目配置抽屉目标缺少可展示名称。")
    val type = effectiveGroup?.type ?: standaloneUserGroup?.type
        ?: error("项目配置抽屉目标缺少制品类型。")
    val tools = effectiveGroup?.tools ?: standaloneUserGroup?.tools
        ?: error("项目配置抽屉目标缺少工具绑定。")
    val singleState = relations.singleOrNull()?.state ?: EffectiveArtifactState.USER_ONLY
    val explanation = when {
        effectiveGroup == null ->
            "该配置只在当前用户目录中发现；选择项目后可查看它与项目级同名配置的生效关系。"
        relations.size == 1 -> relations.single().explanation
        effectiveGroup.requiresAttention ->
            "已把 ${relations.size} 个工具下的同名 ${type.displayName} 汇总为一项；部分工具存在不一致，" +
                "请查看下方逐工具结论。"
        else ->
            "已把 ${relations.size} 个工具下的同名 ${type.displayName} 汇总为一项；逐工具生效语义和" +
                "物理来源完整保留在下方。"
    }
    var selectedProjectIdentity by remember(target) {
        mutableStateOf(projectSources.firstOrNull()?.let { source -> source.tool to source.path })
    }
    val selectedProjectSource = projectSources.firstOrNull { source ->
        (source.tool to source.path) == selectedProjectIdentity
    }
        ?: projectSources.firstOrNull()

    Box(modifier) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color.White,
            border = BorderStroke(1.dp, ProjectConfigurationDrawerBorder),
            shadowElevation = 10.dp,
        ) {
            Column(Modifier.fillMaxSize().padding(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "${type.displayName} · ${tools.sortedBy(ToolType::ordinal).joinToString(" + ", transform = ToolType::displayName)}",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (effectiveGroup != null && relations.size > 1) {
                        DrawerGroupStateBadge(effectiveGroup)
                    } else {
                        DrawerStateBadge(singleState)
                    }
                    TextButton(onClick = onDismiss) { Text("×", fontSize = 20.sp) }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 14.dp), color = ProjectConfigurationDrawerBorder)
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    item {
                        DrawerDetailField("生效结论") {
                            Text(explanation, fontSize = 11.sp)
                        }
                    }
                    if (effectiveGroup != null) {
                        item {
                            Text(
                                "各工具生效关系 ${relations.size}",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        items(
                            relations,
                            key = { relation -> "tool:${relation.tool}:${relation.type}:${relation.name}" },
                        ) { relation ->
                            ToolRelationCard(relation)
                        }
                    }
                    item {
                        Text(
                            "用户级来源 ${userSources.size}",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    if (userSources.isEmpty()) {
                        item {
                            Text("无用户级来源", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else {
                        /*
                         * 同一个 MCP 配置文件可以声明多个 Server。有效关系视图可能同时带入这些
                         * Server，因此来源键除路径外还要包含类型和名称，避免 Compose 重复 key。
                         */
                        items(
                            userSources,
                            key = { source -> "user:${source.type}:${source.name}:${source.path}" },
                        ) { source ->
                            UserSourceCard(
                                source = source,
                                onOpen = { onOpenUserSource(source) },
                            )
                        }
                    }

                    item {
                        Text(
                            "项目级来源 ${projectSources.size}",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    if (projectSources.isEmpty()) {
                        item {
                            Text("无项目级来源", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else {
                        items(
                            projectSources,
                            key = { source -> "project:${source.tool}:${source.path}" },
                        ) { source ->
                            ProjectSourceCard(
                                source = source,
                                selected = (source.tool to source.path) ==
                                    selectedProjectSource?.let { selected -> selected.tool to selected.path },
                                project = project,
                                onSelected = { selectedProjectIdentity = source.tool to source.path },
                                onOpen = { onOpenProjectSource(source) },
                            )
                        }
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 14.dp), color = ProjectConfigurationDrawerBorder)
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (selectedProjectSource != null) {
                            Button(
                                onClick = { onOpenProjectSource(selectedProjectSource) },
                                enabled = project != null,
                            ) {
                                Text("打开目录")
                            }
                        } else {
                            val userSource = userSources.firstOrNull()
                            Button(
                                onClick = { userSource?.let(onOpenUserSource) },
                                enabled = userSource != null,
                            ) {
                                Text("打开目录")
                            }
                        }
                        Button(
                            onClick = { standaloneUserGroup?.let(onSyncUserArtifact) },
                            enabled = isUserConfigurationSyncEnabled(standaloneUserGroup),
                        ) {
                            Text("补齐用户级")
                        }
                        /*
                         * 同步入口必须像旧项目抽屉一样固定存在，不能因当前关系只有用户级来源就从
                         * 布局中消失。用户级配置仍严格只读，因此没有项目物理来源时只禁用按钮，
                         * 不把用户目录伪装成 DiscoveredArtifact，也不绕过既有制品库导航协议。
                         */
                        OutlinedButton(
                            onClick = { selectedProjectSource?.let(onSyncProjectSource) },
                            enabled = isProjectConfigurationSyncEnabled(
                                projectAvailable = project != null,
                                projectSourceAvailable = selectedProjectSource != null,
                            ),
                        ) {
                            Text("同步制品库")
                        }
                    }
                    Text(
                        when {
                            standaloneUserGroup != null &&
                                standaloneUserGroup.type in setOf(
                                    ArtifactType.SKILL,
                                    ArtifactType.MCP,
                                ) &&
                                standaloneUserGroup.tools.size < ToolType.entries.size ->
                                "可选择一个现有物理来源，将它安全补齐到尚未拥有该配置的用户级工具。"
                            standaloneUserGroup != null &&
                                standaloneUserGroup.type in setOf(
                                    ArtifactType.SKILL,
                                    ArtifactType.MCP,
                                ) ->
                                "Codex、Cursor、Claude 用户级均已发现该配置，无需继续补齐。"
                            selectedProjectSource == null ->
                                "当前只有用户级来源；项目制品库同步仍需选择项目级来源。"
                            projectSources.size > 1 ->
                                "当前有多个项目级副本；请先选择需要作为制品库来源的物理目录。"
                            else ->
                                "同步只会导航到制品库，不会在详情抽屉中直接修改项目配置。"
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 10.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        ProjectDrawerHorizontalResizeHandle(
            onDrag = onHorizontalDrag,
            modifier = Modifier.align(Alignment.CenterStart),
        )
        ProjectDrawerVerticalResizeHandle(
            onDrag = onVerticalDrag,
            modifier = Modifier.align(Alignment.TopCenter),
        )
        ProjectDrawerCornerResizeHandle(
            onDrag = onDiagonalDrag,
            modifier = Modifier.align(Alignment.TopStart),
        )
    }
}

/**
 * 判断统一配置抽屉中的“同步制品库”按钮是否可执行。
 *
 * 按钮本身始终组合，避免用户级来源详情把原有入口完全隐藏；只有项目仍存在且已选中一个真实
 * [DiscoveredArtifact] 来源时才允许导航。该函数不读取文件、不创建订阅，也不修改项目配置。
 *
 * @param projectAvailable 抽屉所属登记项目当前是否仍存在。
 * @param projectSourceAvailable 是否已经选中项目扫描得到的物理来源。
 * @return 两项证据同时成立时返回 `true`。
 */
internal fun isProjectConfigurationSyncEnabled(
    projectAvailable: Boolean,
    projectSourceAvailable: Boolean,
): Boolean = projectAvailable && projectSourceAvailable

/**
 * 判断详情抽屉能否进入用户级跨工具补齐。
 *
 * Rule 跨工具需要协议转换，不能仅凭同名文件直接复制；项目关系目标也不携带一个明确的逻辑用户
 * 分组。因此只有独立用户 Skill/MCP 且至少缺少一个工具时开放入口。
 */
internal fun isUserConfigurationSyncEnabled(group: UserConfigurationArtifactGroup?): Boolean =
    group != null &&
        group.type in setOf(
            ArtifactType.SKILL,
            ArtifactType.MCP,
        ) &&
        group.tools.size < ToolType.entries.size

/**
 * 汇总抽屉中的单工具生效关系卡片。
 *
 * 主表只显示一个逻辑 Skill 后，覆盖优先级和内容漂移不能被隐藏；每张卡保留工具、状态、两级来源
 * 数量与应用服务生成的解释，但不重复展开物理路径，路径继续集中在后续来源区。
 */
@Composable
private fun ToolRelationCard(relation: EffectiveArtifactRelation) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = Color(0xFFF8FAFC),
        border = BorderStroke(1.dp, ProjectConfigurationDrawerBorder),
        shape = RoundedCornerShape(8.dp),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(relation.tool.displayName, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                DrawerStateBadge(relation.state)
            }
            Text(
                "用户级 ${relation.userSources.size} · 项目级 ${relation.projectSources.size}",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 10.sp,
            )
            Text(relation.explanation, fontSize = 10.sp)
        }
    }
}

/** 用户级来源卡片，MCP 明确解释为什么不展示整文件 Hash。 */
@Composable
private fun UserSourceCard(
    source: UserConfigurationArtifact,
    onOpen: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = Color(0xFFF8FAFC),
        border = BorderStroke(1.dp, ProjectConfigurationDrawerBorder),
        shape = RoundedCornerShape(8.dp),
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            DrawerDetailField("所在工具") {
                Text(
                    source.tools.sortedBy(ToolType::ordinal).joinToString(" + ", transform = ToolType::displayName),
                    fontSize = 10.sp,
                )
            }
            DrawerDetailField("来源路径") {
                SelectionContainer {
                    Text(source.path.toString(), fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                }
            }
            DrawerDetailField("内容指纹") {
                SelectionContainer {
                    Text(
                        source.contentFingerprint ?: "MCP 整文件可能包含密钥，未计算普通 Hash",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = source.contentFingerprint?.let(::sha256DisplayColor)
                            ?: MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            DrawerDetailField("识别依据") { Text(source.recognitionReason, fontSize = 10.sp) }
            if (source.metadata.isNotEmpty()) {
                DrawerDetailField("解析元数据") {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        source.metadata.toSortedMap().forEach { (key, value) ->
                            Text("$key: $value", fontSize = 10.sp)
                        }
                    }
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onOpen) { Text("打开目录", fontSize = 10.sp) }
            }
        }
    }
}

/**
 * 项目级来源卡片。
 *
 * 当一个逻辑 Skill 同时存在 `.agents/skills` 与 `.codex/skills` 副本时，点击卡片会选定底部
 * “同步制品库”和“打开项目目录”的物理来源，避免默认第一条路径造成歧义。
 */
@Composable
private fun ProjectSourceCard(
    source: DiscoveredArtifact,
    selected: Boolean,
    project: RegisteredProject?,
    onSelected: () -> Unit,
    onOpen: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onSelected),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f) else Color(0xFFF8FAFC),
        border = BorderStroke(
            1.dp,
            if (selected) MaterialTheme.colorScheme.primary else ProjectConfigurationDrawerBorder,
        ),
        shape = RoundedCornerShape(8.dp),
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (selected) "当前操作来源" else "点击选择此来源",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(source.tool.displayName, fontSize = 10.sp)
            }
            DrawerDetailField("来源路径") {
                SelectionContainer {
                    Text(source.path.toString(), fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                }
            }
            DrawerDetailField("SHA-256") {
                SelectionContainer {
                    Text(
                        source.checksum,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = sha256DisplayColor(source.checksum),
                    )
                }
            }
            DrawerDetailField("识别依据") { Text(source.recognitionReason, fontSize = 10.sp) }
            project?.lastScannedAt?.let { scannedAt ->
                DrawerDetailField("扫描时间") { Text(scannedAt.toString(), fontSize = 10.sp) }
            }
            if (source.metadata.isNotEmpty()) {
                DrawerDetailField("解析元数据") {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        source.metadata.toSortedMap().forEach { (key, value) ->
                            Text("$key: $value", fontSize = 10.sp)
                        }
                    }
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onOpen, enabled = project != null) { Text("打开目录", fontSize = 10.sp) }
            }
        }
    }
}

/** 详情字段统一标签、正文间距和长文本选择行为。 */
@Composable
private fun DrawerDetailField(
    label: String,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        content()
    }
}

/** 抽屉头部关系状态徽标。 */
@Composable
private fun DrawerStateBadge(state: EffectiveArtifactState) {
    val foreground = when (state) {
        EffectiveArtifactState.CONTENT_MISMATCH,
        EffectiveArtifactState.REQUIRES_REVIEW,
        -> Color(0xFFC2410C)
        EffectiveArtifactState.PROJECT_OVERRIDES,
        EffectiveArtifactState.SAME_CONTENT,
        -> Color(0xFF047857)
        EffectiveArtifactState.LOADED_TOGETHER -> Color(0xFF1D4ED8)
        EffectiveArtifactState.USER_ONLY,
        EffectiveArtifactState.PROJECT_ONLY,
        -> Color(0xFF475569)
    }
    val background = when (state) {
        EffectiveArtifactState.CONTENT_MISMATCH,
        EffectiveArtifactState.REQUIRES_REVIEW,
        -> Color(0xFFFFF7ED)
        EffectiveArtifactState.PROJECT_OVERRIDES,
        EffectiveArtifactState.SAME_CONTENT,
        -> Color(0xFFECFDF5)
        EffectiveArtifactState.LOADED_TOGETHER -> Color(0xFFEFF6FF)
        EffectiveArtifactState.USER_ONLY,
        EffectiveArtifactState.PROJECT_ONLY,
        -> Color(0xFFF1F5F9)
    }
    Surface(color = background, shape = RoundedCornerShape(12.dp)) {
        Text(
            state.displayName,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            color = foreground,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/** 多工具汇总状态徽标；任一工具需要关注时使用警示色，否则使用信息色。 */
@Composable
private fun DrawerGroupStateBadge(group: EffectiveArtifactGroup) {
    val foreground = if (group.requiresAttention) Color(0xFFC2410C) else Color(0xFF1D4ED8)
    val background = if (group.requiresAttention) Color(0xFFFFF7ED) else Color(0xFFEFF6FF)
    Surface(color = background, shape = RoundedCornerShape(12.dp)) {
        Text(
            group.statusDisplayName,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            color = foreground,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/** 项目抽屉左边缘水平缩放手柄。 */
@Composable
private fun ProjectDrawerHorizontalResizeHandle(
    onDrag: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnDrag by rememberUpdatedState(onDrag)
    Box(
        modifier = modifier
            .width(ProjectConfigurationDrawerHorizontalHandleWidth)
            .fillMaxHeight()
            .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR)))
            .pointerInput(Unit) {
                detectDragGestures { change, amount ->
                    change.consume()
                    currentOnDrag(amount.x)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.width(1.dp).fillMaxHeight().background(ProjectConfigurationDrawerBorder))
    }
}

/** 项目抽屉上边缘垂直缩放手柄。 */
@Composable
private fun ProjectDrawerVerticalResizeHandle(
    onDrag: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnDrag by rememberUpdatedState(onDrag)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(ProjectConfigurationDrawerVerticalHandleHeight)
            .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(Cursor.N_RESIZE_CURSOR)))
            .pointerInput(Unit) {
                detectDragGestures { change, amount ->
                    change.consume()
                    currentOnDrag(amount.y)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(ProjectConfigurationDrawerBorder))
    }
}

/** 项目抽屉左上角双轴缩放手柄。 */
@Composable
private fun ProjectDrawerCornerResizeHandle(
    onDrag: (Float, Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnDrag by rememberUpdatedState(onDrag)
    Box(
        modifier = modifier
            .size(ProjectConfigurationDrawerCornerHandleSize)
            .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(Cursor.NW_RESIZE_CURSOR)))
            .pointerInput(Unit) {
                detectDragGestures { change, amount ->
                    change.consume()
                    currentOnDrag(amount.x, amount.y)
                }
            },
    )
}

/**
 * 判断保留页面当前是否允许组合项目配置抽屉。
 *
 * 页面离开导航后仍以 0×0 保留 Composition，因此必须同时验证活动状态、正尺寸和有效目标，避免
 * 默认高度计算在零尺寸阶段抛异常。
 */
internal fun shouldComposeProjectConfigurationDrawer(
    isActive: Boolean,
    availableWidth: Dp,
    availableHeight: Dp,
    hasTarget: Boolean,
): Boolean = isActive && availableWidth > 0.dp && availableHeight > 0.dp && hasTarget

/** 首次打开时根据当前页面高度计算抽屉高度，不超过可用区域。 */
internal fun defaultProjectConfigurationDrawerHeight(availableHeight: Dp): Dp {
    require(availableHeight > 0.dp) { "项目配置抽屉的可用高度必须大于 0dp。" }
    val minimum = minOf(ProjectConfigurationDrawerMinimumHeight, availableHeight)
    return (availableHeight * ProjectConfigurationDrawerDefaultHeightFraction).coerceAtLeast(minimum)
}

/**
 * 把保存的抽屉宽度限制到当前页面。
 *
 * 窗口缩小时最小宽度同步降到可用宽度，防止 `coerceIn` 无效或抽屉溢出；窗口恢复后父页面仍保留
 * 用户原始设置值，下次会重新使用更宽尺寸。
 */
internal fun resolveProjectConfigurationDrawerWidth(current: Dp, availableWidth: Dp): Dp {
    require(availableWidth > 0.dp) { "项目配置抽屉的可用宽度必须大于 0dp。" }
    val minimum = minOf(ProjectConfigurationDrawerMinimumWidth, availableWidth)
    val maximum = minOf(ProjectConfigurationDrawerMaximumWidth, availableWidth)
    return current.coerceIn(minimum, maximum)
}

/** 根据左边缘水平位移计算新宽度，向左扩大、向右缩小。 */
internal fun resizeProjectConfigurationDrawerWidth(
    current: Dp,
    horizontalDeltaDp: Float,
    availableWidth: Dp,
): Dp {
    require(availableWidth > 0.dp) { "项目配置抽屉的可用宽度必须大于 0dp。" }
    val minimum = minOf(ProjectConfigurationDrawerMinimumWidth, availableWidth)
    val maximum = minOf(ProjectConfigurationDrawerMaximumWidth, availableWidth)
    return (current.value - horizontalDeltaDp).coerceIn(minimum.value, maximum.value).dp
}

/** 根据上边缘垂直位移计算新高度，向上扩大、向下缩小。 */
internal fun resizeProjectConfigurationDrawerHeight(
    current: Dp,
    verticalDeltaDp: Float,
    availableHeight: Dp,
): Dp {
    require(availableHeight > 0.dp) { "项目配置抽屉的可用高度必须大于 0dp。" }
    val minimum = minOf(ProjectConfigurationDrawerMinimumHeight, availableHeight)
    return (current.value - verticalDeltaDp).coerceIn(minimum.value, availableHeight.value).dp
}

/** 左上角拖动时在一次状态计算中同时调整宽高。 */
internal fun resizeProjectConfigurationDrawerFromTopLeft(
    currentWidth: Dp,
    currentHeight: Dp,
    horizontalDeltaDp: Float,
    verticalDeltaDp: Float,
    availableWidth: Dp,
    availableHeight: Dp,
): Pair<Dp, Dp> =
    resizeProjectConfigurationDrawerWidth(currentWidth, horizontalDeltaDp, availableWidth) to
        resizeProjectConfigurationDrawerHeight(currentHeight, verticalDeltaDp, availableHeight)

/** 抽屉目标的稳定 UI 身份，用于尺寸与内部来源选择状态在刷新时正确重置。 */
internal fun ProjectConfigurationDrawerTarget.stableKey(): String = when (this) {
    is ProjectConfigurationDrawerTarget.UserArtifact ->
        "user:${group.type}:${group.name.lowercase(Locale.ROOT)}:" +
            group.sources.joinToString("|") { source -> source.path.toString().lowercase(Locale.ROOT) }
    is ProjectConfigurationDrawerTarget.EffectiveGroup ->
        "group:${group.type}:${group.name.lowercase(Locale.ROOT)}:" +
            group.relations.joinToString("|") { relation ->
                "${relation.tool}:${relation.name.lowercase(Locale.ROOT)}"
            }
}
