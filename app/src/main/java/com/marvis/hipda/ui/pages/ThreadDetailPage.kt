package com.marvis.hipda.ui.pages

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.content.Context
import android.text.InputType
import android.text.Spannable
import android.text.SpannableString
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.marvis.hipda.data.BlockStore
import com.marvis.hipda.data.OfflineStore
import com.marvis.hipda.data.Prefs
import com.marvis.hipda.data.ReadPosStore
import com.marvis.hipda.model.Block
import com.marvis.hipda.model.PostItem
import com.marvis.hipda.model.PostPage
import com.marvis.hipda.net.CfChallengeException
import com.marvis.hipda.net.HiApi
import com.marvis.hipda.net.HiUrls
import com.marvis.hipda.ui.MainActivity
import com.marvis.hipda.ui.Theme
import com.marvis.hipda.ui.Ui
import com.marvis.hipda.ui.dpD
import com.marvis.hipda.util.Async
import com.marvis.hipda.util.AttachmentDownload
import com.marvis.hipda.util.AttachmentFile
import com.marvis.hipda.util.ImageLoader
import com.marvis.hipda.util.TextHit
import com.marvis.hipda.util.ThreadExporter
import com.marvis.hipda.util.ToolRow

/** 帖子正文 */
class ThreadDetailPage(
    host: MainActivity,
    private val tid: String,
    private val fallbackTitle: String,
    /** 从提醒进来时要定位的楼层 pid；空串表示普通打开 */
    private val focusPid: String = "",
    /** 跳转来源（列表 / 收藏 / 我的回复等）已知的楼主名与 uid：翻页兜底判定「楼主」用 */
    listAuthor: String = "",
    listUid: String = ""
) : ScrollPage(host) {

    private var page = 1
    private var lastPage = 1
    private var data: PostPage? = null
    /** 本帖这一页的正文来自离线包时的写入时间；0 表示不是离线内容 */
    private var offlineAt = 0L
    private var loading = false
    private var errorText: String? = null
    private var needVerify = false
    /** 分批渲染代次：重新载入后旧批次不能再往 body 加视图 */
    private var renderToken = 0
    /** 收藏请求在飞：连点长按菜单不重复发第二次，避免收藏/取消收藏互相打架 */
    private var favBusy = false
    /** 这次载入是「顶部下拉要最新」：联网失败时退回原有正文，别把手里能看的内容刷没 */
    private var pullRefreshing = false
    /** 下拉刷新失败的一句话提示，成功则清空 */
    private var pullFailTip = ""
    /** 已渲染的工具行视图（只看 / 搜索 / 跳转 / 导出 / 屏蔽） */
    private var toolRowView: View? = null
    /** 建工具行时的开关快照：从设置页改完返回，配置对不上就就地重建这一行 */
    private var toolRowFlags: Map<String, Boolean> = emptyMap()

    // ── 只看某人 / 页内搜索 / 楼层跳转 / 整帖导出 ──────────────────
    // 全部是「本地视图状态」，不写盘、不改站点数据：退出帖子即失效，下次进来是干净的阅读态。

    /** 只看某人：uid 优先，没有 uid 的老帖子退回按作者名比对；两者都空表示不筛选 */
    private var onlyUid = ""
    private var onlyName = ""
    /** 屏蔽规则命中的楼层是否折叠（false = 用户点了「显示全部」，只影响本次阅读） */
    private var hideBlocked = true
    /** 页内搜索词：非空时正文里高亮并统计命中 */
    private var searchWord = ""
    /** 待跳转的楼层号：跨页跳转时先载入估算页，渲染完成后逐页校正 */
    private var pendingFloor = 0
    private var floorHops = 0
    /** 待滚动的楼层 pid：目标楼还在分批渲染时先记着，渲染到位再滚 */
    private var pendingScrollPid = ""
    /** 导出进行中的对话框（用于把「第 N / M 页」写进提示文案） */
    private var exportDlg: android.app.AlertDialog? = null

    /**
     * 本帖楼主身份：先取跳转来源带过来的（列表 / 收藏里的作者名与 id），
     * 首页解析成功后以 1 楼为准覆盖，翻到第 2 页及以后回传给解析器，
     * 保证楼主自己在后面的回帖也带「楼主」标签。只在取到非空值时更新，刷新/重载不会丢。
     */
    private var opAuthor: String = listAuthor
    private var opUid: String = listUid

    /** 待定位的楼层：载入到含该楼的那一页后清空，后续翻页不再跳 */
    private var pendingFocus = focusPid
    private var focusView: View? = null
    private var focusScrolled = false
    /** 站点也没给出含该楼的那页时，退回普通第一页，只退一次 */
    private var focusMissed = false

    /**
     * 上次读到的位置（「记录浏览的楼层」开着、且不是从提醒点进来时才有值）。
     * 只作两用：给 pendingFocus 提供目标楼层、以及判断能不能直接读本地缓存那一页。
     */
    private val resumePos: ReadPosStore.Pos? =
        if (focusPid.isBlank() && Prefs.rememberFloor) ReadPosStore.get(tid) else null

    /** 本次要定位的楼层 pid：提醒定位与「上次读到这」共用同一套定位流程 */
    private var targetPid: String = focusPid.ifBlank { resumePos?.pid.orEmpty() }

    /** 楼层卡片与 pid 的对照表，用来算「现在屏幕最上面是哪一楼」 */
    private val floorViews = ArrayList<Pair<String, View>>()
    /** 正在定位（目标楼层还没滚到屏首）：期间不记录位置，免得把第一屏当成上次读到的位置 */
    private var locating = false
    /** 已在排队等落盘的位置 */
    private var posPid = ""
    private var posPage = 0
    private val posSave = Runnable {
        if (Prefs.rememberFloor && posPid.isNotBlank()) {
            ReadPosStore.save(tid, posPid, posPage)
        }
    }

    /** 顶栏标题：显示帖子标题，字数超出时顶栏自己收成「…」，点一下可下拉展开全文 */
    override val title: String
        get() = data?.title?.takeIf { it.isNotBlank() } ?: fallbackTitle

    /** 顶栏下拉展开用的完整标题：与顶栏一致，点标题时整段铺开、不截断 */
    override val expandTitle: String
        get() = title

    init {
        // 从提醒点进来优先认提醒里的楼；普通打开则按「记录浏览的楼层」回到上次读到的那一楼
        if (focusPid.isBlank() && resumePos != null) {
            pendingFocus = resumePos.pid
            locating = true
        }
        load(1)
    }

    private fun load(target: Int, force: Boolean = false) {
        if (loading) return
        // 离线包优先：出门前缓存过的帖子先拿本地正文秒开，断网也照样能看。
        // 下拉刷新（force）才联网取最新内容，避免每次点开都白等一次请求。
        if (!force) {
            // 只从提醒定位时不看离线包（提醒里的楼可能不在本地缓存里）；
            // 按「上次读到这」恢复时，只要缓存那一页里正好有这层楼，就直接用本地内容秒开并定位。
            val cached = when {
                pendingFocus.isBlank() -> OfflineStore.loadPage(tid, target)
                resumePos != null -> OfflineStore.loadPage(tid, resumePos.page)
                    ?.takeIf { c -> c.posts.any { it.postId == targetPid } }
                else -> null
            }
            if (cached != null && cached.posts.isNotEmpty()) {
                loading = false
                errorText = null
                needVerify = false
                renderToken++
                data = cached
                page = cached.page.coerceAtLeast(1)
                lastPage = cached.lastPage.coerceAtLeast(1)
                if (cached.opUid.isNotBlank()) opUid = cached.opUid
                if (cached.opAuthor.isNotBlank()) opAuthor = cached.opAuthor
                offlineAt = OfflineStore.pageAt(tid, cached.page)
                pullFailTip = ""
                // 本地这一页已经含着要定位的楼，后续刷新不必再走站点「定位」地址
                if (resumePos != null && cached.posts.any { it.postId == targetPid }) pendingFocus = ""
                focusView = null
                focusScrolled = false
                render()
                return
            }
        }
        offlineAt = 0L
        loading = true
        errorText = null
        needVerify = false
        // 新一次载入：作废上一轮还在排队的分批渲染
        renderToken++
        clearBody()
        body.addView(loadingView())
        chrome()

        // 有 pid 时走「定位」地址：站点直接返回含该楼的那一页，省去自己算页码
        val jump = pendingFocus.isNotBlank()
        val url = if (jump) HiUrls.findPost(pendingFocus, tid) else HiUrls.threadDetail(tid, target)
        loadHtml(
            url = url,
            forceRefresh = force,
            onHtml = { html ->
                Async.run(
                    work = { HiApi.threadDetailFromHtml(html, url, tid, opAuthor, opUid) },
                    onSuccess = { result ->
                        loading = false
                        pullRefreshing = false
                        pullFailTip = ""
                        data = result
                        // 记住楼主身份：本页若含 1 楼就以它为准，否则保留已有值，供后续翻页继续打「楼主」标签
                        if (result.opUid.isNotBlank()) opUid = result.opUid
                        if (result.opAuthor.isNotBlank()) opAuthor = result.opAuthor
                        page = result.page.coerceAtLeast(1)
                        lastPage = result.lastPage.coerceAtLeast(1)
                        // 联网读到的正文是否顺手落盘，由设置里「浏览过的帖子自动缓存」决定（默认关）：
                        // 开着时点开过的帖子越用越全，下次断网进来照样能看；关着就只认手动离线包
                        if (Prefs.cacheVisitedThreads) {
                            Async.run(work = { OfflineStore.savePage(result) }, onSuccess = {}, onError = {})
                        }
                        if (jump) {
                            val hit = result.posts.any { it.postId == pendingFocus }
                            if (hit) pendingFocus = ""
                        }
                        focusView = null
                        focusScrolled = false
                        render()
                        // 定位失败（站点没返回含该楼的页）：退回普通打开，别把用户留在半截页面
                        if (jump && pendingFocus.isNotBlank() && !focusMissed) {
                            focusMissed = true
                            pendingFocus = ""
                            load(1, force = true)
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
        // 下拉刷新没连上：手里已有正文（离线包或上一次在线内容）就别清屏，
        // 顶部加一行说明即可，断网时照样能接着读
        if (pullRefreshing && data != null) {
            pullRefreshing = false
            pullFailTip = when (t) {
                is CfChallengeException -> "站点要求 Cloudflare 验证，暂时还是旧内容"
                is java.net.UnknownHostException -> "无网络，暂时还是旧内容"
                is java.net.SocketTimeoutException -> "连接超时，暂时还是旧内容"
                else -> "取最新失败，暂时还是旧内容"
            }
            offlineAt = OfflineStore.pageAt(tid, page)
            clearBody()
            render()
            chrome()
            return
        }
        // 整页载入失败：楼层跳转的估算状态一并作废，否则下次成功载入会拿旧目标乱跳
        pendingFloor = 0
        floorHops = 0
        needVerify = t is CfChallengeException
        errorText = when (t) {
            is CfChallengeException -> "站点要求 Cloudflare 验证，验证一次即可正常浏览。"
            is java.net.UnknownHostException -> "无法连接站点，请检查网络。"
            is java.net.SocketTimeoutException -> "连接超时，请稍后重试。"
            else -> "载入失败：" + (t.message ?: t.javaClass.simpleName)
        }
        clearBody()
        body.addView(
            noticeView(errorText!!, if (needVerify) "去完成验证" else "重新载入") {
                if (needVerify) host.startCloudflareCheck(HiUrls.threadDetail(tid, page)) else load(page)
            }
        )
        chrome()
    }

    private fun render() {
        clearBody()
        // 每次重建视图都要重新排队定位：楼层卡片是新建的，旧的 view 引用全部作废
        floorViews.clear()
        pendingScrollPid = ""
        locating = targetPid.isNotBlank()
        val current = data ?: return
        if (current.posts.isEmpty()) {
            body.addView(
                noticeView(
                    "没有取到帖子内容：可能需要登录，或该帖已被限制。",
                    if (Prefs.isLoggedIn()) "重新载入" else "去登录"
                ) {
                    if (Prefs.isLoggedIn()) load(page) else host.push(LoginPage(host))
                }
            )
            chrome()
            return
        }
        // 首屏先上两楼，其余分批补：一页 20 楼时一次性建出所有卡片要几十到上百毫秒，
        // 期间屏幕是空白的。先渲染 2 楼能立刻看到内容，剩余按 3 楼一批补齐。
        val token = ++renderToken
        // 工具行固定在最上方：只看 / 搜索 / 跳转 / 导出 / 屏蔽。
        // 墨水屏没有动效，入口必须一进页面就看得到，所以不放长按菜单里当唯一入口。
        body.addView(toolBar())
        // 正文来自离线包：明确标一行，避免用户以为看到的是最新回帖
        if (offlineAt > 0L) {
            body.addView(
                Ui.text(
                    host,
                    "离线缓存 · " + OfflineStore.timeText(offlineAt) + "　·　下拉刷新可联网取最新",
                    Theme.smallSize,
                    Theme.muted
                ).apply { setPadding(0, 0, 0, dpD(8f)) }
            )
        }
        if (pullFailTip.isNotBlank()) {
            body.addView(
                Ui.text(host, pullFailTip, Theme.smallSize, Theme.muted)
                    .apply { setPadding(0, 0, 0, dpD(8f)) }
            )
        }
        // 定位提示：从提醒进来是「提醒里的那一楼」，从浏览记录恢复是「上次读到的那一楼」
        val hitPost = if (targetPid.isNotBlank()) current.posts.firstOrNull { it.postId == targetPid } else null
        if (hitPost != null) {
            val tip = if (focusPid.isNotBlank()) {
                "已定位到提醒里的那一楼"
            } else {
                "已回到上次读到的地方 · 第 " + hitPost.floor + " 楼　·　往下接着看"
            }
            body.addView(
                Ui.text(host, tip, Theme.smallSize, Theme.muted)
                    .apply { setPadding(0, 0, 0, dpD(8f)) }
            )
        }
        // 筛选/搜索/折叠统计条：有筛选就常驻一行，点一下能就地取消条件
        val ft = filterTip()
        if (ft.isNotBlank()) {
            val tv = Ui.text(host, ft, Theme.smallSize, Theme.ink, bold = true)
            tv.setPadding(dpD(10f), dpD(7f), dpD(10f), dpD(7f))
            tv.background = Ui.card(host, stroke = true, fill = false)
            tv.isClickable = true
            tv.setOnClickListener { filterActions() }
            body.addView(
                tv,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dpD(8f) }
            )
        }
        // 定位到的那一楼即使被折叠也要显示出来，否则「回到上次位置」会静默失效
        val shown = current.posts.filter {
            passFilter(it) || (targetPid.isNotBlank() && it.postId == targetPid)
        }
        if (shown.isEmpty()) {
            // 有筛选条件的页常常整页都是「非楼主」或「已屏蔽」：此时最有用的是接着翻，
            // 而不是让用户手动点翻页键；没有筛选条件才是异常，给「显示全部」兜底
            val canSkip = page < lastPage && (onlyActive() || (hideBlocked && BlockStore.total() > 0))
            if (canSkip) {
                body.addView(
                    noticeView("这一页没有符合筛选的楼层（第 " + page + " / " + lastPage + " 页）。", "看下一页") {
                        load(page + 1)
                    }
                )
            } else {
                body.addView(
                    noticeView("这一页的楼层都被筛选或屏蔽规则藏起来了。", "显示全部") { showAllFloors() }
                )
            }
            chrome()
            return
        }
        for (post in shown.take(2)) {
            body.addView(postView(post))
        }
        chrome()
        maybeFocusScroll()
        appendRest(token, shown.drop(2), 0)
    }

    /** 定位楼层渲染出来后滚到屏首；只在首次生效，之后用户自己翻页 */
    private fun maybeFocusScroll() {
        if (focusScrolled) return
        val v = focusView ?: return
        focusScrolled = true
        // 目标楼已经就位，从这里开始「读到哪」才是有效位置
        locating = false
        scrollToView(v)
    }

    /**
     * 记下「现在屏幕最上面是哪一楼」。
     * 翻屏时会被连续调用，所以只更新待落盘的值并延迟写一次，不每次都写盘。
     */
    private fun touchReadPos() {
        if (!Prefs.rememberFloor) return
        // 还在定位途中：此刻屏首是第一楼，记下去会把上次的位置冲掉
        if (locating) return
        if (data == null) return
        val pid = topVisiblePid() ?: return
        if (pid == posPid && page == posPage) return
        posPid = pid
        posPage = page
        body.removeCallbacks(posSave)
        body.postDelayed(posSave, 400L)
    }

    /** 屏首那一楼：在所有已渲染的楼层卡片里，取相对 body 顶部不超过当前滚动位置的最后一楼 */
    private fun topVisiblePid(): String? {
        if (floorViews.isEmpty()) return null
        val limit = scroller.scrollY + dpD(4f)
        var pid: String? = null
        for ((p, v) in floorViews) {
            if (v.top <= limit) pid = p else break
        }
        return pid ?: floorViews.first().first
    }

    override fun onScrolled(y: Int, oldY: Int) {
        touchReadPos()
    }

    /** 离开帖子页：还没落盘的位置立即写掉，翻完就退也不会丢 */
    override fun onLeave() {
        body.removeCallbacks(posSave)
        posSave.run()
    }

    /** 分批补齐剩余楼层；代次变化（重新载入 / 离开本页）后自动停止 */
    private fun appendRest(token: Int, rest: List<PostItem>, from: Int) {
        if (token != renderToken) return
        if (from >= rest.size) {
            appendFooter()
            return
        }
        val end = (from + 3).coerceAtMost(rest.size)
        for (i in from until end) body.addView(postView(rest[i]))
        chrome()
        maybeFocusScroll()
        flushPendingScroll()
        if (end >= rest.size) appendFooter() else body.postDelayed({ appendRest(token, rest, end) }, 16L)
    }

    /** 楼层末尾：回帖按钮 + 页码 */
    private fun appendFooter() {
        val replyTip = if (page >= lastPage) "回复本帖" else "回复本帖（会跳到最后一页）"
        val replyBtn = Ui.text(host, replyTip, Theme.bodySize, Theme.paper, bold = true, gravity = Gravity.CENTER)
        replyBtn.setPadding(0, dpD(12f), 0, dpD(12f))
        replyBtn.background = Ui.solid(host, Theme.ink, 4f)
        replyBtn.isClickable = true
        replyBtn.setOnClickListener { startReply() }
        val btnLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        btnLp.topMargin = dpD(10f)
        body.addView(replyBtn, btnLp)

        body.addView(
            Ui.text(
                host,
                "第 " + page + " / " + lastPage + " 页" + (if (page < lastPage) "　·　继续下翻载入下一页" else ""),
                Theme.smallSize - 1,
                Theme.muted,
                gravity = Gravity.CENTER
            ).apply { setPadding(0, dpD(6f), 0, dpD(2f)) }
        )
        chrome()
        // 一页渲染完再登记阅读位置：布局完成才知道每层卡片的实际高度；
        // 顺带兜住「目标楼不在本页」的情况（楼层被删或站点没返回），别再一直等定位
        body.post {
            locating = false
            // 定位只做一次：这一页已把用户送到位置，之后下拉刷新、翻页都不再往回跳
            targetPid = ""
            touchReadPos()
            // 分批渲染可能还没轮到目标楼，这里补滚一次
            flushPendingScroll()
            // 楼层号跳转可能估值不准：楼层都铺好了再按真实楼层区间校正（必要时前后翻一页）
            locatePendingFloor()
        }
    }

    /** 打开回帖编辑器（菜单页的「回帖」也走这里） */
    fun startReply(post: PostItem? = null) {
        if (!Prefs.isLoggedIn()) {
            host.push(LoginPage(host))
            return
        }
        val subject = data?.title?.takeIf { it.isNotBlank() } ?: fallbackTitle
        // 针对某楼回复时，正文框首行标出楼号与作者，格式对齐站点里常见的
        // 「回复 第 1 楼（ roc.wang ）」——括号内两侧留空格、行尾不跟冒号
        val prefill = if (post == null) "" else (
            "回复 第 " + post.floor + " 楼" +
                (if (post.author.isNotBlank()) "（ " + post.author + " ）" else "") + "\n"
            )
        host.push(
            PostEditorPage(
                host = host,
                fid = "",
                tid = tid,
                newThread = false,
                replySubject = subject,
                initialMessage = prefill,
                onPosted = {
                    host.pop()
                    load(lastPage, force = true)
                }
            )
        )
    }

    /**
     * 长按楼层的菜单：收藏本帖（仅首楼）/ 编辑 / 报告 / 回复 / 引用。
     * 顺序与站点楼层里的功能按钮一致；第 1 楼（楼主）额外多一项「收藏本帖」——收藏是针对整帖的动作。
     * 「编辑」只在站点给这一层输出了编辑入口时出现（本人帖子或本人有管理编辑权），
     * 别人的楼层没有入口，菜单保持原样。
     */
    private fun showPostMenu(post: PostItem) {
        val first = post.floor == 1 || post.op
        val items = ArrayList<String>()
        if (first) items.add("收藏本帖")
        if (post.canEdit) items.add("编辑")
        items.add("只看此人")
        if (post.uid.isNotBlank()) items.add("屏蔽此人")
        items.add("报告")
        items.add("回复")
        items.add("引用")
        android.app.AlertDialog.Builder(host)
            .setTitle("第 " + post.floor + " 楼")
            .setItems(items.toTypedArray()) { _, which ->
                when (items[which]) {
                    "收藏本帖" -> toggleFavorite()
                    "编辑" -> startEdit(post)
                    "只看此人" -> onlyThis(post)
                    "屏蔽此人" -> {
                        BlockStore.addUser(post.author, post.uid)
                        hideBlocked = true
                        render()
                        quickTip("已屏蔽 " + post.author.ifBlank { "该用户" } + "。可在「屏蔽」里随时取消。")
                    }
                    "报告" -> openReport(post)
                    "回复" -> startReply(post)
                    else -> startQuote(post)
                }
            }
            .show()
    }

    /**
     * 编辑楼层。
     *
     * 只有站点在这一层输出了 <a href="post.php?action=edit&fid=..&tid=..&pid=.."> 才会进到这，
     * 所以地址直接用站点给的真实地址（fid 也从里面来，不用自己拼），只补 pid 供表单定位。
     * 提交成功后回到本页并强制联网刷新当前页，被改的那层正文立刻更新，不需要重新进帖。
     */
    private fun startEdit(post: PostItem) {
        if (!Prefs.isLoggedIn()) {
            host.push(LoginPage(host))
            return
        }
        if (post.editUrl.isBlank() || post.pid.isBlank()) {
            android.app.AlertDialog.Builder(host)
                .setTitle("编辑")
                .setMessage("这一层没拿到站点的编辑入口，请下拉刷新帖子后再试。")
                .setPositiveButton("好", null)
                .show()
            return
        }
        host.push(
            PostEditorPage(
                host = host,
                fid = "",
                tid = tid,
                newThread = false,
                formUrlOverride = post.editUrl,
                editPid = post.pid,
                onPosted = {
                    host.pop()
                    load(page, force = true)
                }
            )
        )
    }

    /**
     * 收藏本帖 / 取消收藏：先读一次收藏表单页判断是否已在收藏里，
     * 已收藏时不直接反着操作，而是明确问一句「要取消吗」，避免误点把老收藏删掉。
     */
    private fun toggleFavorite() {
        if (!Prefs.isLoggedIn()) {
            host.push(LoginPage(host))
            return
        }
        if (favBusy) return
        favBusy = true
        Async.run(
            work = { HiApi.favoriteSpec(tid) },
            onSuccess = { spec ->
                if (spec.favorited) {
                    favBusy = false
                    android.app.AlertDialog.Builder(host)
                        .setTitle("本帖已在收藏里")
                        .setMessage("要取消收藏吗？")
                        .setPositiveButton("取消收藏") { _, _ -> applyFavorite(spec, true) }
                        .setNegativeButton("保留", null)
                        .show()
                } else {
                    applyFavorite(spec, false)
                }
            },
            onError = { t ->
                favBusy = false
                favoriteTip("操作失败：" + (t.message ?: "网络异常"))
            }
        )
    }

    private fun applyFavorite(spec: HiApi.FavSpec, cancel: Boolean) {
        Async.run(
            work = { if (cancel) HiApi.removeFavorite(spec, tid) else HiApi.addFavorite(spec, tid) },
            onSuccess = { r ->
                favBusy = false
                favoriteTip(r.message)
            },
            onError = { t ->
                favBusy = false
                favoriteTip("操作失败：" + (t.message ?: "网络异常"))
            }
        )
    }

    /** 收藏结果用应用内对话框提示，不弹系统 Toast（与全站风格一致，E-Ink 下也不闪） */
    private fun favoriteTip(text: String) {
        if (host.isFinishing) return
        android.app.AlertDialog.Builder(host)
            .setTitle("收藏")
            .setMessage(text.ifBlank { "已完成" })
            .setPositiveButton("好", null)
            .show()
    }

    /** 报告：站点自带的举报表单页（misc.php?action=report），在网页里选理由并提交 */
    private fun openReport(post: PostItem) {
        if (!Prefs.isLoggedIn()) {
            host.push(LoginPage(host))
            return
        }
        host.push(
            ReportPage(
                host = host,
                fid = data?.fid.orEmpty(),
                tid = tid,
                floor = post.floor,
                pid = post.postId,
                author = post.author
            )
        )
    }

    /**
     * 引用：本地拼好 [quote] 块（楼层编号 + 原文）直接塞进回复框。
     * 不再依赖站点 repquote 参数预填（实测取不到，站内被 Cloudflare 拦下时会拿空表单）。
     */
    private fun startQuote(post: PostItem) {
        if (!Prefs.isLoggedIn()) {
            host.push(LoginPage(host))
            return
        }
        val subject = data?.title?.takeIf { it.isNotBlank() } ?: fallbackTitle
        host.push(
            PostEditorPage(
                host = host,
                fid = data?.fid.orEmpty(),
                tid = tid,
                newThread = false,
                replySubject = subject,
                initialMessage = quoteText(post),
                onPosted = {
                    host.pop()
                    load(lastPage, force = true)
                }
            )
        )
    }

    /** 楼层原文（纯文本拼装）：图片位置留一行 [图片] 提示，避免引用块里出现破图标签 */
    private fun postText(post: PostItem): String {
        val sb = StringBuilder()
        for (b in post.blocks) {
            when (b) {
                is Block.Text -> sb.append(b.text.trim()).append("\n")
                is Block.Quote -> sb.append("[quote]").append(b.text.trim()).append("[/quote]\n")
                is Block.Link -> sb.append(b.text.trim()).append("\n")
                is Block.Image -> sb.append("[图片]")
                // 引用/复制时附件至少留个文件名，不能被静默丢掉
                is Block.Attachment -> sb.append("[附件] ").append(b.name.trim()).append("\n")
            }
        }
        return sb.toString().trim()
    }

    /**
     * 引用块对齐论坛网页版：原帖由 xxx 于 时间 发表 [指向该楼的链接，显示为「第 N 楼」]，
     * 下面接原文。楼层编号与内容都落在回复框里，可再编辑。
     */
    private fun quoteText(post: PostItem): String {
        val link = HiUrls.baseUrl + "viewthread.php?tid=" + tid + "&pid=" + post.postId + "#pid" + post.postId
        val who = post.author.ifBlank { "匿名" }
        val whenText = post.time.trim()
        val head = "原帖由 " + who + (if (whenText.isNotBlank()) " 于 " + whenText else "") +
            " 发表 [url=" + link + "]第 " + post.floor + " 楼[/url]"
        return "[quote]" + head + "\n" + postText(post) + "\n[/quote]\n\n"
    }

    // ── 只看某人 / 页内搜索 / 楼层跳转 / 整帖导出 / 屏蔽折叠 ─────────────

    /**
     * 顶部工具行：只看 / 搜索 / 跳转 / 导出 / 屏蔽 五个入口平铺，等分宽度，墨水屏上一眼能点到。
     * 哪个按钮显示由设置页的五个独立开关决定（默认只开前三个），全关时整行不占地方。
     */
    private fun toolBar(): View {
        val row = Ui.row(host)
        val flags = Prefs.toolFlags()
        val keys = ToolRow.visibleKeys(flags)
        toolRowView = row
        toolRowFlags = flags
        if (keys.isEmpty()) {
            row.setPadding(0, 0, 0, 0)
            row.visibility = View.GONE
            return row
        }
        row.setPadding(0, 0, 0, dpD(8f))
        val only = onlyActive()
        keys.forEachIndexed { index, key ->
            val last = index == keys.size - 1
            when (key) {
                ToolRow.ONLY -> row.addView(
                    toolBtn(if (only) "取消只看" else "只看楼主", last) {
                        if (only) clearOnly() else onlyOp()
                    }
                )
                ToolRow.SEARCH -> row.addView(
                    toolBtn(if (searchWord.isBlank()) "搜索" else "搜索·" + hitTotal(), last) { askSearch() }
                )
                ToolRow.JUMP -> row.addView(toolBtn("跳转", last) { askJump() })
                ToolRow.EXPORT -> row.addView(toolBtn("导出", last) { askExport() })
                ToolRow.BLOCK -> row.addView(toolBtn("屏蔽", last) { host.push(BlockRulesPage(host)) })
            }
        }
        return row
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // 页面对象还在栈里时不会重建：从设置页改完工具按钮开关返回，这里就地把这一行换掉
        post { syncToolRow() }
    }

    /** 开关快照和当前视图不一致时重建工具行，其余内容与滚动位置原样不动 */
    private fun syncToolRow() {
        if (host.isFinishing || host.isDestroyed) return
        val old = toolRowView ?: return
        if (Prefs.toolFlags() == toolRowFlags) return
        val parent = old.parent as? ViewGroup ?: return
        val index = parent.indexOfChild(old)
        if (index < 0) return
        val params = old.layoutParams
        val fresh = toolBar()
        parent.removeView(old)
        if (params != null) parent.addView(fresh, index, params) else parent.addView(fresh, index)
    }

    /** 工具按钮；last 为整行最后一个时不带右边距，避免隐藏按钮后右侧留白 */
    private fun toolBtn(label: String, last: Boolean = false, action: () -> Unit): View {
        val tv = Ui.text(host, label, Theme.smallSize, Theme.ink, bold = true, gravity = Gravity.CENTER)
        tv.setPadding(dpD(2f), dpD(9f), dpD(2f), dpD(9f))
        tv.background = Ui.card(host, stroke = true, fill = false)
        Ui.singleLine(tv)
        tv.isClickable = true
        tv.setOnClickListener { action() }
        tv.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            .apply { if (!last) rightMargin = dpD(5f) }
        return tv
    }

    private fun quickTip(msg: String) {
        if (host.isFinishing) return
        android.app.AlertDialog.Builder(host).setMessage(msg).setPositiveButton("好", null).show()
    }

    // 只看某人

    private fun onlyActive(): Boolean = onlyUid.isNotBlank() || onlyName.isNotBlank()

    private fun isOnlyTarget(post: PostItem): Boolean {
        if (onlyUid.isNotBlank() && post.uid.isNotBlank() && post.uid == onlyUid) return true
        if (onlyName.isNotBlank() && post.author.trim().equals(onlyName.trim(), ignoreCase = true)) return true
        return false
    }

    /** 楼主身份：优先用解析出的 opAuthor/opUid，缺失时退回 1 楼作者，再退回列表带进来的作者 */
    private fun onlyOp() {
        var uid = data?.opUid.orEmpty().ifBlank { opUid }
        var name = data?.opAuthor.orEmpty().ifBlank { opAuthor }
        if (uid.isBlank() && name.isBlank()) {
            val first = data?.posts?.firstOrNull { it.floor == 1 } ?: data?.posts?.firstOrNull { it.op }
            if (first != null) {
                uid = first.uid
                name = first.author
            }
        }
        if (uid.isBlank() && name.isBlank()) {
            quickTip("没认出楼主是谁。先下拉刷新一次再试，或长按某一楼选「只看此人」。")
            return
        }
        onlyUid = uid
        onlyName = name
        render()
    }

    /** 长按某楼 →「只看此人」：直接按这一楼的作者过滤，不依赖楼主识别 */
    private fun onlyThis(post: PostItem) {
        if (post.uid.isBlank() && post.author.isBlank()) {
            quickTip("这一楼没有作者信息，没法只看此人。")
            return
        }
        onlyUid = post.uid
        onlyName = post.author
        render()
    }

    private fun clearOnly() {
        onlyUid = ""
        onlyName = ""
        render()
    }

    private fun showAllFloors() {
        onlyUid = ""
        onlyName = ""
        hideBlocked = false
        render()
    }

    // 屏蔽折叠

    private fun passFilter(post: PostItem): Boolean {
        if (onlyActive() && !isOnlyTarget(post)) return false
        if (!hideBlocked) return true
        return BlockStore.hitPost(post.author, post.uid, postText(post)) == null
    }

    private fun hiddenCount(): Int {
        val posts = data?.posts.orEmpty()
        return posts.count { !passFilter(it) && !(targetPid.isNotBlank() && it.postId == targetPid) }
    }

    /** 筛选条文案：只有真的存在筛选条件才返回非空 */
    private fun filterTip(): String {
        val tips = ArrayList<String>()
        if (onlyActive()) {
            val who = if (onlyName.isNotBlank()) onlyName else "UID " + onlyUid
            tips.add("只看 " + who)
        }
        if (searchWord.isNotBlank()) {
            tips.add("本页搜索「" + searchWord + "」命中 " + hitTotal() + " 处 / " + hitPosts() + " 楼")
        }
        val hidden = hiddenCount()
        if (hidden > 0) tips.add("已折叠 " + hidden + " 楼")
        if (tips.isEmpty()) return ""
        return tips.joinToString("　·　") + "　·　点此调整"
    }

    /** 筛选条点击：把当前条件下能做的动作列出来，选一个立刻生效 */
    private fun filterActions() {
        val labels = ArrayList<String>()
        val runs = ArrayList<() -> Unit>()
        if (onlyActive()) {
            labels.add("取消只看（显示全部作者）")
            runs.add { clearOnly() }
        }
        if (searchWord.isNotBlank()) {
            if (hitPosts() > 0) {
                labels.add("跳到下一个命中（共 " + hitPosts() + " 楼）")
                runs.add { jumpNextHit() }
            }
            labels.add("清空搜索高亮")
            runs.add { searchWord = ""; hitAtPid = ""; render() }
        }
        if (hiddenCount() > 0 && hideBlocked) {
            labels.add("这次先显示被屏蔽的楼层")
            runs.add { hideBlocked = false; render() }
        }
        labels.add("管理屏蔽规则（用户 / 关键词 / 版块）")
        runs.add { host.push(BlockRulesPage(host)) }
        labels.add("显示全部楼层")
        runs.add { showAllFloors() }
        android.app.AlertDialog.Builder(host)
            .setTitle("当前筛选")
            .setItems(labels.toTypedArray()) { _, which -> runs[which].invoke() }
            .show()
    }

    // 页内搜索

    private fun countIn(text: String): Int = TextHit.count(text, searchWord)

    /** 上一次跳到的命中楼层：空串表示还没跳过，下次从第一个命中开始 */
    private var hitAtPid: String = ""

    private fun hitTotal(): Int {
        if (searchWord.isBlank()) return 0
        var n = 0
        for (p in data?.posts.orEmpty()) {
            if (!passFilter(p)) continue
            n += countIn(postText(p))
        }
        return n
    }

    private fun hitPosts(): Int {
        if (searchWord.isBlank()) return 0
        return data?.posts.orEmpty().count { passFilter(it) && countIn(postText(it)) > 0 }
    }

    /** 有命中的楼层，按楼层顺序排好；「跳到下一个命中」照这个名单循环走 */
    private fun hitPostList(): List<PostItem> =
        data?.posts.orEmpty().filter { passFilter(it) && countIn(postText(it)) > 0 }

    /**
     * 循环跳到下一个命中楼层。
     * 墨水屏一屏装不下几层楼，只给高亮不给跳转等于半个功能，
     * 这里直接把视口滚到命中楼，并用「第几处 / 共几处」告诉用户走到哪了。
     */
    private fun jumpNextHit() {
        if (searchWord.isBlank()) return
        val hits = hitPostList()
        if (hits.isEmpty()) {
            quickTip("本页没有命中「" + searchWord + "」。")
            return
        }
        val cur = hits.indexOfFirst { it.postId == hitAtPid }
        val next = TextHit.nextRing(hits.size, cur)
        val target = hits[next]
        hitAtPid = target.postId
        scrollToFloor(target.postId)
        quickTip("命中 " + (next + 1) + "/" + hits.size + " · 第 " + target.floor + " 楼")
    }

    /** 正文高亮：命中词加底色，颜色取主题徽标配色，E-Ink 下是纯黑底白字，边缘锐利不糊 */
    private fun highlight(text: String): CharSequence {
        if (searchWord.isBlank() || text.isEmpty()) return text
        val hits = TextHit.ranges(text, searchWord)
        if (hits.isEmpty()) return text
        val sp = SpannableString(text)
        for (r in hits) {
            sp.setSpan(
                BackgroundColorSpan(Theme.badgeBg), r.first, r.last + 1,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            sp.setSpan(
                ForegroundColorSpan(Theme.badgeFg), r.first, r.last + 1,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        return sp
    }

    private fun askSearch() {
        val et = numberField("关键词", searchWord)
        et.inputType = InputType.TYPE_CLASS_TEXT
        android.app.AlertDialog.Builder(host)
            .setTitle("页内搜索")
            .setMessage("在当前页正文里标记关键词并计数；不影响站点搜索。")
            .setView(et)
            .setPositiveButton("搜索") { _, _ ->
                searchWord = et.text.toString().trim()
                hitAtPid = ""
                render()
                if (searchWord.isNotBlank()) {
                    if (hitTotal() == 0) {
                        quickTip("这一页没有「" + searchWord + "」。翻到别的页再搜一次，或先点右上角「跳转」。")
                    } else {
                        // 搜完直接把视口带到第一处命中，省得用户在长页里自己找底色
                        jumpNextHit()
                    }
                }
            }
            .setNeutralButton("清空") { _, _ ->
                searchWord = ""
                hitAtPid = ""
                render()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // 楼层 / 页码跳转

    private fun askJump() {
        val items = arrayOf(
            "按楼层号跳（可跨页，共 " + lastPage + " 页）",
            "按页码跳（1 – " + lastPage + "）"
        )
        android.app.AlertDialog.Builder(host)
            .setTitle("跳转")
            .setItems(items) { _, which ->
                if (which == 1) {
                    val et = numberField("页码", "")
                    android.app.AlertDialog.Builder(host)
                        .setTitle("跳到第几页")
                        .setMessage("共 " + lastPage + " 页")
                        .setView(et)
                        .setPositiveButton("跳转") { _, _ ->
                            val n = et.text.toString().trim().toIntOrNull()
                            if (n == null || n < 1) quickTip("请输入 1 到 " + lastPage + " 之间的页码。")
                            else jumpPage(n)
                        }
                        .setNegativeButton("取消", null)
                        .show()
                } else {
                    val et = numberField("楼层号", "")
                    android.app.AlertDialog.Builder(host)
                        .setTitle("跳到第几楼")
                        .setMessage("输入楼层号，跨页也能跳。")
                        .setView(et)
                        .setPositiveButton("跳转") { _, _ ->
                            val n = et.text.toString().trim().toIntOrNull()
                            if (n == null || n < 1) quickTip("请输入大于 0 的楼层号。")
                            else jumpFloor(n)
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }
            }
            .show()
    }

    private fun numberField(hintText: String, preset: String): EditText {
        val et = EditText(host)
        et.hint = hintText
        et.setText(preset)
        et.inputType = InputType.TYPE_CLASS_NUMBER
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.bodySize.toFloat())
        et.setPadding(dpD(12f), dpD(8f), dpD(12f), dpD(8f))
        return et
    }

    private fun jumpPage(n: Int) {
        val p = n.coerceIn(1, lastPage)
        if (p == page && data != null) {
            quickTip("已经停在第 " + p + " 页了。")
            return
        }
        load(p)
    }

    /**
     * 按楼层号跳转。
     * 本页有这层楼就直接滚过去；没有就按站点一页的楼层数估算页码先载入，
     * 渲染完再由 [locatePendingFloor] 比较真实楼层区间校正（估算不准最多前后翻几页，不会乱跳）。
     */
    private fun jumpFloor(n: Int) {
        val posts = data?.posts.orEmpty()
        val exact = posts.firstOrNull { it.floor == n }
        if (exact != null) {
            // 目标楼被「只看」或屏蔽规则藏起来了：先放开条件再滚，否则用户只会看到「没反应」
            if (!passFilter(exact)) {
                onlyUid = ""
                onlyName = ""
                hideBlocked = false
                render()
                quickTip("第 " + n + " 楼原先被筛掉，已临时放开筛选条件。")
            }
            scrollToFloor(exact.postId)
            return
        }
        val perPage = if (posts.size >= 5) posts.size else 20
        val guess = (((n - 1) / perPage) + 1).coerceIn(1, lastPage)
        pendingFloor = n
        floorHops = 0
        if (guess == page && data != null) {
            pendingFloor = 0
            quickTip("本页没有第 " + n + " 楼，可能该楼已被删除。")
            return
        }
        load(guess)
    }

    /** 每批楼层渲染完调一次：待跳转楼层到位就滚过去，没到位就按真实楼层区间前后修正一页 */
    private fun locatePendingFloor() {
        val want = pendingFloor
        if (want <= 0) return
        val posts = data?.posts.orEmpty()
        if (posts.isEmpty()) {
            pendingFloor = 0
            return
        }
        posts.firstOrNull { it.floor == want }?.let {
            pendingFloor = 0
            floorHops = 0
            scrollToFloor(it.postId)
            return
        }
        if (floorHops >= 3) {
            pendingFloor = 0
            floorHops = 0
            quickTip("没有找到第 " + want + " 楼，可能已被删除。")
            return
        }
        val min = posts.minOf { p -> p.floor }
        val max = posts.maxOf { p -> p.floor }
        floorHops++
        when {
            want > max && page < lastPage -> load(page + 1)
            want < min && page > 1 -> load(page - 1)
            else -> {
                pendingFloor = 0
                floorHops = 0
                quickTip("没有找到第 " + want + " 楼，可能已被删除。")
            }
        }
    }

    /**
     * 滚到指定楼层。
     * 楼层卡片是每批 3 楼补出来的，目标楼可能还在排队：这时先记下来，
     * 由 [flushPendingScroll] 在后续批次里补滚，避免「跳了却说没渲染出来」。
     */
    private fun scrollToFloor(pid: String) {
        val v = floorViews.firstOrNull { it.first == pid }?.second
        if (v == null) {
            pendingScrollPid = pid
            return
        }
        pendingScrollPid = ""
        locating = false
        scrollToView(v)
        touchReadPos()
    }

    /** 待滚动楼层补滚一次；没轮到就继续等下一批 */
    private fun flushPendingScroll() {
        val pid = pendingScrollPid
        if (pid.isBlank()) return
        val v = floorViews.firstOrNull { it.first == pid }?.second ?: return
        pendingScrollPid = ""
        locating = false
        scrollToView(v)
        touchReadPos()
    }

    // 整帖导出

    private fun askExport() {
        val title = data?.title?.takeIf { it.isNotBlank() } ?: fallbackTitle
        val items = arrayOf("导出为 Markdown（.md，带链接与图片地址）", "导出为纯文本（.txt，阅读器友好）")
        android.app.AlertDialog.Builder(host)
            .setTitle("导出整帖")
            .setMessage("会把全帖 " + lastPage + " 页逐页抓下来，存到「下载/HiPDA」。")
            .setItems(items) { _, which ->
                startExport(title, if (which == 0) ThreadExporter.FMT_MD else ThreadExporter.FMT_TXT)
            }
            .show()
    }

    private fun startExport(title: String, format: Int) {
        if (ThreadExporter.running) {
            quickTip("已经有一个导出在跑了，等它结束再说。")
            return
        }
        val dlg = android.app.AlertDialog.Builder(host)
            .setTitle("导出整帖")
            .setMessage("正在准备…")
            .setCancelable(false)
            .setNegativeButton("后台进行", null)
            .setNeutralButton("取消导出") { _, _ ->
                ThreadExporter.cancel()
            }
            .create()
        exportDlg = dlg
        dlg.show()
        ThreadExporter.start(
            app = host.applicationContext,
            tid = tid,
            title = title,
            format = format,
            onProgress = { done, total ->
                val d = exportDlg ?: return@start
                if (d.isShowing) d.setMessage("正在导出第 " + done + " / " + total + " 页…")
            },
            onDone = { ok, message ->
                val d = exportDlg
                exportDlg = null
                if (d != null && d.isShowing) d.dismiss()
                android.app.AlertDialog.Builder(host)
                    .setTitle(if (ok) "导出完成" else "导出失败")
                    .setMessage(message)
                    .setPositiveButton("好", null)
                    .show()
            }
        )
    }

    private fun postView(post: PostItem): View {
        val wrapper = Ui.column(host)
        wrapper.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dpD(10f) }

        val focus = targetPid.isNotBlank() && post.postId == targetPid
        if (focus) focusView = wrapper

        val card = Ui.column(host)
        card.background = Ui.card(host, stroke = true, fill = false)

        val head = Ui.row(host)
        head.setPadding(dpD(12f), dpD(9f), dpD(12f), dpD(7f))
        // 头像：与列表同一开关（帖子设置 → 头像显示），默认关
        if (Prefs.showAvatar && post.uid.isNotBlank()) {
            val avatar = ImageView(host)
            avatar.scaleType = ImageView.ScaleType.CENTER_CROP
            val alp = LinearLayout.LayoutParams(dpD(24f), dpD(24f))
            alp.rightMargin = dpD(8f)
            head.addView(avatar, alp)
            val url = HiUrls.avatarUrl(post.uid)
            if (url.isNotBlank()) {
                ImageLoader.load(url) { bmp -> if (bmp != null) avatar.setImageBitmap(bmp) }
            }
        }
        val author = Ui.text(host, post.author.ifBlank { "匿名" }, Theme.smallSize + 1, Theme.ink, bold = true)
        head.addView(author)
        // 楼主回帖时的「楼主」标签：受帖子设置里的开关控制，关闭后标签与前面那段间隔一起不留
        if (post.op && Prefs.showOpBadge) {
            val gap = View(host)
            head.addView(gap, LinearLayout.LayoutParams(dpD(6f), 1))
            head.addView(Ui.badge(host, "楼主"))
        }
        if (focus) {
            val gap = View(host)
            head.addView(gap, LinearLayout.LayoutParams(dpD(6f), 1))
            head.addView(Ui.badge(host, if (focusPid.isNotBlank()) "提醒楼层" else "上次位置"))
        }
        head.addView(Ui.spacer(host))
        val meta = Ui.text(
            host,
            buildString {
                append("第 ").append(post.floor).append(" 楼")
                if (post.time.isNotBlank()) append("   ").append(post.time)
            },
            Theme.smallSize - 1,
            Theme.muted,
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        )
        head.addView(meta)
        card.addView(head)

        // 作者资料：UID / 帖子数 / 积分 / 注册时间，四项各自独立开关，默认全不显示
        val profileText = buildString {
            if (Prefs.showUid && post.uid.isNotBlank()) {
                if (isNotEmpty()) append("  ·  ")
                append("UID ").append(post.uid)
            }
            if (Prefs.showPostCount && post.postCount.isNotBlank()) {
                if (isNotEmpty()) append("  ·  ")
                append("帖子 ").append(post.postCount)
            }
            if (Prefs.showCredits && post.credits.isNotBlank()) {
                if (isNotEmpty()) append("  ·  ")
                append("积分 ").append(post.credits)
            }
            if (Prefs.showRegTime && post.regTime.isNotBlank()) {
                if (isNotEmpty()) append("  ·  ")
                append("注册 ").append(post.regTime)
            }
        }
        if (profileText.isNotBlank()) {
            val pv = Ui.text(host, profileText, Theme.smallSize - 1, Theme.muted)
            pv.setPadding(dpD(12f), 0, dpD(12f), dpD(6f))
            card.addView(pv)
        }

        card.addView(Ui.vsep(host, Theme.line, 1f))

        val contentCol = Ui.column(host)
        contentCol.setPadding(dpD(12f), dpD(9f), dpD(12f), dpD(10f))
        if (post.notice.isNotBlank()) {
            contentCol.addView(Ui.text(host, post.notice, Theme.bodySize - 1, Theme.muted))
        }
        for (block in post.blocks) {
            val bv = blockView(block) ?: continue
            contentCol.addView(bv)
        }
        // 个性签名：站点放在正文之后的 div.signatures 里，默认不显示
        if (Prefs.showSignature && post.signature.isNotBlank()) {
            val sep = Ui.vsep(host, Theme.line, 1f)
            val slp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dpD(1f)
            )
            slp.topMargin = dpD(8f)
            contentCol.addView(sep, slp)
            val sv = Ui.text(host, "签名：" + post.signature, Theme.smallSize - 1, Theme.muted)
            sv.setPadding(0, dpD(6f), 0, 0)
            contentCol.addView(sv)
        }
        card.addView(contentCol)

        wrapper.addView(card)
        // 长按整张贴文卡片弹出「报告 / 回复 / 引用」，与论坛网页上的楼层功能一致
        wrapper.isLongClickable = true
        wrapper.setOnLongClickListener {
            showPostMenu(post)
            true
        }
        floorViews.add(post.postId to wrapper)
        return wrapper
    }

    private fun blockView(block: Block): View? {
        return when (block) {
            is Block.Text -> {
                val tv = Ui.text(host, highlight(block.text), Theme.bodySize, Theme.body)
                tv.setPadding(0, dpD(2f), 0, dpD(4f))
                // 不设 setTextIsSelectable：可选择的 TextView 会把长按吞掉去做选区，
                // 长按菜单就永远弹不出来。需要复制的内容走「引用」进编辑器即可。
                tv
            }
            is Block.Quote -> {
                val box = Ui.row(host)
                box.setPadding(0, dpD(4f), 0, dpD(6f))
                box.addView(Ui.vline(host, 3f, Theme.muted))
                val tv = Ui.text(host, highlight(block.text), Theme.bodySize - 1, Theme.secondary)
                tv.setPadding(dpD(10f), dpD(4f), 0, dpD(4f))
                box.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                box
            }
            is Block.Link -> {
                val tv = Ui.text(host, block.text, Theme.bodySize - 1, Theme.link)
                tv.paintFlags = tv.paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
                tv.setPadding(0, dpD(3f), 0, dpD(3f))
                tv.setOnClickListener { host.push(WebViewPage(host, "链接", block.url)) }
                tv
            }
            is Block.Image -> imageView(block.url)
            is Block.Attachment -> attachmentView(block)
        }
    }

    /**
     * 帖子图片，按设置三态处理：
     * 自动下载 = 进帖即加载；点击下载 = 先显示占位，点一下才下载（省流量、翻页更快）；
     * 不显示 = 留一行图注，整块图片不渲染。
     *
     * 顺带修掉一个「帖子永远没有图片」的老问题：旧代码在回调里判断 iv.isAttachedToWindow，
     * 而缓存命中/网络很快时回调往往早于 View 挂载，判断为 false 就丢弃了位图。
     * View 未挂载也能先 setImageBitmap，挂载后自然可见。
     */
    private fun imageView(url: String): View? {
        val name = url.substringAfterLast("/").substringBefore("?")
        when (Prefs.imageMode) {
            Prefs.IMAGE_NONE -> {
                val tv = Ui.text(host, "[图片] " + name, Theme.smallSize - 1, Theme.muted)
                tv.setPadding(0, dpD(3f), 0, dpD(3f))
                return tv
            }
            Prefs.IMAGE_TAP -> {
                val holder = Ui.column(host)
                holder.addView(downloadCard(url, name, holder))
                return holder
            }
            else -> {
                // 自动下载：先放一个容器，取到图就换成图片，取不到就退化成可点击的文字占位
                // （防盗链拦截 / 附件需登录 / 数据损坏时，至少不会给用户留一片空白）
                val holder = Ui.column(host)
                val iv = buildImageView(url)
                holder.addView(iv)
                ImageLoader.load(url) { bitmap: Bitmap? ->
                    if (bitmap != null) {
                        applyBitmap(iv, bitmap)
                    } else {
                        holder.removeAllViews()
                        val tip = Ui.text(host, "[图片] " + name + "　·　加载失败，长按打开", Theme.smallSize, Theme.muted)
                        tip.setPadding(0, dpD(4f), 0, dpD(4f))
                        tip.setOnClickListener { host.push(WebViewPage(host, "查看图片", url)) }
                        tip.setOnLongClickListener {
                            host.push(WebViewPage(host, "查看图片", url))
                            true
                        }
                        holder.addView(tip)
                    }
                }
                return holder
            }
        }
    }

    /**
     * 「点击下载」模式的占位卡片：
     * 一个带边框的长方形块（比原来一行灰字大得多，触摸热区也更大），
     * 左侧一个下载图示，右侧大字「点击下载图片」，下面小字附文件名。
     * 点一下才真正下载，成功后整块换成图片；失败则在卡内提示可重试，长按可直接用浏览器打开。
     */
    private fun downloadCard(url: String, name: String, holder: LinearLayout): View {
        val card = Ui.row(host)
        card.background = Ui.card(host, stroke = true, fill = true)
        card.setPadding(dpD(14f), dpD(10f), dpD(14f), dpD(10f))
        // 用最小高度而非死值：字号调大时卡片跟着长高，正文不会被裁切
        card.minimumHeight = dpD(68f)
        card.isClickable = true

        card.addView(
            DownloadGlyph(host),
            LinearLayout.LayoutParams(dpD(26f), dpD(26f)).apply { rightMargin = dpD(14f) }
        )

        val texts = Ui.column(host)
        val label = Ui.text(host, "点击下载图片", Theme.bodySize, Theme.ink, bold = true)
        val sub = Ui.text(host, name, Theme.smallSize - 2, Theme.muted)
        Ui.singleLine(sub)
        texts.addView(label)
        texts.addView(sub)
        card.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        card.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dpD(5f)
            bottomMargin = dpD(7f)
        }

        card.setOnClickListener {
            label.text = "正在下载…"
            card.isClickable = false
            ImageLoader.load(url) { bitmap: Bitmap? ->
                if (bitmap != null) {
                    holder.removeAllViews()
                    val iv = buildImageView(url)
                    applyBitmap(iv, bitmap)
                    holder.addView(iv)
                } else {
                    label.text = "下载失败，点击重试"
                    card.isClickable = true
                }
            }
        }
        card.setOnLongClickListener {
            host.push(WebViewPage(host, "查看图片", url))
            true
        }
        return card
    }

    /**
     * 非图片附件行（zip / apk / pdf / txt / rar…）。
     *
     * 版式固定为「左边附件信息、右边一个下载按钮」：
     * 左列上行是文件名，下行是站点标注的大小 / 下载次数，失败时这一行换成人话原因；
     * 右列是一个独立的「下载」按钮，只有点这个按钮才真的下载，行本身不可点，
     * 避免浏览正文时误触（图片附件完全不走这里，也不给下载按钮）。
     *
     * 按钮就地承担全部状态：下载 → N% → 打开（点开已下好的文件）；失败退回「下载」可重试。
     * 全程纯灰阶、无动画、不弹系统 Toast。
     */
    private fun attachmentView(block: Block.Attachment): View {
        val row = Ui.row(host)
        row.background = Ui.card(host, stroke = true, fill = false)
        row.setPadding(dpD(12f), dpD(9f), dpD(10f), dpD(9f))
        row.minimumHeight = dpD(64f)

        row.addView(
            DownloadGlyph(host),
            LinearLayout.LayoutParams(dpD(22f), dpD(22f)).apply { rightMargin = dpD(10f) }
        )

        val texts = Ui.column(host)
        val label = Ui.text(
            host,
            block.name.ifBlank { "附件" },
            Theme.bodySize,
            Theme.ink,
            bold = true
        )
        Ui.twoLines(label)
        // 信息行：默认是「1.15 MB · 下载次数: 21」这类站点标注，下载完成变保存位置，失败变原因
        val meta = Ui.text(host, attachmentMetaLine(block), Theme.smallSize - 2, Theme.muted)
        Ui.singleLine(meta)
        texts.addView(label)
        texts.addView(meta)
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val btn = Ui.text(host, "下载", Theme.bodySize - 1, Theme.ink, bold = true, gravity = Gravity.CENTER)
        btn.background = Ui.card(host, stroke = true, fill = false)
        btn.setPadding(dpD(12f), dpD(6f), dpD(12f), dpD(6f))
        btn.minWidth = dpD(64f)
        btn.isClickable = true
        row.addView(
            btn,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = dpD(10f) }
        )

        row.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dpD(5f)
            bottomMargin = dpD(7f)
        }

        var busy = false
        var saved: AttachmentFile? = null

        btn.setOnClickListener {
            if (busy) return@setOnClickListener
            val done = saved
            if (done != null) {
                // 按钮此时是「打开」：直接调系统打开已下好的文件，不再重复下一份
                val err = AttachmentDownload.open(host, done)
                if (err != null) meta.text = err
                return@setOnClickListener
            }
            busy = true
            btn.isClickable = false
            btn.text = "0%"
            // 低版本写公共下载目录要先拿存储权限；高版本 MediaStore 不需要，回调直接放行
            host.ensureStoragePermission { granted ->
                if (!granted) {
                    busy = false
                    btn.isClickable = true
                    btn.text = "下载"
                    meta.text = "没有存储权限，无法保存到下载目录"
                } else {
                    startAttachmentDownload(block, btn, meta) { file ->
                        busy = false
                        saved = file
                    }
                }
            }
        }
        return row
    }

    /** 附件信息行文案：站点有标注就照抄（大小 / 下载次数），没有就给个中性说明 */
    private fun attachmentMetaLine(block: Block.Attachment): String {
        val meta = block.size.trim()
        return if (meta.isBlank()) "帖子附件" else meta
    }

    /**
     * 真正发起下载。整包流式写盘（不整包进内存），失败由 AttachmentDownload 内部重试一次。
     * 状态全部落在按钮文字上，进度在后台线程回调、跨线程回主线程改一行文字即可。
     */
    private fun startAttachmentDownload(
        block: Block.Attachment,
        btn: TextView,
        meta: TextView,
        onFinished: (AttachmentFile?) -> Unit
    ) {
        btn.text = "下载中"
        Async.run(
            work = {
                AttachmentDownload.download(
                    context = host,
                    url = block.url,
                    referer = HiUrls.threadReferer(tid),
                    fileName = block.name
                ) { pct ->
                    Async.post {
                        btn.text = if (pct in 0..100) pct.toString() + "%" else "下载中"
                    }
                }
            },
            onSuccess = { file ->
                val sizeText = AttachmentDownload.humanSize(file.size)
                btn.text = "打开"
                btn.isClickable = true
                meta.text = "已保存到 " + file.where + "（" + file.displayName +
                    (if (sizeText.isBlank()) "" else "，" + sizeText) + "）"
                onFinished(file)
            },
            onError = { t ->
                btn.text = "下载"
                btn.isClickable = true
                meta.text = "下载失败：" + friendlyDownloadError(t) + "　·　可再点下载重试"
                onFinished(null)
            }
        )
    }

    /** 把异常翻成人话：用户看不懂 SocketTimeoutException，只需要知道该干什么 */
    private fun friendlyDownloadError(t: Throwable): String {
        val msg = t.message.orEmpty()
        return when {
            t is com.marvis.hipda.util.StoragePermissionException ->
                "没有存储权限，请在系统设置里允许本应用写入存储"
            msg.contains("Cloudflare", ignoreCase = true) ->
                "站点要求验证，先返回列表刷新一次再试"
            msg.contains("登录", ignoreCase = true) -> msg
            msg.contains("中断", ignoreCase = true) -> "网络中断，文件没下完"
            msg.contains("timeout", ignoreCase = true) ||
                msg.contains("timed out", ignoreCase = true) ||
                msg.contains("超时") -> "网络超时"
            msg.contains("Unable to resolve host", ignoreCase = true) ->
                "网络不可用或域名解析失败"
            msg.contains("403") || msg.contains("401") ->
                "站点拒绝下载，可能登录已失效，请重新登录后再试"
            msg.contains("404") -> "附件已不存在"
            msg.isBlank() -> "未知错误"
            else -> msg.take(40)
        }
    }

    private fun buildImageView(url: String): ImageView {
        val iv = ImageView(host)
        iv.adjustViewBounds = true
        iv.setPadding(0, dpD(6f), 0, dpD(6f))
        iv.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        iv.scaleType = ImageView.ScaleType.FIT_CENTER
        iv.visibility = View.GONE
        iv.setOnClickListener { host.push(WebViewPage(host, "查看图片", url)) }
        return iv
    }

    /**
     * 图片尺寸自适应：宽度不再一律 MATCH_PARENT。
     *
     * 旧实现固定 width=MATCH_PARENT + adjustViewBounds，会把一张 270px 宽的小图
     * 硬拉到整屏宽再插值放大，于是「帖子里的图片全是模糊的」。现在按位图真实宽度决定：
     * 够大的图铺满整宽，小图按原像素宽度居中显示，不做放大插值。
     */
    private fun applyBitmap(iv: ImageView, bmp: Bitmap) {
        val dm = host.resources.displayMetrics
        val bmpW = bmp.width
        iv.setImageBitmap(bmp)
        val lp = iv.layoutParams as? LinearLayout.LayoutParams
            ?: LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        if (bmpW in 1 until (dm.widthPixels * 9 / 10)) {
            val wdp = (bmpW / dm.density).toInt().coerceAtLeast(60)
            lp.width = dpD(wdp.toFloat())
        } else {
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT
        }
        lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
        lp.gravity = Gravity.CENTER_HORIZONTAL
        iv.layoutParams = lp
        iv.visibility = View.VISIBLE
    }

    override fun hasNextChunk(): Boolean = page < lastPage
    override fun hasPrevChunk(): Boolean = page > 1
    override fun onReachedEnd() = load((page + 1).coerceAtMost(lastPage))
    override fun onReachedStart() = load((page - 1).coerceAtLeast(1))

    /**
     * 顶部继续下拉 = 联网取最新。
     *
     * 帖子打开时走的是离线包秒开（正文顶部那行「离线缓存 · 时间」就是它），
     * 以前下拉这里没有任何实现，提示写着能下拉却拉不出东西。
     * 现在下拉超阈值即强制刷新：绕开页面短缓存与离线包，重新请求站点并写回离线包。
     */
    override fun onPullDownRefresh(distancePx: Int): Boolean {
        // 已经在刷新就吞掉手势，避免下拉一次叠出多个请求
        if (!loading) {
            pullRefreshing = data != null
            refresh()
        }
        return true
    }

    override fun refresh() {
        load(page, force = true)
    }
}

/**
 * 「点击下载图片」占位卡左侧的下载图示：竖箭杆 + 箭头 + 底部托盘，
 * 直接用 Canvas 画，不走 emoji/字体，颜色跟随主题（E-Ink 下纯黑/纯白，边缘锐利）。
 */
private class DownloadGlyph(context: Context) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        paint.color = Theme.ink
        paint.strokeWidth = (w * 0.055f).coerceAtLeast(1f)

        val cx = w / 2f
        val shaftBottom = h * 0.56f
        canvas.drawLine(cx, h * 0.12f, cx, shaftBottom, paint)
        val head = w * 0.17f
        canvas.drawLine(cx - head, shaftBottom - head, cx, shaftBottom, paint)
        canvas.drawLine(cx + head, shaftBottom - head, cx, shaftBottom, paint)

        val trayTop = h * 0.66f
        val bottom = h * 0.92f
        val left = w * 0.13f
        val right = w * 0.87f
        canvas.drawLine(left, trayTop, left, bottom, paint)
        canvas.drawLine(left, bottom, right, bottom, paint)
        canvas.drawLine(right, bottom, right, trayTop, paint)
    }
}