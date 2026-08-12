package com.ttxp.aisync.application

import com.ttxp.aisync.domain.FileChangeType
import com.ttxp.aisync.domain.SkillOccurrence
import com.ttxp.aisync.domain.SkillVariantComparison
import com.ttxp.aisync.domain.SkillVariantFileChangeType
import com.ttxp.aisync.domain.SkillVariantFileDiff
import com.ttxp.aisync.domain.SkillVariantLineChangeType
import com.ttxp.aisync.domain.SkillVariantLineDiff
import com.ttxp.aisync.domain.SkillVariantSource
import com.ttxp.aisync.infrastructure.FileDiffService
import com.ttxp.aisync.infrastructure.FileHasher
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * 对两个项目级或用户级 Skill 副本生成文件级和文本逐行只读差异。
 *
 * 面向新人的功能定位：这是“制品库”页面里“对比所选”功能背后的服务，对应 README 中
 * “主动勾选恰好两个副本，勾选顺序决定左右位置”以及“类似 IDEA 的左右双栏差异窗口”。
 * 用户勾选两个同名 Skill 的项目副本后，本服务会：
 * 1. 先确认两侧内容没有在用户操作过程中被修改（重新计算 Hash 比对）；
 * 2. 找出哪些文件是新增、修改、删除的（文件级差异）；
 * 3. 对内容被修改的文本文件，再生成逐行的“哪些行是左边独有、哪些行是右边独有、
 *    哪些行两边都有（未变化的上下文行）”，这就是差异窗口里红绿背景高亮的数据来源。
 *
 * 服务先实时复核两侧目录 Hash，避免用户依据过期扫描缓存选错版本；文件级比较复用同步计划的
 * [FileDiffService]。文本预览限制文件大小和 LCS 矩阵规模，避免异常 Skill 占满桌面应用内存。
 */
class SkillVariantComparisonService(
    private val fileHasher: FileHasher = FileHasher(),
    private val fileDiffService: FileDiffService = FileDiffService(fileHasher),
) {
    /** 文本预览允许读取的单文件最大字节数；更大文件仍展示 Hash 和文件级变化。 */
    private val maximumPreviewBytes = 512L * 1024L

    /** LCS 两侧允许的最大行数，限制动态规划矩阵的内存和计算时间。 */
    private val maximumLineCount = 600

    /** 两侧各最多 600 行，最坏情况下全部不同会产生 1200 条对齐行。 */
    private val maximumRenderedLines = maximumLineCount * 2

    /**
     * 比较两个项目扫描到的 Skill 副本，保留原有调用入口。
     *
     * @param left 用户选定的基准版本，路径可以是 Skill 目录或单文件。
     * @param right 待比较版本，必须与 left 不是同一路径。
     * @return 按相对路径排序的变化文件及逐行预览；完全一致时 files 为空。
     * @throws IllegalArgumentException 两侧相同、路径无效或实时 Hash 已变化时抛出。
     * @throws java.io.IOException 目录遍历或文件读取失败时抛出；方法没有写入副作用。
     */
    fun compare(left: SkillOccurrence, right: SkillOccurrence): SkillVariantComparison {
        return compare(SkillVariantSource.Project(left), SkillVariantSource.Project(right))
    }

    /**
     * 比较两个已由上层完成作用域身份验证的 Skill 副本。
     *
     * @param left 第一个勾选的项目级或用户级来源，显示在 Diff 左侧。
     * @param right 第二个勾选的来源，显示在 Diff 右侧。
     * @return 保留两侧真实作用域身份的只读差异。
     * @throws IllegalArgumentException 路径相同、缺少安全 Hash 或内容已变化时抛出。
     */
    fun compare(left: SkillVariantSource, right: SkillVariantSource): SkillVariantComparison {
        val leftPath = left.path.toAbsolutePath().normalize()
        val rightPath = right.path.toAbsolutePath().normalize()
        require(leftPath != rightPath) { "请选择两个不同的 Skill 副本进行比较。" }
        val leftHash = requireNotNull(left.checksum) { "左侧 Skill 缺少安全内容 Hash，请重新扫描。" }
        val rightHash = requireNotNull(right.checksum) { "右侧 Skill 缺少安全内容 Hash，请重新扫描。" }
        val files = comparePaths(
            leftPath = leftPath,
            rightPath = rightPath,
            expectedLeftHash = leftHash,
            expectedRightHash = rightHash,
            leftChangedMessage = staleSourceMessage(left),
            rightChangedMessage = staleSourceMessage(right),
        )
        return SkillVariantComparison(left = left, right = right, files = files)
    }

    /** 根据作用域给出准确的过期处理入口，避免用户级来源被误提示“刷新项目”。 */
    private fun staleSourceMessage(source: SkillVariantSource): String = when (source) {
        is SkillVariantSource.Project ->
            "${source.occurrence.projectName} 中的 Skill 已发生变化，请先刷新项目扫描缓存。"
        is SkillVariantSource.User ->
            "用户级 ${source.artifact.name} 已发生变化，请先重新扫描用户环境。"
        is SkillVariantSource.Central ->
            "中央 Skill ${source.artifact.name} 工作目录与 ACTIVE Revision 已不一致，请先刷新中央目录。"
    }

    /**
     * 比较两棵已经由上层确定身份的 Skill 文件树，并生成可供同步计划窗口展示的逐行预览。
     *
     * 与 [compare] 不同，本入口不依赖项目扫描副本模型，允许右侧目标尚不存在；同步规划服务用它
     * 比较“中央 ACTIVE Revision → 项目目标”。调用前后的实时 Hash 都必须与用户看到的计划一致，
     * 否则拒绝返回 Diff，避免用过期内容帮助用户作出接管决定。
     *
     * @param leftPath 左侧中央目录或文件，必须存在。
     * @param rightPath 右侧项目目标；目标尚未创建时可以不存在。
     * @param expectedLeftHash 用户当前计划中展示的中央 Hash，不可为空。
     * @param expectedRightHash 用户当前计划中展示的目标 Hash；目标不存在时为空。
     * @param leftChangedMessage 左侧 Hash 已变化时的用户提示。
     * @param rightChangedMessage 右侧 Hash 已变化时的用户提示。
     * @return 按相对路径稳定排序的全部文件差异以及受大小、编码约束的逐行文本预览。
     * @throws IllegalArgumentException 路径相同、Hash 变化或文件树不受支持时抛出。
     * @throws java.io.IOException 遍历或读取失败时抛出；方法没有写入副作用。
     */
    fun comparePaths(
        leftPath: Path,
        rightPath: Path,
        expectedLeftHash: String,
        expectedRightHash: String?,
        leftChangedMessage: String = "中央 Skill 内容已变化，请重新生成同步计划。",
        rightChangedMessage: String = "项目 Skill 内容已变化，请重新生成同步计划。",
    ): List<SkillVariantFileDiff> {
        val normalizedLeft = leftPath.toAbsolutePath().normalize()
        val normalizedRight = rightPath.toAbsolutePath().normalize()
        require(normalizedLeft != normalizedRight) { "Skill Diff 两侧路径不能相同。" }
        // 和 CentralArtifactService.importLocalSkill 一样执行防过期复核。右侧 null 明确表示计划生成时
        // 目标不存在；如果查看 Diff 前目标被创建，也必须阻断而不是把新现场伪装成旧计划内容。
        require(fileHasher.hash(normalizedLeft) == expectedLeftHash) { leftChangedMessage }
        val liveRightHash = if (Files.exists(normalizedRight)) fileHasher.hash(normalizedRight) else null
        require(liveRightHash == expectedRightHash) { rightChangedMessage }

        // 先做“文件级”比较（只看哪些文件新增/修改/删除，不看具体内容差异），
        // 再对每个发生变化的文件调用 buildFileDiff 补充逐行文本预览。
        return fileDiffService.compare(normalizedLeft, normalizedRight).map { fileDiff ->
            val changeType = when (fileDiff.changeType) {
                FileChangeType.ADD -> SkillVariantFileChangeType.ONLY_LEFT
                FileChangeType.MODIFY -> SkillVariantFileChangeType.MODIFIED
                FileChangeType.DELETE -> SkillVariantFileChangeType.ONLY_RIGHT
                FileChangeType.UNCHANGED -> error("文件比较服务不应返回未变化文件：${fileDiff.relativePath}")
            }
            buildFileDiff(
                leftRoot = normalizedLeft,
                rightRoot = normalizedRight,
                relativePath = fileDiff.relativePath,
                changeType = changeType,
                leftHash = fileDiff.centralHash,
                rightHash = fileDiff.targetHash,
            )
        }
    }

    /**
     * 为一个变化文件补充安全的文本预览。
     *
     * 单侧文件会把全部可预览文本标记为删除或新增；双侧修改文件使用 LCS 对齐。
     */
    private fun buildFileDiff(
        leftRoot: Path,
        rightRoot: Path,
        relativePath: String,
        changeType: SkillVariantFileChangeType,
        leftHash: String?,
        rightHash: String?,
    ): SkillVariantFileDiff {
        val leftFile = leftHash?.let { resolveFile(leftRoot, relativePath) }
        val rightFile = rightHash?.let { resolveFile(rightRoot, relativePath) }
        val leftText = leftFile?.let(::readPreviewText)
        val rightText = rightFile?.let(::readPreviewText)
        val unavailableReason = leftText?.error ?: rightText?.error
        if (unavailableReason != null) {
            return SkillVariantFileDiff(relativePath, changeType, leftHash, rightHash, emptyList(), unavailableReason)
        }

        val leftLines = leftText?.lines.orEmpty()
        val rightLines = rightText?.lines.orEmpty()
        if (leftLines.size > maximumLineCount || rightLines.size > maximumLineCount) {
            return SkillVariantFileDiff(
                relativePath,
                changeType,
                leftHash,
                rightHash,
                emptyList(),
                "文件行数过多，仅展示文件级差异和 Hash。",
            )
        }

        val allLines = buildLineDiff(leftLines, rightLines)
        val truncated = allLines.size > maximumRenderedLines
        val normalizedTextMessage = if (changeType == SkillVariantFileChangeType.MODIFIED && allLines.isEmpty()) {
            // Hash 不同但规范化文本行相同，通常意味着 CRLF/LF 或文件末尾换行差异，必须向用户说明。
            "逐行文本一致，差异可能来自换行符、文件末尾换行或编码标记。"
        } else {
            null
        }
        return SkillVariantFileDiff(
            relativePath = relativePath,
            changeType = changeType,
            leftHash = leftHash,
            rightHash = rightHash,
            previewLines = allLines.take(maximumRenderedLines),
            previewMessage = when {
                truncated -> "差异内容较多，仅展示前 $maximumRenderedLines 行。"
                normalizedTextMessage != null -> normalizedTextMessage
                else -> null
            },
        )
    }

    /**
     * 将相对文件路径解析到指定 Skill 根内。
     * 单文件 Skill 只接受自身文件名；目录 Skill 拒绝绝对路径和 `..` 越界。
     */
    private fun resolveFile(root: Path, relativePath: String): Path {
        val normalizedRoot = root.toAbsolutePath().normalize()
        val resolved = if (Files.isRegularFile(normalizedRoot)) {
            require(relativePath == normalizedRoot.fileName.toString()) { "单文件 Skill 的相对路径不匹配：$relativePath" }
            normalizedRoot
        } else {
            normalizedRoot.resolve(relativePath).normalize()
        }
        require(resolved.startsWith(normalizedRoot)) { "Skill 差异文件路径越界：$relativePath" }
        require(Files.isRegularFile(resolved)) { "Skill 差异文件不存在：$resolved" }
        return resolved
    }

    /**
     * 读取严格 UTF-8 文本；二进制、超限或解码失败时返回用户可理解的原因。
     * 空文件返回零行，末尾换行不会额外制造虚假空行。
     */
    private fun readPreviewText(path: Path): PreviewText {
        val size = Files.size(path)
        if (size > maximumPreviewBytes) return PreviewText(error = "文件超过 512 KiB，仅展示文件级差异和 Hash。")
        val bytes = Files.readAllBytes(path)
        if (bytes.any { it == 0.toByte() }) return PreviewText(error = "检测到二进制内容，无法生成逐行文本预览。")
        val text = try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: java.nio.charset.CharacterCodingException) {
            return PreviewText(error = "文件不是有效 UTF-8 文本，无法生成逐行预览。")
        }
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        val lines = if (normalized.isEmpty()) emptyList() else normalized.split('\n').let { split ->
            if (split.lastOrNull().isNullOrEmpty() && normalized.endsWith('\n')) split.dropLast(1) else split
        }
        return PreviewText(lines = lines)
    }

    /**
     * 使用最长公共子序列对齐两侧文本，并保留准确的一基行号。
     * 行数已由调用方限制，因此 `(left + 1) * (right + 1)` 矩阵大小有明确上界。
     *
     * 面向新人的算法说明：LCS（Longest Common Subsequence，最长公共子序列）是 `git diff`、
     * `diff` 命令等大多数文本对比工具背后使用的经典算法。核心思路分两步：
     *
     * 第一步（下面第一个二重循环）：用动态规划从后往前填一张二维表 `lcs`。
     * `lcs[i][j]` 的含义是“左边从第 i 行开始、右边从第 j 行开始，两段文本最多有多少行
     * 是可以按顺序一一对应的相同内容”。填表规则很简单：如果当前两行内容相同，
     * 答案就是“跳过这一行之后的答案 + 1”；如果不同，就取“左边跳一行”和“右边跳一行”
     * 两种选择里更大的那个——这就是动态规划“用子问题的答案拼出更大问题答案”的思想。
     *
     * 第二步（下面的 while 循环）：填好表之后，从左上角（第 0 行第 0 列）开始，
     * 沿着刚才记录的“更大值”方向一路走到底，边走边判断当前这一行属于三种情况之一：
     * - 两边当前行内容相同 → 标记为 CONTEXT（上下文行，两侧都有，不需要高亮）；
     * - 只能往左边走 → 说明左边这一行在右边找不到对应内容 → 标记为 LEFT_ONLY；
     * - 只能往右边走 → 同理标记为 RIGHT_ONLY。
     * 这样就能重建出一份“逐行对齐”的结果，也就是差异窗口里左右两栏对齐展示、
     * 红绿背景高亮的数据来源。
     */
    private fun buildLineDiff(left: List<String>, right: List<String>): List<SkillVariantLineDiff> {
        // lcs[left.size][*] 和 lcs[*][right.size] 整行/整列保持默认值 0（Kotlin 数组默认填 0），
        // 代表“其中一侧已经没有剩余内容可比较”的边界情况，天然充当动态规划的递归终止条件。
        val lcs = Array(left.size + 1) { IntArray(right.size + 1) }
        for (leftIndex in left.indices.reversed()) {
            for (rightIndex in right.indices.reversed()) {
                lcs[leftIndex][rightIndex] = if (left[leftIndex] == right[rightIndex]) {
                    lcs[leftIndex + 1][rightIndex + 1] + 1
                } else {
                    maxOf(lcs[leftIndex + 1][rightIndex], lcs[leftIndex][rightIndex + 1])
                }
            }
        }

        val result = mutableListOf<SkillVariantLineDiff>()
        var leftIndex = 0
        var rightIndex = 0
        while (leftIndex < left.size || rightIndex < right.size) {
            when {
                leftIndex < left.size && rightIndex < right.size && left[leftIndex] == right[rightIndex] -> {
                    // 两侧当前行内容相同：这是“公共子序列”的一部分，两个指针一起前进。
                    result += SkillVariantLineDiff(
                        SkillVariantLineChangeType.CONTEXT,
                        leftIndex + 1,
                        rightIndex + 1,
                        left[leftIndex],
                    )
                    leftIndex++
                    rightIndex++
                }
                rightIndex >= right.size ||
                    (leftIndex < left.size && lcs[leftIndex + 1][rightIndex] >= lcs[leftIndex][rightIndex + 1]) -> {
                    // 右边已经走完，或者“跳过左边这一行”仍然能得到不劣于“跳过右边这一行”的
                    // 最长公共子序列长度：说明左边这一行更适合判定为“只属于左边”。
                    result += SkillVariantLineDiff(
                        SkillVariantLineChangeType.LEFT_ONLY,
                        leftIndex + 1,
                        null,
                        left[leftIndex],
                    )
                    leftIndex++
                }
                else -> {
                    // 剩下的情况：右边这一行更适合判定为“只属于右边”。
                    result += SkillVariantLineDiff(
                        SkillVariantLineChangeType.RIGHT_ONLY,
                        null,
                        rightIndex + 1,
                        right[rightIndex],
                    )
                    rightIndex++
                }
            }
        }
        return result
    }

    /** UTF-8 预览读取结果；成功时 error 为空，失败时 lines 为空。 */
    private data class PreviewText(
        val lines: List<String> = emptyList(),
        val error: String? = null,
    )
}
