package com.ttxp.aisync.ui.guide

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import com.ttxp.aisync.application.ApplicationUpdateService
import com.ttxp.aisync.domain.ApplicationUpdateCheckResult
import com.ttxp.aisync.domain.ApplicationVersion
import com.ttxp.aisync.ui.update.ApplicationUpdatePanel
import com.ttxp.aisync.ui.update.shouldNotifyApplicationUpdate
import org.jetbrains.skia.Image as SkiaImage

/** 指南卡片使用的中性描边，与主题中的 outlineVariant 保持同一灰阶。 */
private val GuideBorder = Color(0xFFE2E8F0)

/** 安全校验专用语义色；只表达协议安全门，不表示当前项目已经通过检查。 */
private val GuideSafety = Color(0xFF15803D)

/** 安全图标的浅色容器，避免直接复用主题色后丢失成功语义。 */
private val GuideSafetyContainer = Color(0xFFF0FDF4)

/**
 * 指南中的单个核心概念。
 *
 * @property title 用户在治理流程中看到的稳定业务名称。
 * @property description 该概念在整条流程中的单句职责，必须保持短小以适应横向关系带。
 */
internal data class GuideConcept(
    val title: String,
    val description: String,
)

/**
 * 可在指南页打开的内置教程。
 *
 * @property title 教程列表和详情窗口共同显示的标题。
 * @property duration 面向用户的预计阅读或操作时长。
 * @property summary 教程入口展示的一句话目标，帮助用户在打开前判断是否适合当前问题。
 * @property steps 按执行顺序排列的图文步骤；步骤不代表同步授权或完成状态。
 */
internal data class GuideTutorial(
    val title: String,
    val duration: String,
    val summary: String,
    val steps: List<GuideTutorialStep>,
)

/**
 * 教程中的一个可独立跟随步骤。
 *
 * @property title 用户要完成的阶段目标。
 * @property location 应先进入的一级页面或区域，避免新手只看到动作却找不到入口。
 * @property action 按界面顺序描述的具体操作；内容只说明 UI 行为，不授予真实同步权限。
 * @property result 正常完成后可观察到的界面反馈，用于帮助用户判断自己是否走对。
 * @property caution 与本步骤直接相关的安全边界；无额外风险时可为空。
 * @property illustration 决定右侧矢量示意图突出显示的界面区域，不绑定真实运行数据。
 */
internal data class GuideTutorialStep(
    val title: String,
    val location: String,
    val action: String,
    val result: String,
    val caution: String? = null,
    val illustration: GuideIllustration,
)

/**
 * 教程插图类型。
 *
 * 枚举使用稳定业务阶段而不是易随文案变化的列表下标，使教程步骤可调整顺序而不显示错误图片。
 * 每个值只选择随安装包发布的静态教程图片，不触发对应页面导航或业务动作。
 */
internal enum class GuideIllustration {
    /** 项目页中的登记入口。 */
    PROJECT_REGISTRATION,

    /** 项目详情中的 Skill、MCP、Rule 扫描分类。 */
    SCAN_RESULT,

    /** Skill 归集、全部副本、中央 Revision 与同步入口。 */
    ARTIFACT_LIBRARY,

    /** MCP 的新增、发现、导入、详情与同步入口。 */
    MCP_LIBRARY,

    /** Rule 的新增、发现、导入、内容与项目关系。 */
    RULE_LIBRARY,

    /** 中央制品、订阅与项目目标之间的编排关系。 */
    ORCHESTRATION,

    /** 执行前的操作类型、目标路径和 Diff 复核。 */
    PLAN_REVIEW,

    /** 项目事实、中央来源、订阅和计划的概念关系。 */
    CONCEPT_MODEL,

    /** 中央 Hash、可信基线和目标 Hash 形成的冲突证据。 */
    CONFLICT_REVIEW,
}

/** 核心概念按真实业务链路排列，不能为视觉对称交换同步计划与订阅的位置。 */
internal val guideConcepts = listOf(
    GuideConcept("项目", "发现现有配置"),
    GuideConcept("中央制品库", "维护唯一来源"),
    GuideConcept("订阅与编排", "选择同步范围"),
    GuideConcept("同步计划", "确认后再执行"),
)

/**
 * 首批内置教程。
 *
 * 每一步都明确区分只读动作、关系元数据和真实写入，避免教程文案弱化重新规划及二次确认约束。
 */
internal val guideTutorials = listOf(
    GuideTutorial(
        title = "快速开始：完成第一次安全同步",
        duration = "8 分钟",
        summary = "从登记项目、认识三类制品库到确认计划，跟着 7 个真实界面步骤完成第一次同步。",
        steps = listOf(
            GuideTutorialStep(
                title = "登记你的第一个项目",
                location = "左侧导航 → 项目",
                action = "可以手动输入路径，也可以点击“选择目录”。选择包含多个工程的工作区后点击“发现并扫描”；若某个工程未被自动发现，可输入该工程目录并点击“手动登记”，核对弹窗中的目录后确认登记。",
                result = "左侧“环境与项目”出现工作区和子项目；应用只读扫描可证明的工程目录，并发现其中的 Skill、MCP、Rule。",
                caution = "请选择项目根目录或工作区上级目录，不要选择整个磁盘；手动登记也不会直接修改工程文件。",
                illustration = GuideIllustration.PROJECT_REGISTRATION,
            ),
            GuideTutorialStep(
                title = "核对项目现场",
                location = "项目 → 环境与项目 → 选择具体工程",
                action = "选择工程后，使用“全部配置 / 项目级 / 用户级继承 / 不一致”等范围和 Skill、MCP、Rule 类型筛选，核对名称、工具归属、来源层级与状态；数量异常时先点击“刷新”。",
                result = "右侧表格展示该工程当前可观察到的配置关系。扫描结果只是现场事实和缓存，还没有进入中央库或建立订阅。",
                illustration = GuideIllustration.SCAN_RESULT,
            ),
            GuideTutorialStep(
                title = "准备中央 Skill",
                location = "制品库 → Skill",
                action = "从“Skill 归集”选择同名组，在“全部副本”中核对项目级或用户级来源；可通过“导入 SKILL”导入本地 Skill 根，也可从“Skill 仓库”选择公开仓库内容。选中来源后点击“导入制品库”。",
                result = "右侧中央制品库出现生效 Revision；下方“同步”只负责跳转到同步中心，不会在制品库页面直接写项目。",
                caution = "中央 Skill 会成为后续唯一同步来源。导入前应核对 SKILL.md 和所选物理副本，不能仅凭名称判断内容相同。",
                illustration = GuideIllustration.ARTIFACT_LIBRARY,
            ),
            GuideTutorialStep(
                title = "认识中央 MCP",
                location = "制品库 → MCP",
                action = "根据来源选择“新建 MCP”“项目发现”“用户级发现”或“导入 MCP”；选中条目后，在右侧核对传输方式、命令或 URL、环境变量引用、版本和关联项目。",
                result = "中央 MCP 以单 Server 为单位管理并显示各工具状态；点击底部“同步”后才进入目标选择与计划阶段。",
                caution = "教程图片已隐藏环境变量的敏感值。应用只应保存变量名或受支持的引用，密钥明文不得进入教程、数据库、Hash 或普通日志。",
                illustration = GuideIllustration.MCP_LIBRARY,
            ),
            GuideTutorialStep(
                title = "认识中央 Rule",
                location = "制品库 → Rule",
                action = "可通过“新建 Rule”“项目发现”“用户级发现”或“导入 Rule”准备来源；选中规则后核对 Rule 类型、适用工具、当前 SHA-256，并在“内容 / 版本 / 项目”中检查正文与使用关系。",
                result = "中央 Rule 显示生效状态和项目关联，后续仍按目标工具的独立协议生成计划，不能把不同工具格式当成同一种文件覆盖。",
                illustration = GuideIllustration.RULE_LIBRARY,
            ),
            GuideTutorialStep(
                title = "选择目标并完成拖拽编排",
                location = "同步中心 → 拖拽编排",
                action = "先点击“选择目标”勾选项目或用户级工具；再从左侧中央制品库勾选或拖拽 Skill、MCP、Rule 到目标卡对应类型。确认每个目标卡中的制品和工具归属后，点击“生成同步计划”。",
                result = "底部汇总会显示已选项目、用户目标、制品和同步项数量；只有编排完整时“生成同步计划”才可用。此阶段仍未写入目标。",
                caution = "拖拽到目标只形成编排草稿和订阅意图，不能跳过下一步的路径、状态与 Diff 核对。",
                illustration = GuideIllustration.ORCHESTRATION,
            ),
            GuideTutorialStep(
                title = "核对差异并确认执行",
                location = "同步中心 → 计划确认",
                action = "先看顶部“本次执行 / 需确认覆盖 / 不可执行 / 无需执行”统计，再按 Skill、MCP、Rule 页签逐项核对目标路径、状态、警告和 Diff。橙色覆盖项必须逐卡授权，红色项不会执行；取消勾选可排除普通执行项，“移除”只移出本次更新范围。全部无误后执行已选项目并完成最终确认。",
                result = "执行器会按订阅 ID 重新规划并复核 Hash；验证通过后先备份，再按协议安全写入。完成结果和失败摘要可在“操作日志”查看。",
                caution = "所有覆盖默认不执行；只有橙色卡片允许逐项确认使用中央版本。红色卡片表示当前不可执行，绿色已同步项也不会计入执行成功。",
                illustration = GuideIllustration.PLAN_REVIEW,
            ),
        ),
    ),
    GuideTutorial(
        title = "理解项目、制品与订阅",
        duration = "3 分钟",
        summary = "用一张关系图分清“发现事实、唯一来源、消费关系和执行计划”。",
        steps = listOf(
            GuideTutorialStep(
                title = "项目记录现场事实",
                location = "项目",
                action = "把项目页理解为只读发现入口：它记录登记信息和最近一次扫描缓存，而不是配置的中央副本。",
                result = "你能从项目视角看到现有配置及路径，但不会在这里直接覆盖文件。",
                illustration = GuideIllustration.CONCEPT_MODEL,
            ),
            GuideTutorialStep(
                title = "中央制品库维护来源",
                location = "制品库",
                action = "在中央库维护 Skill、MCP、Rule 的当前内容与不可变 Revision；同步始终从已确认的中央版本出发。",
                result = "同一份中央制品可以被不同项目消费，同时保留清晰的版本身份。",
                illustration = GuideIllustration.ARTIFACT_LIBRARY,
            ),
            GuideTutorialStep(
                title = "订阅与计划各司其职",
                location = "同步中心",
                action = "订阅只表达“谁消费什么”；计划根据中央、目标和可信基线计算本次到底需要做什么。",
                result = "创建或取消订阅不会写项目文件，只有确认后的可执行计划才可能进入写入阶段。",
                illustration = GuideIllustration.ORCHESTRATION,
            ),
        ),
    ),
    GuideTutorial(
        title = "处理本地修改与冲突",
        duration = "4 分钟",
        summary = "先辨认状态和 Diff，再决定保留现场、更新中央还是授权覆盖。",
        steps = listOf(
            GuideTutorialStep(
                title = "先确认是哪一种变化",
                location = "同步中心 → 计划详情",
                action = "查看中央 Hash、目标 Hash、上次成功基线和文件 Diff，区分 OUTDATED、LOCAL_MODIFIED 与 CONFLICT。",
                result = "你能说明变化发生在中央、项目本地，还是两边同时发生，而不是只凭时间猜测。",
                illustration = GuideIllustration.CONFLICT_REVIEW,
            ),
            GuideTutorialStep(
                title = "本地修改先保留现场",
                location = "计划状态 → LOCAL_MODIFIED / CONFLICT",
                action = "暂停执行并查看差异；判断本地内容是否应整理回中央，或是否需要保留为项目特例。",
                result = "证据不足的操作保持阻断，项目现场不会被自动覆盖。",
                caution = "不要通过删除文件或重建订阅来伪造“干净”状态。",
                illustration = GuideIllustration.CONFLICT_REVIEW,
            ),
            GuideTutorialStep(
                title = "仅在证据完整时处理",
                location = "Skill 冲突操作行",
                action = "证据完整的 Skill 本地修改或双边冲突可逐项授权中央覆盖；MCP 与 Rule 继续按各自安全门处理。",
                result = "授权与订阅、实时 Hash、基线和 Diff 绑定，执行前仍会重新规划。",
                illustration = GuideIllustration.PLAN_REVIEW,
            ),
        ),
    ),
)

/**
 * 应用指南页。
 *
 * 页面只解释产品模型和安全流程，不读取数据库、不扫描项目、不创建订阅，也不提供会绕过业务页的
 * 快捷操作。教程点击只打开当前组合树中的只读说明窗口；更新日志入口把打开意图交给根组件，确保
 * 指南与全局更新感叹号复用同一个弹窗和会话状态。
 *
 * @param onShowChangelog 用户点击“更新日志”时的根组件回调；本页面不自行持有第二份弹窗状态。
 */
@Composable
fun GuideScreen(onShowChangelog: () -> Unit) {
    var selectedTutorial by remember { mutableStateOf<GuideTutorial?>(null) }
    var allTutorialsVisible by remember { mutableStateOf(false) }
    var safetyDialogVisible by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        GuideHero()
        GuideConceptSection()
        GuideWorkflowSection()
        GuideTutorialSection(
            onShowAll = { allTutorialsVisible = true },
            onTutorialSelected = { tutorial -> selectedTutorial = tutorial },
        )
        GuideResourceSection(
            onShowSafety = { safetyDialogVisible = true },
            onShowChangelog = onShowChangelog,
        )
        Spacer(Modifier.height(8.dp))
    }

    selectedTutorial?.let { tutorial ->
        TutorialDialog(tutorial = tutorial, onDismiss = { selectedTutorial = null })
    }
    if (allTutorialsVisible) {
        AllTutorialsDialog(
            onDismiss = { allTutorialsVisible = false },
            onTutorialSelected = { tutorial ->
                allTutorialsVisible = false
                selectedTutorial = tutorial
            },
        )
    }
    if (safetyDialogVisible) {
        SafetyBoundaryDialog(onDismiss = { safetyDialogVisible = false })
    }
}

/** 顶部介绍区只解释单向治理关系，不展示指标、风险或最近作业。 */
@Composable
private fun GuideHero() {
    Surface(
        modifier = Modifier.fillMaxWidth().height(174.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.18f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, GuideBorder),
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 22.dp),
            horizontalArrangement = Arrangement.spacedBy(28.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "让配置同步更清晰",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    "AI Sync Tool 将 Skill、MCP、Rule 整理到中央制品库，再按确认后的计划同步到项目或用户环境。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            /*
             * 插图使用受控宽度，不参与正文的双权重竞争。系统字体放大时正文可在自身区域换行，
             * 但不会把插图推到卡片边界之外；420dp 仍能完整容纳两组文件夹、中央库和安全盾牌。
             */
            GuideFlowIllustration(modifier = Modifier.width(420.dp))
        }
    }
}

/**
 * 用线性图标表达“多个来源 → 中央库 → 安全校验 → 目标”的关系。
 *
 * 图形完全由 Compose 绘制，可随主题主色和系统 DPI 变化；它不展示动态 Hash 或部署状态，避免被
 * 误解为当前现场检查结果。
 *
 * @param modifier 父级分配的可用空间。
 */
@Composable
private fun GuideFlowIllustration(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(7.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            repeat(3) { GuideIconBox(icon = Icons.Outlined.Folder, size = 42.dp) }
        }
        GuideConnector(modifier = Modifier.weight(0.65f), dashed = true)
        GuideIconBox(icon = Icons.Outlined.Inventory2, size = 66.dp, emphasized = true)
        GuideConnector(modifier = Modifier.weight(0.75f))
        Icon(
            imageVector = Icons.Outlined.Shield,
            contentDescription = null,
            modifier = Modifier.size(54.dp),
            tint = GuideSafety,
        )
        GuideConnector(modifier = Modifier.weight(0.75f), dashed = true)
        Column(
            verticalArrangement = Arrangement.spacedBy(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            repeat(2) { GuideIconBox(icon = Icons.Outlined.Folder, size = 48.dp) }
        }
    }
}

/**
 * Hero 中带边框的图标节点。
 *
 * @param icon 仅用于装饰的线性图标，业务语义由页面正文提供。
 * @param size 正方形节点边长。
 * @param emphasized 中央库节点为 true，使用主题浅容器色与更明显的主色笔画。
 */
@Composable
private fun GuideIconBox(icon: ImageVector, size: Dp, emphasized: Boolean = false) {
    Surface(
        modifier = Modifier.size(size),
        color = if (emphasized) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.62f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        shape = RoundedCornerShape(9.dp),
        border = BorderStroke(1.dp, GuideBorder),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(size * 0.52f),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

/**
 * 绘制不会改变布局高度的水平关系线和箭头。
 *
 * @param modifier 父级必须提供宽度；组件固定使用 28dp 高度以便与图标中心对齐。
 * @param dashed 是否使用虚线，Hero 的来源汇聚与目标分发使用虚线，核心主链使用实线。
 * @param centered 为 true 时只在连接区域中央绘制短箭头，避免箭头头部贴近右侧节点。
 */
@Composable
private fun GuideConnector(
    modifier: Modifier = Modifier,
    dashed: Boolean = false,
    centered: Boolean = false,
) {
    val color = MaterialTheme.colorScheme.primary.copy(alpha = if (dashed) 0.62f else 0.78f)
    Canvas(modifier = modifier.height(28.dp)) {
        val centerY = size.height / 2f
        /*
         * 9dp 箭头头部与 1.5dp 笔画在当前紧凑密度下仍保持轻量，但比原 7dp / 1.25dp 更容易辨认；
         * 居中连接器的总长度同步增至 28dp，放大后继续以相邻节点实际空隙的中点为视觉中心。
         */
        val arrowLength = 9.dp.toPx()
        /*
         * 概念带和步骤带只需要表达“下一个”，箭头应位于两个节点之间的视觉中心。Hero 需要呈现
         * 来源汇聚和目标分发，仍让连接线占满可用宽度。两类语义分开计算，避免箭头头部总贴在右端。
         */
        val preferredLength = 28.dp.toPx().coerceAtMost(size.width)
        val startX = if (centered) (size.width - preferredLength) / 2f else 0f
        val endX = if (centered) startX + preferredLength else size.width - 1.dp.toPx()
        drawLine(
            color = color,
            start = Offset(startX, centerY),
            end = Offset(endX - arrowLength, centerY),
            strokeWidth = 1.5.dp.toPx(),
            cap = StrokeCap.Round,
            pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx())) else null,
        )
        drawLine(
            color = color,
            start = Offset(endX - arrowLength, centerY - arrowLength / 2f),
            end = Offset(endX, centerY),
            strokeWidth = 1.5.dp.toPx(),
            cap = StrokeCap.Round,
        )
        drawLine(
            color = color,
            start = Offset(endX - arrowLength, centerY + arrowLength / 2f),
            end = Offset(endX, centerY),
            strokeWidth = 1.5.dp.toPx(),
            cap = StrokeCap.Round,
        )
    }
}

/** 四个核心概念使用“图标 + 文案 + 连接线”，保持参考设计的单条关系结构。 */
@Composable
private fun GuideConceptSection() {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("先认识这四个概念", style = MaterialTheme.typography.titleMedium)
        Surface(
            modifier = Modifier.fillMaxWidth().height(84.dp),
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, GuideBorder),
        ) {
            Row(
                modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                guideConcepts.forEachIndexed { index, concept ->
                    GuideConceptItem(
                        concept = concept,
                        icon = when (index) {
                            0 -> Icons.Outlined.Folder
                            1 -> Icons.Outlined.Inventory2
                            2 -> Icons.Outlined.AccountTree
                            else -> Icons.Outlined.CalendarMonth
                        },
                    )
                    if (index < guideConcepts.lastIndex) {
                        /*
                         * 节点按真实内容宽度测量后，连接器平分剩余空间。箭头中心因此等于前一节点
                         * 右边界与后一节点左边界的中点，不再受不可见等宽列的左对齐内容影响。
                         */
                        GuideConnector(modifier = Modifier.weight(1f), centered = true)
                    }
                }
            }
        }
    }
}

/**
 * 核心概念带中的一个图文节点。
 *
 * @param concept 标题和短描述。
 * @param icon 与概念对应的线性图标。
 * @param modifier 调用方附加的布局约束；节点默认按图标和文案的真实内容宽度测量。
 */
@Composable
private fun GuideConceptItem(concept: GuideConcept, icon: ImageVector, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(34.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Column(
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                concept.title,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                concept.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

/** 推荐工作流只描述顺序，不保存完成进度，也不会把打开指南误记为业务步骤已完成。 */
@Composable
private fun GuideWorkflowSection() {
    val steps = listOf(
        "登记并扫描项目",
        "整理中央制品",
        "建立订阅或拖拽编排",
        "查看计划并确认执行",
    )
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("推荐工作流程", style = MaterialTheme.typography.titleMedium)
        Surface(
            modifier = Modifier.fillMaxWidth().height(62.dp),
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, GuideBorder),
        ) {
            Row(
                modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                steps.forEachIndexed { index, step ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            modifier = Modifier.size(30.dp),
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text((index + 1).toString(), style = MaterialTheme.typography.labelMedium)
                            }
                        }
                        Text(
                            step,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                        )
                    }
                    if (index < steps.lastIndex) {
                        // 与概念带使用相同算法：箭头中心取相邻两个可见步骤节点之间的实际中点。
                        GuideConnector(modifier = Modifier.weight(1f), centered = true)
                    }
                }
            }
        }
    }
}

/**
 * 操作教程列表。
 *
 * @param onShowAll 打开全部教程目录的回调；当前目录仍只列出内置教程。
 * @param onTutorialSelected 打开具体教程详情的回调，不执行教程中的业务动作。
 */
@Composable
private fun GuideTutorialSection(
    onShowAll: () -> Unit,
    onTutorialSelected: (GuideTutorial) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("操作教程", style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = onShowAll) { Text("查看全部") }
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, GuideBorder),
        ) {
            Column {
                guideTutorials.forEachIndexed { index, tutorial ->
                    GuideTutorialRow(
                        tutorial = tutorial,
                        leadingIcon = if (index == 0) {
                            Icons.AutoMirrored.Outlined.MenuBook
                        } else {
                            Icons.Outlined.PlayCircleOutline
                        },
                        onClick = { onTutorialSelected(tutorial) },
                    )
                    if (index < guideTutorials.lastIndex) {
                        HorizontalDivider(color = GuideBorder)
                    }
                }
            }
        }
    }
}

/**
 * 单条教程入口，整行可点击且图标、标题、时长和箭头保持固定顺序。
 *
 * @param tutorial 当前行的教程摘要。
 * @param leadingIcon 首篇使用书本，其余教程使用播放图标。
 * @param onClick 打开只读详情的回调。
 */
@Composable
private fun GuideTutorialRow(tutorial: GuideTutorial, leadingIcon: ImageVector, onClick: () -> Unit) {
    Surface(modifier = Modifier.fillMaxWidth(), color = Color.Transparent, onClick = onClick) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(13.dp),
        ) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(tutorial.title, fontWeight = FontWeight.Medium)
                Text(
                    tutorial.summary,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                tutorial.duration,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            Icon(
                imageVector = Icons.Outlined.ChevronRight,
                contentDescription = null,
                modifier = Modifier.size(19.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 全部教程目录；当前只展示内置教程，为后续增加分类或搜索保留稳定入口。
 *
 * @param onDismiss 关闭目录的回调。
 * @param onTutorialSelected 选择教程后由调用方关闭目录并打开详情。
 */
@Composable
private fun AllTutorialsDialog(onDismiss: () -> Unit, onTutorialSelected: (GuideTutorial) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("全部教程") },
        text = {
            Column {
                guideTutorials.forEach { tutorial ->
                    GuideTutorialRow(
                        tutorial = tutorial,
                        leadingIcon = Icons.Outlined.PlayCircleOutline,
                        onClick = { onTutorialSelected(tutorial) },
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

/**
 * 单篇教程的图文引导窗口。
 *
 * @param tutorial 当前用户选择的内置教程。
 * @param onDismiss 关闭窗口并清除页面选择的回调，无持久化或文件副作用。
 */
@Composable
private fun TutorialDialog(tutorial: GuideTutorial, onDismiss: () -> Unit) {
    var selectedStepIndex by remember(tutorial.title) { mutableStateOf(0) }
    var expandedIllustration by remember(tutorial.title) { mutableStateOf<GuideIllustration?>(null) }
    val selectedStep = tutorial.steps[selectedStepIndex]
    val dialogState = rememberDialogState(width = 1180.dp, height = 820.dp)

    DialogWindow(
        onCloseRequest = onDismiss,
        state = dialogState,
        title = tutorial.title,
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(tutorial.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(
                            "${tutorial.summary}  ·  预计 ${tutorial.duration}",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    TextButton(onClick = onDismiss) {
                        Icon(Icons.Outlined.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("关闭")
                    }
                }
                HorizontalDivider(color = GuideBorder)
                Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    TutorialStepNavigation(
                        tutorial = tutorial,
                        selectedStepIndex = selectedStepIndex,
                        onStepSelected = { index -> selectedStepIndex = index },
                    )
                    VerticalDivider(color = GuideBorder)
                    TutorialStepContent(
                        step = selectedStep,
                        stepNumber = selectedStepIndex + 1,
                        stepCount = tutorial.steps.size,
                        onOpenImage = { expandedIllustration = selectedStep.illustration },
                        modifier = Modifier.weight(1f),
                    )
                }
                HorizontalDivider(color = GuideBorder)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        enabled = selectedStepIndex > 0,
                        onClick = { selectedStepIndex -= 1 },
                    ) { Text("上一步") }
                    Spacer(Modifier.width(8.dp))
                    TextButton(
                        onClick = {
                            if (selectedStepIndex < tutorial.steps.lastIndex) selectedStepIndex += 1 else onDismiss()
                        },
                    ) {
                        Text(if (selectedStepIndex < tutorial.steps.lastIndex) "下一步" else "完成阅读")
                    }
                }
            }
        }
    }
    expandedIllustration?.let { illustration ->
        TutorialImagePreview(
            illustration = illustration,
            onDismiss = { expandedIllustration = null },
        )
    }
}

/**
 * 教程窗口左侧步骤目录。
 *
 * @param tutorial 当前教程及稳定步骤列表。
 * @param selectedStepIndex 当前高亮的零基步骤下标。
 * @param onStepSelected 用户切换步骤时的回调；只改变弹窗内存状态。
 */
@Composable
private fun TutorialStepNavigation(
    tutorial: GuideTutorial,
    selectedStepIndex: Int,
    onStepSelected: (Int) -> Unit,
) {
    Column(
        modifier = Modifier.width(230.dp).fillMaxHeight().padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            "教程步骤",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        tutorial.steps.forEachIndexed { index, step ->
            val selected = index == selectedStepIndex
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(9.dp),
                color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f) else Color.Transparent,
                onClick = { onStepSelected(index) },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 11.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Surface(
                        modifier = Modifier.size(24.dp),
                        shape = CircleShape,
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                "${index + 1}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Text(
                        step.title,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}

/**
 * 教程当前步骤正文，将界面位置、操作、成功反馈与风险说明分块显示。
 *
 * @param step 当前步骤的静态教学内容。
 * @param stepNumber 面向用户的一基步骤编号。
 * @param stepCount 教程总步骤数。
 * @param onOpenImage 打开当前真实页面图片大图的回调，只改变教程窗口内存状态。
 * @param modifier 父级分配的正文宽度。
 */
@Composable
private fun TutorialStepContent(
    step: GuideTutorialStep,
    stepNumber: Int,
    stepCount: Int,
    onOpenImage: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxHeight().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            "第 $stepNumber / $stepCount 步",
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.labelLarge,
        )
        Text(step.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        TutorialScreenshot(step.illustration, onOpenImage)
        TutorialInformationBlock(
            icon = Icons.Outlined.TouchApp,
            label = "在哪儿操作",
            content = step.location,
        )
        TutorialInformationBlock(
            icon = Icons.Outlined.PlayCircleOutline,
            label = "具体怎么做",
            content = step.action,
        )
        TutorialInformationBlock(
            icon = Icons.Outlined.CheckCircle,
            label = "看到这些就对了",
            content = step.result,
            accent = GuideSafety,
        )
        step.caution?.let { caution ->
            Surface(
                color = Color(0xFFFFF7ED),
                shape = RoundedCornerShape(9.dp),
                border = BorderStroke(1.dp, Color(0xFFFED7AA)),
            ) {
                Text(
                    "注意：$caution",
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    color = Color(0xFF9A3412),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

/**
 * 图文教程中的语义信息块，图标颜色仅用于分组，不代表现场运行状态。
 *
 * @param icon 信息类别对应的装饰图标。
 * @param label 显示在正文上方的简短类别名称。
 * @param content 对新手可直接执行或核对的完整说明。
 * @param accent 图标强调色；成功反馈使用安全绿，其它类别默认使用主题主色。
 */
@Composable
private fun TutorialInformationBlock(
    icon: ImageVector,
    label: String,
    content: String,
    accent: Color = MaterialTheme.colorScheme.primary,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(21.dp), tint = accent)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
            Text(
                content,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

/**
 * 展示与当前教程步骤对应的真实应用页面图片。
 *
 * 图片由产品使用者从同版本真实 Compose 页面手动标注，完整保留标题、导航、操作区和反馈区，便于
 * 新手把教程文字与实际窗口逐项对应。相同业务页的多个步骤可以复用一张图片，避免为局部文案变化
 * 重复增加安装包体积。资源缺失属于发布构建错误，会立即抛出异常而不是回退到误导性占位图。
 *
 * @param illustration 当前业务阶段，用于选择项目、制品库、拖拽编排或同步计划页面图片。
 * @param onOpenImage 用户点击完整页面图片时打开大图的回调。
 * @throws IllegalStateException 对应 classpath 图片资源不存在或无法解码时抛出。
 */
@Composable
private fun TutorialScreenshot(illustration: GuideIllustration, onOpenImage: () -> Unit) {
    val resourcePath = guideScreenshotResource(illustration)
    val screenshot = remember(resourcePath) { loadGuideScreenshot(resourcePath) }
    Surface(
        modifier = Modifier.fillMaxWidth().aspectRatio(1902f / 1221f),
        color = Color(0xFFF8FAFC),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, GuideBorder),
        onClick = onOpenImage,
    ) {
        Box(Modifier.fillMaxSize()) {
            Image(
                bitmap = screenshot,
                contentDescription = "${illustration.name} 对应的实际应用界面",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
            )
            Surface(
                modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp),
                color = Color.Black.copy(alpha = 0.58f),
                contentColor = Color.White,
                shape = RoundedCornerShape(6.dp),
            ) {
                Text("点击查看大图", modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

/**
 * 在独立窗口中按可用空间完整展示教程图片，便于阅读人工标注文字和箭头。
 *
 * @param illustration 需要查看的教程业务阶段。
 * @param onDismiss 关闭大图窗口的回调；不会关闭其下方的教程步骤窗口。
 * @throws IllegalStateException 对应图片未打包或无法解码时由 [loadGuideScreenshot] 抛出。
 */
@Composable
private fun TutorialImagePreview(illustration: GuideIllustration, onDismiss: () -> Unit) {
    val resourcePath = guideScreenshotResource(illustration)
    val screenshot = remember(resourcePath) { loadGuideScreenshot(resourcePath) }
    val dialogState = rememberDialogState(width = 1400.dp, height = 900.dp)
    DialogWindow(
        onCloseRequest = onDismiss,
        state = dialogState,
        title = "教程大图",
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFFF8FAFC)) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("真实界面操作图", modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }
                HorizontalDivider(color = GuideBorder)
                Image(
                    bitmap = screenshot,
                    contentDescription = "${illustration.name} 教程大图",
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(12.dp),
                    contentScale = ContentScale.Fit,
                )
            }
        }
    }
}

/**
 * 返回业务阶段对应的真实页面图片资源。
 *
 * @param illustration 稳定业务阶段；多个同页步骤允许复用同一图片。
 * @return 以 `/guide/` 开头且应随安装包发布的绝对 classpath 路径。
 */
internal fun guideScreenshotResource(illustration: GuideIllustration): String =
    when (illustration) {
        GuideIllustration.PROJECT_REGISTRATION,
        GuideIllustration.SCAN_RESULT,
        GuideIllustration.CONCEPT_MODEL -> "/guide/quick-start-project.png"

        GuideIllustration.ARTIFACT_LIBRARY -> "/guide/quick-start-skill-library.png"
        GuideIllustration.MCP_LIBRARY -> "/guide/quick-start-mcp-library.png"
        GuideIllustration.RULE_LIBRARY -> "/guide/quick-start-rule-library.png"
        GuideIllustration.ORCHESTRATION -> "/guide/quick-start-orchestration.png"

        GuideIllustration.PLAN_REVIEW,
        GuideIllustration.CONFLICT_REVIEW -> "/guide/quick-start-plan.png"
    }

/**
 * 从安装包 classpath 解码教程页面图片。
 *
 * @param resourcePath 以 `/guide/` 开头的绝对 classpath 路径，不可为空。
 * @return 可直接交给 Compose [Image] 的不可变位图。
 * @throws IllegalStateException 资源未进入安装包或 PNG 内容损坏时抛出；函数不访问文件系统和网络。
 */
private fun loadGuideScreenshot(resourcePath: String): ImageBitmap {
    val bytes = GuideTutorial::class.java.getResourceAsStream(resourcePath)?.use { input -> input.readBytes() }
        ?: error("指南页面图片资源不存在：$resourcePath")
    return runCatching { SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap() }
        .getOrElse { cause -> throw IllegalStateException("指南页面图片无法解码：$resourcePath", cause) }
}

/**
 * 指南页底部的次级帮助入口。
 *
 * 安全边界和更新日志都对理解产品有价值，但不应与首次同步主流程争夺注意力，因此使用并列的小型
 * 入口卡而不是新增顶部区块。安全边界保持纯静态；更新日志由弹窗在用户打开后检查公开 Release。
 *
 * @param onShowSafety 打开安全边界说明的回调。
 * @param onShowChangelog 打开当前安装包更新摘要的回调。
 */
@Composable
private fun GuideResourceSection(
    onShowSafety: () -> Unit,
    onShowChangelog: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onShowChangelog) {
            Icon(Icons.Outlined.History, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("更新日志")
        }
        Spacer(Modifier.width(8.dp))
        TextButton(onClick = onShowSafety) {
            Icon(Icons.Outlined.Shield, contentDescription = null, modifier = Modifier.size(18.dp), tint = GuideSafety)
            Spacer(Modifier.width(6.dp))
            Text("安全边界", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * V1.0.5 安装包的内置更新摘要。
 *
 * 版本号由 Gradle 生成资源在弹窗标题区展示，列表只描述本次能力变化，避免下一次改版本时标题与
 * 构建资源不一致。内容必须与根目录 `UpdateNotes.md` 的用户可见语义保持一致，但压缩为弹窗可读长度。
 */
internal val guideReleaseNotes = listOf(
    "同名 Skill 从项目、用户、本地目录、ZIP 或 GitHub 仓库导入中央库时，内容不同会先展示文件级和逐行 Diff。",
    "中央 Skill 导入确认绑定中央与待导入内容的完整 Hash；任一侧变化后必须重新查看 Diff，取消不会写入 Revision 或 SQLite。",
    "GitHub Skill 仓库确认重试仍会重新下载并复核发现阶段 Hash，避免把过期远端快照直接写入中央库。",
    "“全部副本”右键移除支持按当前勾选项批量处理项目级和用户级 Skill；右击未勾选行仍只处理该行。",
    "批量移除仍逐项保留独立 Hash 复核、备份、审计和失败边界，并在完成后刷新受影响的项目或用户级列表。",
    "右键菜单在列表刷新、排序或连续删除后读取最新状态，减少需要切换页面才能继续操作的情况。",
    "数据库结构未变化；新安装继续使用 B4，已有数据库仍按 V1→V4 迁移链启动。",
)

/**
 * 更新日志弹窗同时展示随安装包发布的静态摘要和最新 GitHub 正式 Release 检测结果。
 *
 * @param updateService 只读检查 GitHub Release 的应用服务，用于展示当前安装包版本。
 * @param updateResult 根组件共享的最近一次启动或手动检查结果。
 * @param isUpdateChecking 是否已有检查正在执行，用于防止重复请求。
 * @param onUpdateCheckRequested 用户主动重新检查时的根组件回调。
 * @param ignoredVersion 用户已经忽略的最高远端版本；用于决定是否仍展示忽略按钮。
 * @param isIgnoringUpdate 是否正在原子保存忽略版本。
 * @param ignoreUpdateError 忽略保存失败时的受限错误文本。
 * @param onIgnoreUpdateRequested 用户点击忽略当前远端版本时的回调。
 * @param onDismiss 关闭弹窗的回调；不会修改版本状态或写入“已读”记录。
 */
@Composable
internal fun ChangelogDialog(
    updateService: ApplicationUpdateService,
    updateResult: ApplicationUpdateCheckResult?,
    isUpdateChecking: Boolean,
    onUpdateCheckRequested: () -> Unit,
    ignoredVersion: ApplicationVersion?,
    isIgnoringUpdate: Boolean,
    ignoreUpdateError: String?,
    onIgnoreUpdateRequested: (ApplicationVersion) -> Unit,
    onDismiss: () -> Unit,
) {
    val currentVersion = remember(updateService) { updateService.currentVersionOrNull()?.toString() }
    val availableUpdate = updateResult as? ApplicationUpdateCheckResult.UpdateAvailable
    val canIgnoreCurrentUpdate = shouldNotifyApplicationUpdate(updateResult, ignoredVersion)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("更新日志") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    currentVersion?.let { "当前安装包 v$it 摘要" } ?: "当前安装包摘要",
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                )
                guideReleaseNotes.forEach { note ->
                    Row(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.Top) {
                        Icon(
                            Icons.Outlined.CheckCircle,
                            contentDescription = null,
                            modifier = Modifier.size(17.dp),
                            tint = GuideSafety
                        )
                        Text(note, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    }
                }
                Text(
                    "更新日志描述产品能力变化，不代表当前项目已执行扫描或同步。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
                ApplicationUpdatePanel(
                    service = updateService,
                    result = updateResult,
                    isChecking = isUpdateChecking,
                    onCheckRequested = onUpdateCheckRequested,
                )
                if (availableUpdate != null && !canIgnoreCurrentUpdate && ignoredVersion != null) {
                    Text(
                        "已忽略 v${availableUpdate.release.version} 的更新提示；检测到更高版本时会再次提醒。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                ignoreUpdateError?.let { message ->
                    Text(
                        "忽略更新失败：$message",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
        dismissButton = if (canIgnoreCurrentUpdate && availableUpdate != null) {
            {
                TextButton(
                    onClick = { onIgnoreUpdateRequested(availableUpdate.release.version) },
                    enabled = !isIgnoringUpdate && !isUpdateChecking,
                ) {
                    Text(if (isIgnoringUpdate) "正在忽略…" else "忽略当前版本更新")
                }
            }
        } else {
            null
        },
    )
}

/**
 * 展示全应用最重要的安全边界。
 *
 * @param onDismiss 关闭只读说明窗口的回调；窗口不读取现场，因此不能声称某个项目已经安全。
 */
@Composable
private fun SafetyBoundaryDialog(onDismiss: () -> Unit) {
    val boundaries = listOf(
        "扫描与生成计划均为只读，不会直接修改项目文件。",
        "建立或取消订阅只改变关系元数据，不等于执行同步。",
        "执行前会按订阅 ID 重新规划，并再次复核中央、目标、路径与 Hash。",
        "无法证明的本地修改或冲突会被阻断，不会猜测覆盖现场。",
        "真实写入使用备份、同父 staging 与严格 ATOMIC_MOVE；失败时按协议回滚。",
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("安全边界") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                boundaries.forEach { boundary ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
                        Icon(
                            imageVector = Icons.Outlined.Shield,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = GuideSafety,
                        )
                        Text(boundary, modifier = Modifier.weight(1f))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("知道了") } },
        containerColor = GuideSafetyContainer,
    )
}
