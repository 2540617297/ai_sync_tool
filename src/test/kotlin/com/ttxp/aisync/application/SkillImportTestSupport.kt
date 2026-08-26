package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactImportResult
import com.ttxp.aisync.domain.DiscoverableRepositorySkill
import com.ttxp.aisync.domain.SkillCentralImportConfirmationRequired
import com.ttxp.aisync.domain.SkillOccurrence

/**
 * 测试夹具显式接受中央 Skill 更新 Diff 后重试导入。
 *
 * 普通同步、规划和仓库测试关注导入完成后的协议，不应逐个重复确认流程；专门的
 * `CentralArtifactServiceTest` 仍直接调用生产入口，验证未确认零写入和 Hash 漂移失效。
 */
internal fun CentralArtifactService.importLocalSkillWithConfirmation(
    occurrence: SkillOccurrence,
): ArtifactImportResult = try {
    importLocalSkill(occurrence)
} catch (required: SkillCentralImportConfirmationRequired) {
    importLocalSkill(occurrence, required.conflict.approval())
}

/** 仓库测试专用的显式更新确认；第二次调用仍会重新下载并验证远端发现 Hash。 */
internal fun SkillRepositoryService.downloadToCentralLibraryWithConfirmation(
    repositoryId: String,
    skill: DiscoverableRepositorySkill,
): ArtifactImportResult = try {
    downloadToCentralLibrary(repositoryId, skill)
} catch (required: SkillCentralImportConfirmationRequired) {
    downloadToCentralLibrary(repositoryId, skill, required.conflict.approval())
}
