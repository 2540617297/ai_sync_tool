package com.ttxp.aisync.ui.projects

import com.ttxp.aisync.domain.RecognitionPathEntry
import com.ttxp.aisync.domain.RecognitionOwnership
import com.ttxp.aisync.domain.RecognitionPathRole
import com.ttxp.aisync.domain.RecognizedAsset
import com.ttxp.aisync.domain.RecognizedAssetMember

/**
 * 根据已展开目录计算物理树可见行。
 *
 * 根路径使用 `.`；只有一个条目的全部祖先目录都处于展开状态时才显示该条目。算法只消费扫描
 * 快照，不访问文件系统，因此 UI 展开/折叠不会重新扫描项目或改变识别草稿。
 */
internal fun visibleRecognitionPathEntries(
    entries: List<RecognitionPathEntry>,
    expandedDirectories: Set<String>,
): List<RecognitionPathEntry> = entries.filter { entry ->
    entry.relativePath == "." || directoryAncestors(entry.relativePath).all(expandedDirectories::contains)
}

/**
 * 计算点击逻辑资产组时，左侧物理目录树应该定位的稳定路径。
 *
 * 优先使用资产的显式根路径；没有单一根时，按“入口成员 → ROOT 成员 → PRIMARY 成员 → 其它成员”
 * 选择第一个真实存在于目录快照中的路径。若目录快照因展示上限没有收录精确路径，则退回到该路径
 * 最深的已知祖先，保证点击仍能把用户带到最接近资产的位置。
 *
 * @param asset 用户点击的逻辑资产组。
 * @param entries 当前识别批次的完整目录树快照，不访问现场文件系统。
 * @return 可用于左侧滚动定位的相对路径；目录树为空或资产没有任何可映射路径时返回 `null`。
 */
internal fun recognitionAssetFocusPath(
    asset: RecognizedAsset,
    entries: List<RecognitionPathEntry>,
): String? {
    val entryPaths = entries.mapTo(linkedSetOf(), RecognitionPathEntry::relativePath)
    if (entryPaths.isEmpty()) return null
    val memberCandidates = asset.members.sortedWith(
        compareByDescending<RecognizedAssetMember> { it.entryPoint }
            .thenByDescending { it.role == RecognitionPathRole.ROOT }
            .thenByDescending { it.ownership == RecognitionOwnership.PRIMARY },
    ).map { it.relativePath }
    val candidates = listOfNotNull(asset.rootRelativePath) + memberCandidates
    candidates.firstOrNull(entryPaths::contains)?.let { return it }

    // 快照被截断时不能重新读取项目；只在现有快照中寻找候选路径的最深祖先作为安全降级定位。
    return candidates.asSequence()
        .flatMap { candidate -> recognitionDirectoryAncestors(candidate).toList().asReversed().asSequence() }
        .firstOrNull(entryPaths::contains)
}

/**
 * 返回让指定路径在折叠树中可见所需展开的全部祖先目录。
 *
 * 返回值不包含目标自身：若目标也是目录，滚动后仍由用户决定是否展开其子节点。项目根 `.` 没有
 * 祖先，因此返回空集合。
 */
internal fun recognitionDirectoryAncestors(relativePath: String): Set<String> =
    directoryAncestors(relativePath).toCollection(linkedSetOf())

/**
 * 返回定位目标时需要展开的全部目录。
 *
 * 文件目标只展开祖先；目录目标还要展开自身，确保点击右侧资产组后不只定位到资产根目录，还能立即
 * 看到其直属成员。目标不在当前快照中时沿用祖先集合，避免根据过期路径猜测目录类型。
 */
internal fun recognitionDirectoriesToExpandForFocus(
    relativePath: String,
    entries: List<RecognitionPathEntry>,
): Set<String> = buildSet {
    addAll(recognitionDirectoryAncestors(relativePath))
    if (entries.any { entry -> entry.relativePath == relativePath && entry.directory }) add(relativePath)
}

/** 返回至少含一个直属子节点的目录集合，用于避免给叶子目录显示无效折叠箭头。 */
internal fun recognitionDirectoriesWithChildren(entries: List<RecognitionPathEntry>): Set<String> =
    entries.asSequence()
        .filter { it.relativePath != "." }
        .map { parentRecognitionPath(it.relativePath) }
        .toSet()

/**
 * 返回树行应显示的短名称，避免每一层都重复完整相对路径而破坏视觉层级。
 *
 * 根节点固定显示为“项目根目录”；其它节点只显示最后一个路径片段，完整相对路径仍保留在
 * [RecognitionPathEntry] 中供标签编辑、悬浮信息和后续业务回调使用。
 */
internal fun recognitionTreeDisplayName(entry: RecognitionPathEntry): String =
    if (entry.relativePath == ".") "项目根目录" else entry.relativePath.substringAfterLast('/')

/**
 * 计算一行前面的等宽树形引导线，例如 `│  ├─ `。
 *
 * 每一级是否继续绘制竖线取决于该祖先后面是否还有同级节点；当前节点则使用 `├─` 或 `└─`。
 * 计算只依赖完整扫描快照，因而折叠节点不会让剩余行的分支线发生错误跳变。
 *
 * @param entry 当前物理路径行；根节点返回空字符串。
 * @param entries 同一项目的完整路径快照，顺序即界面使用的稳定兄弟节点顺序。
 * @return 适合等宽字体显示的 Unicode 树形前缀。
 */
internal fun recognitionTreeBranchPrefix(
    entry: RecognitionPathEntry,
    entries: List<RecognitionPathEntry>,
): String {
    if (entry.relativePath == ".") return ""
    val segments = entry.relativePath.split('/')
    return buildString {
        // 先处理当前节点之前的祖先层；祖先不是最后一个兄弟时需要继续向下绘制竖线。
        for (index in 1 until segments.size) {
            val ancestorPath = segments.take(index).joinToString("/")
            append(if (isLastRecognitionSibling(ancestorPath, entries)) "   " else "│  ")
        }
        append(if (isLastRecognitionSibling(entry.relativePath, entries)) "└─ " else "├─ ")
    }
}

/** 返回路径从根到父目录的祖先链；项目根的直属条目只依赖 `.` 展开。 */
private fun directoryAncestors(relativePath: String): List<String> {
    if (relativePath == ".") return emptyList()
    val segments = relativePath.split('/')
    if (segments.size == 1) return listOf(".")
    return buildList {
        add(".")
        for (index in 1 until segments.size) add(segments.take(index).joinToString("/"))
    }
}

/** 将项目根直属路径统一映射到 `.`，其余路径返回 `/` 分隔的父路径。 */
private fun parentRecognitionPath(relativePath: String): String =
    relativePath.substringBeforeLast('/', missingDelimiterValue = ".")

/** 判断指定路径是否是其父目录下最后一个可见于完整快照的直属节点。 */
private fun isLastRecognitionSibling(relativePath: String, entries: List<RecognitionPathEntry>): Boolean {
    val parent = parentRecognitionPath(relativePath)
    return entries.lastOrNull { candidate ->
        candidate.relativePath != "." && parentRecognitionPath(candidate.relativePath) == parent
    }?.relativePath == relativePath
}
