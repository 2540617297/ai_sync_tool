package com.ttxp.aisync.application

import com.ttxp.aisync.domain.RuleTargetManagementMode
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.FileHasher
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * 为被 Codex Guidance 删除安全门阻断的用户提供受控 `AGENTS.md` 文本编辑能力。
 *
 * 本服务只允许编辑已登记项目内、仍有明确 Codex Guidance 订阅的根级 `AGENTS.md`。打开时记录完整
 * SHA-256，暂存前重新构建删除计划并复核项目、订阅、路径与实时 Hash。暂存只产生内存草稿，不写
 * 项目文件；最终确认删除时，执行器才把草稿、Guidance 删除与 manifest 更新放入同一补偿事务。
 * UI 只能传递用户编辑后的文本，不能直接访问或写入项目文件。
 */
class RuleProjectAgentsEditorService(
    private val planningService: RuleSyncPlanningService,
    private val fileHasher: FileHasher = FileHasher(),
) {
    /**
     * 打开当前订阅对应的项目根 `AGENTS.md`。
     *
     * @param projectId 已登记项目 ID。
     * @param artifactId 待移除的中央 Rule ID。
     * @return 严格 UTF-8 文本、当前 Hash、项目路径和待清理 Guidance 引用路径。
     * @throws IllegalStateException 订阅不是 Codex Guidance、文件缺失/过大、包含 NUL 或编码无效时抛出。
     */
    fun open(projectId: String, artifactId: String): RuleProjectAgentsEditSnapshot {
        val operation = planningService.buildRemovalPlan(projectId, artifactId, ToolType.CODEX).operations.single()
        check(operation.managementMode == RuleTargetManagementMode.REFERENCED_GUIDANCE) {
            "只有 Codex Guidance 删除冲突支持在应用内编辑 AGENTS.md。"
        }
        val project = planningService.listProjects().singleOrNull { it.id == projectId }
            ?: error("待编辑 Rule 所属项目已移除：$projectId")
        val projectRoot = project.rootPath.toAbsolutePath().normalize()
        val agentsPath = projectRoot.resolve(AGENTS_FILE_NAME).normalize()
        check(agentsPath.startsWith(projectRoot) && agentsPath != projectRoot) { "AGENTS.md 路径越出项目边界" }
        check(Files.isRegularFile(agentsPath, LinkOption.NOFOLLOW_LINKS)) {
            "项目 AGENTS.md 不存在或不是普通文件：$agentsPath"
        }
        val bytes = Files.readAllBytes(agentsPath)
        check(bytes.size <= MAX_EDITABLE_BYTES) { "AGENTS.md 超过应用内编辑上限 ${MAX_EDITABLE_BYTES / 1024} KiB。" }
        check(bytes.none { it == 0.toByte() }) { "AGENTS.md 包含 NUL，不能作为文本安全编辑。" }
        val content = decodeUtf8(bytes, agentsPath)
        val referencePath = projectRoot.relativize(operation.targetPath.toAbsolutePath().normalize()).joinToString("/")
        return RuleProjectAgentsEditSnapshot(
            projectId = projectId,
            artifactId = artifactId,
            artifactName = operation.artifactName,
            projectRoot = projectRoot,
            agentsPath = agentsPath,
            guidanceReferencePath = referencePath,
            expectedHash = fileHasher.hashFile(agentsPath),
            content = content,
        )
    }

    /**
     * 暂存用户确认的完整 `AGENTS.md` 文本。
     *
     * @param snapshot 打开编辑器时的安全快照；路径和 Hash 不得由 UI 重建。
     * @param editedContent 用户编辑后的完整文本，可为空但不得含 NUL，UTF-8 最大 512 KiB。
     * @return 仅驻留当前删除会话内存的草稿；本方法没有文件写入副作用。
     * @throws IllegalStateException 订阅、项目路径或现场 Hash 在打开后变化时抛出。
     */
    fun stage(snapshot: RuleProjectAgentsEditSnapshot, editedContent: String): RuleProjectAgentsEditDraft {
        check('\u0000' !in editedContent) { "AGENTS.md 包含 NUL，不能暂存。" }
        val bytes = editedContent.toByteArray(StandardCharsets.UTF_8)
        check(bytes.size <= MAX_EDITABLE_BYTES) { "AGENTS.md 超过应用内编辑上限 ${MAX_EDITABLE_BYTES / 1024} KiB。" }
        val fresh = open(snapshot.projectId, snapshot.artifactId)
        check(fresh.projectRoot == snapshot.projectRoot && fresh.agentsPath == snapshot.agentsPath) {
            "项目或 AGENTS.md 路径在编辑期间已变化，请重新打开。"
        }
        check(fresh.expectedHash == snapshot.expectedHash) {
            "AGENTS.md 在编辑期间已被其它程序修改，请重新打开后合并。"
        }
        check(!bytes.contentEquals(snapshot.content.toByteArray(StandardCharsets.UTF_8))) {
            "AGENTS.md 草稿没有变化，无需暂存。"
        }
        return RuleProjectAgentsEditDraft(
            projectId = snapshot.projectId,
            artifactId = snapshot.artifactId,
            agentsPath = snapshot.agentsPath,
            expectedHash = snapshot.expectedHash,
            content = editedContent,
            contentHash = hash(bytes),
        )
    }

    /** 严格 UTF-8 解码，拒绝用替换字符掩盖非法字节。 */
    private fun decodeUtf8(bytes: ByteArray, path: Path): String = runCatching {
        StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    }.getOrElse { error -> throw IllegalStateException("AGENTS.md 不是严格 UTF-8 文本：$path", error) }

    /** 编辑内容使用与项目同步相同的小写 SHA-256 身份。 */
    private fun hash(bytes: ByteArray): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        private const val AGENTS_FILE_NAME: String = "AGENTS.md"
        private const val MAX_EDITABLE_BYTES: Int = 512 * 1024
    }
}

/**
 * 应用内 `AGENTS.md` 编辑快照。
 *
 * 路径、项目根和 [expectedHash] 都是保存安全门的一部分；UI 只能修改 [content] 的后继文本，不得自行
 * 构造该对象。明文只驻留当前编辑会话内存，不写 SQLite 或普通日志。
 */
data class RuleProjectAgentsEditSnapshot(
    val projectId: String,
    val artifactId: String,
    val artifactName: String,
    val projectRoot: Path,
    val agentsPath: Path,
    val guidanceReferencePath: String,
    val expectedHash: String,
    val content: String,
)

/**
 * 项目 Rule 删除会话中的 `AGENTS.md` 内存草稿。
 *
 * [expectedHash] 绑定打开编辑器时的磁盘版本，[contentHash] 绑定用户暂存的完整 UTF-8 文本。规划器
 * 和执行器都会复核项目、制品、路径及两个 Hash；对象不持久化，取消删除即丢弃。
 */
data class RuleProjectAgentsEditDraft(
    val projectId: String,
    val artifactId: String,
    val agentsPath: Path,
    val expectedHash: String,
    val content: String,
    val contentHash: String,
)
