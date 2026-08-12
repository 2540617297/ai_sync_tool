package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactImportChange
import com.ttxp.aisync.domain.ManagedCursorSettings
import com.ttxp.aisync.domain.ManagedRuleDraft
import com.ttxp.aisync.domain.ManagedRuleKind
import com.ttxp.aisync.domain.RuleApplicationScope
import com.ttxp.aisync.domain.RuleRoutingHeadingLevel
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.CentralRegistryStorage
import com.ttxp.aisync.infrastructure.RuleTargetFormatRenderer
import com.ttxp.aisync.infrastructure.database.SqliteCentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 验证新版 Rule 管理纵向切片的中央持久化契约。
 *
 * 测试使用隔离数据库和 registry，不读取或修改用户真实 `~/.ai-sync-tool`、项目 Rule 或订阅。
 */
class ManagedRuleManagementTest {
    /**
     * 场景：早期数据的列表标题仍是旧名称，但 ACTIVE Revision 已使用另一目标文件主体。
     * 预期：列表和编辑草稿都以实际部署使用的 Revision 名称为准，避免打开编辑器后名称突变；该只读
     * 归一过程不创建 Revision，后续用户正常保存时才由中央库事务持久化统一后的名称。
     */
    @Test
    fun `uses active revision rule name consistently in list and editor for legacy metadata`() {
        val temp = Files.createTempDirectory("ai-sync-managed-rule-legacy-name-test")
        try {
            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val service = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(database),
                storage = CentralRegistryStorage(temp.resolve("registry")),
            )
            val created = service.saveManagedRule(
                ManagedRuleDraft(
                    title = "legacy-list-name",
                    kind = ManagedRuleKind.STANDARD_TEXT,
                    content = "# Legacy name\n",
                    supportedTools = setOf(ToolType.CODEX),
                    targetFileStem = "active-target-name",
                ),
            )

            // 模拟旧版本允许标题独立维护后遗留的错位记录；只改测试数据库，不触碰真实应用数据。
            database.connect().use { connection ->
                connection.prepareStatement("UPDATE artifact SET name = ?, normalized_name = ? WHERE id = ?").use { statement ->
                    statement.setString(1, "legacy-list-name")
                    statement.setString(2, "legacy-list-name")
                    statement.setString(3, created.artifact.id)
                    statement.executeUpdate()
                }
                connection.prepareStatement("UPDATE rule_artifact_metadata SET title = ? WHERE artifact_id = ?").use { statement ->
                    statement.setString(1, "legacy-list-name")
                    statement.setString(2, created.artifact.id)
                    statement.executeUpdate()
                }
            }

            val listed = service.listManagedRules().single()
            val editorDraft = service.loadManagedRuleDraft(created.artifact.id)
            assertEquals("active-target-name", listed.metadata.title)
            assertEquals(listed.metadata.title, editorDraft.title)
            assertEquals(listed.metadata.title, editorDraft.targetFileStem)
            assertEquals(1, service.listRevisions(created.artifact.id).size)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：手工创建标准 Rule，随后分别尝试修改内部 title 与 Rule 名称，再修改 Markdown 正文。
     * 预期：正文原样落在 content.md；内部 title 不再形成用户可见身份，只有 Rule 名称变化才创建 r2，
     * 正文再创建 r3；公开模型中不再存在与内容、路由无关的 Rule 标签字段。
     */
    @Test
    fun `stores markdown separately and rule name is the only visible identity`() {
        val temp = Files.createTempDirectory("ai-sync-managed-rule-test")
        try {
            val service = service(temp)
            val markdown = "# Java 规范\n\n第一行尾部保留两个空格  \n下一行\n"
            val created = service.saveManagedRule(
                ManagedRuleDraft(
                    title = "Java 开发规范",
                    kind = ManagedRuleKind.STANDARD_TEXT,
                    content = markdown,
                    supportedTools = ToolType.entries.toSet(),
                    targetFileStem = "java-development",
                    cursorSettings = ManagedCursorSettings(
                        fileName = "java-development.mdc",
                        description = null,
                        globs = listOf("**/*.java", "**/*.kt"),
                        alwaysApply = false,
                    ),
                    routingTitle = "Java 与 Kotlin 编码规范",
                    routingHeadingLevel = RuleRoutingHeadingLevel.LEVEL_2,
                    routingSummary = "Java 与 Kotlin 项目的通用开发约束。",
                ),
            )

            assertEquals(ArtifactImportChange.CREATED_REVISION, created.change)
            assertEquals(markdown, Files.readString(created.revision.storagePath.resolve("content.md")))
            assertTrue(Files.isRegularFile(created.revision.storagePath.resolve("rule.json")))
            assertFalse(Files.exists(created.revision.storagePath.resolve("source.mdc")))

            val originalDraft = service.loadManagedRuleDraft(created.artifact.id)
            assertEquals("java-development", originalDraft.targetFileStem)
            val ignoredTitleOnly = service.saveManagedRule(originalDraft.copy(title = "Java 通用开发规范"))
            assertEquals(ArtifactImportChange.NO_CHANGE, ignoredTitleOnly.change)
            assertEquals(1, service.listRevisions(created.artifact.id).size)

            val metadataOnly = service.saveManagedRule(originalDraft.copy(targetFileStem = "java-common"))
            assertEquals(ArtifactImportChange.CREATED_REVISION, metadataOnly.change)
            assertEquals(2, service.listRevisions(created.artifact.id).size)
            val afterMetadata = service.listManagedRules().single()
            assertEquals("java-common", afterMetadata.metadata.title)
            assertEquals(markdown, afterMetadata.activeContent?.content)
            // Rule 名称决定三端目标路径；独立 AGENTS 标题保持不变，但路径变化仍必须改变 ACTIVE Hash。
            assertTrue(created.revision.contentHash != afterMetadata.activeContentHash)
            assertEquals("Java 与 Kotlin 编码规范", afterMetadata.activeContent?.routingTitle)
            assertEquals(RuleRoutingHeadingLevel.LEVEL_2, afterMetadata.activeContent?.routingHeadingLevel)
            assertEquals("Java 与 Kotlin 项目的通用开发约束。", afterMetadata.activeContent?.routingSummary)
            assertEquals(RuleApplicationScope.DEFAULT, afterMetadata.activeContent?.applicationScope)
            val renderedMdc = RuleTargetFormatRenderer().render(
                requireNotNull(afterMetadata.activeContent).document,
                ToolType.CURSOR,
            ).bytes.toString(StandardCharsets.UTF_8)
            assertFalse(renderedMdc.contains("description:"))
            assertTrue(renderedMdc.contains("  - \"**/*.java\""))
            assertTrue(renderedMdc.contains("alwaysApply: false"))
            assertTrue(renderedMdc.endsWith(markdown))

            val changed = service.saveManagedRule(
                service.loadManagedRuleDraft(created.artifact.id).copy(content = "$markdown\n- 新增约束\n"),
            )
            assertEquals(ArtifactImportChange.CREATED_REVISION, changed.change)
            assertEquals(3L, changed.revision.catalogRevision)
            assertEquals(3, service.listRevisions(created.artifact.id).size)

            // 范围属于 AGENTS 路由协议；即使正文不变，从默认改为必输也必须产生独立 Revision。
            val required = service.saveManagedRule(
                service.loadManagedRuleDraft(created.artifact.id).copy(applicationScope = RuleApplicationScope.REQUIRED),
            )
            assertEquals(ArtifactImportChange.CREATED_REVISION, required.change)
            assertEquals(RuleApplicationScope.REQUIRED, service.listManagedRules().single().activeContent?.applicationScope)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：通过文件选择器语义导入一个包含 frontmatter、空行和尾随换行的 Cursor MDC。
     * 预期：source.mdc 与来源 UTF-8 字节完全一致；默认开放三端，description 成为路由概要；Revision
     * Hash 同时覆盖跨工具配置，Cursor 写回仍保持原文，Codex/Claude 得到可预期的投影。
     */
    @Test
    fun `preserves imported cursor mdc as authoritative source`() {
        val temp = Files.createTempDirectory("ai-sync-managed-mdc-test")
        try {
            val source = temp.resolve("review-rule.mdc")
            val mdc = "---\ndescription: Review rule\nalwaysApply: false\n---\n\n# Review\n\n- 检查边界\n"
            Files.writeString(source, mdc, StandardCharsets.UTF_8)
            val service = service(temp)

            val prepared = service.prepareCursorMdcImport(source)
            val imported = service.saveManagedRule(prepared)

            assertEquals(ManagedRuleKind.CURSOR_MDC, prepared.kind)
            assertEquals(ToolType.entries.toSet(), prepared.supportedTools)
            assertEquals("Review rule", prepared.routingSummary)
            assertEquals(
                Files.readAllBytes(source).toList(),
                Files.readAllBytes(imported.revision.storagePath.resolve("source.mdc")).toList(),
            )
            assertTrue(Files.readString(imported.revision.storagePath.resolve("content.md")).contains("# Review"))
            val listed = service.listManagedRules().single()
            assertEquals(mdc, listed.activeContent?.content)
            assertEquals(imported.revision.contentHash, listed.activeContentHash)
            assertEquals("review-rule", listed.activeContent?.routingTitle)
            assertEquals("Review rule", listed.activeContent?.routingSummary)

            val document = requireNotNull(listed.activeContent).document
            assertEquals(mdc, RuleTargetFormatRenderer().render(document, ToolType.CURSOR).bytes.toString(StandardCharsets.UTF_8))
            val codex = RuleTargetFormatRenderer().render(document, ToolType.CODEX).bytes.toString(StandardCharsets.UTF_8)
            assertTrue(codex.trimStart().startsWith("# Review"))
            assertFalse(codex.contains("description:"))
            val claude = RuleTargetFormatRenderer().render(document, ToolType.CLAUDE).bytes.toString(StandardCharsets.UTF_8)
            assertFalse(claude.contains("paths:"))

            // 仅修改路由配置也必须形成新 Revision，但权威 source.mdc 以及 Cursor 渲染字节不能变化。
            val edited = service.saveManagedRule(
                service.loadManagedRuleDraft(imported.artifact.id).copy(
                    title = "Review 跨工具规范",
                    routingSummary = "适用于 Kotlin 代码审查。",
                    supportedTools = setOf(ToolType.CURSOR, ToolType.CLAUDE),
                ),
            )
            assertEquals(ArtifactImportChange.CREATED_REVISION, edited.change)
            assertTrue(edited.revision.contentHash != imported.revision.contentHash)
            assertEquals(
                Files.readAllBytes(source).toList(),
                Files.readAllBytes(edited.revision.storagePath.resolve("source.mdc")).toList(),
            )
            val editedDocument = requireNotNull(service.listManagedRules().single().activeContent).document
            assertEquals(mdc, RuleTargetFormatRenderer().render(editedDocument, ToolType.CURSOR).bytes.toString(StandardCharsets.UTF_8))

            // 编辑原始 MDC 源码会创建新 Revision；Codex 概要必须重新读取当前智能 description，不能
            // 继续使用导入时的旧值或编辑器暂存的手工概要。
            val editedMdc = mdc
                .replace("description: Review rule", "description: Review updated boundaries")
                .replace("- 检查边界", "- 检查边界\n- 检查事务")
            val sourceEdited = service.saveManagedRule(
                service.loadManagedRuleDraft(imported.artifact.id).copy(
                    content = editedMdc,
                    routingSummary = "该值应被当前 MDC 智能说明覆盖",
                    supportedTools = ToolType.entries.toSet(),
                ),
            )
            assertEquals(ArtifactImportChange.CREATED_REVISION, sourceEdited.change)
            val sourceEditedContent = requireNotNull(service.listManagedRules().single().activeContent)
            assertEquals(editedMdc, sourceEditedContent.content)
            assertEquals("Review updated boundaries", sourceEditedContent.routingSummary)
            assertEquals(
                editedMdc,
                RuleTargetFormatRenderer().render(sourceEditedContent.document, ToolType.CURSOR).bytes.toString(StandardCharsets.UTF_8),
            )
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /** 创建完全隔离的中央 Rule 服务；数据库迁移会自动升级到包含 Rule 元数据表的最新版。 */
    private fun service(temp: java.nio.file.Path): CentralArtifactService {
        val database = SqliteDatabase(temp.resolve("data/sync.db"))
        return CentralArtifactService(
            repository = SqliteCentralArtifactRepository(database),
            storage = CentralRegistryStorage(temp.resolve("registry")),
        )
    }
}
