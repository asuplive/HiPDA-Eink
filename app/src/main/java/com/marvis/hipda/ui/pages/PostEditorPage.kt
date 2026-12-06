package com.marvis.hipda.ui.pages

import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import com.marvis.hipda.data.DraftStore
import com.marvis.hipda.model.FormSpec
import com.marvis.hipda.net.HiApi
import com.marvis.hipda.net.HiUrls
import com.marvis.hipda.ui.MainActivity
import com.marvis.hipda.ui.Theme
import com.marvis.hipda.ui.Ui
import com.marvis.hipda.ui.dpD
import com.marvis.hipda.util.Async

/**
 * 发新帖 / 回帖 / 编辑楼层 编辑器（原生）。
 *
 * 站点防伪是 formhash + posttime，二者每次提交都要重新取，所以进入页面先抓一次表单页；
 * 提交时把表单里的全部隐藏域原样带回（漏一个就会被判「无权发帖」）。
 *
 * 编辑模式和发帖的区别（均已按站点真实页面实测）：
 *   - 表单地址换成 post.php?action=edit&fid=..&tid=..&pid=..，标题预填站点原标题，
 *     正文预填 textarea 的**原始内容**（BBCode / HTML 源码，不 trim、不转义）；
 *   - 提交按钮字段是 editsubmit（发帖是 topicsubmit / replysubmit）；
 *   - 成功后站点会跳回 viewthread.php，页面回调里刷新当前页楼层。
 */
class PostEditorPage(
    host: MainActivity,
    private val fid: String,
    private val tid: String,
    private val newThread: Boolean,
    private val replySubject: String = "",
    /** 指定表单页地址：引用回复要走带 repquote 参数的地址，站点才会预填被引用内容 */
    private val formUrlOverride: String = "",
    /** 正文初始内容（表单本身没有预填时使用） */
    private val initialMessage: String = "",
    /** 非空表示「编辑该楼层」：值是站点的 pid，编辑表单按 pid 定位 */
    private val editPid: String = "",
    /** 从草稿箱点进来时带上的草稿：标题与正文以草稿为准，表单预填只补空位 */
    private val restore: DraftStore.Draft? = null,
    /** 草稿箱里点「重试提交」进来：表单参数一取到就自动再提交一次，不用用户再找按钮 */
    private val autoSubmit: Boolean = false,
    /** 提交成功后回到哪个页面（一般是帖子详情页） */
    private val onPosted: (() -> Unit)? = null
) : ScrollPage(host) {

    private val isEdit: Boolean get() = editPid.isNotBlank()

    /** 标题输入框在发新帖与编辑时都要显示 */
    private val showSubject: Boolean get() = newThread || isEdit

    override val title: String
        get() = when {
            isEdit -> "编辑"
            newThread -> "发新帖"
            else -> "回复"
        }

    private var spec: FormSpec? = null
    private var submitting = false

    /** 进页面时的标题与正文，用于判断「有没有改动过」——编辑页本来就带原文，不能一按返回就报丢草稿 */
    private var initialBody: String = ""
    private var initialSubject: String = ""

    private var statusText: String = if (editPid.isNotBlank()) "正在读取编辑参数…" else "正在读取发帖参数…"

    private val subjectInput: EditText by lazy { input("标题", singleLine = true) }
    private val messageInput: EditText by lazy { input("内容", singleLine = false) }
    private val categoryRow: LinearLayout by lazy { Ui.row(host) }
    private var categoryId: String = ""
    private val statusView: android.widget.TextView by lazy {
        Ui.text(host, statusText, Theme.smallSize, Theme.secondary)
    }

    init {
        // 草稿优先：先落草稿内容，再让 loadSpec 的表单预填只补空位，避免把恢复的内容覆盖回站点原样
        restore?.let { d ->
            if (showSubject && d.subject.isNotBlank()) subjectInput.setText(d.subject)
            if (d.message.isNotBlank()) messageInput.setText(d.message)
            if (d.categoryId.isNotBlank()) categoryId = d.categoryId
            initialSubject = d.subject
            initialBody = d.message
        }
        render()
        watchInputs()
        loadSpec()
    }

    // ── 草稿自动保存 ────────────────────────────────────────────

    /** 草稿键按「场景 + 目标」固定：同一帖的回复始终落同一条草稿，不会越写越多 */
    private val draftKey: String = restore?.key ?: when {
        isEdit -> "edit:" + tid + ":" + editPid
        newThread -> "new:" + fid
        else -> "reply:" + tid
    }

    private val draftHandler = Handler(Looper.getMainLooper())

    /** 输入停顿 900ms 才写盘：既不会丢，也不会一个字一次 I/O */
    private val draftTask = Runnable { saveDraft() }

    /** 提交成功后不再自动保存，否则刚清掉的草稿会被 onLeave 又写回来 */
    private var posted = false

    /** 自动重试只做一次：失败后交回用户，避免网络异常时反复提交造成重复楼层 */
    private var autoRetried = false

    private fun watchInputs() {
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                scheduleSave()
            }
        }
        subjectInput.addTextChangedListener(watcher)
        messageInput.addTextChangedListener(watcher)
    }

    private fun scheduleSave() {
        if (posted) return
        draftHandler.removeCallbacks(draftTask)
        draftHandler.postDelayed(draftTask, 900L)
    }

    private fun threadTitle(): String {
        val fromSpec = spec?.subject.orEmpty().trim()
        return when {
            isEdit -> fromSpec.ifBlank { restore?.threadTitle.orEmpty() }
            newThread -> subjectInput.text?.toString()?.trim().orEmpty()
                .ifBlank { restore?.threadTitle.orEmpty() }
            else -> replySubject.ifBlank { fromSpec }.ifBlank { restore?.threadTitle.orEmpty() }
        }
    }

    /**
     * 把当前输入存进草稿箱。
     *
     * @param force  true 表示不管有没有改动都写（手动存草稿、提交失败备份）
     * @param failure 非空表示这是一次「提交失败备份」，会附上失败原因供草稿箱重试时参考
     * @return 是否真的写入了内容
     */
    private fun saveDraft(force: Boolean = false, failure: String? = null): Boolean {
        if (posted) return false
        val bodyNow = messageInput.text?.toString().orEmpty()
        val subjectNow = if (showSubject) subjectInput.text?.toString().orEmpty() else ""
        val changed = bodyNow != initialBody || (showSubject && subjectNow != initialSubject)
        if (!force && !changed) return false
        if (bodyNow.isBlank() && subjectNow.isBlank()) {
            // 全空等于没草稿，顺手清掉旧的那条
            DraftStore.remove(draftKey)
            return false
        }
        DraftStore.save(
            DraftStore.Draft(
                key = draftKey,
                kind = if (isEdit) "编辑" else if (newThread) "发新帖" else "回复",
                tid = tid,
                fid = fid,
                newThread = newThread,
                replySubject = replySubject,
                formUrlOverride = formUrlOverride,
                editPid = editPid,
                initialMessage = initialMessage,
                subject = subjectNow,
                message = bodyNow,
                categoryId = categoryId,
                threadTitle = threadTitle()
            )
        )
        if (failure != null) DraftStore.markFailure(draftKey, failure)
        return true
    }

    private fun saveDraftNow() {
        draftHandler.removeCallbacks(draftTask)
        val ok = saveDraft(force = true)
        statusText = if (ok) "已存入草稿箱（草稿箱 → 点开可继续写）" else "内容为空，没有存草稿"
        render()
        chrome()
    }

    override fun onLeave() {
        draftHandler.removeCallbacks(draftTask)
        saveDraft()
    }

    private fun formUrl(): String = when {
        isEdit -> formUrlOverride.ifBlank { HiUrls.editForm(fid, tid, editPid) }
        !newThread && formUrlOverride.isNotBlank() -> formUrlOverride
        newThread -> HiUrls.newThreadForm(fid)
        else -> HiUrls.replyForm(fid, tid)
    }

    private fun loadSpec() {
        val url = formUrl()
        loadHtml(
            url = url,
            onHtml = { html ->
                Async.run(
                    work = { HiApi.formSpecFromHtml(html, url) },
                    onSuccess = { s ->
                        spec = s
                        statusText = when {
                            s.error.isNotBlank() -> s.error
                            isEdit -> "正文已按站点原始内容回填（含 BBCode / HTML 标记），提交时原样送回。"
                            else -> ""
                        }
                        if (showSubject && subjectInput.text.isBlank()) {
                            subjectInput.setText(if (isEdit) s.subject else replySubject)
                        }
                        // 预填优先级：调用方本地拼好的内容（引用块 / 楼层落款）> 站点 textarea 预填。
                        // 编辑模式必须用 messageRaw —— 站点里存的是 BBCode/HTML 源码，
                        // trim 掉首尾空白再提交就会把原排版改坏。
                        if (messageInput.text.isBlank()) {
                            val prefill = when {
                                initialMessage.isNotBlank() -> initialMessage
                                isEdit -> s.messageRaw
                                newThread -> ""
                                else -> s.messageText
                            }
                            if (prefill.isNotBlank()) messageInput.setText(prefill)
                        }
                        initialBody = messageInput.text?.toString().orEmpty()
                        initialSubject = subjectInput.text?.toString().orEmpty()
                        render()
                        // 重试入口：参数到手就直接再提交一次。只做一次，失败后回到普通的「手动点提交」
                        if (autoSubmit && !autoRetried && s.error.isBlank()) {
                            autoRetried = true
                            submit()
                        }
                    },
                    onError = { t ->
                        statusText = if (isEdit) {
                            "读取编辑参数失败：" + (t.message ?: "网络异常")
                        } else {
                            "读取发帖参数失败：" + (t.message ?: "网络异常")
                        }
                        render()
                    }
                )
            },
            onFail = { t ->
                statusText = if (isEdit) {
                    "读取编辑参数失败：" + (t.message ?: "网络异常")
                } else {
                    "读取发帖参数失败：" + (t.message ?: "网络异常")
                }
                render()
            }
        )
    }

    private fun render() {
        clearBody()
        val s = spec

        if (showSubject) {
            body.addView(label("标题"))
            body.addView(subjectInput)
        } else if (replySubject.isNotBlank()) {
            val sub = Ui.text(host, "回复：" + replySubject, Theme.smallSize, Theme.muted)
            sub.maxLines = 2
            sub.setPadding(0, 0, 0, dpD(8f))
            body.addView(sub)
        }

        if (s != null && s.categories.isNotEmpty()) {
            body.addView(label("分类"))
            categoryRow.removeAllViews()
            for ((id, name) in s.categories) {
                val chip = Ui.text(
                    host, name, Theme.smallSize + 1,
                    if (id == categoryId) Theme.paper else Theme.body,
                    bold = id == categoryId, gravity = Gravity.CENTER
                )
                chip.setPadding(dpD(10f), dpD(6f), dpD(10f), dpD(6f))
                chip.background = if (id == categoryId) Ui.solid(host, Theme.ink, 4f)
                else Ui.card(host, stroke = true, fill = false)
                chip.isClickable = true
                chip.setOnClickListener {
                    categoryId = if (categoryId == id) "" else id
                    scheduleSave()
                    render()
                }
                val lp = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
                lp.rightMargin = dpD(8f)
                lp.topMargin = dpD(4f)
                categoryRow.addView(chip, lp)
            }
            body.addView(categoryRow)
        }

        body.addView(label("内容"))
        body.addView(messageInput)

        statusView.text = statusText
        statusView.setPadding(0, dpD(10f), 0, 0)
        body.addView(statusView)

        val submit = Ui.text(
            host,
            when {
                isEdit -> "保存修改"
                newThread -> "发表新帖"
                else -> "发表回复"
            },
            Theme.bodySize, Theme.paper, bold = true, gravity = Gravity.CENTER
        )
        submit.setPadding(0, dpD(12f), 0, dpD(12f))
        submit.background = Ui.solid(host, Theme.ink, 4f)
        submit.isClickable = true
        submit.setOnClickListener { submit() }
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.topMargin = dpD(12f)
        body.addView(submit, lp)

        val tipText = if (isEdit) {
            "正文是站点里的原始内容（含 [img] / [quote] 等代码），要保留格式就别删这些标记；" +
                "改完点「保存修改」，站点接受后会回到帖子并刷新这一页。"
        } else {
            "支持站点原有 Discuz 代码（如图片 [img] 标签），纯文本即可。"
        }
        val tip = Ui.text(host, tipText, Theme.smallSize - 1, Theme.muted)
        tip.setPadding(0, dpD(8f), 0, 0)
        body.addView(tip)

        // 自动保存是底噪，这个按钮用于「明确想存一下」的场景（比如要先切出去查资料）
        val save = Ui.text(host, "存入草稿箱", Theme.smallSize + 1, Theme.ink, bold = true, gravity = Gravity.CENTER)
        save.setPadding(0, dpD(10f), 0, dpD(10f))
        save.background = Ui.card(host, stroke = true, fill = false)
        save.isClickable = true
        save.setOnClickListener { saveDraftNow() }
        val saveLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        saveLp.topMargin = dpD(10f)
        body.addView(save, saveLp)
        chrome()
    }

    private fun submit() {
        if (submitting) return
        val s = spec ?: run {
            statusText = if (isEdit) "编辑参数还没取到，请稍后重试。" else "发帖参数还没取到，请稍后重试。"
            render()
            return
        }
        if (s.error.isNotBlank()) {
            statusText = s.error
            render()
            return
        }
        val subject = if (showSubject) subjectInput.text.toString().trim() else replySubject
        // 编辑时正文原样提交：站点存的是 BBCode/HTML 源码，trim 掉首尾空白会改掉原排版
        val message = if (isEdit) messageInput.text.toString() else messageInput.text.toString().trim()
        if (showSubject && subject.isBlank()) {
            statusText = "标题不能为空。"
            render()
            return
        }
        if (message.isBlank()) {
            statusText = "内容不能为空。"
            render()
            return
        }
        // 部分版区（如 Discovery）强制选分类，空着提交会被站点退回，先在这里拦住
        if (newThread && s.categories.isNotEmpty() && categoryId.isBlank()) {
            statusText = "这个版区要求选一个分类，请先点上面的分类。"
            render()
            return
        }
        submitting = true
        statusText = if (isEdit) "正在保存…" else "正在提交…"
        render()
        Async.run(
            work = {
                if (isEdit) HiApi.submitEdit(s, subject, message)
                else HiApi.submitPost(s, subject, message, categoryId)
            },
            onSuccess = { result ->
                submitting = false
                statusText = result.message
                if (result.ok) {
                    posted = true
                    draftHandler.removeCallbacks(draftTask)
                    DraftStore.remove(draftKey)
                    if (!isEdit) messageInput.setText("")
                    val back = onPosted
                    if (back != null) back() else {
                        // 发新帖成功后没有现成详情页可回，退回到上一页让用户自己刷新
                        host.pop()
                    }
                } else {
                    // 站点退回（无权限、字数超限等）：正文照样备份进草稿箱，改完能直接重试
                    saveDraft(force = true, failure = result.message)
                    if (DraftStore.count() > 0) {
                        statusText = result.message + "\n内容已存入草稿箱，改好后可直接再提交。"
                    }
                    render()
                }
            },
            onError = { t ->
                submitting = false
                val base = if (isEdit) {
                    "保存失败：" + (t.message ?: "网络异常")
                } else {
                    "提交失败：" + (t.message ?: "网络异常")
                }
                val backup = saveDraft(force = true, failure = base)
                statusText = if (backup) base + "\n内容已存入草稿箱（失败待重试），网络恢复后点开草稿箱再提交即可。" else base
                render()
            }
        )
    }

    private fun label(text: String): android.widget.TextView {
        val tv = Ui.text(host, text, Theme.smallSize, Theme.muted, bold = true)
        tv.setPadding(0, dpD(10f), 0, dpD(4f))
        return tv
    }

    private fun input(hint: String, singleLine: Boolean): EditText {
        val et = EditText(host)
        et.hint = hint
        et.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, Theme.bodySize.toFloat())
        et.setTextColor(Theme.body)
        et.setHintTextColor(Theme.muted)
        et.setBackgroundColor(Theme.paper)
        et.setPadding(dpD(10f), dpD(8f), dpD(10f), dpD(8f))
        et.background = Ui.card(host, stroke = true, fill = false)
        if (singleLine) {
            et.inputType = InputType.TYPE_CLASS_TEXT
            et.maxLines = 1
        } else {
            et.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            et.gravity = Gravity.TOP or Gravity.START
            et.minLines = 8
            et.maxLines = 24
        }
        et.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        return et
    }

    override fun onBack(): Boolean {
        // 改动过内容才二次确认，避免误触返回。
        // 编辑页一进来就带着原文，所以要和进入时的快照比，不能只看「非空」。
        val bodyNow = messageInput.text?.toString().orEmpty()
        val subjectNow = subjectInput.text?.toString().orEmpty()
        val changed = bodyNow != initialBody || (showSubject && subjectNow != initialSubject)
        if (!changed) return false
        // 确认框弹出前先落盘：之后不管怎么选，用户敲的字都已经在草稿箱里
        draftHandler.removeCallbacks(draftTask)
        val saved = saveDraft()
        confirmDiscard(saved)
        return true
    }

    private fun confirmDiscard(saved: Boolean) {
        val view = Ui.column(host)
        view.setPadding(dpD(4f), dpD(10f), dpD(4f), 0)
        val msg = if (saved) {
            "内容已自动存入草稿箱，随时可以回来接着写。"
        } else {
            "当前内容为空，离开不会留下草稿。"
        }
        view.addView(Ui.text(host, msg, Theme.smallSize + 1, Theme.secondary))
        val row = Ui.row(host)
        val yes = Ui.text(host, if (saved) "离开" else "直接离开", Theme.smallSize + 1, Theme.ink, bold = true)
        yes.setPadding(0, dpD(10f), 0, 0)
        yes.isClickable = true
        yes.setOnClickListener { host.pop() }
        val no = Ui.text(host, "继续编辑", Theme.smallSize + 1, Theme.muted)
        no.setPadding(dpD(20f), dpD(10f), 0, 0)
        no.isClickable = true
        no.setOnClickListener {
            clearBody()
            render()
        }
        row.addView(yes)
        row.addView(Ui.spacer(host, 1f), LinearLayout.LayoutParams(0, 1, 1f))
        row.addView(no)
        if (saved) {
            val del = Ui.text(host, "删掉草稿", Theme.smallSize + 1, Theme.alert)
            del.setPadding(dpD(20f), dpD(10f), 0, 0)
            del.isClickable = true
            del.setOnClickListener {
                DraftStore.remove(draftKey)
                initialBody = messageInput.text?.toString().orEmpty()
                initialSubject = subjectInput.text?.toString().orEmpty()
                host.pop()
            }
            row.addView(del)
        }
        view.addView(row)
        clearBody()
        body.addView(view)
        chrome()
    }

    override fun onNext() {}
    override fun onPrev() {}
}
