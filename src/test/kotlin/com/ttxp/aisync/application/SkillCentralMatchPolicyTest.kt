package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactNamespace
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.CentralArtifact
import com.ttxp.aisync.domain.SkillOccurrence
import com.ttxp.aisync.domain.ToolType
import java.nio.file.Path
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证“与中央生效版本一致”标签只在完整身份和 Hash 均匹配时出现。 */
class SkillCentralMatchPolicyTest {
    /** 相同 Hash 的同名 local Skill 匹配；不同 Hash、未激活和 company 制品均不得匹配。 */
    @Test
    fun `matches only same local active revision`() {
        val hash = "bf6c".padEnd(64, '1')
        val occurrence = SkillOccurrence(
            projectId = "project-1",
            projectName = "order-service",
            name = "shared-review",
            tool = ToolType.CODEX,
            path = Path.of("shared-review"),
            checksum = hash,
        )
        val active = artifact(hash)

        assertTrue(SkillCentralMatchPolicy.matchesActiveRevision(occurrence, active))
        assertFalse(SkillCentralMatchPolicy.matchesActiveRevision(occurrence, active.copy(activeContentHash = "a17d".padEnd(64, '2'))))
        assertFalse(SkillCentralMatchPolicy.matchesActiveRevision(occurrence, active.copy(activeVersionId = null, activeContentHash = null)))
        assertFalse(SkillCentralMatchPolicy.matchesActiveRevision(occurrence, active.copy(namespace = ArtifactNamespace.COMPANY)))
    }

    /** 创建具有当前生效 Revision 的同名中央 Skill 测试对象。 */
    private fun artifact(hash: String): CentralArtifact = CentralArtifact(
        id = "artifact-1",
        namespace = ArtifactNamespace.LOCAL,
        type = ArtifactType.SKILL,
        name = "shared-review",
        normalizedName = "shared-review",
        storageKey = "shared-review-key",
        activeVersionId = "revision-1",
        activeCatalogRevision = 1,
        activeContentHash = hash,
        createdAt = Instant.EPOCH,
        updatedAt = Instant.EPOCH,
    )
}
