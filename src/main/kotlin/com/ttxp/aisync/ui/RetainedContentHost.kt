package com.ttxp.aisync.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * 记录当前应用运行周期内已经访问过的页面键。
 *
 * 该注册表刻意只保存在 Compose 内存中，不写入数据库或配置文件，因此应用重启后仍从默认页面开始。
 * 使用 [LinkedHashSet] 同时保证页面只登记一次和首次访问顺序稳定；稳定顺序配合 Compose [key] 可以让
 * 每个页面持续复用原来的 Composition，从而保留页面内部的 `remember` 状态和协程作用域。
 *
 * @param K 页面或页签使用的稳定键类型，例如 `AppPage` 或 `ArtifactType`；键在单次运行中必须保持稳定。
 * @param initialKey 宿主首次组合时展示的页面键，不可为空。
 */
internal class RetainedContentRegistry<K>(initialKey: K) {
    private val retainedKeys = linkedSetOf(initialKey)

    /**
     * 登记本次选中的页面并返回全部已访问页面的稳定快照。
     *
     * 重复登记不会改变集合顺序，也不会导致页面重新创建。该类型只允许在 Compose UI 线程使用，
     * 不提供线程安全保证；后台任务不得直接调用它。
     *
     * @param selectedKey 当前需要显示的页面键。
     * @return 按首次访问顺序排列的只读键快照，至少包含 [selectedKey]。
     */
    fun retain(selectedKey: K): List<K> {
        retainedKeys += selectedKey
        return retainedKeys.toList()
    }
}

/**
 * 惰性保留已访问内容的通用宿主，用于桌面应用的侧栏页面和页面内部页签。
 *
 * 与只渲染当前 `when` 分支不同，本宿主不会在切换后把旧内容移出 Composition。已访问但未选中的
 * 内容仍会参与组合，因此其输入、选择、滚动位置、弹窗草稿以及 `rememberCoroutineScope` 启动的任务
 * 都能继续存在；布局阶段则把非活动内容约束为 0×0，使普通内容不可见且没有可点击区域。由独立窗口
 * 承载的 Dialog、Popup、Tooltip 和输入法会话不受 0×0 约束，调用页面必须通过活动状态主动关闭这类
 * 窗口级交互对象。尚未访问的内容不会提前创建，避免应用启动时同时读取所有页面数据或运行恢复检查。
 *
 * 本组件不负责刷新业务数据。调用方返回旧页面时会看到离开前的原样状态；只有页面已有的刷新操作
 * 或明确的跨页面请求才应更新数据，防止导航动作覆盖尚未提交的输入和计划。
 *
 * @param K 内容使用的稳定键类型。
 * @param selectedKey 当前可见内容键。
 * @param modifier 宿主在父布局中的尺寸和位置。
 * @param content 根据稳定键创建页面内容；同一个键在应用运行期间只会建立一份保留的 Composition。
 */
@Composable
internal fun <K> RetainedContentHost(
    selectedKey: K,
    modifier: Modifier = Modifier,
    content: @Composable (K) -> Unit,
) {
    val registry = remember { RetainedContentRegistry(selectedKey) }
    val retainedKeys = registry.retain(selectedKey)

    Box(modifier = modifier) {
        retainedKeys.forEach { retainedKey ->
            key(retainedKey) {
                val contentModifier = if (retainedKey == selectedKey) {
                    Modifier.fillMaxSize()
                } else {
                    // 保持 Composition 但移除布局和命中区域；不能使用条件调用，否则 remember 状态仍会丢失。
                    Modifier.size(0.dp)
                }
                Box(modifier = contentModifier) {
                    content(retainedKey)
                }
            }
        }
    }
}
