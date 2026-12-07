package com.marvis.hipda.ui.pages

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.marvis.hipda.data.BlockStore
import com.marvis.hipda.data.FeedCache
import com.marvis.hipda.data.OfflineStore
import com.marvis.hipda.data.Prefs
import com.marvis.hipda.model.FeedItem
import com.marvis.hipda.net.CfChallengeException
import com.marvis.hipda.net.HiApi
import com.marvis.hipda.net.HiUrls
import com.marvis.hipda.net.NotLoggedInException
import com.marvis.hipda.ui.MainActivity
import com.marvis.hipda.ui.Theme
import com.marvis.hipda.ui.Ui
import com.marvis.hipda.ui.dpD
import com.marvis.hipda.util.Async
import com.marvis.hipda.util.FeedSort
import com.marvis.hipda.util.OfflineFetcher

/**
 * 「我的帖子 / 我的回复 / 我的收藏 / 搜索结果」通用原生单列列表。
 *
 * <p>这些页面在站点上是 table.datatable 网页表格，手机上横向拥挤、必须左右拖动；
 * 这里统一改成一条一卡片、整行可点、信息分两行的单列版式，
 * 并把 Discuz 的 page=N 分页接到整屏翻页上：翻到最后一屏继续下翻即载入下一页。</p>
 */
class FeedListPage(
    host: MainActivity,
    private val pageTitle: String,
    private val urlOf: (Int) -> String,
    private val tidFromPid: Boolean = false,
    private val startPage: Int = 1,
    private val emptyHint: String = "这里还没有内容。",
    /** 采集页 / 搜索结果里额外带 uid 时才展示作者 */
    private val showAuthor: Boolean = true,
    /**
     * 传入缓存键（目前只有「我的收藏」用 FeedCache.FAVORITES）即开启本地缓存：
     * 进页面先秒出上次结果，同时后台刷新；刷新失败则继续显示缓存并标注时间。
     */
    private val cacheKey: String? = null,
    /**
     * 是否在列表顶部给出排序条（发表时间 / 回复时间 × 正序逆序）。
     * 目前只有「我的帖子」用：站点 my.php 固定按发表时间倒序，不接受排序参数，
     * 所以排序完全在本地做，翻页越多排得越准。
     */
    private val sortable: Boolean = false
) : ScrollPage(host) {

    private var page = startPage.coerceAtLeast(1)
    private var lastPage = 1
    private var loading = false
    private var errorText: String? = null
    private var needLogin = false
    private var needVerify = false
    private val items = ArrayList<FeedItem>()

    /** 当前列表来自本地缓存时的写入时间（0 表示内容来自刚刚的实时请求） */
    private var cacheAt = 0L

    /** 本次浏览里是否临时取消屏蔽折叠（退出列表即恢复按规则折叠） */
    private var showFolded = false

    /** 顶部「离线缓存」按钮：缓存进行中要实时改文字，所以留一个引用 */
    private var offlineBtn: TextView? = null

    /** 排序字段：见 [FeedSort.PUBLISH_TIME] / [FeedSort.LAST_POST_TIME]，0 表示不排序 */
    private var sortField = 0

    /** false = 新的在前（站点默认），true = 早的在前 */
    private var sortAsc = false

    /** 排序条开关的快照：从设置页改完返回时靠它判断要不要重排 */
    private var sortBarSnapshot = Prefs.myThreadsSortBar

    /** 点过「载入全部页」后为 true：每页到货就自动接着抓下一页，抓齐再排 */
    private var loadAllWanted = false

    override val title: String get() = pageTitle

    init {
        if (sortable) {
            sortField = Prefs.myThreadsSort
            sortAsc = Prefs.myThreadsAsc
        }
        if (cacheKey != null) {
            // 离线缓存任务跨页面存活：回到列表页时把当前进度接上
            OfflineFetcher.watch { st -> onOfflineState(st) }
        }
        val snap = if (cacheKey != null) FeedCache.load(cacheKey) else null
        if (snap != null && snap.items.isNotEmpty()) {
            // 缓存里没存 seq，按缓存顺序补上，保证排序时有稳定的原始顺序
            snap.items.forEachIndexed { i, it -> items.add(it.copy(seq = i)) }
            page = snap.page.coerceAtLeast(1)
            lastPage = snap.lastPage.coerceAtLeast(page)
            cacheAt = snap.at
            render()
            // 缓存先顶上，紧接着静默刷新一次；失败时保留缓存内容
            load(page, append = false, keepContent = true)
        } else {
            load(page, append = false)
        }
    }

    private fun load(target: Int, append: Boolean, keepContent: Boolean = false) {
        if (loading) return
        loading = true
        errorText = null
        needLogin = false
        needVerify = false
        if (!append && !keepContent) {
            clearBody()
            body.addView(loadingView())
            chrome()
        }
        val url = urlOf(target)
        loadHtml(
            url = url,
            onHtml = { html ->
                Async.run(
                    work = { HiApi.feedFromHtml(html, url, tidFromPid) },
                    onSuccess = { result ->
                        loading = false
                        page = result.page.coerceAtLeast(1)
                        lastPage = result.lastPage.coerceAtLeast(1)
                        if (!append) items.clear()
                        // 逐页追加时去重，避免翻页边界重复条目
                        val seen = items.map { it.tid + "/" + it.pid }.toHashSet()
                        for (it in result.items) {
                            // seq 用当前累计条数：跨页连续，等价于站点原始顺序
                            if (seen.add(it.tid + "/" + it.pid)) items.add(it.copy(seq = items.size))
                        }
                        // 实时数据到手：回写缓存（只缓存第一页整页结果，翻页不覆盖），并取消缓存标记
                        if (cacheKey != null) {
                            if (!append && page <= 1) FeedCache.save(cacheKey, items, page, lastPage)
                            cacheAt = 0L
                        }
                        render()
                        // 「载入全部页」进行中：这页到货就接着抓下一页，抓齐再整体重排
                        if (loadAllWanted && page < lastPage) {
                            load(page + 1, append = true)
                        } else {
                            loadAllWanted = false
                        }
                    },
                    onError = { t -> fail(t, append) }
                )
            },
            onFail = { t -> fail(t, append) }
        )
    }

    private fun fail(t: Throwable, append: Boolean) {
        loading = false
        needLogin = t is NotLoggedInException
        needVerify = t is CfChallengeException
        errorText = when (t) {
            is NotLoggedInException -> "这个列表需要登录后才能看。"
            is CfChallengeException -> "站点要求 Cloudflare 验证，验证一次即可。"
            is java.net.UnknownHostException -> "无法连接站点，请检查网络。"
            is java.net.SocketTimeoutException -> "连接超时，请稍后重试。"
            else -> "载入失败：" + (t.message ?: t.javaClass.simpleName)
        }
        render()
    }

    private fun render() {
        clearBody()
        val err = errorText
        if (err != null && items.isEmpty()) {
            body.addView(noticeView(err, actionLabel()) {
                when {
                    needLogin -> host.push(LoginPage(host))
                    needVerify -> host.startCloudflareCheck(urlOf(page))
                    else -> load(page, append = false)
                }
            })
            chrome()
            return
        }
        if (items.isEmpty()) {
            body.addView(noticeView(emptyHint, "重新载入") { load(page, append = false) })
            chrome()
            return
        }

        val off = if (cacheKey != null) OfflineStore.stats() else null
        val metaLine = "共 " + items.size + " 条　·　第 " + page + " / " + lastPage + " 页" +
            (if (cacheAt > 0L) "　·　缓存 " + FeedCache.timeText(cacheAt) else "") +
            (if (off != null && off.pages > 0) "　·　离线包 " + off.threads + " 篇 " + OfflineStore.sizeText(off.bytes) else "") +
            (if (sortBarEnabled()) "　·　按" + sortText() else "")
        if (cacheKey != null) {
            // 有缓存的列表多给一个显式「离线缓存」按钮：
            // 点一下把列表、全部收藏帖子的正文与图片都存到本地，出门前做完即可完全离线浏览
            val bar = Ui.row(host)
            bar.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dpD(8f) }
            bar.addView(
                Ui.text(host, metaLine, Theme.smallSize - 1, Theme.muted),
                Ui.weightParams(1f)
            )
            val st = OfflineFetcher.state
            val cacheBtn = Ui.text(
                host,
                if (st.running) offlineRunningText(st) else "离线缓存",
                Theme.smallSize - 1,
                Theme.body,
                gravity = Gravity.CENTER
            )
            cacheBtn.setPadding(dpD(10f), dpD(4f), dpD(10f), dpD(4f))
            cacheBtn.background = Ui.card(host, stroke = true, fill = false)
            cacheBtn.isClickable = true
            cacheBtn.setOnClickListener { onOfflineButton() }
            offlineBtn = cacheBtn
            bar.addView(cacheBtn)
            body.addView(bar)
        } else {
            body.addView(
                Ui.text(
                    host,
                    metaLine,
                    Theme.smallSize - 1,
                    Theme.muted
                ).apply { setPadding(dpD(2f), 0, 0, dpD(8f)) }
            )
        }

        if (sortBarEnabled()) {
            body.addView(sortBar())
            val hint = sortRangeHint()
            if (hint != null) body.addView(hint)
        }

        // 本地屏蔽：命中的条目不进列表，只留一行折叠提示，点一下可临时全部显示
        val visible = ArrayList<FeedItem>()
        var folded = 0
        for (item in displayItems()) {
            val hit = BlockStore.hitThread(item.author, "", item.title, "", item.forumName)
            if (hit == null || showFolded) visible.add(item) else folded++
        }
        if (folded > 0 || showFolded) {
            val tip = if (showFolded) {
                "屏蔽规则已暂停：正在显示全部 " + items.size + " 条（点此恢复折叠）"
            } else {
                "已按屏蔽规则折叠 " + folded + " 条（点此全部显示）"
            }
            val tv = Ui.text(host, tip, Theme.smallSize, Theme.ink, bold = true)
            tv.setPadding(dpD(10f), dpD(7f), dpD(10f), dpD(7f))
            tv.background = Ui.card(host, stroke = true, fill = false)
            tv.isClickable = true
            tv.setOnClickListener {
                showFolded = !showFolded
                render()
            }
            body.addView(
                tv,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dpD(8f) }
            )
        }
        if (visible.isEmpty() && items.isNotEmpty()) {
            body.addView(
                noticeView("这一页都被屏蔽规则折叠了。", "全部显示") {
                    showFolded = true
                    render()
                }
            )
            chrome()
            return
        }

        for (item in visible) {
            body.addView(feedCard(item))
        }

        val tail = when {
            err != null && cacheAt > 0L -> "离线缓存 · 刷新失败：" + err + "　·　点这里重试"
            err != null -> "载入下一页失败：" + err + "　·　点这里重试"
            page < lastPage -> "继续下翻载入下一页（" + page + "/" + lastPage + "）"
            else -> "已经到底了"
        }
        val tailView = Ui.text(host, tail, Theme.smallSize - 1, Theme.muted, gravity = Gravity.CENTER)
        tailView.setPadding(0, dpD(10f), 0, dpD(4f))
        if (err != null || page < lastPage) {
            tailView.isClickable = true
            tailView.setOnClickListener {
                if (loading) return@setOnClickListener
                when {
                    // 缓存内容 + 刷新失败：重试的是刷新本身，而不是下一页
                    err != null && cacheAt > 0L -> load(1, append = false, keepContent = true)
                    err != null && page < lastPage -> load((page + 1).coerceAtMost(lastPage), true)
                    err != null -> load(page, append = false, keepContent = items.isNotEmpty())
                    else -> load((page + 1).coerceAtMost(lastPage), true)
                }
            }
        }
        body.addView(tailView)
        chrome()
    }

    // ────────────────────────────────────────────────────────────────
    // 排序：发表时间 / 回复时间 × 正序逆序
    //
    // 站点 my.php 的 SQL 写死 ORDER BY dateline DESC，URL 上没有排序参数可传，
    // 所以排序只能在本地做：
    //   · 发表时间 → 直接用站点给出的原始顺序（[FeedItem.seq]），
    //     因为它本身就是按 dateline 倒序排出来的，反排即正序；
    //   · 回复时间 → 用列表时间文本解析出的时间戳（[FeedItem.lastAt]）。
    // 站点一页 20 条，没载入的页不参与排序，所以要排得准得先「载入全部页」。
    // ────────────────────────────────────────────────────────────────

    private fun sortText(): String =
        FeedSort.label(sortField) + (if (sortAsc) " 正序" else " 倒序")

    private fun sortBar(): View {
        val bar = Ui.row(host)
        bar.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dpD(6f) }
        val label = Ui.text(host, "排序", Theme.smallSize - 1, Theme.muted)
        label.setPadding(dpD(2f), 0, dpD(6f), 0)
        bar.addView(label)
        bar.addView(sortChip("发表时间", FeedSort.PUBLISH_TIME))
        bar.addView(sortChip("回复时间", FeedSort.LAST_POST_TIME))
        return bar
    }

    /** 一个排序按钮：选中项反白并带 ↑/↓ 箭头，未选中项只有线框 */
    private fun sortChip(label: String, field: Int): TextView {
        val on = sortField == field
        val arrow = if (!on) "" else if (sortAsc) " ↑" else " ↓"
        val chip = Ui.text(
            host,
            label + arrow,
            Theme.smallSize - 1,
            if (on) Theme.badgeFg else Theme.body,
            bold = on,
            gravity = Gravity.CENTER
        )
        chip.setPadding(dpD(10f), dpD(4f), dpD(10f), dpD(4f))
        chip.background = if (on) {
            Ui.solid(host, Theme.badgeBg)
        } else {
            Ui.card(host, stroke = true, fill = false)
        }
        chip.isClickable = true
        chip.setOnClickListener { onSortChip(field) }
        chip.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { rightMargin = dpD(6f) }
        return chip
    }

    /** 点已选中的按钮就地翻转正逆序，点另一个按钮换字段并回到倒序；选择记进 Prefs */
    private fun onSortChip(field: Int) {
        if (sortField == field) {
            sortAsc = !sortAsc
        } else {
            sortField = field
            sortAsc = false
        }
        Prefs.myThreadsSort = sortField
        Prefs.myThreadsAsc = sortAsc
        render()
    }

    /** 还没载入全部页时给一行提示，点一下自动把剩下的页抓完再重排 */
    private fun sortRangeHint(): View? {
        if (page >= lastPage) return null
        val text = if (loadAllWanted) {
            "正在载入全部页 " + page + "/" + lastPage + "…"
        } else {
            "只排了已载入的 " + items.size + " 条，还有 " + (lastPage - page) + " 页 · 点此载入后重排"
        }
        val tv = Ui.text(
            host,
            text,
            Theme.smallSize - 1,
            if (loadAllWanted) Theme.muted else Theme.ink,
            bold = !loadAllWanted
        )
        tv.setPadding(dpD(10f), dpD(6f), dpD(10f), dpD(6f))
        tv.background = Ui.card(host, stroke = true, fill = false)
        tv.isClickable = true
        tv.setOnClickListener {
            if (loading || loadAllWanted) return@setOnClickListener
            if (page < lastPage) {
                loadAllWanted = true
                render()
                load(page + 1, append = true)
            }
        }
        tv.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dpD(8f) }
        return tv
    }

    /** 排序条是否显示：「我的帖子」才支持，且受设置里「排序条」开关控制（默认隐藏） */
    private fun sortBarEnabled(): Boolean = sortable && Prefs.myThreadsSortBar

    /** 真正拿去渲染的顺序：不排序时原样返回；排序返回新列表，不改 items 本身 */
    private fun displayItems(): List<FeedItem> {
        if (!sortBarEnabled() || sortField == 0) return items
        return FeedSort.apply(items, sortField, sortAsc)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // 页面还在栈里时不会重建：从设置页改完「排序条」开关返回，这里就地重排
        post { syncSortBar() }
    }

    /**
     * 排序条开关与快照不一致时重排一次：
     * 打开 → 按记住的字段与方向排；关掉 → 回站点给的原始顺序（发表时间倒序）。
     * 「我的帖子」的排序完全在本地做，不需要重新请求站点，重渲染即可。
     */
    private fun syncSortBar() {
        if (!sortable) return
        if (host.isFinishing || host.isDestroyed) return
        if (Prefs.myThreadsSortBar == sortBarSnapshot) return
        sortBarSnapshot = Prefs.myThreadsSortBar
        render()
    }

    /** 离开列表页就停掉「载入全部页」，避免用户已经走了还在后台连抓 */
    override fun onLeave() {
        loadAllWanted = false
    }

    /**
     * 「离线缓存」按钮：弹出缓存范围，让用户选「只存列表」还是「连正文和图片一起存」。
     * 任务在 [OfflineFetcher] 里独立跑，切页面不中断；进行中再点就是取消。
     */
    private fun onOfflineButton() {
        val st = OfflineFetcher.state
        if (st.running) {
            AlertDialog.Builder(host)
                .setTitle("正在缓存离线包")
                .setMessage(progressText(st) + "\n\n完成后「我的收藏」里的帖子无需网络即可看正文与图片。")
                .setPositiveButton("取消缓存") { _, _ ->
                    OfflineFetcher.cancel()
                    Toast.makeText(host, "正在停止…", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("继续后台缓存", null)
                .show()
            return
        }
        val choices = arrayOf(
            "只缓存列表条目（最快）",
            "缓存正文与图片 · 每帖第一页（已有的跳过）",
            "缓存正文与图片 · 全部页（已有的跳过）",
            "全部重抓一遍（帖子有更新时用）"
        )
        AlertDialog.Builder(host)
            .setTitle("离线缓存")
            .setItems(choices) { _, which ->
                when (which) {
                    0 -> cacheNow()
                    1 -> startOffline(allPages = false)
                    2 -> startOffline(allPages = true)
                    3 -> startOffline(allPages = true, refresh = true)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 先存列表本身（离线至少能翻标题），再逐帖抓正文与图片 */
    private fun startOffline(allPages: Boolean, refresh: Boolean = false) {
        cacheNow()
        if (OfflineFetcher.isRunning()) return
        OfflineFetcher.start(allPages, refresh) { st ->
            Toast.makeText(host, st.message, Toast.LENGTH_LONG).show()
            render()
        }
        Toast.makeText(host, "开始缓存正文与图片，可切到其他页面等待", Toast.LENGTH_SHORT).show()
    }

    private fun offlineRunningText(st: OfflineFetcher.State): String =
        "缓存中 " + st.done + "/" + st.total

    private fun progressText(st: OfflineFetcher.State): String = buildString {
        append("进度 ").append(st.done).append("/").append(st.total).append(" 篇")
        if (st.pages > 0) append("　·　").append(st.pages).append(" 页")
        if (st.images > 0) append("　·　").append(st.images).append(" 张图")
        if (st.skipped > 0) append("　·　已存跳过 ").append(st.skipped)
        if (st.failed > 0) append("　·　失败 ").append(st.failed)
        if (st.current.isNotBlank()) {
            append("\n正在处理：").append(st.current)
        }
    }

    /** 抓取任务的进度回调：只改按钮文字，不整页重绘，E-Ink 上不会闪 */
    private fun onOfflineState(st: OfflineFetcher.State) {
        val btn = offlineBtn ?: return
        val text = if (st.running) offlineRunningText(st) else "离线缓存"
        if (btn.text.toString() != text) btn.text = text
        if (!st.running && st.message.isNotBlank()) render()
    }

    /**
     * 只缓存列表条目：把当前已加载的全部条目（含已翻过的页）写入本地，
     * 之后无论断网还是被验证拦住，进页面都能直接看到这份列表。
     */
    private fun cacheNow() {
        val key = cacheKey ?: return
        if (items.isEmpty()) return
        FeedCache.save(key, items, 1, lastPage)
        cacheAt = FeedCache.load(key)?.at ?: System.currentTimeMillis()
        Toast.makeText(host, "已缓存 " + items.size + " 条 · " + FeedCache.timeText(cacheAt), Toast.LENGTH_SHORT).show()
        render()
    }

    private fun actionLabel(): String = when {
        needLogin -> "去登录"
        needVerify -> "去完成验证"
        else -> "重新载入"
    }

    /** 一条一卡片：标题占满整行、最多两行，元信息压到第二行 */
    private fun feedCard(item: FeedItem): View {
        val card = Ui.column(host)
        card.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dpD(8f) }
        card.background = Ui.card(host, stroke = true, fill = false)
        card.setPadding(dpD(12f), dpD(9f), dpD(12f), dpD(9f))

        val titleView = Ui.text(
            host,
            item.title.ifBlank { "（无标题）" },
            Theme.bodySize + 0.5f,
            Theme.body,
            bold = true
        )
        titleView.maxLines = 2
        titleView.ellipsize = android.text.TextUtils.TruncateAt.END
        card.addView(titleView)

        val metaText = buildString {
            if (item.forumName.isNotBlank()) append(item.forumName)
            if (showAuthor && item.author.isNotBlank()) {
                if (isNotEmpty()) append("  ·  ")
                append(item.author)
            }
            if (item.time.isNotBlank()) {
                if (isNotEmpty()) append("  ·  ")
                append(item.time)
            }
            if (item.info.isNotBlank()) {
                if (isNotEmpty()) append("  ·  ")
                append(item.info)
            }
        }
        if (metaText.isNotBlank()) {
            val meta = Ui.text(host, metaText, Theme.smallSize - 1, Theme.muted)
            meta.maxLines = 2
            meta.ellipsize = android.text.TextUtils.TruncateAt.END
            meta.setPadding(0, dpD(5f), 0, 0)
            card.addView(meta)
        }

        if (item.tid.isNotBlank()) {
            card.isClickable = true
            card.setOnClickListener {
                // 同上：带上已知的作者名，供详情页翻页兜底判定「楼主」
                host.push(ThreadDetailPage(host, item.tid, item.title, "", item.author, ""))
            }
        }
        return card
    }

    override fun hasNextChunk(): Boolean = page < lastPage
    override fun hasPrevChunk(): Boolean = false
    override fun onReachedEnd() {
        if (page < lastPage && !loading) load(page + 1, append = true)
    }

    override fun refresh() {
        invalidatePageCache()
        if (cacheKey == null) items.clear()
        // 有缓存时不先清空：刷新失败仍能看到上次的列表，只把提示改成「离线缓存」
        load(1, append = false, keepContent = cacheKey != null && items.isNotEmpty())
    }

    companion object {
        /**
         * 「我的帖子」：带排序条。
         * 站点 my.php 这页固定按发表时间倒序、URL 上没有排序参数，
         * 所以「发表时间」直接用站点原始顺序，「回复时间」用时间文本解析后本地排。
         */
        fun myThreads(host: MainActivity) = FeedListPage(
            host, "我的帖子", { p -> HiUrls.page(HiUrls.myThreadsUrl, p) },
            emptyHint = "你还没有发过帖子。",
            sortable = true
        )

        fun myReplies(host: MainActivity) = FeedListPage(
            host, "我的回复", { p -> HiUrls.page(HiUrls.myRepliesUrl, p) },
            tidFromPid = true,
            emptyHint = "你还没有回复过帖子。"
        )

        fun myFavorites(host: MainActivity) = FeedListPage(
            host, "我的收藏", { p -> HiUrls.page(HiUrls.myFavoritesUrl, p) },
            emptyHint = "收藏夹是空的。",
            cacheKey = FeedCache.FAVORITES
        )

        fun search(host: MainActivity, keyword: String) = FeedListPage(
            host,
            "搜索：" + keyword,
            { p -> HiUrls.page(HiUrls.search(keyword), p) },
            tidFromPid = true,
            emptyHint = "没有搜到「" + keyword + "」相关的帖子。"
        )

        /**
         * 高级搜索结果页：直接吃高级搜索页拼好的第一页 URL，分页沿用 HiUrls.page(url, n)，
         * 其余列表渲染、续翻、去重、错误页全部复用本页逻辑。
         *
         * @param summary 条件摘要，放在标题下方用来说明这次搜的是什么
         * @param firstPageUrl 高级搜索构造出的第一页地址（含 srchfid[] 等全部参数）
         */
        fun advancedSearch(host: MainActivity, summary: String, firstPageUrl: String) = FeedListPage(
            host,
            "高级搜索",
            { p -> HiUrls.page(firstPageUrl, p) },
            tidFromPid = true,
            emptyHint = if (summary.isBlank()) {
                "没有搜到符合条件的帖子。"
            } else {
                "没有搜到符合条件的帖子（" + summary + "）。"
            }
        )
    }
}
