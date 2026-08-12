package com.ttxp.aisync.ui.projects

import androidx.compose.ui.unit.dp
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserConfigurationArtifact
import com.ttxp.aisync.domain.UserConfigurationArtifactGroup
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * 验证项目配置详情抽屉的纯尺寸规则和稳定目标身份。
 *
 * 测试不组合 Compose 窗口、不启动文件管理器，也不调用制品库导航；只验证与拖拽交互有关的无副作用
 * 计算，保证保留页面进入 0×0 布局或用户把窗口缩小时不会产生抽屉溢出。
 */
class ProjectConfigurationDrawerPresentationTest {
    /**
     * 场景：项目配置首个作用域会包含一致、不一致和待检查等全部可观察关系。
     * 预期：入口称为“全部配置”，且不生成没有领域状态支撑的“无效配置”分类。
     */
    @Test
    fun `labels complete project scope as all configurations`() {
        assertEquals("全部配置", ProjectConfigurationView.ALL.displayName)
        assertFalse(ProjectConfigurationView.entries.any { view -> view.displayName == "无效配置" })
    }

    /**
     * 场景：用户首次进入一个已登记项目，尚未主动选择其它作用域。
     * 预期：默认选中“项目级”，且三种独立工具列使用明确的“支持/不支持”文案。
     */
    @Test
    fun `defaults to project scope and exposes explicit tool support labels`() {
        assertEquals(ProjectConfigurationView.PROJECT, DefaultProjectConfigurationView)
        assertEquals("支持", projectToolSupportLabel(true))
        assertEquals("不支持", projectToolSupportLabel(false))
    }

    /**
     * 场景：统一抽屉可能展示项目级来源、用户级来源，或项目已在后台被移除。
     * 预期：同步按钮只有在项目和项目物理来源同时存在时可点击；其它情况保留按钮但保持禁用。
     */
    @Test
    fun `enables sync only for a selected project source in an existing project`() {
        assertEquals(true, isProjectConfigurationSyncEnabled(true, true))
        assertEquals(false, isProjectConfigurationSyncEnabled(true, false))
        assertEquals(false, isProjectConfigurationSyncEnabled(false, true))
        assertEquals(false, isProjectConfigurationSyncEnabled(false, false))
    }

    /**
     * 场景：用户逻辑 Skill 尚缺 Claude、三种工具都已有，或当前条目是不可直接转换的 Rule。
     * 预期：只有 Skill/MCP 且至少缺一个用户级工具时开放“补齐用户级”入口。
     */
    @Test
    fun `enables user sync only for supported artifacts with a missing tool`() {
        assertEquals(true, isUserConfigurationSyncEnabled(userArtifactGroup()))
        assertEquals(
            false,
            isUserConfigurationSyncEnabled(
                UserConfigurationArtifactGroup(
                    name = "define-goal",
                    type = ArtifactType.SKILL,
                    sources = listOf(
                        userArtifact().copy(tools = ToolType.entries.toSet()),
                    ),
                ),
            ),
        )
        assertEquals(
            false,
            isUserConfigurationSyncEnabled(
                UserConfigurationArtifactGroup(
                    name = "team-style",
                    type = ArtifactType.RULE,
                    sources = listOf(
                        userArtifact().copy(
                            name = "team-style",
                            type = ArtifactType.RULE,
                            path = Path.of("C:/Users/test/.claude/rules/team-style.md"),
                        ),
                    ),
                ),
            ),
        )
    }

    /**
     * 场景：项目页离开导航、处于零尺寸保留布局、没有目标，以及正常打开详情。
     * 预期：只有活动、正尺寸且已经选择配置时才组合覆盖抽屉。
     */
    @Test
    fun `composes drawer only for active positive sized page with target`() {
        assertEquals(false, shouldComposeProjectConfigurationDrawer(false, 1000.dp, 700.dp, true))
        assertEquals(false, shouldComposeProjectConfigurationDrawer(true, 0.dp, 700.dp, true))
        assertEquals(false, shouldComposeProjectConfigurationDrawer(true, 1000.dp, 0.dp, true))
        assertEquals(false, shouldComposeProjectConfigurationDrawer(true, 1000.dp, 700.dp, false))
        assertEquals(true, shouldComposeProjectConfigurationDrawer(true, 1000.dp, 700.dp, true))
    }

    /**
     * 场景：用户从左边缘向左/向右拖动，并把主窗口缩到小于抽屉最小宽度。
     * 预期：常规窗口限制在 360–860dp；窄窗口自动使用全部可用宽度而不抛出无效区间。
     */
    @Test
    fun `resizes drawer width within page aware bounds`() {
        assertEquals(600.dp, resizeProjectConfigurationDrawerWidth(520.dp, -80f, 1000.dp))
        assertEquals(360.dp, resizeProjectConfigurationDrawerWidth(400.dp, 100f, 1000.dp))
        assertEquals(860.dp, resizeProjectConfigurationDrawerWidth(820.dp, -100f, 1000.dp))
        assertEquals(300.dp, resolveProjectConfigurationDrawerWidth(520.dp, 300.dp))
    }

    /**
     * 场景：用户上下拖动抽屉上边缘，或抓住左上角同时向左上方拖动。
     * 预期：底边固定，向上扩大、向下缩小；双轴调整在一次计算中同时更新宽高。
     */
    @Test
    fun `resizes drawer height and top left corner`() {
        assertEquals(680.dp, resizeProjectConfigurationDrawerHeight(600.dp, -80f, 800.dp))
        assertEquals(500.dp, resizeProjectConfigurationDrawerHeight(600.dp, 100f, 800.dp))
        assertEquals(
            600.dp to 700.dp,
            resizeProjectConfigurationDrawerFromTopLeft(
                currentWidth = 520.dp,
                currentHeight = 600.dp,
                horizontalDeltaDp = -80f,
                verticalDeltaDp = -100f,
                availableWidth = 1000.dp,
                availableHeight = 800.dp,
            ),
        )
    }

    /**
     * 场景：同一个用户制品目标在列表重组后由等价快照重新创建。
     * 预期：稳定键由类型和真实路径组成，不依赖对象地址或列表位置，抽屉内部选择可正确重置/保留。
     */
    @Test
    fun `builds stable key from user artifact identity`() {
        val first = ProjectConfigurationDrawerTarget.UserArtifact(userArtifactGroup())
        val reloaded = ProjectConfigurationDrawerTarget.UserArtifact(userArtifactGroup())

        assertEquals(first.stableKey(), reloaded.stableKey())
    }

    /** 构造一个包含单一物理来源的用户 Skill 逻辑分组。 */
    private fun userArtifactGroup(): UserConfigurationArtifactGroup = UserConfigurationArtifactGroup(
        name = "define-goal",
        type = ArtifactType.SKILL,
        sources = listOf(userArtifact()),
    )

    /** 构造一个不访问磁盘的用户 Skill 快照。 */
    private fun userArtifact(): UserConfigurationArtifact = UserConfigurationArtifact(
        name = "define-goal",
        type = ArtifactType.SKILL,
        tools = setOf(ToolType.CODEX, ToolType.CURSOR),
        path = Path.of("C:/Users/test/.agents/skills/define-goal"),
        contentFingerprint = "a".repeat(64),
        recognitionReason = "测试共享用户 Skill",
    )
}
