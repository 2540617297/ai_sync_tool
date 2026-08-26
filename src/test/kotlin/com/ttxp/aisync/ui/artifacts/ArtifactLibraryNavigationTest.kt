package com.ttxp.aisync.ui.artifacts

import com.ttxp.aisync.application.CentralUserMcpSyncState
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.ArtifactNamespace
import com.ttxp.aisync.domain.CentralArtifact
import com.ttxp.aisync.domain.DiscoveredMcpGroup
import com.ttxp.aisync.domain.DiscoveredMcpLibraryState
import com.ttxp.aisync.domain.McpServerDefinition
import com.ttxp.aisync.domain.McpServerOccurrence
import com.ttxp.aisync.domain.McpTransport
import com.ttxp.aisync.domain.McpDifference
import com.ttxp.aisync.domain.McpDifferenceType
import com.ttxp.aisync.domain.SkillVariantLineChangeType
import com.ttxp.aisync.domain.SkillComparisonGroup
import com.ttxp.aisync.domain.SkillOccurrence
import com.ttxp.aisync.domain.SkillVariantSource
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserConfigurationArtifact
import com.ttxp.aisync.domain.UserConfigurationArtifactGroup
import java.nio.file.Path
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 验证制品库可见页签与领域支持类型同步，防止内容页面存在但用户没有导航入口。 */
class ArtifactLibraryNavigationTest {
    /**
     * 验证目标：中部副本面板的 Tips 完整覆盖设置页定义的三端 Skill 目录关系。
     * 场景：用户需要从简短提示判断一个物理目录会被哪些工具发现。
     * 输入：读取 UI 使用的静态提示正文，不启动 Compose 窗口或访问真实用户目录。
     * 预期：Codex、Cursor、Claude 和四个标准目录均被明确列出，且提示区分兼容读取与副本归属。
     */
    @Test
    fun `skill copy tips summarize tool directory discovery`() {
        listOf(
            "Codex",
            "Cursor",
            "Claude",
            ".agents/skills",
            ".codex/skills",
            ".cursor/skills",
            ".claude/skills",
            "兼容读取不会额外生成副本",
        ).forEach { expected ->
            assertTrue(SkillDirectoryDiscoveryTipText.contains(expected), "Tips 缺少目录发现说明：$expected")
        }
    }

    /**
     * 场景：当前应用同时支持 Skill、MCP、Rule 三类中央制品。
     * 预期：制品库页签按领域枚举顺序完整展示三个类型，MCP 不得被旧版二项硬编码遗漏。
     */
    @Test
    fun `shows every supported artifact type including mcp`() {
        assertEquals(
            listOf(ArtifactType.SKILL, ArtifactType.MCP, ArtifactType.RULE),
            artifactLibraryVisibleTypes,
        )
    }

    /**
     * 场景：项目详情传入保留原始大小写的 Skill 名称，而制品库分组键已经归一化。
     * 预期：名称匹配忽略大小写和首尾空白；不存在的名称不回退到其它分组。
     */
    @Test
    fun `locates the exact skill group requested by project details`() {
        val groups = listOf(
            libraryGroup("release-note", "Release-Note"),
            libraryGroup("db-query", "DB Query"),
        )

        assertEquals("db-query", findSkillGroupForNavigation(groups, "  db query ")?.normalizedName)
        assertNull(findSkillGroupForNavigation(groups, "unknown-skill"))
    }

    /**
     * 场景：用户从右侧中央制品库依次点击有项目副本和没有项目副本的 Skill。
     * 预期：仅按规范化名称选择同名项目分组；无匹配时返回空，由界面清除旧分组而不展示错误副本。
     */
    @Test
    fun `links a selected central skill to its project copy group`() {
        val groups = listOf(
            libraryGroup("release-note", "Release Note"),
            libraryGroup("db-query", "DB Query"),
        )

        assertEquals(
            groups[1],
            findSkillGroupForCentralArtifact(groups, centralArtifact("db-query")),
        )
        assertNull(findSkillGroupForCentralArtifact(groups, centralArtifact("not-installed")))
    }

    /**
     * 验证目标：覆盖应用刚打开时中央列表先于用户级 Skill 扫描完成的异步顺序。
     * 场景：用户立即点击右侧 `flux-git-pr-workflow`，首次匹配时左侧分组为空，随后用户扫描返回同名组。
     * 输入：同一中央 Skill，以及加载前后的两份左侧分组快照。
     * 预期：首次允许返回空供界面暂存请求；分组到达后使用同一规范化名称即可恢复精确定位。
     */
    @Test
    fun `recovers central skill link after user groups finish loading`() {
        val central = centralArtifact("flux-git-pr-workflow")

        assertNull(findSkillGroupForCentralArtifact(emptyList(), central))
        val loadedGroup = libraryGroup("flux-git-pr-workflow", "flux-git-pr-workflow")
        assertEquals(
            loadedGroup,
            findSkillGroupForCentralArtifact(listOf(loadedGroup), central),
        )
    }

    /**
     * 场景：其它协议制品与项目 Skill 使用了相同规范化名称。
     * 预期：三栏联动严格限定 Skill，不能因为重名把 MCP/Rule 点击错误映射为项目 Skill。
     */
    @Test
    fun `does not link a non-skill central artifact to a skill group`() {
        val groups = listOf(
            libraryGroup("db-query", "DB Query"),
        )
        val mcpArtifact = centralArtifact("db-query").copy(type = ArtifactType.MCP)

        assertNull(findSkillGroupForCentralArtifact(groups, mcpArtifact))
    }

    /**
     * 场景：用户从左侧归集选择一个已经入库的 Skill，同时中央快照还包含同名 MCP 与其它 Skill。
     * 预期：反向联动只定位规范化名称完全一致的中央 Skill；未入库分组和空选择都清空右侧目标，
     * 不能继续高亮上一次中央制品。
     */
    @Test
    fun `links a selected skill group back to the exact central skill`() {
        val targetGroup = libraryGroup("db-query", "DB Query")
        val targetSkill = centralArtifact("db-query")
        val sameNameMcp = targetSkill.copy(id = "mcp-db-query", type = ArtifactType.MCP)
        val artifacts = listOf(sameNameMcp, centralArtifact("release-note"), targetSkill)

        assertEquals(targetSkill, findCentralArtifactForSkillGroup(artifacts, targetGroup))
        assertNull(findCentralArtifactForSkillGroup(artifacts, libraryGroup("missing", "Missing")))
        assertNull(findCentralArtifactForSkillGroup(artifacts, null))
    }

    /**
     * 场景：用户分别在项目 Skill 归集和 local 中央制品库输入大小写不同、带空白的名称片段。
     * 预期：两个搜索框均忽略大小写与首尾空白，只保留名称匹配项；空查询保持原列表顺序。
     */
    @Test
    fun `filters project groups and central skills by name`() {
        val groups = listOf(
            libraryGroup("release-note", "Release Note"),
            libraryGroup("db-query", "DB Query"),
        )
        val centralSkills = listOf(
            centralArtifact("release-note"),
            centralArtifact("db-query"),
        )

        assertEquals(listOf(groups[0]), filterSkillLibrarySourceGroups(groups, " RELEASE "))
        assertEquals(listOf(centralSkills[1]), filterCentralSkills(centralSkills, "QUERY"))
        assertEquals(groups, filterSkillLibrarySourceGroups(groups, " "))
        assertEquals(centralSkills, filterCentralSkills(centralSkills, ""))
    }

    /**
     * 场景：中央制品库当前高亮 A，用户直接右键另一行 B。
     * 预期：B 的选择回调必须先于菜单打开执行，使菜单出现瞬间行背景和 Revision 上下文已经切换，
     * 不能等用户点击某个菜单项后才改变选择。
     */
    @Test
    fun `selects central skill before opening its context menu`() {
        val target = centralArtifact("right-click-target")
        val events = mutableListOf<String>()

        selectCentralArtifactBeforeOpeningContextMenu(
            artifact = target,
            onArtifactSelected = { artifact -> events += "selected:${artifact.id}" },
            openMenu = { events += "menu-opened" },
        )

        assertEquals(listOf("selected:${target.id}", "menu-opened"), events)
    }

    /**
     * 场景：同名 Skill 同时存在于项目和用户目录，另一个 Skill 只存在于用户目录。
     * 预期：制品库左侧形成两个逻辑组；同名组保留两种来源并用两个 Hash 标记变体，用户独有项也
     * 能进入左侧归集和中间“全部副本”面板。
     */
    @Test
    fun `merges project and user skills while retaining user-only groups`() {
        val projectOccurrence = com.ttxp.aisync.domain.SkillOccurrence(
            projectId = "project-order",
            projectName = "order",
            name = "review",
            tool = ToolType.CODEX,
            path = Path.of("C:/workspace/order/.codex/skills/review"),
            checksum = "project-hash",
        )
        val projectGroups = listOf(
            SkillComparisonGroup("review", "review", listOf(projectOccurrence), setOf("project-hash")),
        )
        val userGroups = listOf(
            userSkillGroup("review", ToolType.CURSOR, "C:/Users/test/.cursor/skills/review", "user-hash"),
            userSkillGroup("personal", ToolType.CLAUDE, "C:/Users/test/.claude/skills/personal", "personal-hash"),
        )

        val merged = mergeSkillLibrarySourceGroups(projectGroups, userGroups)
        val review = merged.single { group -> group.normalizedName == "review" }
        val personal = merged.single { group -> group.normalizedName == "personal" }

        assertEquals(1, review.projectOccurrences.size)
        assertEquals(1, review.userSources.size)
        assertEquals(setOf("project-hash", "user-hash"), review.distinctHashes)
        assertEquals(com.ttxp.aisync.domain.SkillComparisonState.VARIANTS, review.state)
        assertEquals(0, personal.projectOccurrences.size)
        assertEquals(1, personal.userSources.size)
    }

    /**
     * 场景：用户在“全部副本”中勾选多个用户级/项目级副本，并直接右键其中一个已勾选行选择移除。
     * 预期：移除动作使用全部已勾选的非中央来源，顺序与勾选顺序一致，供确认弹窗批量展示。
     */
    @Test
    fun `uses checked skill copies for batch removal when right clicking a checked row`() {
        val user = SkillVariantSource.User(userSkill("review", ToolType.CODEX, "C:/Users/test/.codex/skills/review"))
        val project = SkillVariantSource.Project(projectOccurrence("review", ToolType.CURSOR))
        val sourcesByKey = listOf(user, project).associateBy(::skillVariantSourceIdentity)
        val selectedKeys = listOf(
            skillVariantSourceIdentity(user),
            skillVariantSourceIdentity(project),
        )

        assertEquals(
            listOf(user, project),
            skillRemovalSourcesForContextMenu(
                rightClickedSource = project,
                selectedOccurrenceKeys = selectedKeys,
                sourcesByKey = sourcesByKey,
            ),
        )
    }

    /**
     * 场景：用户保留了之前用于 Diff 的勾选，但这次右键点击的是另一条未勾选副本。
     * 预期：移除动作只绑定被右击行，避免旧勾选把删除范围意外扩大。
     */
    @Test
    fun `removes only right clicked skill copy when the row is not checked`() {
        val selected = SkillVariantSource.User(userSkill("review", ToolType.CODEX, "C:/Users/test/.codex/skills/review"))
        val rightClicked = SkillVariantSource.Project(projectOccurrence("review", ToolType.CURSOR))
        val sourcesByKey = listOf(selected, rightClicked).associateBy(::skillVariantSourceIdentity)

        assertEquals(
            listOf(rightClicked),
            skillRemovalSourcesForContextMenu(
                rightClickedSource = rightClicked,
                selectedOccurrenceKeys = listOf(skillVariantSourceIdentity(selected)),
                sourcesByKey = sourcesByKey,
            ),
        )
    }

    /**
     * 场景：中央库同时存在 ACTIVE Skill、已停用 Skill 和一个同名 MCP。
     *
     * 预期：左侧 Skill 归集标签只消费 Skill 记录，并区分“已入库”与“已停用”；
     * 同名 MCP 不得让未入库 Skill 误显示标签。
     */
    @Test
    fun `maps central skill presence labels without matching other artifact types`() {
        val active = centralArtifact("review")
        val inactive = centralArtifact("personal").copy(
            activeVersionId = null,
            activeCatalogRevision = null,
            activeContentHash = null,
        )
        val sameNameMcp = centralArtifact("mcp-only").copy(type = ArtifactType.MCP)

        val states = centralSkillLibraryStates(listOf(active, inactive, sameNameMcp))

        assertEquals(CentralSkillLibraryState.ACTIVE, states["review"])
        assertEquals(CentralSkillLibraryState.INACTIVE, states["personal"])
        assertNull(states["mcp-only"])
    }

    /**
     * 场景：左侧 Skill 归集同时包含用户独有、项目独有和两级共有分组，其中部分名称已有中央
     * ACTIVE Revision，另一个中央记录已经停用。
     *
     * 预期：“用户级/项目级”按是否存在对应物理来源筛选，共有项同时进入两类；“已入库”只匹配
     * ACTIVE 中央 Skill，已停用记录不能混入，且所有筛选都保持原列表顺序。
     */
    @Test
    fun `filters skill groups by user project and active central scope`() {
        val shared = projectSkillGroup("shared").copy(
            userSources = libraryGroup("shared", "shared").userSources,
        )
        val userOnly = libraryGroup("user-only", "user-only")
        val projectOnly = projectSkillGroup("project-only")
        val groups = listOf(shared, userOnly, projectOnly)
        val centralStates = mapOf(
            "shared" to CentralSkillLibraryState.ACTIVE,
            "user-only" to CentralSkillLibraryState.INACTIVE,
            "project-only" to CentralSkillLibraryState.ACTIVE,
        )

        assertEquals(groups, filterSkillLibraryGroupsByScope(groups, SkillGroupScopeFilter.ALL, centralStates))
        assertEquals(
            listOf(shared, userOnly),
            filterSkillLibraryGroupsByScope(groups, SkillGroupScopeFilter.USER, centralStates),
        )
        assertEquals(
            listOf(shared, projectOnly),
            filterSkillLibraryGroupsByScope(groups, SkillGroupScopeFilter.PROJECT, centralStates),
        )
        assertEquals(
            listOf(shared, projectOnly),
            filterSkillLibraryGroupsByScope(groups, SkillGroupScopeFilter.IMPORTED, centralStates),
        )
    }

    /**
     * 场景：MCP 项目发现弹窗分别按详情预填名称和用户输入的项目名查询。
     * 预期：查询不区分大小写，只保留名称、传输类型、来源项目或工具命中的分组。
     */
    @Test
    fun `filters mcp discoveries using name transport project and tool`() {
        val filesystem = mcpGroup("filesystem", McpTransport.STDIO, "WMS", ToolType.CODEX)
        val issueTracker = mcpGroup("issue-tracker", McpTransport.HTTP, "TMS", ToolType.CURSOR)
        val groups = listOf(filesystem, issueTracker)

        assertEquals(listOf(filesystem), filterDiscoveredMcps(groups, "FILEsystem"))
        assertEquals(listOf(issueTracker), filterDiscoveredMcps(groups, "http"))
        assertEquals(listOf(issueTracker), filterDiscoveredMcps(groups, "tms"))
        assertEquals(listOf(filesystem), filterDiscoveredMcps(groups, "codex"))
        assertEquals(groups, filterDiscoveredMcps(groups, " "))
    }

    /**
     * 场景：同一个中央 MCP 在两个项目扫描缓存中被引用，且项目发现入口已经加载逻辑分组。
     *
     * 预期：按钮显示逻辑发现数量；右侧“项目”关系按中央制品 ID 收集两个真实项目来源，而未关联
     * 中央制品的发现结果不会被误算为该中央 MCP 的依赖项目。
     */
    @Test
    fun `counts mcp discoveries and maps project references to central artifacts`() {
        val centralId = "central-flux-db"
        val wms = mcpGroup("flux-db", McpTransport.HTTP, "WMS", ToolType.CURSOR).copy(
            state = DiscoveredMcpLibraryState.SAME_AS_CENTRAL,
            centralArtifactId = centralId,
        )
        val tms = mcpGroup("flux-db", McpTransport.HTTP, "TMS", ToolType.CLAUDE).copy(
            state = DiscoveredMcpLibraryState.DIFFERENT_FROM_CENTRAL,
            centralArtifactId = centralId,
        )
        val unrelated = mcpGroup("filesystem", McpTransport.STDIO, "OMS", ToolType.CODEX)

        assertEquals("项目发现 (3)", mcpProjectDiscoveryButtonLabel(3))
        assertEquals("项目发现", mcpProjectDiscoveryButtonLabel(0))
        val references = mcpProjectReferencesByArtifact(listOf(wms, tms, unrelated))

        assertEquals(setOf(centralId), references.keys)
        assertEquals(listOf("TMS", "WMS"), references.getValue(centralId).map { it.projectName })
        assertEquals(
            listOf(
                DiscoveredMcpLibraryState.DIFFERENT_FROM_CENTRAL,
                DiscoveredMcpLibraryState.SAME_AS_CENTRAL,
            ),
            references.getValue(centralId).map { it.state },
        )
        assertTrue(
            mcpProjectsTabHasDifferenceTip(references.getValue(centralId), emptyMap()),
            "任一项目物理来源与中央 ACTIVE 不同时，项目页签必须显示红色 Tips 图标",
        )
        val matchingProjectReferences = references.getValue(centralId).filter { it.projectName == "WMS" }
        assertFalse(
            mcpProjectsTabHasDifferenceTip(matchingProjectReferences, emptyMap()),
            "全部项目来源均与中央一致时，项目页签不能误显示 Tips 图标",
        )
        assertTrue(
            mcpProjectsTabHasDifferenceTip(
                matchingProjectReferences,
                mapOf(ToolType.CURSOR to CentralUserMcpSyncState.DIFFERENT),
            ),
            "项目内容一致但对应工具用户级存在不同配置时，项目页签仍必须显示 Tips 图标",
        )
        assertFalse(
            mcpProjectsTabHasDifferenceTip(
                matchingProjectReferences,
                mapOf(ToolType.CODEX to CentralUserMcpSyncState.DIFFERENT),
            ),
            "未被当前项目引用的其它工具差异不能污染项目页签",
        )
        assertTrue(mcpDiscoveryCanCompareWithCentral(wms))
        assertTrue(mcpDiscoveryCanCompareWithCentral(tms))
        assertFalse(mcpDiscoveryCanCompareWithCentral(unrelated))
        assertFalse(
            mcpDiscoveryCanCompareWithCentral(
                wms.copy(state = DiscoveredMcpLibraryState.CENTRAL_INACTIVE),
            ),
            "中央停用时没有 ACTIVE 对比基准，项目发现对比按钮必须禁用",
        )
    }

    /**
     * 场景：显式刷新分别读取用户级配置与 MCP 制品库，其中任一来源可能独立失败。
     * 预期：全部成功时不展示错误；局部失败保留具体原因；双边失败按执行顺序合并，不能覆盖前一项。
     */
    @Test
    fun `reports independent mcp library refresh failures`() {
        assertNull(mcpLibraryRefreshFailureMessage(null, null))
        assertEquals(
            "用户配置被占用",
            mcpLibraryRefreshFailureMessage(IllegalStateException("用户配置被占用"), null),
        )
        assertEquals(
            "用户配置被占用；中央数据库不可读",
            mcpLibraryRefreshFailureMessage(
                userEnvironmentFailure = IllegalStateException("用户配置被占用"),
                libraryFailure = IllegalStateException("中央数据库不可读"),
            ),
        )
    }

    /**
     * 场景：项目 MCP 与中央 ACTIVE 一致，同时同工具用户级配置也与中央一致。
     * 预期：项目页签可以提示项目级配置可移除；任一侧存在差异时只能展示核对提示，不能给出删除建议。
     */
    @Test
    fun `suggests removing project mcp only when project and user level both match central`() {
        assertEquals(
            McpProjectUserLevelHint.REMOVABLE,
            mcpProjectUserLevelHint(
                DiscoveredMcpLibraryState.SAME_AS_CENTRAL,
                CentralUserMcpSyncState.SYNCED,
            ),
        )
        assertEquals(
            McpProjectUserLevelHint.SYNCED_PROJECT_DIFFERENT,
            mcpProjectUserLevelHint(
                DiscoveredMcpLibraryState.DIFFERENT_FROM_CENTRAL,
                CentralUserMcpSyncState.SYNCED,
            ),
        )
        assertEquals(
            McpProjectUserLevelHint.DIFFERENT,
            mcpProjectUserLevelHint(
                DiscoveredMcpLibraryState.SAME_AS_CENTRAL,
                CentralUserMcpSyncState.DIFFERENT,
            ),
        )
        assertEquals(
            McpProjectUserLevelHint.NOT_SYNCED,
            mcpProjectUserLevelHint(
                DiscoveredMcpLibraryState.SAME_AS_CENTRAL,
                CentralUserMcpSyncState.NOT_SYNCED,
            ),
        )
    }

    /**
     * 场景：同一项目同时存在 Codex、Cursor 两个 MCP 来源，只有 Cursor 用户级存在同名 Server。
     *
     * 预期：查看、对比、打开目录和项目级移除都归一为一个一级动作，并在二级工具项列出两个工具；
     * 用户级移除只列出已证明存在的 Cursor，不能为 Codex 生成危险入口。
     */
    @Test
    fun `groups mcp project context actions and filters user removal tools`() {
        val centralId = "central-flux-db"
        val groups = listOf(
            mcpGroup("flux-db", McpTransport.HTTP, "WMS", ToolType.CODEX).copy(
                state = DiscoveredMcpLibraryState.SAME_AS_CENTRAL,
                centralArtifactId = centralId,
            ),
            mcpGroup("flux-db", McpTransport.HTTP, "WMS", ToolType.CURSOR).copy(
                state = DiscoveredMcpLibraryState.SAME_AS_CENTRAL,
                centralArtifactId = centralId,
            ),
        )
        val referencesByTool = mcpProjectReferencesByTool(
            mcpProjectReferencesByArtifact(groups).getValue(centralId),
        )
        val userStates = mapOf(
            ToolType.CODEX to CentralUserMcpSyncState.NOT_SYNCED,
            ToolType.CURSOR to CentralUserMcpSyncState.DIFFERENT,
        )

        McpProjectContextAction.entries
            .filterNot { action ->
                action in setOf(McpProjectContextAction.COMPARE_USER, McpProjectContextAction.REMOVE_USER)
            }
            .forEach { action ->
                assertEquals(
                    listOf(ToolType.CODEX, ToolType.CURSOR),
                    mcpProjectContextTools(action, referencesByTool, userStates),
                    "$action 应在同一个一级动作下列出全部项目工具",
                )
            }
        assertEquals(
            listOf(ToolType.CURSOR),
            mcpProjectContextTools(McpProjectContextAction.REMOVE_USER, referencesByTool, userStates),
        )
        assertEquals(
            listOf(ToolType.CURSOR),
            mcpProjectContextTools(McpProjectContextAction.COMPARE_USER, referencesByTool, userStates),
            "对比用户级配置同样只能列出已证明存在同名 Server 的工具",
        )
    }

    /**
     * 场景：项目详情中的 MCP 配置条目名称与项目名称不同，并携带项目来源跳转到制品库。
     *
     * 预期：项目发现二级框使用项目名称作为预填查询；历史请求未携带项目名时仍回退制品名称。
     */
    @Test
    fun `prefills mcp discovery query with source project name`() {
        val currentRequest = ArtifactLibraryNavigationRequest(
            sequence = 1,
            artifactType = ArtifactType.MCP,
            artifactName = "mcp.json",
            projectName = "tmsv6-tm03-srv",
        )
        val legacyRequest = ArtifactLibraryNavigationRequest(
            sequence = 2,
            artifactType = ArtifactType.MCP,
            artifactName = "filesystem",
        )

        assertEquals("tmsv6-tm03-srv", mcpDiscoveryQueryForNavigation(currentRequest))
        assertEquals("filesystem", mcpDiscoveryQueryForNavigation(legacyRequest))
    }

    /**
     * 场景：中央比来源多一个显式 enabled 默认值和一个真正的扩展字段，同时完整 canonical 配置还
     * 包含未变化行。预期：原因说明区分“通常等效”和“实际差异”；双栏 Diff 保留全部上下文并准确
     * 标出左右独有行，使用户既能看懂原因，也能像文件对比一样核对完整配置。
     */
    @Test
    fun `explains mcp differences and builds complete canonical side by side diff`() {
        val enabled = mcpDifferencePresentation(
            McpDifference(McpDifferenceType.FIELD_CHANGED, "flux-db", "enabled", null, "true"),
        )
        val extension = mcpDifferencePresentation(
            McpDifference(
                McpDifferenceType.FIELD_CHANGED,
                "flux-db",
                "unknownFields.workspace",
                null,
                "\"central\"",
            ),
        )

        assertTrue(enabled.usuallyEquivalent)
        assertTrue(enabled.explanation.contains("默认都启用"))
        assertFalse(extension.usuallyEquivalent)
        assertTrue(extension.label.contains("workspace"))
        assertTrue(extension.explanation.contains("实际原因"))

        val diff = buildMcpCanonicalFileDiff(
            sourceText = "{\n  \"name\" : \"flux-db\",\n  \"enabled\" : true\n}",
            centralText = "{\n  \"name\" : \"flux-db\",\n  \"workspace\" : \"central\",\n  \"enabled\" : true\n}",
        )
        assertEquals(4, diff.previewLines.count { it.changeType == SkillVariantLineChangeType.CONTEXT })
        assertEquals(1, diff.previewLines.count { it.changeType == SkillVariantLineChangeType.RIGHT_ONLY })
        assertTrue(diff.previewLines.single { it.changeType == SkillVariantLineChangeType.RIGHT_ONLY }.text.contains("workspace"))
    }

    /**
     * 验证目标：项目 MCP 导入遇到过期扫描缓存后，只能重新绑定用户点击的同一物理来源。
     * 场景：刷新后的列表同时包含同名 Server 的其它项目、其它工具以及目标来源的新 Hash。
     * 输入：刷新前 occurrence 与混合顺序的刷新后候选；不访问真实文件或数据库。
     * 预期：返回四重身份完全一致且携带新 Hash 的来源；目标缺失或身份重复时安全返回空，绝不取首项。
     */
    @Test
    fun `rebinds exact mcp occurrence after refreshing stale project cache`() {
        val previous = mcpGroup(
            name = "database",
            transport = McpTransport.STDIO,
            projectName = "order-service",
            tool = ToolType.CURSOR,
        ).occurrences.single()
        val refreshed = previous.copy(sourceChecksum = "refreshed-hash")
        val otherProject = previous.copy(projectId = "other-project", projectName = "payment-service")
        val otherTool = previous.copy(tool = ToolType.CODEX)

        assertEquals(
            refreshed,
            findRefreshedMcpOccurrence(previous, listOf(otherProject, otherTool, refreshed)),
        )
        assertNull(findRefreshedMcpOccurrence(previous, listOf(otherProject, otherTool)))
        assertNull(findRefreshedMcpOccurrence(previous, listOf(refreshed, refreshed.copy())))
    }

    /**
     * 创建 MCP 项目发现测试夹具。路径和配置均为纯内存模型，不要求文件真实存在，也不会触发 IO。
     *
     * @param name MCP Server 名称，作为弹窗名称查询字段。
     * @param transport 脱敏统一模型中的传输类型。
     * @param projectName 来源项目显示名称，作为弹窗项目查询字段。
     * @param tool 发现该配置的 AI 工具，作为弹窗工具查询字段。
     * @return 包含单个项目副本、状态为未入库的发现分组。
     */
    private fun mcpGroup(
        name: String,
        transport: McpTransport,
        projectName: String,
        tool: ToolType,
    ): DiscoveredMcpGroup {
        val server = McpServerDefinition(
            name = name,
            transport = transport,
            command = null,
            arguments = emptyList(),
            url = null,
            workingDirectory = null,
            environment = emptyMap(),
            forwardedEnvironmentVariables = emptyList(),
            headers = emptyMap(),
            environmentHeaders = emptyMap(),
            bearerToken = null,
            enabled = null,
            required = null,
            enabledTools = emptyList(),
            disabledTools = emptyList(),
            unknownFields = emptyMap(),
        )
        return DiscoveredMcpGroup(
            name = name,
            transport = transport,
            contentHash = "hash-$name",
            occurrences = listOf(
                McpServerOccurrence(
                    projectId = "project-$projectName",
                    projectName = projectName,
                    tool = tool,
                    sourcePath = Path.of("C:/workspace/$projectName/mcp.json"),
                    sourceChecksum = "source-$name",
                    server = server,
                    warnings = emptyList(),
                ),
            ),
            state = DiscoveredMcpLibraryState.NOT_IMPORTED,
            centralArtifactId = null,
        )
    }

    /**
     * 创建名称可控的 local 中央 Skill 搜索夹具。
     *
     * @param name 制品名称，同时用作规范化名称和稳定测试 ID。
     * @return 具有 ACTIVE Revision 的最小中央 Skill；测试不读取中央快照。
     */
    private fun centralArtifact(name: String): CentralArtifact = CentralArtifact(
        id = "artifact-$name",
        namespace = ArtifactNamespace.LOCAL,
        type = ArtifactType.SKILL,
        name = name,
        normalizedName = name,
        storageKey = "storage-$name",
        activeVersionId = "revision-$name",
        activeCatalogRevision = 1,
        activeContentHash = "hash-$name",
        createdAt = Instant.EPOCH,
        updatedAt = Instant.EPOCH,
    )

    /**
     * 创建只用于三栏导航测试的统一 Skill 来源组。
     *
     * 空项目/用户来源在生产模型中不合法，因此这里放入一个最小用户物理来源；测试仅关心名称定位。
     */
    private fun libraryGroup(normalizedName: String, displayName: String): SkillLibrarySourceGroup =
        SkillLibrarySourceGroup(
            normalizedName = normalizedName,
            displayName = displayName,
            projectOccurrences = emptyList(),
            userSources = listOf(
                UserConfigurationArtifact(
                    name = displayName,
                    type = ArtifactType.SKILL,
                    tools = setOf(ToolType.CODEX),
                    path = Path.of("C:/Users/test/.codex/skills/$normalizedName"),
                    contentFingerprint = "hash-$normalizedName",
                    recognitionReason = "导航测试来源",
                ),
            ),
        )

    /**
     * 创建仅含一个 Codex 项目物理副本的 Skill 归集分组。
     *
     * 路径和 Hash 只参与纯内存筛选，不触发文件读取；来源数量用于验证“项目级”不会依赖中央状态。
     */
    private fun projectSkillGroup(name: String): SkillLibrarySourceGroup {
        val occurrence = SkillOccurrence(
            projectId = "project-$name",
            projectName = "project-$name",
            name = name,
            tool = ToolType.CODEX,
            path = Path.of("C:/workspace/project-$name/.codex/skills/$name"),
            checksum = "hash-$name",
        )
        return SkillLibrarySourceGroup(
            normalizedName = name,
            displayName = name,
            projectOccurrences = listOf(occurrence),
            userSources = emptyList(),
        )
    }

    /**
     * 创建项目级 Skill 物理副本模型。
     *
     * 路径与 Hash 仅作为 UI 纯函数身份输入，不要求真实存在。
     */
    private fun projectOccurrence(name: String, tool: ToolType): SkillOccurrence = SkillOccurrence(
        projectId = "project-$name-${tool.name.lowercase()}",
        projectName = "project-$name",
        name = name,
        tool = tool,
        path = Path.of("C:/workspace/project-$name/.codex/skills/$name-${tool.name.lowercase()}"),
        checksum = "hash-$name-${tool.name.lowercase()}",
    )

    /**
     * 创建用户级 Skill 物理副本模型。
     *
     * @param path 绝对路径文本；测试只验证选择范围，不读取文件系统。
     */
    private fun userSkill(name: String, tool: ToolType, path: String): UserConfigurationArtifact =
        UserConfigurationArtifact(
            name = name,
            type = ArtifactType.SKILL,
            tools = setOf(tool),
            path = Path.of(path),
            contentFingerprint = "hash-$name-${tool.name.lowercase()}",
            recognitionReason = "批量移除选择测试来源",
        )

    /**
     * 创建用户级 Skill 逻辑组，供项目/用户来源合并测试使用。
     *
     * @param fingerprint 固定测试 Hash，不要求满足真实 SHA-256 长度，因为合并逻辑只比较字符串身份。
     */
    private fun userSkillGroup(
        name: String,
        tool: ToolType,
        path: String,
        fingerprint: String,
    ): UserConfigurationArtifactGroup = UserConfigurationArtifactGroup(
        name = name,
        type = ArtifactType.SKILL,
        sources = listOf(
            UserConfigurationArtifact(
                name = name,
                type = ArtifactType.SKILL,
                tools = setOf(tool),
                path = Path.of(path),
                contentFingerprint = fingerprint,
                recognitionReason = "合并测试来源",
            ),
        ),
    )
}
