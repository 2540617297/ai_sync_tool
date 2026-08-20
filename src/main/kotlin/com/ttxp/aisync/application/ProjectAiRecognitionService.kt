package com.ttxp.aisync.application

import com.ttxp.aisync.domain.AiAccessMode
import com.ttxp.aisync.domain.AiAssetDecisionState
import com.ttxp.aisync.domain.ArtifactScope
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.DiscoveredArtifact
import com.ttxp.aisync.domain.ProjectAiAccessPolicy
import com.ttxp.aisync.domain.ProjectAiAssetDecision
import com.ttxp.aisync.domain.ProjectScanResult
import com.ttxp.aisync.domain.RecognitionDraft
import com.ttxp.aisync.domain.RecognitionPathEntry
import com.ttxp.aisync.domain.RecognitionRunStatus
import com.ttxp.aisync.domain.RecognitionSource
import com.ttxp.aisync.domain.ScanIssue
import com.ttxp.aisync.domain.RecognizedAsset
import com.ttxp.aisync.domain.RecognizedAssetKind
import com.ttxp.aisync.domain.RecognizedAssetMember
import com.ttxp.aisync.domain.RecognizedAssetPreview
import com.ttxp.aisync.domain.RecognizedAssetPreviewEntry
import com.ttxp.aisync.domain.RecognizedAssetTextPreview
import com.ttxp.aisync.domain.RecognitionPathRole
import com.ttxp.aisync.domain.RecognitionOwnership
import com.ttxp.aisync.domain.SkillDependencyInclusionMode
import com.ttxp.aisync.domain.SkillDependencySourceKind
import com.ttxp.aisync.domain.SkillExternalDependency
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.decisionIdentityKey
import com.ttxp.aisync.domain.decisionMatchIdentityKeys
import com.ttxp.aisync.domain.decisionRelativePath
import com.ttxp.aisync.domain.isEffectiveFromStandardScan
import com.ttxp.aisync.infrastructure.AppPaths
import com.ttxp.aisync.infrastructure.FileHasher
import com.ttxp.aisync.infrastructure.LocalFolderOpener
import com.ttxp.aisync.infrastructure.McpConfigurationParser
import com.ttxp.aisync.infrastructure.RuleConfigurationParser
import com.ttxp.aisync.infrastructure.ScanIgnoreRules
import com.ttxp.aisync.infrastructure.SkillFrontmatterParser
import com.ttxp.aisync.infrastructure.SkillNamePolicy
import com.ttxp.aisync.infrastructure.SkillExternalDependencyCodec
import com.ttxp.aisync.infrastructure.SkillExternalDependencyPolicy
import com.ttxp.aisync.infrastructure.database.AiRecognitionRepository
import com.ttxp.aisync.infrastructure.database.ProjectRepository
import com.ttxp.aisync.infrastructure.database.SqliteAiRecognitionRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteProjectRepository
import java.nio.file.Files
import java.nio.file.FileVisitResult
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.file.attribute.BasicFileAttributes
import java.time.Instant
import java.util.Locale
import java.util.UUID

/**
 * 项目 AI 识别的应用层编排服务。
 *
 * 该服务负责确定性扫描、草稿合并、项目级授权和用户确认，不启动 CLI 进程。CLI 生命周期由
 * [AiRecognitionSessionManager] 管理，从而确保关闭窗口、取消进程和数据库事务不会混在 Compose
 * 回调中。所有方法只读取项目文件；唯一写入目标是应用 SQLite。
 */
class ProjectAiRecognitionService(
    private val projectRepository: ProjectRepository,
    private val recognitionRepository: AiRecognitionRepository,
    private val discoveryService: ProjectDiscoveryService = ProjectDiscoveryService(),
    private val candidateService: RecognitionCandidateService = RecognitionCandidateService(),
    private val fileHasher: FileHasher = FileHasher(),
    private val mcpConfigurationParser: McpConfigurationParser = McpConfigurationParser(),
    private val ruleConfigurationParser: RuleConfigurationParser = RuleConfigurationParser(),
    private val localFolderOpener: LocalFolderOpener = LocalFolderOpener(),
    private val skillDependencyCodec: SkillExternalDependencyCodec = SkillExternalDependencyCodec(),
) {
    /** 二级框所需的结构化草稿和当前物理树。 */
    data class WorkspaceSnapshot(
        val draft: RecognitionDraft,
        val pathEntries: List<RecognitionPathEntry>,
        val treeTruncated: Boolean,
    )

    /**
     * “手动操作项”恢复结果。
     *
     * [restoredCount] 是本次清除的抑制决策数；[snapshot] 是清除后按当前磁盘现场重新生成的精确
     * 识别工作区，调用方必须整体替换旧草稿和目录映射，不能只更新列表计数。
     */
    data class ManualDecisionRestoreResult(
        val snapshot: WorkspaceSnapshot,
        val restoredCount: Int,
    )

    /**
     * 对项目执行最新标准扫描和通用目录识别，并自动保存未确认草稿。
     *
     * 已确认或用户手工修改的同路径资产保持原 UUID 和类型；新扫描只能刷新证据、成员和过期状态，
     * 不得静默覆盖人工结论。
     */
    fun prepareDraft(
        projectId: String,
        accessMode: AiAccessMode,
        cliTool: ToolType?,
    ): WorkspaceSnapshot {
        val project = projectRepository.findProject(projectId) ?: error("找不到项目：$projectId")
        require(Files.isDirectory(project.rootPath)) { "项目目录不存在：${project.rootPath}" }
        val previous = recognitionRepository.findLatestDraft(projectId)
        val latestConfirmed = previous?.takeIf { it.status == RecognitionRunStatus.CONFIRMED }
            ?: recognitionRepository.findLatestConfirmedDraft(projectId)
        val standardScan = discoveryService.scan(project.rootPath)
        // 新一轮识别不能先把上一轮人工确认的非标准制品从项目发现缓存中抹掉；确认结果仍需按当前
        // 现场重新解析和 Hash，失效项转成扫描问题而不是继续保留旧 Hash。
        val effectiveScan = latestConfirmed
            ?.let { confirmed -> overlayConfirmedDraft(project.rootPath, confirmed, standardScan) }
            ?: standardScan
        projectRepository.replaceScanResult(projectId, effectiveScan)
        val deterministic = candidateService.analyze(project.rootPath, effectiveScan)
        val previousAssets = removeLegacyRuntimeStateSemantics(previous?.assets.orEmpty())
        val mergedAssets = normalizePrimaryOwnership(
            applyPersistentDecisions(
                projectId,
                mergeStableUserResults(project.rootPath, previousAssets, deterministic.assets),
            ),
        )
        val now = Instant.now()
        val draft = RecognitionDraft(
            id = UUID.randomUUID().toString(),
            projectId = projectId,
            projectFingerprint = deterministic.projectFingerprint,
            status = RecognitionRunStatus.REVIEW_REQUIRED,
            accessMode = accessMode,
            cliTool = cliTool,
            cliVersion = null,
            assets = mergedAssets,
            createdAt = now,
            updatedAt = now,
            errorSummary = if (deterministic.truncated) "物理目录树超过展示上限，已截断；标准制品仍完整保留。" else null,
        )
        recognitionRepository.saveDraft(draft)
        /*
         * `mergeStableUserResults` 可能为重复出现的资产恢复上一轮 UUID，而 deterministic.pathEntries
         * 仍引用本轮候选扫描临时生成的 UUID。二级框依赖左右两侧一致的资产 ID 绘制定位高亮，
         * 因此返回工作区前必须按最终草稿重新映射目录树，不能直接暴露候选扫描的中间映射。
         */
        return WorkspaceSnapshot(
            draft,
            mapTreeAssets(deterministic.pathEntries, draft.assets),
            deterministic.truncated,
        )
    }

    /**
     * 恢复项目最近草稿，并基于当前磁盘重建物理树。
     *
     * 物理树不保存到数据库，避免大型项目把普通源码路径长期复制一份；现场指纹变化时草稿标记为
     * STALE，但仍保留用户维护结果供比较和重新识别。
     */
    fun loadLatest(projectId: String): WorkspaceSnapshot? {
        val stored = recognitionRepository.findLatestDraft(projectId) ?: return null
        val project = projectRepository.findProject(projectId) ?: return null
        val standardScan = projectRepository.getCachedScanResult(projectId) ?: discoveryService.scan(project.rootPath)
        val current = candidateService.analyze(project.rootPath, standardScan)
        /*
         * RUNTIME_STATE/LOCAL_STATE 是旧版草稿兼容值。加载历史批次时立即移除独立运行状态资产，并
         * 把遗留成员角色恢复为所属资产的普通角色，避免用户不重新扫描时仍看到已取消的特殊分类。
         */
        val compatibleAssets = removeLegacyRuntimeStateSemantics(stored.assets)
        val compatibleStored = if (compatibleAssets == stored.assets) {
            stored
        } else {
            stored.copy(assets = compatibleAssets, updatedAt = Instant.now())
                .also(recognitionRepository::saveDraft)
        }
        val draft = if (current.projectFingerprint == compatibleStored.projectFingerprint) {
            compatibleStored
        } else {
            compatibleStored.copy(status = RecognitionRunStatus.STALE, updatedAt = Instant.now())
                .also(recognitionRepository::saveDraft)
        }
        return WorkspaceSnapshot(draft, mapTreeAssets(current.pathEntries, draft.assets), current.truncated)
    }

    /** 把 AI 返回的完整合法资产集合合入现有草稿；人工结论优先，AI 不能删除确定性结果。 */
    fun mergeAiResult(
        runId: String,
        aiAssets: List<RecognizedAsset>,
        cliTool: ToolType,
        cliVersion: String?,
        postRunFingerprint: String,
    ): RecognitionDraft {
        val current = findRun(runId)
        val compatibleCurrentAssets = removeLegacyRuntimeStateSemantics(current.assets)
        val compatibleAiAssets = removeLegacyRuntimeStateSemantics(aiAssets)
        val normalizedAiAssets = applyPersistentDecisions(
            current.projectId,
            normalizeAiSkillPackages(compatibleCurrentAssets, compatibleAiAssets),
        )
        validateAiEvidencePaths(current.projectId, normalizedAiAssets)
        val sourceChanged = current.projectFingerprint != postRunFingerprint
        val merged = normalizePrimaryOwnership(
            applyPersistentDecisions(
                current.projectId,
                mergeAiWithExisting(compatibleCurrentAssets, normalizedAiAssets),
            ),
        )
        val updated = current.copy(
            status = if (sourceChanged) RecognitionRunStatus.SOURCE_CHANGED_DURING_RUN else RecognitionRunStatus.REVIEW_REQUIRED,
            cliTool = cliTool,
            cliVersion = cliVersion,
            assets = merged,
            updatedAt = Instant.now(),
            errorSummary = if (sourceChanged) "AI 分析期间项目现场发生变化，请重新复核。" else null,
        )
        recognitionRepository.saveDraft(updated)
        return updated
    }

    /** 记录 AI 失败或用户取消；本轮 AI 结构化输出不会被保存或合并。 */
    fun markRunState(runId: String, status: RecognitionRunStatus, message: String?): RecognitionDraft {
        require(status in setOf(
            RecognitionRunStatus.QUEUED,
            RecognitionRunStatus.AI_ANALYZING,
            RecognitionRunStatus.CANCEL_REQUESTED,
            RecognitionRunStatus.CANCELLING,
            RecognitionRunStatus.CANCELLED,
            RecognitionRunStatus.CANCEL_FAILED,
            RecognitionRunStatus.FAILED,
            RecognitionRunStatus.REVIEW_REQUIRED,
        )) { "不允许通过运行状态接口写入：$status" }
        val current = findRun(runId)
        val updated = current.copy(status = status, updatedAt = Instant.now(), errorSummary = message)
        recognitionRepository.saveDraft(updated)
        return updated
    }

    /** 用户手工调整未确认资产类型后立即自动保存草稿；正式资产必须通过新一轮识别产生修订。 */
    fun updateAssetKind(runId: String, assetId: String, kind: RecognizedAssetKind): RecognitionDraft {
        require(kind != RecognizedAssetKind.RUNTIME_STATE) {
            "运行状态不再是独立资产类型；请把该路径归入所属 Skill、工具包或其它资产"
        }
        requireMutableAsset(findRun(runId), assetId, "修改类型")
        return recognitionRepository.updateAssetKind(runId, assetId, kind)
    }

    /**
     * 为物理树中的任意项目内路径创建或更新用户标签。
     *
     * 已属于资产的路径会修改该资产类型；未归组路径会创建单成员 UUID 资产，后续可在更完整的成员
     * 编辑器中继续合并。该动作只保存应用草稿，不修改路径对应的真实文件或目录。
     */
    fun setPathKind(runId: String, relativePath: String, kind: RecognizedAssetKind): RecognitionDraft {
        require(kind != RecognizedAssetKind.RUNTIME_STATE) {
            "运行状态不再是独立资产类型；请把该路径归入所属 Skill、工具包或其它资产"
        }
        val current = findRun(runId)
        val existing = current.assets.firstOrNull { asset ->
            asset.members.any { member -> member.relativePath == relativePath }
        }
        if (existing != null) {
            requireMutableAsset(current, existing.id, "修改路径标签")
            return recognitionRepository.updateAssetKind(runId, existing.id, kind)
        }
        val name = relativePath.substringAfterLast('/').ifBlank { kind.displayName }
        val created = RecognizedAsset(
            id = UUID.randomUUID().toString(),
            name = name,
            kind = kind,
            rootRelativePath = relativePath,
            members = listOf(
                RecognizedAssetMember(
                    relativePath = relativePath,
                    role = RecognitionPathRole.ROOT,
                    entryPoint = relativePath != ".",
                ),
            ),
            source = RecognitionSource.USER,
            confidence = 1.0,
        )
        val updated = current.copy(
            status = RecognitionRunStatus.REVIEW_REQUIRED,
            assets = current.assets + created,
            updatedAt = Instant.now(),
            confirmedAt = null,
        )
        recognitionRepository.saveDraft(updated)
        return updated
    }

    /**
     * 删除草稿中的逻辑资产标签，并把该路径持久标记为忽略。
     *
     * 决策与草稿在一个 SQLite 事务中提交；后续确定性候选和 AI 返回都会在合并前应用该决策，因此
     * 相同路径不会因为换批次或换 UUID 重新出现。该动作不删除项目真实路径。
     */
    fun removeAsset(runId: String, assetId: String): RecognitionDraft {
        val current = findRun(runId)
        val asset = requireMutableAsset(current, assetId, "移除标签")
        require(!asset.isEffectiveFromStandardScan()) {
            "资产“${asset.name}”已由标准扫描生效，不能从增强识别中移除"
        }
        val updated = current.copy(
            status = RecognitionRunStatus.REVIEW_REQUIRED,
            assets = current.assets.filterNot { it.id == assetId },
            updatedAt = Instant.now(),
            // 移除的是未确认候选；同批次其它正式资产的最近确认时间仍然有效，不能因此退回更旧批次。
            confirmedAt = current.confirmedAt,
        )
        recognitionRepository.saveDraftWithDecision(
            updated,
            assetDecision(current, asset, AiAssetDecisionState.IGNORED),
        )
        return updated
    }

    /**
     * 把两个或更多资产合并为一个新的 UUID 资产组。
     *
     * 成员按路径去重；类型使用第一个选中资产，用户可在合并后继续调整。合并只重组逻辑资产和
     * 成员所有权，不创建或推断资产之间的额外关系。
     */
    fun mergeAssets(runId: String, assetIds: Set<String>): RecognitionDraft {
        require(assetIds.size >= 2) { "至少选择两个资产才能合并" }
        val current = findRun(runId)
        val selected = current.assets.filter { it.id in assetIds }
        check(selected.size == assetIds.size) { "待合并资产包含不存在的 ID" }
        require(selected.none(RecognizedAsset::userConfirmed)) { "已确认资产不能继续合并，请重新识别后处理新草稿" }
        val first = selected.first()
        val merged = RecognizedAsset(
            id = UUID.randomUUID().toString(),
            name = selected.joinToString(" + ") { it.name }.take(200),
            kind = first.kind,
            rootRelativePath = selected.mapNotNull(RecognizedAsset::rootRelativePath).distinct().singleOrNull(),
            members = selected.flatMap(RecognizedAsset::members).distinctBy { it.relativePath },
            supportedTools = selected.flatMapTo(linkedSetOf(), RecognizedAsset::supportedTools),
            source = RecognitionSource.USER,
            confidence = 1.0,
            evidence = selected.flatMap(RecognizedAsset::evidence).distinct(),
            warnings = listOf("该资产由用户合并生成，请复核入口和跨目录成员。"),
        )
        val updated = current.copy(
            status = RecognitionRunStatus.REVIEW_REQUIRED,
            assets = normalizePrimaryOwnership(current.assets.filterNot { it.id in assetIds } + merged),
            updatedAt = Instant.now(),
            confirmedAt = null,
        )
        recognitionRepository.saveDraft(updated)
        return updated
    }

    /** 把多成员资产按成员路径拆成多个单成员资产；单成员资产不能继续拆分。 */
    fun splitAsset(runId: String, assetId: String): RecognitionDraft {
        val current = findRun(runId)
        val selected = current.assets.firstOrNull { it.id == assetId } ?: error("找不到待拆分资产：$assetId")
        require(!selected.userConfirmed) { "已确认资产不能继续拆分，请重新识别后处理新草稿" }
        require(selected.members.size > 1) { "该资产只有一个成员，无需拆分" }
        val splitAssets = selected.members.map { member ->
            selected.copy(
                id = UUID.randomUUID().toString(),
                name = member.relativePath.substringAfterLast('/').ifBlank { selected.name },
                rootRelativePath = member.relativePath,
                members = listOf(member),
                source = RecognitionSource.USER,
                confidence = 1.0,
                userConfirmed = false,
                warnings = listOf("该资产由用户拆分生成，请重新确认类型和入口。"),
            )
        }
        val updated = current.copy(
            status = RecognitionRunStatus.REVIEW_REQUIRED,
            assets = normalizePrimaryOwnership(current.assets.filterNot { it.id == assetId } + splitAssets),
            updatedAt = Instant.now(),
            confirmedAt = null,
        )
        recognitionRepository.saveDraft(updated)
        return updated
    }

    /**
     * 为已有 Skill 新增或替换一个项目内普通文件/目录快照依赖。
     *
     * 用户在确认弹窗中已经明确选择来源、用途、发布方式和目标路径，因此本操作同时把 Skill 提升为
     * USER 结论并保持正式确认；标准扫描得到的原 Skill 不需要先取消确认。操作只写应用 SQLite 和
     * 项目扫描缓存，不修改来源文件，也不导入中央库。
     *
     * @param sourceRelativePath 项目根内来源普通文件或真实目录相对路径。
     * @param role 文件在 Skill 中的职责，不能是根、入口、本地状态或排除项。
     * @param inclusionMode 仅记录引用或在中央导入 staging 中物化。
     * @param targetRelativePath VENDOR 模式下的 Skill 根内目标相对路径；仅引用模式必须为空。
     */
    fun upsertSkillExternalDependency(
        runId: String,
        assetId: String,
        sourceRelativePath: String,
        role: RecognitionPathRole,
        inclusionMode: SkillDependencyInclusionMode,
        targetRelativePath: String?,
    ): RecognitionDraft {
        val draft = findRun(runId)
        val asset = requireAsset(draft, assetId)
        require(asset.kind == RecognizedAssetKind.SKILL) { "只有 Skill 可以添加外部文件/目录依赖" }
        require(role !in INVALID_EXTERNAL_DEPENDENCY_ROLES) { "该路径角色不能作为 Skill 外部依赖：${role.displayName}" }
        val project = projectRepository.findProject(draft.projectId) ?: error("找不到项目：${draft.projectId}")
        val normalizedSource = normalizeProjectRelativePath(sourceRelativePath, "外部依赖来源")
        val source = resolveProjectPath(project.rootPath, normalizedSource, "外部依赖来源")
        val sourceKind = when {
            Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(source) ->
                SkillDependencySourceKind.FILE
            Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(source) ->
                SkillDependencySourceKind.DIRECTORY
            else -> throw IllegalArgumentException("外部依赖来源必须是项目内普通文件或真实目录：$normalizedSource")
        }
        SkillExternalDependencyPolicy.validateSource(source, sourceKind, normalizedSource)
        if (sourceKind == SkillDependencySourceKind.FILE) {
            require(!ScanIgnoreRules.shouldIgnoreFile(source)) {
                "日志或临时文件不能作为 Skill 外部依赖：$normalizedSource"
            }
        }
        val skillRootRelative = asset.rootRelativePath
            ?: throw IllegalArgumentException("Skill 没有单一资产根，不能添加外部依赖")
        val skillRoot = resolveProjectPath(project.rootPath, skillRootRelative, "Skill 根目录")
        val sourceReal = source.toRealPath()
        val skillRootReal = skillRoot.toRealPath()
        require(!sourceReal.startsWith(skillRootReal)) {
            "该来源已经位于 Skill 根内，无需建立外部依赖：$normalizedSource"
        }
        require(sourceKind != SkillDependencySourceKind.DIRECTORY || !skillRootReal.startsWith(sourceReal)) {
            "外部依赖目录不能包含目标 Skill 根：$normalizedSource"
        }
        val normalizedTarget = when (inclusionMode) {
            SkillDependencyInclusionMode.REFERENCE_ONLY -> {
                require(targetRelativePath.isNullOrBlank()) { "仅记录引用时不能设置 Skill 内目标路径" }
                null
            }
            SkillDependencyInclusionMode.VENDOR_INTO_SKILL ->
                normalizeSkillTargetRelativePath(requireNotNull(targetRelativePath) { "随 Skill 发布时必须填写目标路径" })
        }
        val dependency = SkillExternalDependency(
            sourceRelativePath = normalizedSource,
            sourceKind = sourceKind,
            role = role,
            inclusionMode = inclusionMode,
            targetRelativePath = normalizedTarget,
            sourceHash = fileHasher.hash(source),
        )
        val updatedDependencies = (
            asset.externalDependencies.filterNot {
                it.sourceRelativePath.equals(normalizedSource, ignoreCase = true)
            } + dependency
            ).sortedBy(SkillExternalDependency::sourceRelativePath)
        require(updatedDependencies.size <= SkillExternalDependencyPolicy.MAX_DEPENDENCY_COUNT) {
            "单个 Skill 最多允许 ${SkillExternalDependencyPolicy.MAX_DEPENDENCY_COUNT} 个外部依赖"
        }
        val updatedAsset = asset.copy(
            source = RecognitionSource.USER,
            confidence = 1.0,
            userConfirmed = true,
            members = (
                asset.members.filterNot { member ->
                    // 同一个 Skill 内同一路径只能有一种成员语义；如果 AI 曾把该根外文件标成
                    // SHARED_REFERENCE/PRIMARY，用户本次明确操作应将其收敛为外部依赖，而不是让
                    // distinctBy 偶然保留旧所有权。Skill 根内文件已在前置校验中被拒绝。
                    member.relativePath.equals(normalizedSource, ignoreCase = true)
                } + RecognizedAssetMember(
                    relativePath = normalizedSource,
                    role = role,
                    ownership = RecognitionOwnership.EXTERNAL_DEPENDENCY,
                )
                ).distinctBy { member -> member.relativePath.lowercase(Locale.ROOT) },
            externalDependencies = updatedDependencies,
            warnings = asset.warnings.filterNot(::isExternalDependencyWarning) +
                "$EXTERNAL_DEPENDENCY_WARNING_PREFIX 已人工维护 ${updatedDependencies.size} 个根外文件/目录引用。",
        )
        val updated = draft.copy(
            status = RecognitionRunStatus.REVIEW_REQUIRED,
            assets = draft.assets.map { current -> if (current.id == asset.id) updatedAsset else current },
            updatedAt = Instant.now(),
            confirmedAt = draft.confirmedAt ?: Instant.now(),
        )
        // 只重建本次编辑的 Skill：同一共享来源被多个 Skill 引用时，其它 Skill 可能仍锁定旧 Hash。
        // 全量严格重建会迫使它们同时升级，破坏分批发布；旧扫描候选应继续保留到用户逐个更新。
        val promoted = buildConfirmedSkillCandidate(project.rootPath, updated, updatedAsset)
        recognitionRepository.saveDraftWithDecision(
            updated,
            assetDecision(updated, updatedAsset, AiAssetDecisionState.CONFIRMED),
        )
        val cached = projectRepository.getCachedScanResult(draft.projectId) ?: discoveryService.scan(project.rootPath)
        projectRepository.replaceScanResult(
            draft.projectId,
            mergePromotedArtifacts(cached, listOf(promoted), replacePreviousAiArtifacts = false),
        )
        return updated
    }

    /**
     * 移除 Skill 的一条人工外部文件/目录依赖。
     *
     * 已发布中央 Revision 保持不可变；项目扫描缓存立即回到不含该依赖的虚拟 Hash，用户下次导入才
     * 会生成新的中央版本。方法不删除来源文件或目标项目中的历史同步副本。
     */
    fun removeSkillExternalDependency(runId: String, assetId: String, sourceRelativePath: String): RecognitionDraft {
        val draft = findRun(runId)
        val asset = requireAsset(draft, assetId)
        require(asset.kind == RecognizedAssetKind.SKILL) { "只有 Skill 可以移除外部依赖" }
        val normalizedSource = normalizeProjectRelativePath(sourceRelativePath, "外部依赖来源")
        require(asset.externalDependencies.any {
            it.sourceRelativePath.equals(normalizedSource, ignoreCase = true)
        }) { "Skill 中不存在该外部依赖：$normalizedSource" }
        val remainingDependencies = asset.externalDependencies.filterNot {
            it.sourceRelativePath.equals(normalizedSource, ignoreCase = true)
        }
        val remainingWarnings = asset.warnings.filterNot(::isExternalDependencyWarning) +
            if (remainingDependencies.isNotEmpty()) {
                listOf(
                    "$EXTERNAL_DEPENDENCY_WARNING_PREFIX 已人工维护 " +
                        "${remainingDependencies.size} 个根外文件/目录引用。",
                )
            } else {
                emptyList()
            }
        val updatedAsset = asset.copy(
            source = RecognitionSource.USER,
            userConfirmed = true,
            members = asset.members.filterNot { member ->
                member.relativePath.equals(normalizedSource, ignoreCase = true) &&
                    member.ownership == RecognitionOwnership.EXTERNAL_DEPENDENCY
            },
            externalDependencies = remainingDependencies,
            warnings = remainingWarnings,
        )
        val updated = draft.copy(
            status = RecognitionRunStatus.REVIEW_REQUIRED,
            assets = draft.assets.map { current -> if (current.id == asset.id) updatedAsset else current },
            updatedAt = Instant.now(),
        )
        val project = projectRepository.findProject(draft.projectId) ?: error("找不到项目：${draft.projectId}")
        // 与新增/修改一致，只替换目标 Skill，保留其它仍锁定旧共享资源 Hash 的项目候选。
        val promoted = buildConfirmedSkillCandidate(project.rootPath, updated, updatedAsset)
        recognitionRepository.saveDraftWithDecision(
            updated,
            assetDecision(updated, updatedAsset, AiAssetDecisionState.CONFIRMED),
        )
        val cached = projectRepository.getCachedScanResult(draft.projectId) ?: discoveryService.scan(project.rootPath)
        projectRepository.replaceScanResult(
            draft.projectId,
            mergePromotedArtifacts(cached, listOf(promoted), replacePreviousAiArtifacts = false),
        )
        return updated
    }

    /**
     * 单独确认一个逻辑资产，并在适用时立即写入项目 Skill 归集/项目发现缓存。
     *
     * Skill/MCP/Rule 在修改确认状态之前先完成协议、项目边界和实时 Hash 校验；其它类型只形成项目
     * 资产明细。成功确认的资产会锁定，同批次其余资产继续保持可编辑、可逐条确认。该方法只写应用
     * SQLite 和项目扫描缓存，不发布中央制品、不创建订阅，也不修改任何项目文件。
     */
    fun confirmAsset(runId: String, assetId: String): RecognitionDraft {
        val draft = findRun(runId)
        validateConfirmableDraft(draft)
        val asset = draft.assets.firstOrNull { it.id == assetId } ?: error("找不到待确认资产：$assetId")
        require(asset.kind != RecognizedAssetKind.OTHER) { "该资产仍为“其它”类型，请先完成分类" }
        require(asset.kind != RecognizedAssetKind.RUNTIME_STATE) {
            "运行状态不再是独立资产类型；请重新扫描并把文件归入所属资产"
        }
        require(!asset.isEffectiveFromStandardScan()) {
            "资产“${asset.name}”已由标准扫描识别并进入项目发现，无需重复确认；如需改变类型，请先修改标签"
        }
        // “忽略”不是一种正式项目资产；确认该标签等价于持久移除候选，避免产生 userConfirmed IGNORE。
        if (asset.kind == RecognizedAssetKind.IGNORE) return removeAsset(runId, assetId)
        if (asset.userConfirmed) return draft
        val project = projectRepository.findProject(draft.projectId) ?: error("找不到项目：${draft.projectId}")
        // 支持中央协议的资产必须先验证成功，避免出现“状态已确认但项目发现无法归集”的半成品。
        if (asset.kind in CENTRAL_SUPPORTED_RECOGNITION_KINDS) {
            buildPromotedCandidate(project.rootPath, draft, asset)
        }
        val confirmed = recognitionRepository.confirmAsset(
            runId,
            assetId,
            assetDecision(draft, asset, AiAssetDecisionState.CONFIRMED),
        )
        val promoted = buildPromotedCandidates(project.rootPath, confirmed, strict = true).first
        val cached = projectRepository.getCachedScanResult(draft.projectId) ?: discoveryService.scan(project.rootPath)
        projectRepository.replaceScanResult(
            draft.projectId,
            mergePromotedArtifacts(cached, promoted, replacePreviousAiArtifacts = true),
        )
        return confirmed
    }

    /**
     * 取消一个资产的正式确认并立即重建项目扫描缓存。
     *
     * 撤销以长期 REVOKED 决策保存；当前草稿仍保留该行且回到未确认状态，用户若改变主意可直接再次
     * 确认并用 CONFIRMED 覆盖撤销。关闭窗口后的下一轮识别会过滤该候选。该方法不删除任何项目
     * 文件、中央制品、订阅或同步历史。
     */
    fun revokeAsset(runId: String, assetId: String): RecognitionDraft {
        val draft = findRun(runId)
        val asset = requireAsset(draft, assetId)
        require(asset.userConfirmed) { "资产“${asset.name}”尚未确认，无需取消确认" }
        val revoked = recognitionRepository.revokeAsset(
            runId,
            assetId,
            assetDecision(draft, asset, AiAssetDecisionState.REVOKED),
        )
        val project = projectRepository.findProject(draft.projectId) ?: error("找不到项目：${draft.projectId}")
        // 从真实标准扫描重新开始，避免只从旧缓存删除一项时残留其它已经失效的 AI Hash。
        val standardScan = discoveryService.scan(project.rootPath)
        projectRepository.replaceScanResult(
            draft.projectId,
            overlayLatestConfirmedArtifacts(draft.projectId, standardScan),
        )
        return revoked
    }

    /** 兼容旧调用方的一次性确认入口；桌面端主流程已改为逐条确认。 */
    fun confirmDraft(runId: String): RecognitionDraft {
        val draft = findRun(runId)
        validateConfirmableDraft(draft)
        require(draft.assets.none(RecognizedAsset::isEffectiveFromStandardScan)) {
            "批次包含已由标准扫描生效的资产，无需批量重复确认；请逐项处理其余待确认资产"
        }
        require(
            draft.assets.none {
                it.kind in setOf(
                    RecognizedAssetKind.OTHER,
                    RecognizedAssetKind.IGNORE,
                    RecognizedAssetKind.RUNTIME_STATE,
                )
            },
        ) {
            "仍有“其它”“忽略”或旧版“运行状态”资产未处理，不能整体确认"
        }
        val project = projectRepository.findProject(draft.projectId) ?: error("找不到项目：${draft.projectId}")
        // 仓储尚未标记 userConfirmed，先逐项构建以确保整批协议校验无误，再原子确认全部资产。
        draft.assets.filter { it.kind in CENTRAL_SUPPORTED_RECOGNITION_KINDS }
            .forEach { asset -> buildPromotedCandidate(project.rootPath, draft, asset) }
        val confirmed = recognitionRepository.confirmDraft(
            runId,
            draft.assets.map { asset -> assetDecision(draft, asset, AiAssetDecisionState.CONFIRMED) },
        )
        val promoted = buildPromotedCandidates(project.rootPath, confirmed, strict = true).first
        val cached = projectRepository.getCachedScanResult(draft.projectId) ?: discoveryService.scan(project.rootPath)
        projectRepository.replaceScanResult(
            draft.projectId,
            mergePromotedArtifacts(cached, promoted, replacePreviousAiArtifacts = true),
        )
        return confirmed
    }

    /**
     * 返回资产真实目录/文件清单，供二级确认框只读预览。
     *
     * 遍历不跟随符号链接，并受固定条目数保护；超过上限只返回前部清单并标记截断。该入口不读取文件
     * 正文，不修改磁盘，也不把清单持久化到数据库。
     */
    fun inspectAsset(runId: String, assetId: String): RecognizedAssetPreview {
        val draft = findRun(runId)
        val asset = requireAsset(draft, assetId)
        val projectRoot = requireProjectRoot(draft.projectId)
        val projectReal = projectRoot.toRealPath()
        val entries = linkedMapOf<String, RecognizedAssetPreviewEntry>()
        var truncated = false
        assetPreviewRoots(projectRoot, asset).forEach { previewRoot ->
            if (truncated) return@forEach
            if (Files.isRegularFile(previewRoot, LinkOption.NOFOLLOW_LINKS)) {
                addPreviewEntry(projectRoot, previewRoot, false, Files.size(previewRoot), entries).also { accepted ->
                    if (!accepted) truncated = true
                }
            } else {
                Files.walkFileTree(previewRoot, object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                        // Windows Junction 不一定表现为普通符号链接，因此同时用 real path 证明目录仍在项目内。
                        if (Files.isSymbolicLink(dir) || attrs.isOther || !dir.toRealPath().startsWith(projectReal)) {
                            return FileVisitResult.SKIP_SUBTREE
                        }
                        return if (addPreviewEntry(projectRoot, dir, true, null, entries)) {
                            FileVisitResult.CONTINUE
                        } else {
                            truncated = true
                            FileVisitResult.TERMINATE
                        }
                    }

                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (!attrs.isRegularFile || Files.isSymbolicLink(file) || !file.toRealPath().startsWith(projectReal)) {
                            return FileVisitResult.CONTINUE
                        }
                        return if (addPreviewEntry(projectRoot, file, false, attrs.size(), entries)) {
                            FileVisitResult.CONTINUE
                        } else {
                            truncated = true
                            FileVisitResult.TERMINATE
                        }
                    }
                })
            }
        }
        return RecognizedAssetPreview(
            assetId = asset.id,
            assetName = asset.name,
            entries = entries.values.sortedWith(compareBy<RecognizedAssetPreviewEntry>({ it.relativePath.count { ch -> ch == '/' } }, { it.relativePath.lowercase(Locale.ROOT) })),
            truncated = truncated,
        )
    }

    /**
     * 读取资产清单内一个普通文本文件的有界正文。
     *
     * @throws IllegalArgumentException 路径不属于该资产、文件不存在、为链接/特殊文件或检测为二进制时抛出。
     */
    fun readAssetText(runId: String, assetId: String, relativePath: String): RecognizedAssetTextPreview {
        val draft = findRun(runId)
        val asset = requireAsset(draft, assetId)
        val projectRoot = requireProjectRoot(draft.projectId)
        val source = resolveProjectPath(projectRoot, relativePath, "预览文件")
        require(Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) { "预览目标不是普通文件：$relativePath" }
        val roots = assetPreviewRoots(projectRoot, asset)
        require(roots.any { root -> source == root || (Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) && source.startsWith(root)) }) {
            "预览文件不属于当前资产：$relativePath"
        }
        return readBoundedText(source, relativePath)
    }

    /**
     * 读取 AI 识别目录树中一个普通文本文件的有界正文。
     *
     * @param runId 当前识别批次 UUID，用于把相对路径绑定到对应项目。
     * @param relativePath 目录树快照提供的 `/` 分隔项目相对路径。
     * @return 最多 512 KiB 的只读文本预览，超限时 [RecognizedAssetTextPreview.truncated] 为 `true`。
     * @throws IllegalArgumentException 路径越界、不存在、是链接/特殊文件或检测为二进制时抛出。
     *
     * 该入口供左侧目录树“查看内容”使用，只返回当前文件正文，不要求它已经归入逻辑资产组。
     */
    fun readRecognitionText(runId: String, relativePath: String): RecognizedAssetTextPreview {
        val draft = findRun(runId)
        val projectRoot = requireProjectRoot(draft.projectId)
        val source = resolveProjectPath(projectRoot, relativePath, "目录树预览文件")
        require(Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) { "目录树预览目标不是普通文件：$relativePath" }
        return readBoundedText(source, relativePath)
    }

    /** 统一执行文件大小、二进制检测和字符集解码，保证两种预览入口的安全规则完全一致。 */
    private fun readBoundedText(source: Path, relativePath: String): RecognizedAssetTextPreview {
        Files.newInputStream(source).use { input ->
            val bytes = input.readNBytes(MAX_PREVIEW_TEXT_BYTES + 1)
            val truncated = bytes.size > MAX_PREVIEW_TEXT_BYTES
            val retained = if (truncated) bytes.copyOf(MAX_PREVIEW_TEXT_BYTES) else bytes
            require(!looksBinary(retained)) { "该文件包含二进制内容，应用内不展示正文：$relativePath" }
            return RecognizedAssetTextPreview(relativePath, decodePreviewText(retained), truncated)
        }
    }

    /** 使用系统文件管理器打开资产根；跨目录资产没有单一根时打开第一个成员所在位置。 */
    fun openAssetFolder(runId: String, assetId: String): Path {
        val draft = findRun(runId)
        val asset = requireAsset(draft, assetId)
        val projectRoot = requireProjectRoot(draft.projectId)
        val target = asset.rootRelativePath?.let { resolveProjectPath(projectRoot, it, "资产根路径") }
            ?: assetPreviewRoots(projectRoot, asset).firstOrNull()
            ?: error("资产没有可打开的项目内成员：${asset.name}")
        return localFolderOpener.openFolderFor(target)
    }

    /**
     * 打开 AI 识别目录树条目对应的文件夹。
     *
     * 目录条目打开自身，文件条目打开父目录；路径仍需重新通过项目边界、链接和存在性校验。该操作只
     * 启动系统文件管理器，不修改识别草稿、扫描缓存、数据库或项目文件。
     */
    fun openRecognitionFolder(runId: String, relativePath: String): Path {
        val draft = findRun(runId)
        val projectRoot = requireProjectRoot(draft.projectId)
        val source = resolveProjectPath(projectRoot, relativePath, "目录树路径")
        return localFolderOpener.openFolderFor(source)
    }

    /**
     * 把项目最近一次确认结果叠加到新的标准扫描快照，供普通“刷新项目”持续保留人工确认制品。
     *
     * 该入口不写数据库，由调用方把返回快照作为一次完整扫描结果提交。已确认资产会重新解析并计算
     * 当前 Hash；协议已经失效的资产不会沿用旧缓存，而是转成 [ScanIssue] 供项目页提示用户重新识别。
     */
    fun overlayLatestConfirmedArtifacts(projectId: String, scanResult: ProjectScanResult): ProjectScanResult {
        val project = projectRepository.findProject(projectId) ?: error("找不到项目：$projectId")
        val confirmed = recognitionRepository.findLatestConfirmedDraft(projectId)
            ?: return scanResult
        return overlayConfirmedDraft(project.rootPath, confirmed, scanResult)
    }

    /** 将一个受支持的确认资产映射为现有 Skill/MCP/Rule 扫描模型。 */
    private fun buildPromotedCandidate(
        projectRoot: Path,
        draft: RecognitionDraft,
        asset: RecognizedAsset,
    ): DiscoveredArtifact = when (asset.kind) {
        RecognizedAssetKind.SKILL -> buildConfirmedSkillCandidate(projectRoot, draft, asset)
        RecognizedAssetKind.MCP_CONFIG -> buildConfirmedMcpCandidate(projectRoot, draft, asset)
        RecognizedAssetKind.RULE -> buildConfirmedRuleCandidate(projectRoot, draft, asset)
        else -> throw IllegalArgumentException("${asset.kind.displayName} 是项目资产，当前没有对应的中央制品协议")
    }

    /**
     * 构建草稿内全部可归集候选。
     *
     * @param strict 为 `true` 时任一候选失败即阻止整体确认；为 `false` 时跳过失效候选并返回扫描问题。
     * @return 成功候选与非严格模式收集的问题；问题路径固定为项目根，避免错误草稿路径越界展示。
     */
    private fun buildPromotedCandidates(
        projectRoot: Path,
        draft: RecognitionDraft,
        strict: Boolean,
    ): Pair<List<DiscoveredArtifact>, List<ScanIssue>> {
        val candidates = mutableListOf<DiscoveredArtifact>()
        val issues = mutableListOf<ScanIssue>()
        val decisions = recognitionRepository.findAssetDecisions(draft.projectId)
            /*
             * 旧版独立 RUNTIME_STATE 的路径决定只针对已经取消的资产类型。运行参数文件现在成为
             * Skill 等资产的普通成员，不能让旧决定通过成员路径命中并撤销整个所属资产。
             */
            .filterNot { decision -> decision.assetKind == RecognizedAssetKind.RUNTIME_STATE }
            .associateBy(ProjectAiAssetDecision::identityKey)
        // 部分确认批次只能把已经由用户逐条确认且未被长期撤销的资产视为正式事实。没有决策记录的
        // 历史 userConfirmed 资产继续兼容；一旦存在 IGNORED/REVOKED，则任何旧批次都不能把它复活。
        draft.assets.filter { asset ->
            val decision = latestDecisionForAsset(asset, decisions)
            asset.userConfirmed &&
                asset.kind in CENTRAL_SUPPORTED_RECOGNITION_KINDS &&
                decision?.state !in SUPPRESSING_DECISION_STATES
        }.forEach { asset ->
            runCatching { buildPromotedCandidate(projectRoot, draft, asset) }
                .onSuccess(candidates::add)
                .onFailure { error ->
                    val message = "人工确认资产“${asset.name}”无法进入项目发现：${safeProtocolMessage(error)}"
                    if (strict) throw IllegalArgumentException(message, error)
                    issues += ScanIssue(projectRoot, message)
                }
        }
        return candidates to issues
    }

    /** 以最新确认结果覆盖旧 AI 候选，同时保留本轮标准扫描得到的其它制品与问题。 */
    private fun overlayConfirmedDraft(
        projectRoot: Path,
        draft: RecognitionDraft,
        scanResult: ProjectScanResult,
    ): ProjectScanResult {
        val (candidates, issues) = buildPromotedCandidates(projectRoot, draft, strict = false)
        return mergePromotedArtifacts(
            scanResult.copy(issues = scanResult.issues + issues),
            candidates,
            replacePreviousAiArtifacts = true,
        )
    }

    /**
     * 合并确认候选到扫描快照。
     *
     * [replacePreviousAiArtifacts] 为 `true` 时先移除全部旧 `ai.confirmed` 条目，使最新确认结果成为
     * 项目发现的唯一人工事实；无论取值如何，同类型、同工具、同路径的标准候选都会由带确认元数据
     * 和实时 Hash 的候选替换，避免中央归集出现重复项目副本。
     */
    private fun mergePromotedArtifacts(
        scanResult: ProjectScanResult,
        candidates: List<DiscoveredArtifact>,
        replacePreviousAiArtifacts: Boolean,
    ): ProjectScanResult {
        val retained = scanResult.artifacts.filterNot { existing ->
            (replacePreviousAiArtifacts && existing.metadata["ai.confirmed"] == "true") ||
                candidates.any { candidate -> sameArtifactLocation(existing, candidate) }
        }
        return scanResult.copy(
            artifacts = (retained + candidates).distinctBy { candidate ->
                Triple(candidate.type, candidate.tool, candidate.path.toAbsolutePath().normalize())
            }.sortedWith(PROMOTED_ARTIFACT_COMPARATOR),
        )
    }

    /** 制品身份按类型、工具和规范化现场路径判定，名称变化不应制造重复副本。 */
    private fun sameArtifactLocation(left: DiscoveredArtifact, right: DiscoveredArtifact): Boolean =
        left.type == right.type &&
            left.tool == right.tool &&
            left.path.toAbsolutePath().normalize() == right.path.toAbsolutePath().normalize()

    /** Skill 必须拥有单一目录根和根级普通 SKILL.md；根外 PRIMARY 成员意味着无法完整打包。 */
    private fun buildConfirmedSkillCandidate(
        projectRoot: Path,
        draft: RecognitionDraft,
        asset: RecognizedAsset,
    ): DiscoveredArtifact {
        val relativeRoot = asset.rootRelativePath
            ?: throw IllegalArgumentException("Skill 没有单一资产根，请先在识别结果中拆分或指定根目录")
        val root = resolveProjectPath(projectRoot, relativeRoot, "Skill 根目录")
        require(Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) { "Skill 根路径不是目录：$relativeRoot" }
        validateSkillTree(root)
        val descriptor = root.resolve("SKILL.md")
        require(Files.isRegularFile(descriptor, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(descriptor)) {
            "Skill 根目录缺少普通文件 SKILL.md：$relativeRoot"
        }
        val rootReal = root.toRealPath()
        asset.members.filter { it.ownership == RecognitionOwnership.PRIMARY }.forEach { member ->
            val memberPath = resolveProjectPath(projectRoot, member.relativePath, "Skill 主要成员")
            require(memberPath.toRealPath().startsWith(rootReal)) {
                "Skill 主要成员位于资产根之外：${member.relativePath}；请改为共享引用/外部依赖或重新分组"
            }
        }
        val metadata = runCatching { SkillFrontmatterParser.parse(descriptor) }.getOrElse { error ->
            throw IllegalArgumentException("SKILL.md frontmatter 无法解析：${safeProtocolMessage(error)}", error)
        }
        val sourceRootHash = fileHasher.hash(root)
        val vendorSources = linkedMapOf<String, Path>()
        asset.externalDependencies.forEach { dependency ->
            val source = resolveProjectPath(projectRoot, dependency.sourceRelativePath, "Skill 外部依赖")
            SkillExternalDependencyPolicy.validateSource(source, dependency.sourceKind, dependency.sourceRelativePath)
            val sourceReal = source.toRealPath()
            require(!sourceReal.startsWith(rootReal)) {
                "Skill 外部依赖已经位于资产根内：${dependency.sourceRelativePath}"
            }
            require(
                dependency.sourceKind != SkillDependencySourceKind.DIRECTORY ||
                    !rootReal.startsWith(sourceReal),
            ) {
                "Skill 外部依赖目录不能包含 Skill 根：${dependency.sourceRelativePath}"
            }
            if (dependency.inclusionMode == SkillDependencyInclusionMode.VENDOR_INTO_SKILL) {
                require(fileHasher.hash(source) == dependency.sourceHash) {
                    "Skill 外部依赖已变化，请在增强识别中重新确认：${dependency.sourceRelativePath}"
                }
                vendorSources[requireNotNull(dependency.targetRelativePath)] = source
            }
        }
        val packagedHash = fileHasher.hashDirectoryWithExternalSources(root, vendorSources)
        val tool = preferredTools(asset, draft, root, RecognizedAssetKind.SKILL).first()
        return promotedArtifact(
            draft = draft,
            asset = asset,
            type = ArtifactType.SKILL,
            tool = tool,
            path = root,
            name = SkillNamePolicy.resolve(metadata, asset.name),
            metadata = metadata + mapOf(
                SkillExternalDependencyCodec.SOURCE_ROOT_HASH_METADATA_KEY to sourceRootHash,
                SkillExternalDependencyCodec.METADATA_KEY to skillDependencyCodec.encode(asset.externalDependencies),
            ),
            checksum = packagedHash,
        )
    }

    /** MCP 配置必须能收敛到一个普通文件，并至少按一个目标工具方言完成只读解析。 */
    private fun buildConfirmedMcpCandidate(
        projectRoot: Path,
        draft: RecognitionDraft,
        asset: RecognizedAsset,
    ): DiscoveredArtifact {
        val source = resolveSingleFileAsset(projectRoot, asset, "MCP 配置")
        val (tool, parsed) = parseWithPreferredTool(
            label = "MCP 配置",
            tools = preferredTools(asset, draft, source, RecognizedAssetKind.MCP_CONFIG),
        ) { candidateTool -> mcpConfigurationParser.parse(candidateTool, source) }
        val metadata = mapOf(
            "mcp.serverCount" to parsed.document.servers.size.toString(),
            "mcp.serverNames" to parsed.document.servers.joinToString(",") { it.name },
            "mcp.warningCount" to parsed.warnings.size.toString(),
        )
        return promotedArtifact(draft, asset, ArtifactType.MCP, tool, source, asset.name, metadata)
    }

    /** Rule 必须能收敛到一个普通文件，并按推断或用户声明的工具方言成功解析。 */
    private fun buildConfirmedRuleCandidate(
        projectRoot: Path,
        draft: RecognitionDraft,
        asset: RecognizedAsset,
    ): DiscoveredArtifact {
        val source = resolveSingleFileAsset(projectRoot, asset, "Rule")
        val (tool, parsed) = parseWithPreferredTool(
            label = "Rule",
            tools = preferredTools(asset, draft, source, RecognizedAssetKind.RULE),
        ) { candidateTool -> ruleConfigurationParser.parse(candidateTool, source) }
        val metadata = mapOf(
            "rule.warningCount" to parsed.warnings.size.toString(),
            "rule.sourceName" to parsed.document.name,
        )
        return promotedArtifact(draft, asset, ArtifactType.RULE, tool, source, asset.name, metadata)
    }

    /** 组装不含源码和密钥值的扫描缓存候选；实时 Hash 是后续防过期导入的基线。 */
    private fun promotedArtifact(
        draft: RecognitionDraft,
        asset: RecognizedAsset,
        type: ArtifactType,
        tool: ToolType,
        path: Path,
        name: String,
        metadata: Map<String, String>,
        checksum: String = fileHasher.hash(path),
    ): DiscoveredArtifact = DiscoveredArtifact(
        name = name,
        type = type,
        tool = tool,
        scope = ArtifactScope.PROJECT,
        path = path.toAbsolutePath().normalize(),
        checksum = checksum,
        metadata = metadata + mapOf(
            "ai.confirmed" to "true",
            "ai.recognitionRunId" to draft.id,
            "ai.assetId" to asset.id,
        ),
        recognitionReason = "用户已在增强识别中确认类型；确认时已完成协议、路径边界和实时 Hash 校验并自动进入项目发现。",
    )

    /**
     * 文件型资产优先使用根文件，其次使用唯一入口/配置成员；无法唯一确定时要求用户先拆分。
     */
    private fun resolveSingleFileAsset(projectRoot: Path, asset: RecognizedAsset, label: String): Path {
        asset.rootRelativePath?.let { root ->
            val rootPath = resolveProjectPath(projectRoot, root, "$label 根路径")
            if (Files.isRegularFile(rootPath, LinkOption.NOFOLLOW_LINKS)) return rootPath
        }
        val prioritized = asset.members.filter { member ->
            member.entryPoint || member.role in setOf(RecognitionPathRole.ENTRY, RecognitionPathRole.CONFIG)
        }
        val sourceMembers = prioritized.ifEmpty { asset.members }
        val files = sourceMembers.map { member ->
            resolveProjectPath(projectRoot, member.relativePath, "$label 成员")
        }.filter { path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) }.distinct()
        require(files.size == 1) {
            when {
                files.isEmpty() -> "$label 没有可导入的普通入口文件，请指定入口或重新分类"
                else -> "$label 包含多个候选入口文件，请先拆分资产组或只保留一个入口"
            }
        }
        return files.single()
    }

    /** 解析项目内相对路径并用 real path 阻止符号链接/Junction 把读取范围带出项目。 */
    private fun resolveProjectPath(projectRoot: Path, relativePath: String, label: String): Path {
        val root = projectRoot.toAbsolutePath().normalize()
        val relative = Path.of(relativePath.replace('/', java.io.File.separatorChar))
        require(!relative.isAbsolute && relative.none { it.toString() == ".." }) { "$label 不是安全的项目相对路径：$relativePath" }
        val resolved = root.resolve(relative).normalize()
        require(resolved.startsWith(root) && Files.exists(resolved, LinkOption.NOFOLLOW_LINKS)) { "$label 不存在或越过项目根：$relativePath" }
        require(!Files.isSymbolicLink(resolved)) { "$label 不能是符号链接：$relativePath" }
        require(resolved.toRealPath().startsWith(root.toRealPath())) { "$label 通过符号链接/Junction 越过项目根：$relativePath" }
        return resolved
    }

    /** 统一校验单条/批量确认的批次状态和项目现场指纹。 */
    private fun validateConfirmableDraft(draft: RecognitionDraft) {
        require(draft.status !in setOf(
            RecognitionRunStatus.STALE,
            RecognitionRunStatus.SOURCE_CHANGED_DURING_RUN,
            RecognitionRunStatus.CANCEL_REQUESTED,
            RecognitionRunStatus.CANCELLING,
            RecognitionRunStatus.CANCEL_FAILED,
        )) { "当前识别结果已过期或运行未安全结束，请重新识别后再确认" }
        require(currentFingerprint(draft.projectId) == draft.projectFingerprint) {
            "项目现场已发生变化，请重新识别后再确认"
        }
    }

    /** 返回指定资产，不存在时给出面向当前操作的稳定错误。 */
    private fun requireAsset(draft: RecognitionDraft, assetId: String): RecognizedAsset =
        draft.assets.firstOrNull { it.id == assetId } ?: error("找不到识别资产：$assetId")

    /** 已确认资产是项目正式明细，不允许在原批次原地改写其类型、成员或删除状态。 */
    private fun requireMutableAsset(draft: RecognitionDraft, assetId: String, operation: String): RecognizedAsset {
        val asset = requireAsset(draft, assetId)
        require(!asset.userConfirmed) { "资产“${asset.name}”已经确认，不能$operation；请重新识别后处理新草稿" }
        return asset
    }

    /**
     * 解析资产预览的最小真实根集合。
     *
     * 如果单一资产根存在，只遍历该根；跨目录资产才逐个使用成员路径。所有路径都复用项目边界与
     * 链接校验，避免预览能力成为读取项目外文件的旁路。
     */
    private fun assetPreviewRoots(projectRoot: Path, asset: RecognizedAsset): List<Path> {
        val relativeRoots = asset.rootRelativePath?.let(::listOf)
            ?: asset.members.map(RecognizedAssetMember::relativePath).distinct()
        return relativeRoots.map { relative -> resolveProjectPath(projectRoot, relative, "资产预览路径") }
            .distinct()
    }

    /** 在固定上限内追加清单条目；返回 false 表示调用方必须停止继续遍历。 */
    private fun addPreviewEntry(
        projectRoot: Path,
        path: Path,
        directory: Boolean,
        sizeBytes: Long?,
        entries: MutableMap<String, RecognizedAssetPreviewEntry>,
    ): Boolean {
        val relative = projectRoot.toAbsolutePath().normalize().relativize(path.toAbsolutePath().normalize())
            .toString().replace('\\', '/').ifBlank { "." }
        if (relative in entries) return true
        if (entries.size >= MAX_PREVIEW_ENTRIES) return false
        entries[relative] = RecognizedAssetPreviewEntry(relative, directory, sizeBytes)
        return true
    }

    /** NUL 字节或过高控制字符比例视为二进制，避免把压缩包/图片误塞入文本组件。 */
    private fun looksBinary(bytes: ByteArray): Boolean {
        if (bytes.any { it == 0.toByte() }) return true
        if (bytes.isEmpty()) return false
        val controls = bytes.count { byte ->
            val value = byte.toInt() and 0xFF
            value < 0x20 && value !in setOf(0x09, 0x0A, 0x0D, 0x0C)
        }
        return controls.toDouble() / bytes.size > MAX_BINARY_CONTROL_RATIO
    }

    /** 优先严格 UTF-8 解码；旧工程文件不是 UTF-8 时再按当前 JVM 默认字符集只读展示。 */
    private fun decodePreviewText(bytes: ByteArray): String = runCatching {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    }.getOrElse { bytes.toString(Charset.defaultCharset()) }

    /** 复用中央 Skill 的严格树约束：忽略目录不打包，其余受管内容禁止链接和特殊文件。 */
    private fun validateSkillTree(root: Path) {
        val attributes = Files.readAttributes(root, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        require(attributes.isDirectory && !attributes.isOther && !Files.isSymbolicLink(root)) { "Skill 根不是普通目录：$root" }
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                require(!Files.isSymbolicLink(dir) && !attrs.isOther) { "Skill 包含链接或特殊目录：$dir" }
                return if (dir != root && ScanIgnoreRules.shouldIgnoreDirectory(dir)) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                require(!Files.isSymbolicLink(file) && attrs.isRegularFile) { "Skill 包含链接或特殊文件：$file" }
                return FileVisitResult.CONTINUE
            }
        })
    }

    /** 工具优先级先看路径方言，再看用户/AI 声明，最后才用分析 CLI 和稳定枚举兜底。 */
    private fun preferredTools(
        asset: RecognizedAsset,
        draft: RecognitionDraft,
        source: Path,
        kind: RecognizedAssetKind,
    ): List<ToolType> = buildList {
        inferTool(source, kind)?.let(::add)
        addAll(asset.supportedTools.sortedBy(ToolType::ordinal))
        draft.cliTool?.let(::add)
        addAll(ToolType.entries)
    }.distinct()

    /** 从稳定文件名/目录名推断配置方言；无法确定时返回 null，交由显式工具集合和解析结果判断。 */
    private fun inferTool(source: Path, kind: RecognizedAssetKind): ToolType? {
        val normalized = source.toString().replace('\\', '/').lowercase(Locale.ROOT)
        val name = source.fileName?.toString()?.lowercase(Locale.ROOT).orEmpty()
        return when (kind) {
            RecognizedAssetKind.MCP_CONFIG -> when {
                name == "config.toml" || normalized.contains("/.codex/") -> ToolType.CODEX
                normalized.contains("/.cursor/") -> ToolType.CURSOR
                normalized.contains("/.claude/") || name.contains("claude") -> ToolType.CLAUDE
                else -> null
            }
            RecognizedAssetKind.RULE -> when {
                name == "agents.md" -> ToolType.CODEX
                name == "claude.md" || name == "claude.local.md" -> ToolType.CLAUDE
                name.endsWith(".mdc") || normalized.contains("/.cursor/rules/") -> ToolType.CURSOR
                else -> null
            }
            else -> null
        }
    }

    /** 按工具优先级尝试只读解析，全部失败时仅回显受控首行错误，不包含配置正文。 */
    private inline fun <T> parseWithPreferredTool(
        label: String,
        tools: List<ToolType>,
        parser: (ToolType) -> T,
    ): Pair<ToolType, T> {
        val failures = mutableListOf<String>()
        tools.forEach { tool ->
            runCatching { parser(tool) }
                .onSuccess { parsed -> return tool to parsed }
                .onFailure { error -> failures += "${tool.displayName}: ${safeProtocolMessage(error)}" }
        }
        throw IllegalArgumentException("$label 无法按 Codex/Cursor/Claude 协议解析：${failures.joinToString("；").take(500)}")
    }

    /** 协议失败提示只保留异常首行并限制长度，禁止把配置正文或密钥值带到普通 UI 错误区。 */
    private fun safeProtocolMessage(error: Throwable): String =
        error.message?.lineSequence()?.firstOrNull()?.take(180)?.takeIf(String::isNotBlank) ?: error::class.simpleName.orEmpty()

    /** 保存当前项目根和 CLI 的精确源码访问授权。 */
    fun authorize(projectId: String, tool: ToolType, accessMode: AiAccessMode): ProjectAiAccessPolicy {
        require(accessMode != AiAccessMode.AI_DISABLED) { "增强识别不调用 AI，因此不需要源码访问授权" }
        val project = projectRepository.findProject(projectId) ?: error("找不到项目：$projectId")
        val policy = ProjectAiAccessPolicy(
            projectId = projectId,
            normalizedRootPath = project.rootPath.toAbsolutePath().normalize().toString(),
            cliTool = tool,
            accessMode = accessMode,
            confirmedAt = Instant.now(),
        )
        recognitionRepository.saveAccessPolicy(policy)
        return policy
    }

    /** 验证当前根路径、CLI 和访问模式是否拥有仍然有效的授权。 */
    fun isAuthorized(projectId: String, tool: ToolType, accessMode: AiAccessMode): Boolean {
        if (accessMode == AiAccessMode.AI_DISABLED) return true
        val project = projectRepository.findProject(projectId) ?: return false
        val normalizedRoot = project.rootPath.toAbsolutePath().normalize().toString()
        return recognitionRepository.findAccessPolicy(projectId, normalizedRoot, tool)?.accessMode == accessMode
    }

    /**
     * 返回当前项目会阻止后续规则/AI 再次识别的人工操作项。
     *
     * 正式 `CONFIRMED` 事实不属于“误移除回收站”，因此不在此列表展示；调用前校验项目存在，
     * 防止 UI 使用过期项目 ID 查询到含义不明确的空列表。
     */
    fun findSuppressingAssetDecisions(projectId: String): List<ProjectAiAssetDecision> {
        require(projectRepository.findProject(projectId) != null) { "找不到项目：$projectId" }
        return recognitionRepository.findAssetDecisions(projectId)
            .filter { decision ->
                /*
                 * 旧版 RUNTIME_STATE 决策不再对应可创建的资产类型，保留数据库兼容读取即可，不在
                 * “手动操作项”中提供恢复入口，避免恢复动作重新制造已取消的特殊标签。
                 */
                decision.state in SUPPRESSING_DECISION_STATES &&
                    decision.assetKind != RecognizedAssetKind.RUNTIME_STATE
            }
    }

    /**
     * 恢复一条被忽略或撤销的路径，并立即按当前现场重建增强识别草稿。
     *
     * 对标准扫描仍能发现的路径，清除决策后候选会自然回来；对用户曾手工标识、规则无法推断的普通
     * 路径，只要它仍存在于本轮物理树，就按决策中保留的原类型重建单路径候选。真实文件已不存在时
     * 仍会清除旧决策，但不会凭空创建失效资产。
     */
    fun restoreSuppressingAssetDecision(
        projectId: String,
        identityKey: String,
    ): ManualDecisionRestoreResult {
        val decision = findSuppressingAssetDecisions(projectId)
            .firstOrNull { candidate -> candidate.identityKey == identityKey }
            ?: error("找不到待恢复的手动操作项")
        check(recognitionRepository.deleteAssetDecision(projectId, identityKey)) {
            "手动操作项已被其它操作恢复，请刷新后重试"
        }
        val prepared = prepareDraft(projectId, AiAccessMode.AI_DISABLED, null)
        val alreadyRecognized = prepared.draft.assets.any { asset ->
            decision.identityKey in asset.decisionMatchIdentityKeys()
        }
        val pathStillVisible = prepared.pathEntries.any { entry -> entry.relativePath == decision.relativePath }
        if (alreadyRecognized || !pathStillVisible) {
            return ManualDecisionRestoreResult(prepared, restoredCount = 1)
        }
        /*
         * 普通目录/文件没有确定性候选时，单条恢复必须还原用户误删前的类型，否则用户虽然清除了
         * IGNORE，却仍需要凭记忆重新打标签。setPathKind 只写应用草稿，不会修改真实项目文件。
         */
        val restoredDraft = setPathKind(prepared.draft.id, decision.relativePath, decision.assetKind)
        return ManualDecisionRestoreResult(
            snapshot = prepared.copy(
                draft = restoredDraft,
                pathEntries = mapTreeAssets(prepared.pathEntries, restoredDraft.assets),
            ),
            restoredCount = 1,
        )
    }

    /**
     * 恢复当前项目默认识别行为：清除全部 `IGNORED / REVOKED`，保留正式确认事实并重新扫描。
     *
     * 该操作不会重放历史人工标签，因为“恢复默认”的目标是回到当前扫描器自然结果；用户若只想
     * 恢复某个普通路径，应使用 [restoreSuppressingAssetDecision]。
     */
    fun restoreDefaultSuppressingDecisions(projectId: String): ManualDecisionRestoreResult {
        require(projectRepository.findProject(projectId) != null) { "找不到项目：$projectId" }
        val restoredCount = recognitionRepository.deleteSuppressingAssetDecisions(projectId)
        return ManualDecisionRestoreResult(
            snapshot = prepareDraft(projectId, AiAccessMode.AI_DISABLED, null),
            restoredCount = restoredCount,
        )
    }

    /** 返回项目真实根目录；CLI 管理器只能通过此受控查询取得工作目录。 */
    fun requireProjectRoot(projectId: String) =
        projectRepository.findProject(projectId)?.rootPath?.toAbsolutePath()?.normalize()
            ?: error("找不到项目：$projectId")

    /** 使用与确定性识别相同算法计算分析后的项目指纹。 */
    fun currentFingerprint(projectId: String): String {
        val project = projectRepository.findProject(projectId) ?: error("找不到项目：$projectId")
        val scan = discoveryService.scan(project.rootPath)
        return candidateService.analyze(project.rootPath, scan).projectFingerprint
    }

    private fun findRun(runId: String): RecognitionDraft =
        recognitionRepository.findDraft(runId) ?: error("找不到识别批次：$runId")

    /**
     * 在候选进入当前草稿前应用项目级忽略/撤销决策。
     *
     * 匹配只依赖项目内代表路径，不依赖资产 UUID、类型或 CLI 来源，因此 AI 改分类、重新分组或生成
     * 新 ID 都不会绕过人工移除。CONFIRMED 决策不在此强制恢复资产正文；正式内容仍来自受校验草稿。
     */
    private fun applyPersistentDecisions(
        projectId: String,
        assets: List<RecognizedAsset>,
    ): List<RecognizedAsset> {
        val decisions = recognitionRepository.findAssetDecisions(projectId)
            /*
             * 旧版可能为单个 runtime-state.json 保存 IGNORED/REVOKED。新版该文件会成为 Skill
             * 等资产的普通成员；若继续参与路径匹配，历史文件级决定会错误抑制整个所属资产。
             */
            .filterNot { decision -> decision.assetKind == RecognizedAssetKind.RUNTIME_STATE }
            .associateBy(ProjectAiAssetDecision::identityKey)
        if (decisions.isEmpty()) return assets
        return assets.filterNot { asset ->
            /*
             * Skill/MCP/Rule 的标准扫描结果是项目当前现场事实，不能被旧版“移除 AI 标签”留下的
             * IGNORED 决策继续隐藏。负向决策只约束增强识别候选和人工确认叠加层。
             */
            !asset.isEffectiveFromStandardScan() &&
                latestDecisionForAsset(asset, decisions)?.state in SUPPRESSING_DECISION_STATES
        }
    }

    /**
     * 从资产根和全部成员路径命中的记录中选择最后一次人工操作。
     *
     * 重新确认通常只覆盖当前代表路径；按 [ProjectAiAssetDecision.updatedAt] 取最新值可确保它优先于
     * 早先从另一个成员路径命中的 IGNORE/REVOKED，同时仍能阻止 AI 改分组绕过最新负向决定。
     */
    private fun latestDecisionForAsset(
        asset: RecognizedAsset,
        decisions: Map<String, ProjectAiAssetDecision>,
    ): ProjectAiAssetDecision? = asset.decisionMatchIdentityKeys()
        .mapNotNull(decisions::get)
        .maxWithOrNull(
            compareBy<ProjectAiAssetDecision>(ProjectAiAssetDecision::updatedAt)
                .thenBy(ProjectAiAssetDecision::identityKey),
        )

    /** 从当前资产构造不含绝对路径和源码正文的项目级人工决策。 */
    private fun assetDecision(
        draft: RecognitionDraft,
        asset: RecognizedAsset,
        state: AiAssetDecisionState,
    ): ProjectAiAssetDecision = ProjectAiAssetDecision(
        projectId = draft.projectId,
        identityKey = asset.decisionIdentityKey(),
        relativePath = asset.decisionRelativePath(),
        state = state,
        assetKind = asset.kind,
        runId = draft.id,
        assetId = asset.id,
        updatedAt = Instant.now(),
    )

    /**
     * 把新一轮规则候选与上一轮人工资产组稳定合并。
     *
     * 路径相同时旧人工分类优先；不属于目录启发式候选的普通文件/目录也必须保留，只要它仍真实存在
     * 于项目根内。否则用户在“增强识别”中手工标注普通路径后，一点击 AI 增强就会丢失刚才的工作。
     * 已从磁盘删除或越过项目根的旧人工资产不会继续带入新草稿。
     */
    private fun mergeStableUserResults(
        projectRoot: Path,
        previous: List<RecognizedAsset>,
        scanned: List<RecognizedAsset>,
    ): List<RecognizedAsset> {
        val matchedPreviousIds = mutableSetOf<String>()
        val mergedScanned = scanned.map { candidate ->
            val old = previous.firstOrNull {
                it.rootRelativePath == candidate.rootRelativePath && it.kind == candidate.kind
            } ?: previous.firstOrNull {
                it.rootRelativePath == candidate.rootRelativePath && it.source == RecognitionSource.USER
            }
            when {
                old == null -> candidate
                old.source == RecognitionSource.USER || old.userConfirmed -> {
                    matchedPreviousIds += old.id
                    candidate.copy(
                        id = old.id,
                        name = old.name,
                        kind = old.kind,
                        source = old.source,
                        userConfirmed = old.userConfirmed,
                    )
                }
                else -> {
                    matchedPreviousIds += old.id
                    candidate.copy(id = old.id)
                }
            }
        }

        val unmatchedUserAssets = previous.filter { old ->
            old.id !in matchedPreviousIds &&
                (old.source == RecognitionSource.USER || old.userConfirmed) &&
                assetStillExists(projectRoot, old)
        }
        return (mergedScanned + unmatchedUserAssets).distinctBy(RecognizedAsset::id)
    }

    /** 只用项目内相对路径检查人工资产是否仍有真实成员；不读取正文、不跟随最终路径符号链接。 */
    private fun assetStillExists(projectRoot: Path, asset: RecognizedAsset): Boolean {
        val normalizedRoot = projectRoot.toAbsolutePath().normalize()
        val paths = buildList {
            asset.rootRelativePath?.let(::add)
            addAll(asset.members.map(RecognizedAssetMember::relativePath))
        }.distinct()
        return paths.any { relativePath ->
            runCatching {
                val relative = Path.of(relativePath.replace('/', java.io.File.separatorChar))
                if (relative.isAbsolute || relative.any { segment -> segment.toString() == ".." }) return@runCatching false
                val resolved = normalizedRoot.resolve(relative).normalize()
                resolved.startsWith(normalizedRoot) &&
                    Files.exists(resolved, LinkOption.NOFOLLOW_LINKS) &&
                    !Files.isSymbolicLink(resolved)
            }.getOrDefault(false)
        }
    }

    /** AI 只能追加或增强候选，不能覆盖 USER/已确认项，也不能移除扫描器已发现资产。 */
    private fun mergeAiWithExisting(existing: List<RecognizedAsset>, aiAssets: List<RecognizedAsset>): List<RecognizedAsset> {
        val result = existing.toMutableList()
        aiAssets.forEach { ai ->
            val index = result.indexOfFirst { it.rootRelativePath == ai.rootRelativePath }
            if (index < 0) {
                result += ai
            } else {
                val old = result[index]
                if (old.source != RecognitionSource.USER && !old.userConfirmed && old.source !in AUTHORITATIVE_RECOGNITION_SOURCES) {
                    result[index] = ai.copy(id = old.id)
                } else if (old.source in AUTHORITATIVE_RECOGNITION_SOURCES && old.kind == ai.kind) {
                    result[index] = old.copy(
                        members = (old.members + ai.members).distinctBy(RecognizedAssetMember::relativePath),
                        supportedTools = old.supportedTools + ai.supportedTools,
                        evidence = (old.evidence + ai.evidence).distinct(),
                        warnings = (old.warnings + ai.warnings).distinct(),
                        confidence = maxOf(old.confidence, ai.confidence),
                    )
                }
            }
        }
        return result.sortedBy { it.rootRelativePath.orEmpty().lowercase() }
    }

    /**
     * 把 AI 或用户合并产生的重复 PRIMARY 成员降级为共享引用，保证每个物理路径只有一个主要所有者。
     *
     * 所有者选择按“用户结论 → 确定性/Manifest 结论 → 资产根精确命中 → 成员角色 → 稳定 ID”排序。
     * 因此扫描器已经证明的 Skill 不会被低置信的文件名启发式 Runtime State 抢走成员；当结论都来自
     * AI 时，直接以该文件为资产根的更具体资产优先。被降级资产仍保留成员和路径关系，只把所有权改成
     * [RecognitionOwnership.SHARED_REFERENCE]，避免丢失跨资产引用证据。
     */
    private fun normalizePrimaryOwnership(assets: List<RecognizedAsset>): List<RecognizedAsset> {
        data class OwnerCandidate(val asset: RecognizedAsset, val member: RecognizedAssetMember)

        val ownerComparator = compareByDescending<OwnerCandidate> { candidate ->
            candidate.asset.userConfirmed || candidate.asset.source == RecognitionSource.USER
        }.thenByDescending { candidate ->
            candidate.asset.source in AUTHORITATIVE_RECOGNITION_SOURCES
        }.thenByDescending { candidate ->
            candidate.asset.rootRelativePath == candidate.member.relativePath
        }.thenByDescending { candidate ->
            when (candidate.member.role) {
                RecognitionPathRole.ROOT -> 5
                RecognitionPathRole.ENTRY -> 4
                RecognitionPathRole.CONFIG,
                RecognitionPathRole.SCRIPT,
                RecognitionPathRole.CONTENT,
                RecognitionPathRole.RESOURCE,
                -> 3
                RecognitionPathRole.REFERENCE, RecognitionPathRole.FIXTURE -> 2
                RecognitionPathRole.LOCAL_STATE -> 1
                RecognitionPathRole.EXCLUDED -> 0
            }
        }.thenBy { candidate -> candidate.asset.id }

        val primaryOwners = assets.flatMap { asset ->
            asset.members.filter { it.ownership == RecognitionOwnership.PRIMARY }
                .map { member -> OwnerCandidate(asset, member) }
        }.groupBy { candidate -> candidate.member.relativePath }
            .mapValues { (_, candidates) -> candidates.sortedWith(ownerComparator).first() }

        return assets.map { asset ->
            val downgradedPaths = mutableListOf<String>()
            val normalizedMembers = asset.members.map { member ->
                val selectedOwner = primaryOwners[member.relativePath]
                if (member.ownership == RecognitionOwnership.PRIMARY && selectedOwner?.asset?.id != asset.id) {
                    downgradedPaths += member.relativePath
                    member.copy(ownership = RecognitionOwnership.SHARED_REFERENCE)
                } else {
                    member
                }
            }
            if (downgradedPaths.isEmpty()) {
                asset.copy(members = normalizedMembers)
            } else {
                val ownershipWarnings = downgradedPaths.map { path ->
                    val ownerName = primaryOwners.getValue(path).asset.name
                    "路径 $path 的主要所有者为“$ownerName”，当前资产按共享引用保留。"
                }
                asset.copy(
                    members = normalizedMembers,
                    warnings = (asset.warnings + ownershipWarnings).distinct(),
                )
            }
        }
    }

    /**
     * 清理旧版“独立运行状态资产”语义，同时保留普通文件在所属资产中的成员关系。
     *
     * `RUNTIME_STATE` 和 `LOCAL_STATE` 已经写入过 SQLite，不能直接删除枚举，否则历史数据库无法
     * 反序列化。新版读取草稿、开始扫描和合并 AI 结果时统一经过此兼容层：
     *
     * 1. 删除独立的 `RUNTIME_STATE` 资产组；真实文件不会被删除，仍存在于物理目录树。
     * 2. 其它资产中遗留的 `LOCAL_STATE` 成员改回由资产类型、入口和所在子目录决定的普通角色。
     * 3. Skill 的 `references/scripts/assets/evals/agents` 继续使用既有包结构角色，因此
     *    `references/runtime-state.json` 会像同目录其它文件一样参与 Skill Hash、导入和同步。
     *
     * @param assets 来自历史草稿、确定性扫描或 AI CLI 的逻辑资产列表。
     * @return 不再包含独立运行状态资产和本地状态成员角色的兼容列表。
     */
    private fun removeLegacyRuntimeStateSemantics(assets: List<RecognizedAsset>): List<RecognizedAsset> =
        assets.filterNot { asset -> asset.kind == RecognizedAssetKind.RUNTIME_STATE }
            .map { asset ->
                val members = asset.members.map { member ->
                    if (member.role != RecognitionPathRole.LOCAL_STATE) {
                        member
                    } else {
                        member.copy(role = ordinaryMemberRole(asset, member))
                    }
                }
                asset.copy(members = members)
            }

    /**
     * 为旧版 `LOCAL_STATE` 成员恢复普通资产角色。
     *
     * 入口和根路径优先；Skill 再按规范辅助目录分类，其它资产按配置型或正文型成员处理。该方法只
     * 改结构化元数据，不访问文件，也不会根据文件名重新推断独立资产。
     */
    private fun ordinaryMemberRole(
        asset: RecognizedAsset,
        member: RecognizedAssetMember,
    ): RecognitionPathRole {
        if (member.entryPoint) return RecognitionPathRole.ENTRY
        if (member.relativePath == asset.rootRelativePath) return RecognitionPathRole.ROOT
        if (asset.kind == RecognizedAssetKind.SKILL) {
            val root = asset.rootRelativePath
            val prefix = root?.let { if (it == ".") "" else "$it/" }
            if (prefix != null && member.relativePath.startsWith(prefix)) {
                return when (member.relativePath.removePrefix(prefix).substringBefore('/').lowercase(Locale.ROOT)) {
                    "agents" -> RecognitionPathRole.CONFIG
                    "scripts" -> RecognitionPathRole.SCRIPT
                    "references" -> RecognitionPathRole.REFERENCE
                    "assets" -> RecognitionPathRole.CONTENT
                    "evals" -> RecognitionPathRole.FIXTURE
                    else -> RecognitionPathRole.CONTENT
                }
            }
        }
        return when (asset.kind) {
            RecognizedAssetKind.MCP_CONFIG, RecognizedAssetKind.RULE -> RecognitionPathRole.CONFIG
            else -> RecognitionPathRole.CONTENT
        }
    }

    /**
     * 修正 AI 对 Agent Skills 包结构的常见误判。
     *
     * 部分 CLI 会把 `<skill>/agents/openai.yaml` 解释为独立 AGENT。该文件实际是 Skill 的产品元数据；
     * 因此只要父目录已被确定性扫描或本轮 AI 识别为 SKILL，就把直属规范辅助目录成员并回 Skill，
     * 并移除伪资产。真正位于项目其它位置的 Agent 不受影响。
     */
    private fun normalizeAiSkillPackages(
        existing: List<RecognizedAsset>,
        aiAssets: List<RecognizedAsset>,
    ): List<RecognizedAsset> {
        val skillRoots = (existing + aiAssets).asSequence()
            .filter { it.kind == RecognizedAssetKind.SKILL }
            .mapNotNull(RecognizedAsset::rootRelativePath)
            .toSet()
        if (skillRoots.isEmpty()) return aiAssets

        val auxiliaryBySkill = mutableMapOf<String, MutableList<RecognizedAssetMember>>()
        val retained = aiAssets.filterNot { candidate ->
            if (candidate.kind == RecognizedAssetKind.SKILL) return@filterNot false
            val root = candidate.rootRelativePath ?: return@filterNot false
            val owner = skillRoots.firstOrNull { skillRoot ->
                val prefix = if (skillRoot == ".") "" else "$skillRoot/"
                val relative = root.removePrefix(prefix)
                root.startsWith(prefix) && '/' !in relative && relative.lowercase() in SKILL_AUXILIARY_DIRECTORIES
            } ?: return@filterNot false
            auxiliaryBySkill.getOrPut(owner, ::mutableListOf).addAll(candidate.members)
            true
        }.toMutableList()

        auxiliaryBySkill.forEach { (skillRoot, members) ->
            val index = retained.indexOfFirst { it.kind == RecognizedAssetKind.SKILL && it.rootRelativePath == skillRoot }
            if (index >= 0) {
                retained[index] = retained[index].copy(
                    members = (retained[index].members + members.map { it.copy(role = RecognitionPathRole.CONFIG) })
                        .distinctBy(RecognizedAssetMember::relativePath),
                    evidence = (retained[index].evidence + "Skill 规范辅助目录已归入 $skillRoot").distinct(),
                )
            }
        }
        return retained
    }

    /**
     * 按最终逻辑资产集合重建物理树的资产 ID 与展示标签映射。
     *
     * 候选扫描、人工维护和 AI 合并都可能保留旧 UUID、创建新 UUID 或改变成员归属。调用方每次整体
     * 替换草稿后都必须使用本方法同步 [entries]，否则右侧资产虽然能够按路径定位，左侧却会因为
     * `assetIds` 仍是旧值而无法高亮。该转换只消费内存快照，不访问项目文件，也不持久化正文。
     *
     * @param entries 当前项目物理目录树快照；相对路径已通过项目边界校验。
     * @param assets 即将展示的最终逻辑资产集合。
     * @return 保留目录顺序和结构、但资产 ID 与建议类型已和 [assets] 对齐的新列表。
     */
    internal fun mapTreeAssets(
        entries: List<RecognitionPathEntry>,
        assets: List<RecognizedAsset>,
    ): List<RecognitionPathEntry> =
        entries.map { entry ->
            val matches = assets.filter { asset -> asset.members.any { member -> member.relativePath == entry.relativePath } }
            entry.copy(
                assetIds = matches.mapTo(linkedSetOf(), RecognizedAsset::id),
                suggestedKind = matches.maxByOrNull(RecognizedAsset::confidence)?.kind,
            )
        }

    /** 规范化并校验项目根内相对路径；文件是否存在由随后带项目根上下文的解析负责。 */
    private fun normalizeProjectRelativePath(path: String, label: String): String {
        val normalized = path.replace('\\', '/').removePrefix("./").trimEnd('/')
        require(normalized.isNotBlank() && !normalized.startsWith('/') && !DRIVE_PREFIX.matches(normalized)) {
            "$label 必须是项目内相对路径：$path"
        }
        require(normalized.split('/').none { segment -> segment.isBlank() || segment == "." || segment == ".." }) {
            "$label 包含空片段或越界片段：$path"
        }
        return normalized
    }

    /** 校验 VENDOR 模式的目标只能是 Skill 根内文件或目录快照的安全相对路径。 */
    private fun normalizeSkillTargetRelativePath(path: String): String {
        val normalized = normalizeProjectRelativePath(path, "Skill 内目标路径")
        require(normalized != ".") { "Skill 外部依赖不能覆盖整个 Skill 根目录" }
        val target = Path.of(normalized)
        require(!ScanIgnoreRules.shouldIgnoreFile(target)) { "Skill 内目标会被 Hash 忽略：$normalized" }
        require(target.none(ScanIgnoreRules::shouldIgnoreDirectory)) { "Skill 内目标位于忽略目录：$normalized" }
        return normalized
    }

    /** 同时识别当前与单文件旧版警告前缀，避免用户升级后看到重复提示。 */
    private fun isExternalDependencyWarning(warning: String): Boolean =
        warning.startsWith(EXTERNAL_DEPENDENCY_WARNING_PREFIX) ||
            warning.startsWith(LEGACY_EXTERNAL_DEPENDENCY_WARNING_PREFIX)

    /** AI 的每个成员必须真实存在且经 real path 证明仍位于项目根内；链接越界结果整体拒绝。 */
    private fun validateAiEvidencePaths(projectId: String, assets: List<RecognizedAsset>) {
        val projectRoot = requireProjectRoot(projectId)
        val realRoot = projectRoot.toRealPath()
        assets.forEach { asset ->
            asset.members.forEach { member ->
                val relative = java.nio.file.Path.of(member.relativePath.replace('/', java.io.File.separatorChar))
                require(!relative.isAbsolute && relative.none { it.toString() == ".." }) {
                    "AI 返回越界成员路径：${member.relativePath}"
                }
                val resolved = projectRoot.resolve(relative).normalize()
                require(resolved.startsWith(projectRoot) && Files.exists(resolved)) {
                    "AI 返回不存在或越界成员路径：${member.relativePath}"
                }
                require(resolved.toRealPath().startsWith(realRoot)) {
                    "AI 返回的成员路径通过符号链接/Junction 越界：${member.relativePath}"
                }
            }
        }
    }

    companion object {
        /** 单资产目录预览最多列出 500 个条目，防止意外选择大型源码根后长时间占用 UI。 */
        private const val MAX_PREVIEW_ENTRIES = 500
        /** 单文件正文最多保留 512 KiB；超出部分通过 UI 截断提示和“打开文件夹”交给用户查看。 */
        private const val MAX_PREVIEW_TEXT_BYTES = 512 * 1024
        /** 控制字符超过 3% 时认为是二进制；换行、制表和换页不计入控制字符。 */
        private const val MAX_BINARY_CONTROL_RATIO = 0.03
        /** 人工依赖警告的稳定前缀，修改或移除依赖时只替换本功能自己的提示。 */
        private const val EXTERNAL_DEPENDENCY_WARNING_PREFIX = "Skill 外部依赖："
        /** 兼容目录版上线前已经持久化到 recognized_asset_note 的单文件提示。 */
        private const val LEGACY_EXTERNAL_DEPENDENCY_WARNING_PREFIX = "Skill 外部文件依赖："
        private val DRIVE_PREFIX = Regex("^[A-Za-z]:")
        /** 根、入口、本地状态和排除项不能作为 Skill 根外待物化来源的业务角色。 */
        private val INVALID_EXTERNAL_DEPENDENCY_ROLES = setOf(
            RecognitionPathRole.ROOT,
            RecognitionPathRole.ENTRY,
            RecognitionPathRole.LOCAL_STATE,
            RecognitionPathRole.EXCLUDED,
        )
        private val SKILL_AUXILIARY_DIRECTORIES = setOf("agents", "scripts", "references", "assets", "evals")
        /** 只有三类已经具备安全中央协议的确认资产会进入项目扫描缓存。 */
        private val CENTRAL_SUPPORTED_RECOGNITION_KINDS = setOf(
            RecognizedAssetKind.SKILL,
            RecognizedAssetKind.MCP_CONFIG,
            RecognizedAssetKind.RULE,
        )
        /** 两类负向人工决策都必须在扫描和 AI 合并边界过滤。 */
        private val SUPPRESSING_DECISION_STATES = setOf(
            AiAssetDecisionState.IGNORED,
            AiAssetDecisionState.REVOKED,
        )
        /** 与普通扫描缓存一致的稳定顺序，避免每次确认后项目明细无意义跳动。 */
        private val PROMOTED_ARTIFACT_COMPARATOR =
            compareBy<DiscoveredArtifact>({ it.type.ordinal }, { it.tool.ordinal }, { it.name.lowercase(Locale.ROOT) })
                .thenBy { it.path.toString().lowercase(Locale.ROOT) }
        /** 标准扫描器和入口清单都是可由物理文件证明的结论，AI 只能增强同类型信息，不能改写类型。 */
        private val AUTHORITATIVE_RECOGNITION_SOURCES = setOf(
            RecognitionSource.DETERMINISTIC_SCANNER,
            RecognitionSource.MANIFEST,
        )

        /** 创建共享同一 SQLite 文件的默认应用服务。 */
        fun createDefault(): ProjectAiRecognitionService {
            val database = SqliteDatabase(AppPaths.databasePath())
            val projectRepository = SqliteProjectRepository(database)
            return ProjectAiRecognitionService(
                projectRepository = projectRepository,
                recognitionRepository = SqliteAiRecognitionRepository(database),
            )
        }
    }
}
