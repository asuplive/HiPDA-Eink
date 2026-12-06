package com.marvis.hipda.ui.pages

import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import com.marvis.hipda.data.DraftStore
import com.marvis.hipda.ui.MainActivity
import com.marvis.hipda.ui.Theme
import com.marvis.hipda.ui.Ui
import com.marvis.hipda.ui.dpD
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 草稿箱：自动保存的草稿都在这里，随时接着写。
 *
 * <p>两类草稿分开看：普通草稿是「写到一半退出」，提交失败的会带一条失败原因，
 * 排在列表最前面，点开恢复原文再点提交就是重试——不用重新打字，也不用回忆上次错在哪。</p>
 */
class DraftBoxPage(host: MainActivity) : ScrollPage(host) {

    override val title: String = "草稿箱"

    private val timeFmt = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)

    init {
        render()
    }

    fun refreshList() {
        render()
        chrome()
    }

    private fun render() {
        clearBody()
        val list = DraftStore.list()

        if (list.isEmpty()) {
            body.addView(
                hint(
                    "还没有草稿。写帖 / 回帖时内容会自动保存在这里，退出、切后台或提交失败都不会丢。"
                )
            )
            chrome()
            return
        }

        val failed = list.count { it.failed }
        body.addView(
            hint(
                "共 " + list.size + " 条" + (if (failed > 0) " · 其中 " + failed + " 条提交失败待重试" else "") +
                    " · 点开接着写，长按删除"
            )
        )

        for (d in list) {
            body.addView(card(d))
        }

        body.addView(actionRow("清空草稿箱") { confirmClear() })
        chrome()
    }

    private fun card(d: DraftStore.Draft): View {
        val box = Ui.column(host)
        box.background = Ui.card(host, stroke = true, fill = false)
        box.setPadding(dpD(14f), dpD(10f), dpD(14f), dpD(10f))

        val head = Ui.row(host)
        val name = Ui.text(host, d.label(), Theme.bodySize, Theme.body, bold = true)
        Ui.singleLine(name)
        head.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(Ui.badge(host, d.kind))
        if (d.failed) {
            val b = Ui.badge(host, "失败待重试")
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            lp.leftMargin = dpD(6f)
            head.addView(b, lp)
        }
        box.addView(head)

        val summary = Ui.text(host, d.summary(), Theme.smallSize, Theme.secondary)
        summary.maxLines = 2
        summary.setPadding(0, dpD(4f), 0, 0)
        box.addView(summary)

        val metaText = StringBuilder()
        metaText.append(timeFmt.format(Date(d.updatedAt)))
        if (d.failCount > 0) metaText.append(" · 失败 ").append(d.failCount).append(" 次")
        if (d.failed) metaText.append("：").append(d.lastError)
        val meta = Ui.text(host, metaText.toString(), Theme.smallSize - 1, Theme.muted)
        meta.maxLines = 2
        meta.setPadding(0, dpD(4f), 0, 0)
        box.addView(meta)

        // 失败草稿给一个一键重试：点开编辑器、参数一到就自动再提交，不用自己再翻按钮
        if (d.failed) {
            val retry = Ui.text(host, "重试提交", Theme.smallSize + 1, Theme.ink, bold = true)
            retry.setPadding(0, dpD(8f), 0, 0)
            retry.isClickable = true
            retry.setOnClickListener { confirmRetry(d) }
            box.addView(retry)
        }

        box.isClickable = true
        box.setOnClickListener { open(d) }
        box.isLongClickable = true
        box.setOnLongClickListener {
            confirmDelete(d)
            true
        }

        val wrapper = LinearLayout(host)
        wrapper.orientation = LinearLayout.VERTICAL
        wrapper.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dpD(8f) }
        wrapper.addView(box)
        return wrapper
    }

    private fun open(d: DraftStore.Draft, retry: Boolean = false) {
        host.push(
            PostEditorPage(
                host = host,
                fid = d.fid,
                tid = d.tid,
                newThread = d.newThread,
                replySubject = d.replySubject,
                formUrlOverride = d.formUrlOverride,
                initialMessage = d.initialMessage,
                editPid = d.editPid,
                restore = d,
                autoSubmit = retry,
                onPosted = {
                    host.pop()
                    (host.top as? DraftBoxPage)?.refreshList()
                }
            )
        )
    }

    /** 重试前先确认：上一次可能其实已经发出去了，重复提交需要用户自己判断 */
    private fun confirmRetry(d: DraftStore.Draft) {
        AlertDialog.Builder(host)
            .setTitle("重试提交")
            .setMessage(
                "会按草稿原文再提交一次「" + d.label() + "」。\n" +
                    "如果上次其实已经发出去了，重试会出现重复内容，先确认再点。"
            )
            .setPositiveButton("重试") { _, _ -> open(d, retry = true) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmDelete(d: DraftStore.Draft) {
        AlertDialog.Builder(host)
            .setTitle("删除草稿")
            .setMessage("「" + d.label() + "」的内容会被删掉，确认删除？")
            .setPositiveButton("删除") { _, _ ->
                DraftStore.remove(d.key)
                render()
                chrome()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmClear() {
        AlertDialog.Builder(host)
            .setTitle("清空草稿箱")
            .setMessage("将删除全部 " + DraftStore.count() + " 条草稿，包括提交失败待重试的内容。")
            .setPositiveButton("清空") { _, _ ->
                DraftStore.clear()
                render()
                chrome()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun hint(text: String): View {
        val tv = Ui.text(host, text, Theme.smallSize - 1, Theme.muted)
        tv.setPadding(dpD(2f), dpD(8f), dpD(2f), dpD(6f))
        return tv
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
        ).apply { topMargin = dpD(4f) }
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
