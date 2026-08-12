package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.ToolType
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * [ProjectDiscoveryService] 的文件系统边界测试。
 *
 * 每个用例都使用独立临时目录构造 Codex、Cursor、Claude Code 配置，验证只读发现、异常隔离和最大扫描层级，
 * 避免读取或修改开发者机器上的真实配置。
 */
class ProjectDiscoveryServiceTest {
    private val service = ProjectDiscoveryService()

    /**
     * 验证标准 Codex/Cursor 制品均可被识别，同时构建输出目录会被忽略。
     * 预期返回两种工具各自的 Skill、MCP、Rule，并额外发现 Codex Guidance，共 7 个制品且无扫描问题。
     */
    @Test
    fun `discovers codex and cursor artifacts without scanning ignored directories`() {
        val root = Files.createTempDirectory("ai-sync-discovery-test")
        try {
            write(
                root.resolve(".codex/skills/java-review/SKILL.md"),
                """
                ---
                name: java-code-review
                description: Review Java code
                ---
                # Review
                """.trimIndent(),
            )
            write(root.resolve(".codex/skills/java-review/scripts/check.ps1"), "Write-Output ok")
            write(root.resolve("AGENTS.md"), "# Project rules")
            write(root.resolve(".codex/guidance/java-style.md"), "# Java style\n\nUse immutable values.")
            write(root.resolve(".codex/config.toml"), "[mcp_servers.database]\ncommand = \"db-mcp\"")

            write(root.resolve(".cursor/skills/cursor-review/SKILL.md"), "# Cursor skill")
            write(root.resolve(".cursor/rules/kotlin.mdc"), "---\ndescription: Kotlin\n---")
            write(root.resolve(".cursor/mcp.json"), "{\"mcpServers\":{}}")

            write(root.resolve("build/.agents/skills/ignored/SKILL.md"), "# Ignored")

            val result = service.scan(root)

            assertEquals(7, result.artifacts.size)
            assertEquals(2, result.artifacts.count { it.type == ArtifactType.SKILL })
            assertEquals(2, result.artifacts.count { it.type == ArtifactType.MCP })
            assertEquals(3, result.artifacts.count { it.type == ArtifactType.RULE })
            assertTrue(result.issues.isEmpty())

            val codexMcp = result.artifacts.single {
                it.type == ArtifactType.MCP && it.tool == ToolType.CODEX
            }
            assertEquals("1", codexMcp.metadata["mcp.serverCount"])
            assertEquals("database", codexMcp.metadata["mcp.serverNames"])
            assertEquals("STDIO", codexMcp.metadata["mcp.transports"])

            val codexSkill = result.artifacts.firstOrNull {
                it.type == ArtifactType.SKILL && it.tool == ToolType.CODEX
            }
            assertNotNull(codexSkill)
            assertEquals("java-code-review", codexSkill.name)
            assertEquals("Review Java code", codexSkill.metadata["description"])
            assertTrue(codexSkill.recognitionReason.contains(".codex/skills"))
            assertEquals(64, codexSkill.checksum.length)

            val codexGuidance = result.artifacts.single {
                it.type == ArtifactType.RULE && it.path == root.resolve(".codex/guidance/java-style.md")
            }
            assertEquals("java-style", codexGuidance.name)
            assertEquals("35", codexGuidance.metadata["rule.bodyLength"])
            assertTrue(codexGuidance.recognitionReason.contains(".codex/guidance"))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：`.codex` 同时包含标准 Guidance、嵌套 Markdown、非 Markdown 文件和命令执行策略文件。
     * 预期：只发现 `.codex/guidance` 的直接 `.md` 子项，避免把非标准层级或 `.codex/rules` 策略
     * 误报为可同步的 Codex Guidance Rule。
     */
    @Test
    fun `discovers only direct markdown files from codex guidance directory`() {
        val root = Files.createTempDirectory("ai-sync-codex-guidance-test")
        try {
            write(root.resolve(".codex/guidance/review.md"), "# Review")
            write(root.resolve(".codex/guidance/backend/security.md"), "# Nested")
            write(root.resolve(".codex/guidance/readme.txt"), "Not a Rule")
            write(root.resolve(".codex/rules/approval.rules"), "prefix_rule(pattern=[\"git\"], decision=\"allow\")")

            val result = service.scan(root)

            assertEquals(1, result.artifacts.size)
            assertEquals("review", result.artifacts.single().name)
            assertEquals(root.resolve(".codex/guidance/review.md"), result.artifacts.single().path)
            assertTrue(result.issues.isEmpty())
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：同一项目的官网 `.agents/skills` 和现有 `.codex/skills` 同时提供 frontmatter 名称相同
     * 但正文不同的 Skill。
     * 预期：扫描缓存同时保留两个物理副本，并通过真实路径和 Hash 区分；扫描过程不修改任一现场目录。
     */
    @Test
    fun `keeps both physical copies when codex compatible roots contain duplicate name`() {
        val root = Files.createTempDirectory("ai-sync-codex-skill-dual-root-test")
        try {
            write(
                root.resolve(".codex/skills/current-codex/SKILL.md"),
                "---\nname: shared-review\n---\n# Current Codex",
            )
            write(
                root.resolve(".agents/skills/official/SKILL.md"),
                "---\nname: shared-review\n---\n# Official agents",
            )

            val result = service.scan(root)
            val discovered = result.artifacts

            assertEquals(2, discovered.size)
            assertTrue(discovered.all { it.name == "shared-review" })
            assertEquals(
                setOf(
                    root.resolve(".agents/skills/official"),
                    root.resolve(".codex/skills/current-codex"),
                ),
                discovered.mapTo(linkedSetOf()) { it.path },
            )
            assertEquals(2, discovered.mapTo(linkedSetOf()) { it.checksum }.size)
            assertTrue(discovered.any { it.recognitionReason.contains(".agents/skills") })
            assertTrue(discovered.any { it.recognitionReason.contains(".codex/skills") })
            assertTrue(Files.exists(root.resolve(".agents/skills/official/SKILL.md")))
            assertTrue(Files.exists(root.resolve(".codex/skills/current-codex/SKILL.md")))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：项目只包含误写的单数 `.codex/skill/<name>/SKILL.md`。
     * 预期：扫描结果为空，明确防止以后再次把单数目录误加入 Codex 兼容范围。
     */
    @Test
    fun `does not discover singular codex skill directory`() {
        val root = Files.createTempDirectory("ai-sync-codex-singular-skill-test")
        try {
            write(root.resolve(".codex/skill/review/SKILL.md"), "# Review")

            assertTrue(service.scan(root).artifacts.isEmpty())
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    /**
     * 验证 Claude Code 当前官方项目路径和仍兼容的旧 commands 路径均可识别。
     * 输入包含目录型 Skill、旧版单文件命令、共享/本地/模块化规则以及项目 MCP；预期全部归属 Claude，
     * 其中 Skill 2 个、Rule 4 个、MCP 1 个，并能解析目录型 Skill 的 frontmatter 名称。
     */
    @Test
    fun `discovers claude skills rules legacy commands and project mcp`() {
        val root = Files.createTempDirectory("ai-sync-claude-discovery-test")
        try {
            write(
                root.resolve(".claude/skills/safe-refactor/SKILL.md"),
                """
                ---
                name: safe-refactor
                description: Refactor code safely
                ---
                # Safe refactor
                """.trimIndent(),
            )
            write(root.resolve(".claude/commands/release.md"), "---\ndescription: Release project\n---")
            write(root.resolve("CLAUDE.md"), "# Shared project instructions")
            write(root.resolve("CLAUDE.local.md"), "# Local project instructions")
            write(root.resolve(".claude/rules/testing.md"), "# Testing rules")
            write(root.resolve(".claude/rules/backend/security.md"), "# Security rules")
            write(root.resolve(".mcp.json"), "{\"mcpServers\":{}}")

            val result = service.scan(root)
            val claudeArtifacts = result.artifacts.filter { it.tool == ToolType.CLAUDE }

            assertEquals(7, claudeArtifacts.size)
            assertEquals(2, claudeArtifacts.count { it.type == ArtifactType.SKILL })
            assertEquals(4, claudeArtifacts.count { it.type == ArtifactType.RULE })
            assertEquals(1, claudeArtifacts.count { it.type == ArtifactType.MCP })
            assertEquals(
                "Refactor code safely",
                claudeArtifacts.single { it.name == "safe-refactor" }.metadata["description"],
            )
            assertTrue(
                claudeArtifacts.single { it.path.fileName.toString() == "CLAUDE.local.md" }
                    .recognitionReason.contains("不应同步"),
            )
            assertTrue(result.issues.isEmpty())
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    /**
     * 验证损坏的 Skill frontmatter 只产生一个问题，不影响同目录下其他规则的发现。
     * 损坏 Skill 仍保留为候选制品，以便用户在界面中定位和修复源文件。
     */
    @Test
    fun `malformed skill reports issue and does not stop other discoveries`() {
        val root = Files.createTempDirectory("ai-sync-malformed-test")
        try {
            write(root.resolve(".agents/skills/broken/SKILL.md"), "---\nname: broken\n# missing end")
            write(root.resolve(".cursor/rules/still-found.mdc"), "# Rule")

            val result = service.scan(root)

            assertEquals(2, result.artifacts.size)
            assertEquals(1, result.issues.size)
            assertTrue(result.issues.single().message.contains("frontmatter"))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：Cursor MCP JSON 语法损坏，但同项目还有正常 Codex Rule。
     * 预期：损坏 MCP 仍以 Hash 快照保留并产生一个脱敏问题，正常 Rule 继续被发现。
     */
    @Test
    fun `malformed mcp reports issue without exposing secret or stopping scan`() {
        val root = Files.createTempDirectory("ai-sync-malformed-mcp-test")
        try {
            write(root.resolve(".cursor/mcp.json"), "{\"mcpServers\":{\"API_TOKEN\":\"very-secret\"")
            write(root.resolve("AGENTS.md"), "# Safe rule")

            val result = service.scan(root)

            assertEquals(2, result.artifacts.size)
            assertEquals(1, result.issues.size)
            assertTrue(result.issues.single().message.contains("语法无效"))
            assertTrue("very-secret" !in result.issues.single().message)
            assertTrue(result.artifacts.any { it.type == ArtifactType.RULE })
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    /**
     * 验证默认扫描边界为 4 层目录。
     * 第 4 层目录中的 Skill 描述文件应被读取，第 5 层目录及其文件不得进入发现和计数流程。
     */
    @Test
    fun `discovers files in level four directory and skips level five directory`() {
        val root = Files.createTempDirectory("ai-sync-depth-test")
        try {
            // 使用根项目自身的 Claude rules 深目录测试层级，避免 `.agents` 子目录被正确识别为独立项目边界。
            write(root.resolve(".claude/rules/group/backend/level-four.md"), "# Included")
            write(root.resolve(".claude/rules/group/backend/deeper/level-five.md"), "# Excluded")

            val result = service.scan(root)

            assertEquals(1, result.artifacts.size)
            assertEquals("level-four", result.artifacts.single().name)
            assertEquals(1, result.scannedFileCount)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：父项目 TM03 内嵌一个具有 `.idea/.cursor` 的独立子项目。
     * 预期：扫描父项目只返回父级 Skill，扫描子项目只返回子级 Skill，不能跨项目归集。
     */
    @Test
    fun `stops parent scan at nested independent project boundary`() {
        val workspace = Files.createTempDirectory("ai-sync-nested-project-scan")
        try {
            val parent = Files.createDirectories(workspace.resolve("TM03"))
            Files.createDirectories(parent.resolve(".idea"))
            write(parent.resolve(".cursor/skills/parent-skill/SKILL.md"), "# Parent")
            val child = Files.createDirectories(parent.resolve("tmsv6-tm03-srv"))
            Files.createDirectories(child.resolve(".idea"))
            write(child.resolve(".cursor/skills/child-skill/SKILL.md"), "# Child")

            val parentResult = service.scan(parent)
            val childResult = service.scan(child)

            assertEquals(listOf("parent-skill"), parentResult.artifacts.map { it.name })
            assertEquals(listOf("child-skill"), childResult.artifacts.map { it.name })
            assertTrue(parentResult.artifacts.all { it.path.startsWith(parent.resolve(".cursor")) })
            assertTrue(childResult.artifacts.all { it.path.startsWith(child.resolve(".cursor")) })
        } finally {
            workspace.toFile().deleteRecursively()
        }
    }

    /**
     * 在临时目录中创建 UTF-8 测试文件，并自动补齐父目录。
     *
     * @param path 待创建文件的绝对路径，父目录可以尚不存在。
     * @param content 写入的文本内容，不允许为 `null`。
     */
    private fun write(path: Path, content: String) {
        Files.createDirectories(path.parent)
        Files.writeString(path, content)
    }
}
