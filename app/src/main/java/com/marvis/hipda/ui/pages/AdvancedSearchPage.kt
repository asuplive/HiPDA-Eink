package com.marvis.hipda.ui.pages

import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.marvis.hipda.data.SearchBoards
import com.marvis.hipda.net.HiUrls
import com.marvis.hipda.ui.MainActivity
import com.marvis.hipda.ui.Theme
import com.marvis.hipda.ui.Ui
import com.marvis.hipda.ui.dpD

/**
 * 高级搜索页。
 *
 * <p>字段与取值全部对齐站点 search.php 的真实表单（2026-12 抓登录态页面核对）：
 * 关键词 srchtxt、作者 srchuname、主题范围 srchfilter(all/digest/top)、
 * 特殊主题 special[]=1..5、搜索时间 srchfrom + before、排序 orderby + ascdesc、
 * 版块 srchfid[]（多选，不选即全部版块）。</p>
 *
 * <p>普通搜索（菜单里的「搜索」）仍然是纯标题搜索，本页是独立入口，互不影响。</p>
 */
class AdvancedSearchPage(host: MainActivity) : ScrollPage(host) {

    override val title: String get() = "高级搜索"

    private var keyword = ""
    private var author = ""
    private var range = "all"
    private var specials = LinkedHashSet<String>()
    private var timeSeconds = 0
    private var timeBefore = false
    private var orderBy = "lastpost"
    private var ascending = false
    private val fids = LinkedHashSet<String>()
    private var hint = ""

    // ---- 真实取值表（值来自站点表单，顺序按站点展示顺序） ----

    private val rangeOptions = listOf(
        "all" to "全部主题",
        "digest" to "精华主题",
        "top" to "置顶主题"
    )

    private val specialOptions = listOf(
        "1" to "投票",
        "2" to "商品",
        "3" to "悬赏",
        "4" to "活动",
        "5" to "辩论"
    )

    /** 搜索时间：(秒数, 是否「以前」)，0 表示全部时间 */
    private val timeOptions = listOf(
        Triple("全部时间", 0, false),
        Triple("以内 1 天", 86400, false),
        Triple("以内 2 天", 172800, false),
        Triple("以内 1 周", 604800, false),
        Triple("以内 1 个月", 2592000, false),
        Triple("以内 3 个月", 7776000, false),
        Triple("以内 6 个月", 15552000, false),
        Triple("以内 1 年", 31536000, false),
        Triple("以前 1 天", 86400, true),
        Triple("以前 1 周", 604800, true),
        Triple("以前 1 个月", 2592000, true),
        Triple("以前 3 个月", 7776000, true),
        Triple("以前 6 个月", 15552000, true),
        Triple("以前 1 年", 31536000, true)
    )

    /** 排序类型：取值与站点 <select name="orderby"> 完全一致（lastpost / dateline / replies / views） */
    private val orderOptions = listOf(
        "lastpost" to "回复时间",
        "dateline" to "发布时间",
        "replies" to "回复数量",
        "views" to "浏览次数"
    )

    // 必须在上面所有取值表初始化完成之后再渲染：render() 是同步执行的，
    // 若放在取列表字段之前会读到未初始化的 null，构造页面瞬间就 NPE 闪退。
    init {
        render()
    }

    // ---- 渲染 ----

    private fun rangeLabel(): String = rangeOptions.firstOrNull { it.first == range }?.second ?: "全部主题"

    private fun specialLabel(): String {
        if (specials.isEmpty()) return "不限"
        return specialOptions.filter { specials.contains(it.first) }.joinToString("、") { it.second }
    }

    private fun timeLabel(): String =
        timeOptions.firstOrNull { it.second == timeSeconds && it.third == timeBefore }?.first ?: "全部时间"

    private fun orderLabel(): String =
        orderOptions.firstOrNull { it.first == orderBy }?.second ?: "回复时间"

    private fun ascLabel(): String = if (ascending) "升序" else "降序"

    private fun boardLabel(): String {
        if (fids.isEmpty()) return "全部版块"
        if (fids.size == 1) {
            val name = SearchBoards.ALL.firstOrNull { it.fid == fids.first() }?.name
            return name ?: ("1 个版块")
        }
        return "已选 " + fids.size + " 个版块"
    }

    private fun render() {
        clearBody()
        body.addView(head("关键词 / 作者"))
        body.addView(
            note(
                "关键词按标题匹配；关键词与作者至少填一个，两个都空站点会直接拒绝。"
            )
        )
        body.addView(
            fieldRow("关键词", keyword.ifBlank { "不限" }) {
                editText("关键词（按标题匹配）", keyword) {
                    keyword = it
                    render()
                }
            }
        )
        body.addView(
            fieldRow("作者", author.ifBlank { "不限" }) {
                editText("作者用户名", author) {
                    author = it
                    render()
                }
            }
        )

        body.addView(head("主题与时间"))
        body.addView(fieldRow("主题范围", rangeLabel()) { pickRange() })
        body.addView(fieldRow("特殊主题", specialLabel()) { pickSpecial() })
        body.addView(fieldRow("搜索时间", timeLabel()) { pickTime() })

        body.addView(head("排序"))
        body.addView(fieldRow("排序类型", orderLabel()) { pickOrder() })
        body.addView(fieldRow("排列顺序", ascLabel()) {
            ascending = !ascending
            render()
        })

        body.addView(head("搜索范围"))
        body.addView(fieldRow("版块", boardLabel()) {
            host.push(AdvancedBoardPickPage(host, fids) { render() })
        })

        if (hint.isNotBlank()) {
            body.addView(note(hint))
        }

        body.addView(actionRow())

        body.addView(note("不选版块就是全部版块；特殊主题不选就是不限。"))
        body.addView(View(host).apply { layoutParams = LinearLayout.LayoutParams(1, dpD(12f)) })
    }

    private fun head(text: String): TextView {
        val tv = Ui.text(host, text, Theme.smallSize, Theme.muted, bold = true)
        tv.setPadding(dpD(4f), dpD(10f), dpD(4f), dpD(6f))
        return tv
    }

    private fun note(text: String): TextView {
        val tv = Ui.text(host, text, Theme.smallSize, Theme.muted)
        tv.setPadding(dpD(4f), dpD(4f), dpD(4f), dpD(6f))
        return tv
    }

    /** 一行「标签 + 当前值 + ›」，纯灰阶描边卡片 */
    private fun fieldRow(label: String, value: String, onClick: () -> Unit): View {
        val line = Ui.row(host)
        line.background = Ui.card(host)
        line.setPadding(dpD(12f), dpD(10f), dpD(12f), dpD(10f))
        line.isClickable = true
        line.setOnClickListener { onClick() }

        val name = Ui.text(host, label, Theme.bodySize, Theme.body)
        name.minWidth = dpD(72f)
        line.addView(name)

        val valText = Ui.text(host, value, Theme.bodySize, Theme.secondary)
        valText.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        Ui.singleLine(valText)
        line.addView(valText, Ui.weightParams(1f))

        val arrow = Ui.text(host, "›", Theme.bodySize, Theme.muted)
        arrow.setPadding(dpD(6f), 0, 0, 0)
        line.addView(arrow)

        val params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        params.bottomMargin = dpD(6f)
        line.layoutParams = params
        return line
    }

    private fun actionRow(): View {
        val line = Ui.row(host)
        line.setPadding(0, dpD(8f), 0, dpD(4f))

        val go = Ui.text(host, "搜索", Theme.bodySize, Theme.inverse, bold = true, gravity = Gravity.CENTER)
        go.background = Ui.solid(host, Theme.ink)
        go.setPadding(0, dpD(10f), 0, dpD(10f))
        go.isClickable = true
        go.setOnClickListener { submit() }
        line.addView(go, Ui.weightParams(1f))

        val gap = View(host)
        gap.layoutParams = LinearLayout.LayoutParams(dpD(10f), 1)
        line.addView(gap)

        val reset = Ui.text(host, "清空", Theme.bodySize, Theme.body, gravity = Gravity.CENTER)
        reset.background = Ui.card(host)
        reset.setPadding(0, dpD(10f), 0, dpD(10f))
        reset.isClickable = true
        reset.setOnClickListener { clearAll() }
        line.addView(reset, Ui.weightParams(1f))
        return line
    }

    // ---- 弹窗 ----

    private fun editText(titleText: String, current: String, onOk: (String) -> Unit) {
        val holder = LinearLayout(host)
        holder.orientation = LinearLayout.VERTICAL
        holder.setPadding(dpD(16f), dpD(6f), dpD(16f), 0)
        val input = EditText(host)
        input.inputType = InputType.TYPE_CLASS_TEXT
        input.setTextColor(Theme.body)
        input.setHintTextColor(Theme.muted)
        input.setText(current)
        input.hint = "留空表示不限"
        input.isSingleLine = true
        holder.addView(input)
        AlertDialog.Builder(host)
            .setTitle(titleText)
            .setView(holder)
            .setPositiveButton("确定") { _, _ -> onOk(input.text.toString().trim()) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun pickRange() {
        val labels = rangeOptions.map { it.second }.toTypedArray()
        val checked = rangeOptions.indexOfFirst { it.first == range }.coerceAtLeast(0)
        AlertDialog.Builder(host)
            .setTitle("主题范围")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                range = rangeOptions[which].first
                dialog.dismiss()
                render()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun pickSpecial() {
        val labels = specialOptions.map { it.second }.toTypedArray()
        val checked = BooleanArray(specialOptions.size) { specials.contains(specialOptions[it].first) }
        AlertDialog.Builder(host)
            .setTitle("特殊主题（可多选）")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                val value = specialOptions[which].first
                if (isChecked) specials.add(value) else specials.remove(value)
            }
            .setPositiveButton("确定") { _, _ -> render() }
            .setNeutralButton("不限") { _, _ ->
                specials = LinkedHashSet()
                render()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun pickTime() {
        val labels = timeOptions.map { it.first }.toTypedArray()
        val checked = timeOptions.indexOfFirst { it.second == timeSeconds && it.third == timeBefore }
            .coerceAtLeast(0)
        AlertDialog.Builder(host)
            .setTitle("搜索时间")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                val pick = timeOptions[which]
                timeSeconds = pick.second
                timeBefore = pick.third
                dialog.dismiss()
                render()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun pickOrder() {
        val labels = orderOptions.map { it.second }.toTypedArray()
        val checked = orderOptions.indexOfFirst { it.first == orderBy }.coerceAtLeast(0)
        AlertDialog.Builder(host)
            .setTitle("排序类型")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                orderBy = orderOptions[which].first
                dialog.dismiss()
                render()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ---- 提交 ----

    private fun clearAll() {
        keyword = ""
        author = ""
        range = "all"
        specials = LinkedHashSet()
        timeSeconds = 0
        timeBefore = false
        orderBy = "lastpost"
        ascending = false
        fids.clear()
        hint = ""
        render()
    }

    private fun submit() {
        if (keyword.isBlank() && author.isBlank()) {
            hint = "关键词和作者都是空的，站点会返回「您没有指定要搜索的关键字或用户名」，先在关键词或作者里填一个。"
            render()
            return
        }
        hint = ""
        render()
        val url = HiUrls.advancedSearch(
            keyword = keyword,
            author = author,
            range = range,
            specials = specials.toList(),
            fromSeconds = timeSeconds,
            before = timeBefore,
            orderBy = orderBy,
            ascending = ascending,
            fids = fids.toList()
        )
        host.push(FeedListPage.advancedSearch(host, summary(), url))
    }

    /** 结果页标题下的一行摘要，方便回看搜的是什么条件 */
    fun summary(): String {
        val parts = ArrayList<String>()
        if (keyword.isNotBlank()) parts.add("标题含「" + keyword + "」")
        if (author.isNotBlank()) parts.add("作者 " + author)
        parts.add(rangeLabel())
        if (specials.isNotEmpty()) parts.add(specialLabel())
        if (timeSeconds > 0) parts.add(timeLabel())
        parts.add(orderLabel() + ascLabel())
        parts.add(boardLabel())
        return parts.joinToString(" · ")
    }
}

/**
 * 版块多选页：按站点真实版块树分组展示（fid 来自登录态 search.php 的 srchfid[] 下拉实测），
 * 勾选状态直接写回高级搜索页，返回上级时刷新汇总文字。
 */
class AdvancedBoardPickPage(
    host: MainActivity,
    private val selected: MutableSet<String>,
    private val onChange: () -> Unit
) : ScrollPage(host) {

    override val title: String get() = "搜索版块"

    init {
        render()
    }

    override fun onBack(): Boolean {
        onChange()
        return false
    }

    private fun render() {
        clearBody()

        val count = if (selected.isEmpty()) "全部版块" else ("已选 " + selected.size + " 个")
        val headline = Ui.text(host, count, Theme.bodySize, Theme.body, bold = true)
        headline.setPadding(dpD(4f), dpD(8f), dpD(4f), dpD(6f))
        body.addView(headline)

        val tip = Ui.text(host, "不勾选任何一个版块就是全部版块。", Theme.smallSize, Theme.muted)
        tip.setPadding(dpD(4f), 0, dpD(4f), dpD(8f))
        body.addView(tip)

        val allRow = itemRow("[ 全部版块 ]", selected.isEmpty())
        allRow.setOnClickListener {
            selected.clear()
            render()
        }
        body.addView(allRow)

        for ((group, items) in SearchBoards.grouped()) {
            val head = Ui.text(host, group, Theme.smallSize, Theme.muted, bold = true)
            head.setPadding(dpD(4f), dpD(12f), dpD(4f), dpD(6f))
            body.addView(head)
            for (item in items) {
                val label = if (item.level > 0) "└ " + item.name else item.name
                val row = itemRow(label, selected.contains(item.fid))
                row.setOnClickListener {
                    if (selected.contains(item.fid)) selected.remove(item.fid) else selected.add(item.fid)
                    render()
                }
                body.addView(row)
            }
        }

        val done = Ui.text(host, "完成", Theme.bodySize, Theme.inverse, bold = true, gravity = Gravity.CENTER)
        done.background = Ui.solid(host, Theme.ink)
        done.setPadding(0, dpD(10f), 0, dpD(10f))
        done.isClickable = true
        done.setOnClickListener {
            onChange()
            host.pop()
        }
        val params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        params.topMargin = dpD(12f)
        done.layoutParams = params
        body.addView(done)
    }

    private fun itemRow(label: String, checked: Boolean): View {
        val line = Ui.row(host)
        line.background = Ui.card(host)
        line.setPadding(dpD(12f), dpD(9f), dpD(12f), dpD(9f))
        line.isClickable = true

        val mark = Ui.text(host, if (checked) "[×]" else "[  ]", Theme.bodySize, Theme.ink)
        mark.setPadding(0, 0, dpD(8f), 0)
        line.addView(mark)

        val name = Ui.text(host, label, Theme.bodySize, Theme.body)
        Ui.singleLine(name)
        line.addView(name, Ui.weightParams(1f))

        val params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        params.bottomMargin = dpD(6f)
        line.layoutParams = params
        return line
    }
}
