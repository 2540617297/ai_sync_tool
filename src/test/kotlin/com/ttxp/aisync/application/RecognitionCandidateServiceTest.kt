package com.ttxp.aisync.application

import com.ttxp.aisync.domain.RecognizedAssetKind
import com.ttxp.aisync.domain.RecognitionSource
import com.ttxp.aisync.domain.isEffectiveFromStandardScan
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertNotEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证非标准 AI 工程可以在不调用 CLI 的前提下形成保守候选和物理目录树。 */
class RecognitionCandidateServiceTest {
    /**
     * 场景包含标准 Skill、知识库、Prompt、CLI 工具目录和普通 runtime-state.json 文件。
     * 预期标准结论置信度为 1，其余目录只形成待确认建议；运行参数文件只进入物理树、不形成独立
     * 资产，修改现场后项目指纹仍应发生变化。
     */
    @Test
    fun `builds deterministic assets and changes fingerprint when project changes`() {
        val root = Files.createTempDirectory("ai-recognition-candidate-test")
        try {
            write(root.resolve(".codex/skills/review/SKILL.md"), "# Review")
            write(root.resolve("knowledge/domain.md"), "# Domain")
            write(root.resolve("prompts/release.md"), "Release prompt")
            write(root.resolve("cli/run.ps1"), "Write-Output ok")
            write(root.resolve("runtime-state.json"), "{}")
            val discovery = ProjectDiscoveryService()
            val service = RecognitionCandidateService()

            val first = service.analyze(root, discovery.scan(root))

            val standardSkill = first.assets.single { it.kind == RecognizedAssetKind.SKILL }
            val knowledge = first.assets.single { it.kind == RecognizedAssetKind.KNOWLEDGE }
            assertEquals(1.0, standardSkill.confidence)
            assertEquals(RecognitionSource.DETERMINISTIC_SCANNER, standardSkill.source)
            assertTrue(standardSkill.isEffectiveFromStandardScan())
            assertFalse(knowledge.isEffectiveFromStandardScan())
            assertTrue(first.assets.any { it.kind == RecognizedAssetKind.PROMPT })
            assertTrue(first.assets.any { it.kind == RecognizedAssetKind.TOOL_BUNDLE })
            assertFalse(first.assets.any { it.kind == RecognizedAssetKind.RUNTIME_STATE })
            assertTrue(first.pathEntries.any { it.relativePath == "knowledge/domain.md" })
            assertTrue(first.pathEntries.any { it.relativePath == "runtime-state.json" && it.assetIds.isEmpty() })

            write(root.resolve("knowledge/new.md"), "# Added")
            val second = service.analyze(root, discovery.scan(root))
            assertNotEquals(first.projectFingerprint, second.projectFingerprint)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    /**
     * 公司自定义目录中的 SKILL.md 仍是确定 Skill 入口；Skill 内 agents/openai.yaml 与 scripts
     * 必须归入上层 Skill，而项目根独立 agents 目录仍保留为 Agent 候选。
     */
    @Test
    fun `recognizes arbitrary skill root and folds skill metadata into skill`() {
        val root = Files.createTempDirectory("ai-recognition-skill-package-test")
        try {
            write(root.resolve("company-assets/reviewer/SKILL.md"), "# Reviewer")
            write(root.resolve("company-assets/reviewer/agents/openai.yaml"), "name: Reviewer")
            write(root.resolve("company-assets/reviewer/scripts/check.ps1"), "Write-Output ok")
            write(root.resolve("company-assets/reviewer/references/runtime-state.json"), "{}")
            write(root.resolve("agents/release.yaml"), "name: release")

            val result = RecognitionCandidateService().analyze(root, ProjectDiscoveryService().scan(root))
            val skill = result.assets.single {
                it.kind == RecognizedAssetKind.SKILL && it.rootRelativePath == "company-assets/reviewer"
            }

            assertEquals(0.99, skill.confidence)
            assertEquals(RecognitionSource.MANIFEST, skill.source)
            // 任意目录 SKILL.md 是高可信候选，但并非普通工具协议目录，仍须经过用户确认。
            assertFalse(skill.isEffectiveFromStandardScan())
            assertTrue(skill.members.any { it.relativePath == "company-assets/reviewer/SKILL.md" && it.entryPoint })
            assertTrue(skill.members.any { it.relativePath == "company-assets/reviewer/agents/openai.yaml" })
            assertTrue(skill.members.any { it.relativePath == "company-assets/reviewer/scripts/check.ps1" })
            assertTrue(
                skill.members.any {
                    it.relativePath == "company-assets/reviewer/references/runtime-state.json" &&
                        it.role == com.ttxp.aisync.domain.RecognitionPathRole.REFERENCE
                },
            )
            assertFalse(result.assets.any { it.kind == RecognizedAssetKind.RUNTIME_STATE })
            assertFalse(result.assets.any { it.rootRelativePath == "company-assets/reviewer/agents" })
            assertFalse(result.assets.any { it.rootRelativePath == "company-assets/reviewer/scripts" })
            assertTrue(result.assets.any { it.kind == RecognizedAssetKind.AGENT && it.rootRelativePath == "agents" })
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    /**
     * 增强识别必须继续进入登记根下的嵌套 Git 工程。
     *
     * 普通项目扫描仍把子仓库作为独立项目边界，但公司 AI 资产容器会把多个仓库放在同一根下；物理
     * 树如果在 `.git` 标志处提前停止，用户未启用 AI 时就无法通过根节点查看或标识这些目录。
     */
    @Test
    fun `keeps nested git projects in precise recognition tree`() {
        val root = Files.createTempDirectory("ai-recognition-nested-project-test")
        try {
            Files.createDirectories(root.resolve("company-skill-repo/.git"))
            write(root.resolve("company-skill-repo/reviewer/SKILL.md"), "# Reviewer")
            write(root.resolve("company-skill-repo/wiki/domain.md"), "# Domain")

            val standardScan = ProjectDiscoveryService().scan(root)
            val result = RecognitionCandidateService().analyze(root, standardScan)
            val paths = result.pathEntries.mapTo(linkedSetOf()) { it.relativePath }

            assertTrue("company-skill-repo" in paths)
            assertTrue("company-skill-repo/reviewer" in paths)
            assertTrue("company-skill-repo/reviewer/SKILL.md" in paths)
            assertTrue("company-skill-repo/wiki/domain.md" in paths)
            assertFalse(paths.any { it == "company-skill-repo/.git" || it.startsWith("company-skill-repo/.git/") })
            assertTrue(result.assets.any {
                it.kind == RecognizedAssetKind.SKILL &&
                    it.rootRelativePath == "company-skill-repo/reviewer" &&
                    it.source == RecognitionSource.MANIFEST
            })
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    /** 测试夹具只在临时项目内创建 UTF-8 文件。 */
    private fun write(path: Path, content: String) {
        Files.createDirectories(path.parent)
        Files.writeString(path, content)
    }
}
