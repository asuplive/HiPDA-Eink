package com.marvis.hipda.ui.pages

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import android.widget.EditText
import android.widget.LinearLayout
import com.marvis.hipda.data.BlockStore
import com.marvis.hipda.data.Forums
import com.marvis.hipda.ui.MainActivity
import com.marvis.hipda.ui.Theme
import com.marvis.hipda.ui.Ui
import com.marvis.hipda.ui.dpD

/**
 * 屏蔽规则管理：用户 / 关键词 / 版块。
 *
 * <p>规则全部只在本地生效，命中后列表项折叠、楼层隐藏，随时可停用或删掉。
 * 版块是从站点真实抓到的版块表里选，不让人手打 fid —— 打错了规则会静默失效。</p>
 */
class BlockRulesPage(host: MainActivity) : ScrollPage(host) {

    override val title: String = "屏蔽规则"

    init {
        render()
    }

    private fun render() {
        clearBody()

        body.addView(
            row("屏蔽生效", if (BlockStore.enabled) "开" else "关") {
                BlockStore.enabled = !BlockStore.enabled
                render()
                chrome()
            }
        )
        body.addView(
            hint(
                "开启后，命中的楼层与列表项在本地折叠不显示，站点数据不受影响；" +
                    "帖子页顶部会提示「已屏蔽 N 楼」，点一下就能展开查看。"
            )
        )

        body.addView(sectionLabel("屏蔽用户 · " + BlockStore.users().size))
        if (BlockStore.users().isEmpty()) {
            body.addView(hint("还没有。帖子页长按某一楼 →「屏蔽此人」即可加入。"))
        } else {
            for (rule in BlockStore.users()) {
                val meta = if (rule.key.startsWith("n:")) "按用户名匹配" else "UID " + rule.key
                body.addView(
                    ruleRow(rule.label, meta) {
                        BlockStore.remove(BlockStore.Kind.USER, rule.key)
                        render()
                        chrome()
                    }
                )
            }
        }
        body.addView(actionRow("添加用户…") { askUser() })

        body.addView(sectionLabel("屏蔽关键词 · " + BlockStore.keywords().size))
        if (BlockStore.keywords().isEmpty()) {
            body.addView(hint("标题与正文里出现这些词就会被折叠，比如「代购」「广告」。"))
        } else {
            for (rule in BlockStore.keywords()) {
                body.addView(
                    ruleRow(rule.label, "标题 / 正文匹配") {
                        BlockStore.remove(BlockStore.Kind.KEYWORD, rule.key)
                        render()
                        chrome()
                    }
                )
            }
        }
        body.addView(actionRow("添加关键词…") { askKeyword() })

        body.addView(sectionLabel("屏蔽版块 · " + BlockStore.forums().size))
        if (BlockStore.forums().isEmpty()) {
            body.addView(hint("版块首页与列表里该版块的帖子会折叠。"))
        } else {
            for (rule in BlockStore.forums()) {
                body.addView(
                    ruleRow(rule.label, "fid " + rule.key) {
                        BlockStore.remove(BlockStore.Kind.FORUM, rule.key)
                        render()
                        chrome()
                    }
                )
            }
        }
        body.addView(actionRow("选择版块…") { chooseForum() })

        body.addView(actionRow("清空全部规则") { confirmClear() })

        body.addView(
            hint(
                "导出、收藏、离线缓存都不受屏蔽影响：屏蔽只是「看得见的过滤」，不会改动已缓存的内容。"
            )
        )
        chrome()
    }

    private fun askUser() {
        val input = EditText(host)
        input.hint = "用户名（与帖子里显示的一致）"
        input.setSingleLine(true)
        input.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, Theme.bodySize.toFloat())
        input.setTextColor(Theme.body)
        input.setHintTextColor(Theme.muted)
        input.background = Ui.card(host, stroke = true, fill = false)
        val pad = dpD(16f)
        val holder = LinearLayout(host)
        holder.setPadding(pad, dpD(8f), pad, 0)
        holder.addView(
            input,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        AlertDialog.Builder(host)
            .setTitle("屏蔽用户")
            .setView(holder)
            .setPositiveButton("加入") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    BlockStore.addUser(name, "")
                    render()
                    chrome()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun askKeyword() {
        val input = EditText(host)
        input.hint = "关键词"
        input.setSingleLine(true)
        input.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, Theme.bodySize.toFloat())
        input.setTextColor(Theme.body)
        input.setHintTextColor(Theme.muted)
        input.background = Ui.card(host, stroke = true, fill = false)
        val pad = dpD(16f)
        val holder = LinearLayout(host)
        holder.setPadding(pad, dpD(8f), pad, 0)
        holder.addView(
            input,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        AlertDialog.Builder(host)
            .setTitle("屏蔽关键词")
            .setView(holder)
            .setPositiveButton("加入") { _, _ ->
                val word = input.text.toString().trim()
                if (word.isNotEmpty()) {
                    BlockStore.addKeyword(word)
                    render()
                    chrome()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun chooseForum() {
        val forums = Forums.ALL
        if (forums.isEmpty()) {
            AlertDialog.Builder(host)
                .setTitle("选择版块")
                .setMessage("版块表还没拉到，先去版块首页刷新一次再回来。")
                .setPositiveButton("好", null)
                .show()
            return
        }
        val labels = forums.map { it.name }.toTypedArray()
        AlertDialog.Builder(host)
            .setTitle("选择要屏蔽的版块")
            .setItems(labels) { _, which ->
                val f = forums[which]
                BlockStore.addForum(f.fid, f.name)
                render()
                chrome()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmClear() {
        if (BlockStore.total() == 0) {
            AlertDialog.Builder(host)
                .setMessage("当前没有规则可清空。")
                .setPositiveButton("好", null)
                .show()
            return
        }
        AlertDialog.Builder(host)
            .setTitle("清空全部屏蔽规则")
            .setMessage("将删除 " + BlockStore.total() + " 条规则，之后被折叠的内容会立即恢复显示。")
            .setPositiveButton("清空") { _, _ ->
                BlockStore.clearAll()
                render()
                chrome()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ── 视图 ────────────────────────────────────────────────────

    private fun row(label: String, value: String, action: () -> Unit): View {
        val holder = Ui.row(host)
        holder.background = Ui.card(host, stroke = true, fill = false)
        holder.setPadding(dpD(14f), 0, dpD(14f), 0)
        val name = Ui.text(host, label, Theme.bodySize, Theme.body)
        Ui.singleLine(name)
        holder.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (value.isNotBlank()) {
            holder.addView(
                Ui.text(host, value, Theme.smallSize + 1, Theme.secondary, gravity = Gravity.END)
            )
        }
        val wrapper = LinearLayout(host)
        wrapper.orientation = LinearLayout.VERTICAL
        wrapper.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dpD(7f) }
        wrapper.addView(
            holder,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.rowHeight(host))
        )
        wrapper.isClickable = true
        wrapper.setOnClickListener { action() }
        return wrapper
    }

    private fun sectionLabel(text: String): View {
        val tv = Ui.text(host, text, Theme.smallSize - 1, Theme.muted, bold = true)
        tv.setPadding(dpD(2f), dpD(14f), 0, dpD(6f))
        return tv
    }

    private fun hint(text: String): View {
        val tv = Ui.text(host, text, Theme.smallSize - 1, Theme.muted)
        tv.setPadding(dpD(2f), dpD(8f), dpD(2f), dpD(2f))
        return tv
    }

    private fun ruleRow(label: String, meta: String, onDelete: () -> Unit): View {
        val holder = Ui.row(host)
        holder.background = Ui.card(host, stroke = true, fill = false)
        holder.setPadding(dpD(14f), 0, dpD(12f), 0)

        val col = Ui.column(host)
        val name = Ui.text(host, label, Theme.bodySize, Theme.body)
        Ui.singleLine(name)
        col.addView(name)
        if (meta.isNotBlank()) {
            val m = Ui.text(host, meta, Theme.smallSize - 1, Theme.muted)
            Ui.singleLine(m)
            col.addView(m)
        }
        holder.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val del = Ui.text(host, "删除", Theme.smallSize, Theme.alert, gravity = Gravity.END or Gravity.CENTER_VERTICAL)
        del.setPadding(dpD(12f), dpD(8f), dpD(2f), dpD(8f))
        del.isClickable = true
        del.setOnClickListener { onDelete() }
        holder.addView(del)

        val wrapper = LinearLayout(host)
        wrapper.orientation = LinearLayout.VERTICAL
        wrapper.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dpD(7f) }
        wrapper.addView(
            holder,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.rowHeight(host))
        )
        return wrapper
    }

    private fun actionRow(label: String, action: () -> Unit): View {
        val tv = Ui.text(host, label, Theme.smallSize + 1, Theme.ink, bold = true)
        tv.setPadding(dpD(14f), dpD(10f), dpD(14f), dpD(10f))
        tv.background = Ui.card(host, stroke = true, fill = false)
        tv.isClickable = true
        tv.setOnClickListener { action() }
        val wrapper = LinearLayout(host)
        wrapper.orientation = LinearLayout.VERTICAL
        wrapper.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpD(2f) }
        wrapper.addView(
            tv,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.rowHeight(host))
        )
        return wrapper
    }

    override fun pageText(): String = ""

    override fun canNext(): Boolean {
        val content = body.height
        if (content <= 0) return false
        return content - scroller.height - scroller.scrollY > dpD(4f)
    }
}
