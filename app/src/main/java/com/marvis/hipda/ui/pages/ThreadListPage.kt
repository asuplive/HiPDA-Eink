package com.marvis.hipda.ui.pages

import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import com.marvis.hipda.data.BlockStore
import com.marvis.hipda.data.Prefs
import com.marvis.hipda.model.ThreadItem
import com.marvis.hipda.net.CfChallengeException
import com.marvis.hipda.net.HiApi
import com.marvis.hipda.net.HiUrls
import com.marvis.hipda.net.NotLoggedInException
import com.marvis.hipda.ui.MainActivity
import com.marvis.hipda.ui.Theme
import com.marvis.hipda.ui.Ui
import com.marvis.hipda.ui.dpD
import com.marvis.hipda.util.Async
import com.marvis.hipda.util.ImageLoader
import com.marvis.hipda.util.Prefetch
import com.marvis.hipda.util.ThreadSort

/** 版块帖子列表 */
class ThreadListPage(
    host: MainActivity,
    private val fid: String,
    private val forumName: String,
    private val startPage: Int = 1
) : ScrollPage(host) {

    private var page = 1
    private var lastPage = 1
    private var items: List<ThreadItem> = emptyList()
    private var loading = false
    private var errorText: String? = null
    private var needVerify = false
    private var needLogin = false

    /** 顶部下拉刷新中（与整页 load 分开：刷新时保留屏幕上的旧列表） */
    private var refreshing = false
    /** 列表顶部那一行纯灰阶状态文字：正在刷新… / 已刷新 / 刷新失败，下拉重试 */
    private var pullState: String? = null
    private var statusView: View? = null

    /** 本次浏览里是否临时取消屏蔽折叠（不进设置，退出列表即恢复按规则折叠） */
    private var showFolded = false

    // ────────────────────────────────────────────────────────────────
    // 排序：发表时间 / 回复时间 × 正序 / 倒序
    //
    // 字段交给站点（forumdisplay.php?orderby=dateline|lastpost），站点固定倒序；
    // 正序由客户端把页序倒着走（从最后一页开始 + 页内倒排），详见 ThreadSort。
    // ────────────────────────────────────────────────────────────────
    private var sortField = Prefs.threadListSort
    private var sortAsc = Prefs.threadListAsc

    /**
     * 正序还没落到「最后一页」时置 true。
     * 首次进入 / 切到正序 / 刷新时，手上可能只有站点第 1 页，拿不到总页数就不知道该从哪一页开始，
     * 所以先取一次第 1 页拿到 totalPages，再静默跳到最后一页。
     */
    private var anchorPending = false

    /** 排序条是否启用：设置里控制，默认关闭 */
    private fun sortEnabled(): Boolean = Prefs.threadListSortBar

    /** 实际生效的方向：排序条关闭时不走正序，恒为站点默认的新→旧 */
    private fun ascending(): Boolean = sortEnabled() && sortAsc

    /** 实际生效的站点 orderby：排序条关闭时不带这个参数，交给站点默认顺序 */
    private fun orderParam(): String = if (sortEnabled()) ThreadSort.orderBy(sortField) else ""

    /** 上次和设置页对齐时的开关状态，用于从设置页返回时就地生效 */
    private var sortBarSnapshot = Prefs.threadListSortBar

    private val rowHeight = dpD(66f)

    override val title: String get() = forumName

    init {
        anchorPending = ascending()
        load(startPage)
    }

    private fun load(target: Int, force: Boolean = false, silent: Boolean = false) {
        if (loading) return
        loading = true
        refreshing = false
        pullState = null
        errorText = null
        needVerify = false
        needLogin = false
        if (!silent) {
            clearBody()
            body.addView(loadingView())
        }
        chrome()

        val url = HiUrls.threadList(fid, target, orderParam())
        loadHtml(
            url = url,
            forceRefresh = force,
            onHtml = { html ->
                Async.run(
                    work = { HiApi.threadListFromHtml(html, url) },
                    onSuccess = { result ->
                        loading = false
                        lastPage = result.lastPage.coerceAtLeast(1)
                        page = result.page.coerceAtLeast(1)
                        // 正序：拿到总页数后落到最后一页（最老的帖子所在），静默切过去不闪「载入中」

                        val jump = if (anchorPending && lastPage > 1 && page != lastPage) lastPage else 0
                        anchorPending = false
                        if (jump > 0) {
                            load(jump, silent = true)
                        } else {
                            items = ThreadSort.arrange(result.items, ascending())
                            render()
                        }
                    },
                    onError = { t -> fail(t) }
                )
            },
            onFail = { t -> fail(t) }
        )
    }

    private fun fail(t: Throwable) {
        loading = false
        refreshing = false
        pullState = null
        needVerify = t is CfChallengeException
        needLogin = t is NotLoggedInException
        errorText = when (t) {
            is NotLoggedInException ->
                "该版块需要登录后查看。当前会话未登录或登录已失效，登录后即可正常浏览。"
            is CfChallengeException -> "站点要求 Cloudflare 验证（会返回验证页而不是帖子列表），验证一次即可正常浏览。"
            is java.net.UnknownHostException -> "无法连接站点，请检查网络。"
            is java.net.SocketTimeoutException -> "连接超时，请稍后重试。"
            else -> "载入失败：" + (t.message ?: t.javaClass.simpleName)
        }
        render()
    }

    private fun render() {
        clearBody()
        body.addView(headerBar())
        if (sortEnabled()) body.addView(sortBar())
        addPullStatus()
        val err = errorText
        if (err != null) {
            val btn = when {
            needLogin -> "去登录"
            needVerify -> "去完成验证"
            else -> "重新载入"
            }
            body.addView(noticeView(err, btn) {
                when {
                    needLogin -> host.push(LoginPage(host))
                    needVerify -> host.startCloudflareCheck(HiUrls.threadList(fid, page, orderParam()))
                    else -> load(page)
                }
            })
            chrome()
            return
        }
        if (items.isEmpty()) {
            val tip = if (Prefs.isLoggedIn()) {
            "没有取到帖子。站点全站开启 Cloudflare 校验，会话过期时会返回验证页而不是帖子列表。" +
            "点下面「去完成验证」过一次即可。"
            } else {
            "没有取到帖子。这个版块可能要求登录后才显示，也可能是 Cloudflare 校验拦截。"
            }
        val box = noticeView(tip, if (Prefs.isLoggedIn()) "去完成验证" else "去登录") {
                if (Prefs.isLoggedIn()) host.startCloudflareCheck(HiUrls.threadList(fid, page, orderParam()))
                else host.push(LoginPage(host))
            }
        val reload = Ui.text(host, "重新载入", Theme.smallSize + 1, Theme.ink, bold = true)
            reload.setPadding(dpD(12f), dpD(10f), 0, dpD(2f))
            reload.isClickable = true
            reload.setOnClickListener { load(page) }
            (box.getChildAt(0) as? LinearLayout)?.addView(reload)
            body.addView(box)
            chrome()
            return
        }
        // 屏蔽命中：命中规则的帖子整条折叠不显示，只留一行「已折叠 N 条」的提示，点开恢复
        val visible = ArrayList<ThreadItem>()
        var folded = 0
        for (item in items) {
            // 带上 fid：屏蔽「整个版块」时用 id 比对才稳（版块名在站点上常带后缀）

            val hit = BlockStore.hitThread(item.author, item.authorId, item.title, fid, forumName)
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
        noticeView("这一页的帖子都被屏蔽规则折叠了。", "全部显示") {
                    showFolded = true
                    render()
                }
            )
            chrome()
            return
        }
        for (item in visible) {
            body.addView(threadRow(item))
        }
        val pullHint = if (atFirstScreen()) "　·　已在顶部时下滑刷新" else ""
        val moreAfter = hasMoreForward()
        val pageHint = if (moreAfter) {
            "第 " + logicalScreen() + " / " + lastPage + " 屏　·　继续下滑载入" +
            (if (ascending()) "更晚的帖子" else "更早的帖子") + pullHint
        } else {
            "第 " + logicalScreen() + " / " + lastPage + " 屏　·　" +
            (if (ascending()) "已是最新的一屏" else "已到最后一页") + pullHint
        }
        body.addView(
            Ui.text(
                host,
                pageHint,
                Theme.smallSize - 1,
                Theme.muted,
                gravity = android.view.Gravity.CENTER
            ).apply { setPadding(0, dpD(6f), 0, 0) }
        )
        // 刷新手势（列表最顶部下滑）走独立通道，见 onPullDownRefresh；
        // 这个按钮保留成随时可用的显式入口，不必非得把列表拖回顶部。

        val reload = Ui.text(
            host, "↻ 刷新列表（回到第 1 屏）", Theme.smallSize + 1, Theme.ink,
            bold = true, gravity = android.view.Gravity.CENTER
        )
        reload.setPadding(0, dpD(10f), 0, dpD(4f))
        reload.isClickable = true
        reload.setOnClickListener { refreshList() }
        body.addView(reload)
        chrome()
        prefetchTopThreads()
    }

    /**
     * 列表最上面那一行纯灰阶状态文字。
     * 只在「顶部下拉刷新」期间出现，不占位时不渲染（null 就整行不加）。
     * 用纯文字表达状态，没有转圈、没有下拉回弹、没有动画。
     */
    private fun addPullStatus() {
        val state = pullState
        if (state == null) {
            statusView = null
            return
        }
        val line = Ui.text(
            host, state, Theme.smallSize + 1, Theme.ink,
            bold = true, gravity = android.view.Gravity.CENTER
        )
        line.setPadding(0, dpD(3f), 0, dpD(9f))
        statusView = line
        body.addView(line)
    }

    /**
     * 预取列表前几个帖子的第 1 页 HTML。
     * 用户在列表上停留的这几秒里，帖子正文已经悄悄拉进页面缓存，
     * 点进去时直接命中、不再等一次完整往返 —— 这是「打开帖子」最省的解法。
     */
    private fun prefetchTopThreads() {
        val tops = items.asSequence()
            .filter { it.tid.isNotBlank() }
            .filter { !it.sticky }
            .take(3)
            .map { it.tid }
            .toList()
        if (tops.isEmpty()) return
        Prefetch.submit {
            for (tid in tops) HiApi.prefetchHtml(HiUrls.threadDetail(tid, 1))
        }
    }

    /** 顶部条：板块名 + 发帖入口 */
    private fun headerBar(): View {
        val row = Ui.row(host)
        row.setPadding(dpD(2f), dpD(2f), dpD(2f), dpD(6f))
        val label = Ui.text(host, forumName, Theme.smallSize - 1, Theme.muted)
        Ui.singleLine(label)
        row.addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val post = Ui.text(host, "✎ 发新帖", Theme.smallSize + 1, Theme.ink, bold = true)
        post.setPadding(dpD(8f), dpD(4f), dpD(2f), dpD(4f))
        post.isClickable = true
        post.setOnClickListener {
            if (!Prefs.isLoggedIn()) {
                host.push(LoginPage(host))
            } else {
                host.push(
                    PostEditorPage(host, fid = fid, tid = "", newThread = true) {
                        load(1)
                    }
                )
            }
        }
        row.addView(post)
        return row
    }

    /**
     * 排序条：两个字段按钮 + 一行方向说明。
     *
     * <p>点已选中的按钮就地翻转正逆序，点另一个按钮换字段并回到倒序 —— 与「我的帖子」一致的动手感。
     * 排序字段直接进 URL（站点 orderby），所以翻页翻到哪一页都是按目标字段排好的。</p>
     */
    private fun sortBar(): View {
        val wrap = Ui.column(host)
        wrap.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dpD(6f) }
        val bar = Ui.row(host)
        val label = Ui.text(host, "排序", Theme.smallSize - 1, Theme.muted)
        label.setPadding(dpD(2f), 0, dpD(6f), 0)
        bar.addView(label)
        bar.addView(sortChip("发表时间", ThreadSort.PUBLISH_TIME))
        bar.addView(sortChip("回复时间", ThreadSort.LAST_POST_TIME))
        wrap.addView(bar)

        val message = buildString {
            append(ThreadSort.directionLabel(sortAsc))
            append("　·　按").append(ThreadSort.label(sortField)).append("，站点排序")
            if (sortAsc) append("，从最老的一页开始")
        }
        val note = Ui.text(host, message, Theme.smallSize - 2, Theme.muted)
        note.setPadding(dpD(2f), dpD(4f), 0, 0)
        wrap.addView(note)
        return wrap
    }

    /** 一个排序按钮：选中项反白并带 ↑/↓ 箭头，未选中项只有线框 */
    private fun sortChip(name: String, field: Int): View {
        val on = sortField == field
        val arrow = if (!on) "" else if (sortAsc) " ↑" else " ↓"
        val chip = Ui.text(
            host,
            name + arrow,
            Theme.smallSize - 1,
            if (on) Theme.badgeFg else Theme.body,
            bold = on,
            gravity = android.view.Gravity.CENTER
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

    /**
     * 切换排序：记进 Prefs，然后重新落到「该方向的第一屏」。
     *
     * 倒序的第一屏是站点第 1 页；正序的第一屏是站点最后一页（最老的帖子在那儿），
     * 手上还没有总页数时先取第 1 页，拿到页数后由 [anchorPending] 静默跳到最后一页。
     */
    private fun onSortChip(field: Int) {
        if (loading) return
        if (sortField == field) {
            sortAsc = !sortAsc
        } else {
            sortField = field
            sortAsc = false
        }
        Prefs.threadListSort = sortField
        Prefs.threadListAsc = sortAsc
        invalidatePageCache()
        anchorPending = sortAsc
        load(if (sortAsc && lastPage > 1) lastPage else 1)
    }

    /** 往下滑还有没有内容：倒序往后翻到最后一页为止，正序往前翻到第 1 页为止 */
    private fun hasMoreForward(): Boolean = if (ascending()) page > 1 else page < lastPage

    /** 是否停在该方向的第一屏（顶部下滑刷新只在这一屏生效） */
    private fun atFirstScreen(): Boolean = if (ascending()) page >= lastPage else page <= 1

    /** 屏幕上说的第几屏：正序时站点最后一页就是第 1 屏 */
    private fun logicalScreen(): Int = if (ascending()) lastPage - page + 1 else page

    /** 该方向第一屏对应的站点页号 */
    private fun firstScreenPage(): Int = if (ascending()) lastPage.coerceAtLeast(1) else 1

    private fun threadRow(item: ThreadItem): View {
        val row = Ui.column(host)
        row.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, rowHeight
        ).apply { bottomMargin = dpD(8f) }
        row.background = Ui.card(host, stroke = true, fill = false)
        row.setPadding(dpD(12f), dpD(8f), dpD(12f), dpD(8f))

        val titleRow = Ui.row(host)
        // 头像：仅在「帖子设置 - 显示头像」开启时出现，列表与帖子详情保持一致

        if (Prefs.showAvatar && item.authorId.isNotBlank()) {
            val avatar = ImageView(host)
            avatar.scaleType = ImageView.ScaleType.CENTER_CROP
            val lp = LinearLayout.LayoutParams(dpD(20f), dpD(20f))
            lp.rightMargin = dpD(6f)
            titleRow.addView(avatar, lp)
            val url = HiUrls.avatarUrl(item.authorId)
            if (url.isNotBlank()) {
                ImageLoader.load(url) { bmp -> if (bmp != null) avatar.setImageBitmap(bmp) }
            }
        }
            // 特殊状态：加粗 + [状态] 前缀（置顶 / 精华 / 高亮 / 锁帖），可在帖子设置关掉
        val statusPrefix = if (Prefs.showStatus && item.statuses.isNotEmpty()) {
            item.statuses.joinToString("") { "[" + it + "]" }
        } else {
            ""
        }
        val titleView = Ui.text(
            host,
            statusPrefix + item.title,
            Theme.bodySize + 0.5f,
            if (item.sticky) Theme.ink else Theme.body,
            bold = true
        )
        Ui.singleLine(titleView)
        titleRow.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(titleRow)

        val metaText = buildString {
            append(item.author.ifBlank { "匿名" })
            if (item.replyCount.isNotBlank()) append("  ·  ").append(item.replyCount).append(" 回复")
            if (item.viewCount.isNotBlank()) append("  ·  ").append(item.viewCount).append(" 查看")
            if (item.lastPostTime.isNotBlank()) append("  ·  ").append(item.lastPostTime)
        }
        val meta = Ui.text(host, metaText, Theme.smallSize - 1, Theme.muted)
        Ui.singleLine(meta)
        meta.setPadding(0, dpD(5f), 0, 0)
        row.addView(meta)

        row.isClickable = true
        row.setOnClickListener {
            // 把列表里的作者名 / uid 带进详情页：翻页时用来兜底判定「楼主」

            host.push(ThreadDetailPage(host, item.tid, item.title, "", item.author, item.authorId))
        }
        return row
    }

    override fun hasNextChunk(): Boolean = hasMoreForward()

    /** 顶部的下滑始终可用：第一屏顶部下滑即刷新，后面的屏下滑回上一屏 */
    override fun hasPrevChunk(): Boolean = true

    /** 滑到底：倒序翻到 sitePage+1，正序翻到 sitePage-1（时间上更晚的那一屏） */
    override fun onReachedEnd() {
        if (ascending()) {
            if (page > 1) load(page - 1)
        } else if (page < lastPage) {
            load(page + 1)
        }
    }

    /**
     * 滑到列表开头：回上一屏。
     * 第一屏的顶部下滑由 onPullDownRefresh 接成「刷新列表」，
     * 所以这里不掺刷新逻辑，两者互不干扰。
     */
    override fun onReachedStart() {
        if (ascending()) {
            if (page < lastPage) load(page + 1)
        } else if (page > 1) {
            load(page - 1)
        }
    }

    /**
     * 列表已滚到最顶部、手指继续下滑超过 60dp 时，由 EinkPager / 自带 ScrollView 回调到这里。
*
     * - 第 1 屏：刷新当前板块列表（重拉第一屏即可回到顶部），返回 true 消费手势；
     * - 第 2 屏及以后：返回 false，按原有逻辑继续「回上一屏」，不破坏分页加载；
     * - 正在刷新或正在载入：吞掉手势但不重复发请求（防抖）。
     */
    override fun onPullDownRefresh(distancePx: Int): Boolean {
        if (!atFirstScreen()) return false
        if (refreshing || loading) return true
        // 列表空的 / 正停在错误提示上：走整页重载（会显示「载入中…」）
        if (items.isEmpty() || errorText != null) {
            refreshList()
            return true
        }
        pullRefresh()
        return true
    }

    /**
     * 顶部下拉刷新：重拉当前方向的第一屏。
     * 倒序时是站点第 1 页；正序时是站点最后一页（最老的帖子那一屏）。
     * 屏幕上已有的列表保持不动，顶部插一行灰阶状态文字，刷新成功后回到列表最顶部；
     * 排序 / 过滤（置顶、头像、状态标记等）沿用原有 render() 逻辑，不做任何改动。
     */
    private fun pullRefresh() {
        refreshing = true
        errorText = null
        pullState = "正在刷新…"
        render()
        invalidatePageCache()
        val url = HiUrls.threadList(fid, firstScreenPage(), orderParam())
        loadHtml(
            url = url,
            forceRefresh = true,
            onHtml = { html ->
                Async.run(
                    work = { HiApi.threadListFromHtml(html, url) },
                    onSuccess = { result ->
                        refreshing = false
                        lastPage = result.lastPage.coerceAtLeast(1)
                        page = result.page.coerceAtLeast(1)
                        items = ThreadSort.arrange(result.items, ascending())
                        pullState = if (result.items.isEmpty()) "已刷新（这个版块暂时没有新帖）" else "已刷新"
                        render()
                        scroller.scrollTo(0, 0)
                        chrome()
                        scheduleClearStatus()
                    },
                    onError = { t -> pullRefreshFail(t) }
                )
            },
            onFail = { t -> pullRefreshFail(t) }
        )
    }

    /** 刷新失败：旧列表保留在屏幕上，只在顶部留一行可重试提示 */
    private fun pullRefreshFail(t: Throwable) {
        refreshing = false
        if (items.isEmpty()) {
            fail(t)
            return
        }
        val reason = when (t) {
            is java.net.UnknownHostException -> "（没有网络）"
            is java.net.SocketTimeoutException -> "（连接超时）"
            is CfChallengeException -> "（需要先过 Cloudflare 验证）"
            is NotLoggedInException -> "（登录已失效）"
            else -> ""
        }
        pullState = "刷新失败，下拉重试" + reason
        render()
        chrome()
    }

    /** 「已刷新」只留 1.6 秒：直接移除那一行，无动画、无渐变 */
    private fun scheduleClearStatus() {
        val v = statusView ?: return
        v.postDelayed({
            val state = pullState
                if (state != null && state != "正在刷新…" && v.isAttachedToWindow) {
                pullState = null
                (v.parent as? ViewGroup)?.removeView(v)
                if (statusView === v) statusView = null
                chrome()
            }
        }, 1600L)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // 页面对象还在栈里时不会重建：从设置页改完「排序条」开关返回，这里就地生效
        post { syncSortBar() }
    }

    /**
     * 排序条开关和快照不一致时按新规则重载第一屏：
     * 打开 → 按记住的字段与方向排；关掉 → 回站点默认顺序（最新回复在前）。
     */
    private fun syncSortBar() {
        if (host.isFinishing || host.isDestroyed) return
        if (Prefs.threadListSortBar == sortBarSnapshot) return
        if (loading) return
        sortBarSnapshot = Prefs.threadListSortBar
        invalidatePageCache()
        anchorPending = ascending()
        load(firstScreenPage())
    }

    override fun refresh() = refreshList()

    private fun refreshList() {
        if (loading) return
        invalidatePageCache()
        // 正序的第一屏是「站点最后一页」，页数会随新帖变化，所以先取第 1 页拿最新页数，
        // 再由 anchorPending 静默跳到那一页，避免停在已过期的旧尾页上。

        if (ascending()) anchorPending = true
        load(1, force = true)
    }
}
