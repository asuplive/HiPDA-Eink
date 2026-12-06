package com.marvis.hipda.util

/**
 * 帖子详情页顶部工具行的按钮定义与显隐决策。
 *
 * 五个按钮（只看楼主 / 搜索 / 跳转 / 导出 / 屏蔽）可在设置页逐个显示或隐藏，
 * 默认只显示前三个，导出与屏蔽默认隐藏（不常用且占地方）。
 *
 * 纯逻辑，不依赖 Android，便于在 JVM harness 里直接断言。
 */
object ToolRow {

    const val ONLY = "only"
    const val SEARCH = "search"
    const val JUMP = "jump"
    const val EXPORT = "export"
    const val BLOCK = "block"

    /** key 与按钮文字，列表顺序即真实渲染顺序 */
    val LABELS: List<Pair<String, String>> = listOf(
        ONLY to "只看楼主",
        SEARCH to "搜索",
        JUMP to "跳转",
        EXPORT to "导出",
        BLOCK to "屏蔽"
    )

    val KEYS: List<String> = LABELS.map { it.first }

    /** 默认显隐：只看楼主、搜索、跳转开；导出、屏蔽关 */
    private val DEFAULTS: Map<String, Boolean> = mapOf(
        ONLY to true,
        SEARCH to true,
        JUMP to true,
        EXPORT to false,
        BLOCK to false
    )

    fun defaultOf(key: String): Boolean = DEFAULTS[key] ?: true

    fun labelOf(key: String): String = LABELS.firstOrNull { it.first == key }?.second ?: key

    /** 按开关状态给出实际要渲染的按钮 key，顺序固定；缺失项按默认值处理 */
    fun visibleKeys(flags: Map<String, Boolean>): List<String> =
        KEYS.filter { flags[it] ?: defaultOf(it) }

    fun visibleCount(flags: Map<String, Boolean>): Int = visibleKeys(flags).size
}
