package com.marvis.hipda.ui.pages

import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.marvis.hipda.data.BlockStore
import com.marvis.hipda.data.DraftStore
import com.marvis.hipda.data.FeedCache
import com.marvis.hipda.data.Forums
import com.marvis.hipda.data.OfflineStore
import com.marvis.hipda.data.Prefs
import com.marvis.hipda.data.ReadPosStore
import com.marvis.hipda.model.Forum
import com.marvis.hipda.net.HiHttp
import com.marvis.hipda.ui.MainActivity
import com.marvis.hipda.ui.PageKeys
import com.marvis.hipda.ui.Theme
import com.marvis.hipda.ui.Ui
import com.marvis.hipda.ui.dpD
import com.marvis.hipda.util.BoardFilter
import com.marvis.hipda.util.OfflineFetcher
import com.marvis.hipda.util.ToolRow

/** 设置页：E-Ink 模式开关即在这里 */
class SettingsPage(host: MainActivity) : ScrollPage(host) {

    override val title: String = "设置"

    private val refreshOptions = listOf(0, 4, 8, 12, 16)

    init {
        render()
    }

    private fun render() {
        clearBody()

        body.addView(sectionLabel("显示"))
        body.addView(row("E-Ink 模式", if (Prefs.einkMode) "开" else "关") {
            Prefs.einkMode = !Prefs.einkMode
            // 整屏翻页栏与圆角都随之变化，重建界面
            host.applyThemeChange()
        })
        body.addView(hint("开启后使用纯灰阶配色、整屏翻页、底部翻页栏，视觉与墨水屏一致。"))
        body.addView(row("夜间模式", if (Prefs.darkMode) "开" else "关") {
            Prefs.darkMode = !Prefs.darkMode
            host.applyThemeChange()
        })
        body.addView(row("字号", Prefs.fontSize.toString() + " sp") { pickFontSize() })
        body.addView(row("框间距", Prefs.gapScale.toString() + "%") { pickGapScale() })
        body.addView(row("行间距", Prefs.lineSpacing.toString() + "%") { pickLineSpacing() })
        body.addView(
            hint(
                "字号可 10~30 sp 任意取整；框间距按 50%~200% 缩放卡片与列表行的留白；" +
                    "行间距按 60%~250% 缩放多行文字之间的行距，100% 为各自默认值。\n" +
                    "三项互不影响：字号只改文字大小，框间距只改框内外留白，行间距只改文字行与行的距离。"
            )
        )
        body.addView(row("字体", if (Prefs.serifFont) "宋体" else "黑体") {
            Prefs.serifFont = !Prefs.serifFont
            host.applyThemeChange()
        })
        body.addView(row("帖子图片", Prefs.imageModeLabel()) {
            Prefs.imageMode = (Prefs.imageMode + 1) % 3
            render()
        })
        body.addView(
            hint(
                "自动下载：进帖即加载全部图片（流量大、翻页稍慢）。\n" +
                    "点击下载：图片位置显示占位，点一下才下载（推荐，省流量、开帖更快）。\n" +
                    "不显示：只保留一行图注，完全不下载图片。"
            )
        )

        body.addView(sectionLabel("板块管理"))
        val boardIds = Forums.ALL.map { it.fid }
        body.addView(
            row(
                "恢复默认板块显示",
                "当前 " + BoardFilter.visibleCount(boardIds, Prefs.forumFlags(boardIds)).toString() +
                    " / " + boardIds.size
            ) {
                Prefs.resetForumVisible(boardIds)
                render()
                chrome()
            }
        )
        body.addView(
            hint(
                "首页板块列表里每个板块都可以单独显示或隐藏，名称按站点原样完整显示。\n" +
                    "默认只显示 Discovery、Buy & Sell 交易服务区、Geek Talks · 奇客怪谈 三个板块，" +
                    "其余板块默认隐藏；点下面任意一行即可切换，改完返回首页即时生效。\n" +
                    "上排「恢复默认板块显示」点一下即回到只显示三个板块。板块清单跟随站点同步，新出现的板块也会列在这里。"
            )
        )
        for ((group, list) in Forums.grouped()) {
            body.addView(groupLabel(group))
            for (forum in list) {
                body.addView(boardRow(forum))
            }
        }

        body.addView(sectionLabel("板块列表"))
        body.addView(row("排序条", if (Prefs.threadListSortBar) "显示" else "隐藏") {
            Prefs.threadListSortBar = !Prefs.threadListSortBar
            render()
            chrome()
        })
        body.addView(
            hint(
                "默认隐藏，板块帖子列表按站点默认顺序排（最新回复在前），与没有这个功能时完全一样。\n" +
                    "打开后列表顶部出现一行排序条：点「发表时间 / 回复时间」换排序字段，" +
                    "再点同一个按钮在正序、倒序之间来回切；正序会从最老的一页开始往前翻。\n" +
                    "关掉排序条后列表立刻回到站点默认顺序，之前选的字段和方向仍记着，再打开还是原样。"
            )
        )

        body.addView(sectionLabel("我的帖子"))
        body.addView(row("排序条", if (Prefs.myThreadsSortBar) "显示" else "隐藏") {
            Prefs.myThreadsSortBar = !Prefs.myThreadsSortBar
            render()
            chrome()
        })
        body.addView(
            hint(
                "「我的帖子」列表顶部的排序条，默认隐藏。\n" +
                    "隐藏时列表按站点默认顺序排（发表时间，新的在前），与没有这个功能时完全一样。\n" +
                    "打开后列表顶部出现一行：点「发表时间 / 回复时间」换排序字段，" +
                    "再点同一个按钮在正序、倒序之间来回切。站点 my.php 不接受排序参数，" +
                    "所以排序在本地做，翻页越多排得越准（越往前的页越老）。\n" +
                    "关掉后列表立刻回到站点默认顺序，之前选的字段和方向仍记着，再打开还是原样。"
            )
        )

        body.addView(sectionLabel("帖子设置"))
        body.addView(row("头像显示", if (Prefs.showAvatar) "开" else "关") {
            Prefs.showAvatar = !Prefs.showAvatar
            render()
            chrome()
        })
        body.addView(
            hint(
                "默认关闭。开启后板块列表与帖子详情的作者区都显示头像；" +
                    "关闭时不占地方，列表一屏能多看几行。"
            )
        )
        body.addView(row("帖子状态标注", if (Prefs.showStatus) "开" else "关") {
            Prefs.showStatus = !Prefs.showStatus
            render()
            chrome()
        })
        body.addView(
            hint(
                "默认开启。带特殊状态的帖子在列表里加粗，并在标题前用 [置顶] [精华] [高亮] [热] 标注，" +
                    "与论坛网页上的标记一致。关闭后列表只按普通样式显示。"
            )
        )
        body.addView(row("显示 UID", if (Prefs.showUid) "开" else "关") {
            Prefs.showUid = !Prefs.showUid
            render()
            chrome()
        })
        body.addView(row("显示帖子数量", if (Prefs.showPostCount) "开" else "关") {
            Prefs.showPostCount = !Prefs.showPostCount
            render()
            chrome()
        })
        body.addView(row("显示积分", if (Prefs.showCredits) "开" else "关") {
            Prefs.showCredits = !Prefs.showCredits
            render()
            chrome()
        })
        body.addView(row("显示注册时间", if (Prefs.showRegTime) "开" else "关") {
            Prefs.showRegTime = !Prefs.showRegTime
            render()
            chrome()
        })
        body.addView(row("显示个性签名", if (Prefs.showSignature) "开" else "关") {
            Prefs.showSignature = !Prefs.showSignature
            render()
            chrome()
        })
        body.addView(
            hint(
                "以上五项默认全部关闭，开启后在每层楼的作者名下方显示 UID / 帖子数 / 积分 / 注册时间，" +
                    "个性签名显示在正文末尾。"
            )
        )
        body.addView(row("显示楼主标签", if (Prefs.showOpBadge) "开" else "关") {
            Prefs.showOpBadge = !Prefs.showOpBadge
            render()
            chrome()
        })
        body.addView(
            hint(
                "默认开启。楼主回帖的楼层在作者名后显示「楼主」标签，方便一眼分辨楼主的回复；" +
                    "关闭后不再显示该标签，也不留多余间隔。"
            )
        )
        body.addView(row("记录浏览的楼层", if (Prefs.rememberFloor) "开" else "关") {
            Prefs.rememberFloor = !Prefs.rememberFloor
            render()
            chrome()
        })
        body.addView(
            hint(
                "默认开启。每读到一个位置就记下「帖子 + 楼层」，下次点进同一个帖子直接到上次看到的那一楼，" +
                    "下方标「上次位置」的楼层就是它；用返回键退出、切到别的页面都会记一次。\n" +
                    "关闭后既不记录也不自动定位，之后进帖都从第一页第一楼开始；已记下的位置保留不删，" +
                    "重新打开立刻恢复使用。"
            )
        )
        body.addView(row("清除浏览过的楼层记录", ReadPosStore.count().toString() + " 个帖子") {
            confirmClearReadPos()
        })
        body.addView(row("浏览过的帖子自动缓存", if (Prefs.cacheVisitedThreads) "开" else "关") {
            Prefs.cacheVisitedThreads = !Prefs.cacheVisitedThreads
            render()
            chrome()
        })
        body.addView(
            hint(
                "默认关闭。开启后点开过的帖子会把正文顺手存到本机，断网或被拦截时照样能读，越看越全；" +
                    "关闭后不存新内容，「缓存」里已存的浏览内容可用「清除浏览内容」清掉。" +
                    "「我的收藏」里主动点的「离线缓存」不受此开关影响。"
            )
        )

        body.addView(sectionLabel("帖子工具按钮"))
        ToolRow.LABELS.forEach { (key, label) ->
            body.addView(row(label + " 按钮", if (Prefs.toolVisible(key)) "显示" else "隐藏") {
                Prefs.toggleToolVisible(key)
                render()
                chrome()
            })
        }
        body.addView(
            hint(
                "帖子详情页正文顶部那一行工具按钮，五个各自独立开关，改完再进帖子即时生效。\n" +
                    "默认只显示「只看楼主 / 搜索 / 跳转」；「导出」「屏蔽」默认隐藏，需要时在这里打开。\n" +
                    "五个全关时整行不显示，正文直接顶到最上面。"
            )
        )

        body.addView(sectionLabel("过滤与草稿"))
        body.addView(row("屏蔽生效", if (BlockStore.enabled) "开" else "关") {
            BlockStore.enabled = !BlockStore.enabled
            render()
            chrome()
        })
        body.addView(
            hint(
                "命中屏蔽规则的帖子与楼层只在本地折叠，站点数据不受影响；任意列表顶部点「已折叠 N 条」可临时展开。"
            )
        )
        body.addView(row("屏蔽规则", BlockStore.summary()) {
            host.push(BlockRulesPage(host))
        })
        body.addView(row("草稿箱", draftLabel()) {
            host.push(DraftBoxPage(host))
        })
        body.addView(
            hint(
                "写帖、回帖、编辑时输入的内容会自动存草稿（停顿约 1 秒落盘），" +
                    "提交失败会自动进「失败待重试」，网络恢复后从草稿箱点开即可再提交。"
            )
        )

        body.addView(sectionLabel("翻页"))
        body.addView(row("按键翻页", if (Prefs.keyTurn) "开" else "关") {
            Prefs.keyTurn = !Prefs.keyTurn
            render()
            chrome()
        })
        body.addView(
            hint(
                "默认开启：音量+ / 音量-、方向键 ↑ ↓ ← →、PageUp / PageDown 均为翻屏键。\n" +
                    "关闭后按键不再翻页，音量键恢复正常调节音量。"
            )
        )
        body.addView(row("上翻页键", PageKeys.label(Prefs.keyPrevCode)) { chooseKey(true) })
        body.addView(row("下翻页键", PageKeys.label(Prefs.keyNextCode)) { chooseKey(false) })
        body.addView(
            hint(
                "点一下可改绑：从常用键里选，或选「按下按键捕获」后按设备上的任意键。\n" +
                    "自定义键优先于默认键位，例如把上翻页键设为方向↓，按 ↓ 就是上翻。"
            )
        )
        body.addView(row("智能全刷", if (Prefs.smartRefresh) "每 ${Prefs.fullRefreshPages} 屏" else "关") {
            cycleRefresh()
        })
        body.addView(hint("模拟墨水屏残影治理：连续翻屏达到设定次数后插入一次整屏刷新。设为关则不闪。"))

        body.addView(sectionLabel("底部按钮"))
        body.addView(row("上屏按钮", if (Prefs.navPrevVisible) "显示" else "隐藏") {
            Prefs.navPrevVisible = !Prefs.navPrevVisible
            host.refreshBottomBar()
            render()
            chrome()
        })
        body.addView(row("下屏按钮", if (Prefs.navNextVisible) "显示" else "隐藏") {
            Prefs.navNextVisible = !Prefs.navNextVisible
            host.refreshBottomBar()
            render()
            chrome()
        })
        body.addView(row("返回按钮", if (Prefs.navBackVisible) "显示" else "隐藏") {
            Prefs.navBackVisible = !Prefs.navBackVisible
            host.refreshBottomBar()
            render()
            chrome()
        })
        body.addView(row("左右手习惯", if (Prefs.leftHanded) "左手" else "右手") {
            Prefs.leftHanded = !Prefs.leftHanded
            host.refreshBottomBar()
            render()
            chrome()
        })
        body.addView(
            hint(
                "上屏 / 下屏 / 返回三个按钮可各自隐藏或显示，隐藏后空出的位置自动分给剩下的按钮。\n" +
                    "符号统一为小三角：上屏用 ◂，下屏用 ▸，返回用 ▴，与墨水屏极简黑白风格一致。\n" +
                    "右手（默认）顺序：上屏、下屏、返回；左手顺序整排镜像：返回、下屏、上屏。"
            )
        )

        body.addView(sectionLabel("网络"))
        body.addView(row("Cloudflare 验证", if (HiHttp.cookies.hasCookie("cf_clearance")) "已通过" else "未验证") {
            host.startCloudflareCheck()
        })
        body.addView(hint("站点启用 Cloudflare 防护时，先在验证页过一次人机校验，凭据会保存下来供后台请求复用。"))

        body.addView(sectionLabel("账号"))
        body.addView(row("登录状态", if (Prefs.isLoggedIn()) Prefs.username else "未登录") {
            if (Prefs.isLoggedIn()) {
                host.push(LoginPage(host))
            } else {
                host.push(LoginPage(host))
            }
        })
        body.addView(row("清除 Cookie", "执行") { confirmClear() })

        body.addView(sectionLabel("缓存"))
        body.addView(row("收藏缓存", FeedCache.desc(FeedCache.FAVORITES)) { confirmClearFeedCache() })
        body.addView(hint("「我的收藏」进页面先显示上次结果再后台刷新；断网或验证被拦时仍可翻看。只存标题等文字，不存网页，清除不影响站点收藏。"))
        body.addView(row("帖子离线包", OfflineStore.desc()) { confirmClearOffline() })
        body.addView(hint("在「我的收藏」点「离线缓存」选「缓存正文与图片」后，收藏里每个帖子的正文与图片都会存在本机，断网也能读；这里是它的占用。清除不影响站点收藏。"))
        body.addView(row("浏览内容", OfflineStore.readDesc()) { confirmClearRead() })
        body.addView(hint("「浏览过的帖子自动缓存」开着时，点开过的帖子会顺手存一份正文，占用记在这里；去「帖子设置」可关掉该开关。清除只删这部分浏览内容，不影响上面主动缓存的离线包。"))

        body.addView(sectionLabel("关于"))
        body.addView(row("版本", com.marvis.hipda.BuildConfig.VERSION_NAME) {})
        body.addView(hint("界面参考 HiPDA·E-INK 设计稿，内容解析参考 GreenSkinMonster/hipda 开源项目。"))
    }

    /** 字号：滑杆 10~30 sp 任意取整 */
    private fun pickFontSize() {
        pickValue("字号", 10, 30, 1, Prefs.fontSize, { v -> v.toString() + " sp" }) { v ->
            Prefs.fontSize = v
            render()
            chrome()
        }
    }

    /** 框间距：滑杆 50%~200%，步长 5% */
    private fun pickGapScale() {
        pickValue("框间距", 50, 200, 5, Prefs.gapScale, { v -> v.toString() + "%" }) { v ->
            Prefs.gapScale = v
            render()
            chrome()
        }
    }

    /** 行间距：滑杆 60%~250%，步长 5%；确定后立即刷新已建页面，无需重进 */
    private fun pickLineSpacing() {
        pickValue("行间距", 60, 250, 5, Prefs.lineSpacing, { v -> v.toString() + "%" }) { v ->
            Prefs.lineSpacing = v
            host.refreshLineSpacingNow()
            render()
            chrome()
        }
    }

    /** 通用数值滑杆对话框：实时显示当前值，确定后回调 */
    private fun pickValue(
        title: String,
        min: Int,
        max: Int,
        step: Int,
        current: Int,
        label: (Int) -> String,
        onPick: (Int) -> Unit
    ) {
        val box = LinearLayout(host)
        box.orientation = LinearLayout.VERTICAL
        val padH = dpD(16f)
        box.setPadding(padH, dpD(10f), padH, dpD(2f))

        val valueView = Ui.text(
            host, label(current), Theme.bodySize + 4f, Theme.ink,
            bold = true, gravity = Gravity.CENTER
        )
        box.addView(valueView)

        val bar = SeekBar(host)
        bar.max = (max - min) / step
        bar.progress = ((current - min) / step).coerceIn(0, bar.max)
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                valueView.text = label(min + progress * step)
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}

            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        box.addView(
            bar,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dpD(6f) }
        )

        AlertDialog.Builder(host)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("确定") { _, _ -> onPick(min + bar.progress * step) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun cycleRefresh() {
        if (!Prefs.smartRefresh) {
            Prefs.smartRefresh = true
            Prefs.fullRefreshPages = 4
        } else {
            val index = refreshOptions.indexOf(Prefs.fullRefreshPages)
            val next = refreshOptions[(index + 1).mod(refreshOptions.size)]
            if (next == 0) {
                Prefs.smartRefresh = false
            } else {
                Prefs.fullRefreshPages = next
            }
        }
        render()
        chrome()
    }

    private fun confirmClearFeedCache() {
        AlertDialog.Builder(host)
            .setTitle("清除收藏缓存")
            .setMessage("只清掉本地缓存的收藏列表，不影响站点上已收藏的帖子。")
            .setPositiveButton("清除") { _, _ ->
                FeedCache.clear(FeedCache.FAVORITES)
                render()
                chrome()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmClearReadPos() {
        val n = ReadPosStore.count()
        if (n == 0) {
            AlertDialog.Builder(host)
                .setTitle("清除浏览过的楼层记录")
                .setMessage("现在没有记录：进帖读一段就会自动记下，下次点进来直接回到那一步。")
                .setPositiveButton("知道了", null)
                .show()
            return
        }
        AlertDialog.Builder(host)
            .setTitle("清除浏览过的楼层记录")
            .setMessage("将清掉 " + n + " 个帖子的「读到哪一楼」记录，只影响本机；清掉后再进帖从第一楼开始。" +
                "帖子正文、离线包、收藏都不受影响。")
            .setPositiveButton("清除") { _, _ ->
                ReadPosStore.clearAll()
                render()
                chrome()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmClearRead() {
        AlertDialog.Builder(host)
            .setTitle("清除浏览内容")
            .setMessage("将删掉浏览时顺手缓存的帖子正文，只影响本机；「我的收藏」里主动缓存的离线包会保留。")
            .setPositiveButton("清除") { _, _ ->
                OfflineStore.clearRead()
                render()
                chrome()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmClearOffline() {
        AlertDialog.Builder(host)
            .setTitle("清除帖子离线包")
            .setMessage("将删掉本机已缓存的收藏帖子正文与图片，只影响本机离线内容，不影响站点收藏。")
            .setPositiveButton("清除") { _, _ ->
                OfflineFetcher.cancel()
                OfflineStore.clear()
                render()
                chrome()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmClear() {
        AlertDialog.Builder(host)
            .setTitle("清除 Cookie")
            .setMessage("将清除本站所有登录态与 Cloudflare 验证凭据。")
            .setPositiveButton("清除") { _, _ ->
                HiHttp.cookies.clear()
                Prefs.clearLogin()
                render()
                chrome()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ────────────────────────────────────────────────────────────────
    // 翻页按键设置
    // ────────────────────────────────────────────────────────────────

    private fun chooseKey(isPrev: Boolean) {
        val labels = PageKeys.choices.map { PageKeys.label(it) }.toMutableList()
        labels.add("按下按键捕获…")
        AlertDialog.Builder(host)
            .setTitle(if (isPrev) "上翻页键" else "下翻页键")
            .setItems(labels.toTypedArray()) { _, which ->
                if (which >= PageKeys.choices.size) {
                    captureKey(isPrev)
                } else {
                    applyKey(isPrev, PageKeys.choices[which])
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 直接按设备上的实体键绑定，适配各种墨水屏的自定义侧键 */
    private fun captureKey(isPrev: Boolean) {
        val dialog = AlertDialog.Builder(host)
            .setTitle(if (isPrev) "设置上翻页键" else "设置下翻页键")
            .setMessage("请按下设备上要绑定的按键…\n（返回键不可绑定）")
            .setNegativeButton("取消", null)
            .create()

        dialog.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener true
            if (PageKeys.isBlocked(keyCode)) {
                Toast.makeText(host, PageKeys.label(keyCode) + " 不能用作翻页键", Toast.LENGTH_SHORT).show()
                return@setOnKeyListener true
            }
            dialog.dismiss()
            applyKey(isPrev, keyCode)
            Toast.makeText(host, "已绑定：" + PageKeys.label(keyCode), Toast.LENGTH_SHORT).show()
            true
        }
        dialog.show()
    }

    private fun applyKey(isPrev: Boolean, code: Int) {
        if (isPrev) {
            Prefs.keyPrevCode = code
            if (code != PageKeys.NONE && Prefs.keyNextCode == code) Prefs.keyNextCode = PageKeys.NONE
        } else {
            Prefs.keyNextCode = code
            if (code != PageKeys.NONE && Prefs.keyPrevCode == code) Prefs.keyPrevCode = PageKeys.NONE
        }
        render()
        chrome()
    }

    private fun draftLabel(): String {
        val failed = DraftStore.failedCount()
        val total = DraftStore.count()
        if (total == 0) return "空"
        return if (failed > 0) total.toString() + " 条 · " + failed + " 条待重试" else total.toString() + " 条"
    }

    private fun sectionLabel(text: String): View {
        val tv = Ui.text(host, text, Theme.smallSize - 1, Theme.muted, bold = true)
        tv.setPadding(dpD(2f), dpD(14f), 0, dpD(6f))
        return tv
    }

    /** 板块管理里的分组小标题（Discovery / 交易服务区 / 技术版区 / 生活与其他） */
    private fun groupLabel(text: String): View {
        val tv = Ui.text(host, text, Theme.smallSize - 1, Theme.muted)
        tv.setPadding(dpD(2f), dpD(8f), 0, dpD(4f))
        return tv
    }

    /**
     * 板块管理的一行：左侧板块名完整显示（长名自动换行，不裁剪），右侧「显示 / 隐藏」。
     * 点整行切换该板块在首页是否出现。
     */
    private fun boardRow(forum: Forum): View {
        val holder = Ui.row(host)
        holder.background = Ui.card(host, stroke = true, fill = false)
        holder.setPadding(dpD(14f), dpD(8f), dpD(12f), dpD(8f))
        holder.minimumHeight = Ui.rowHeight(host)

        val col = Ui.column(host)
        col.addView(Ui.text(host, forum.name, Theme.bodySize, Theme.body))
        if (forum.desc.isNotBlank()) {
            val sub = Ui.text(host, forum.desc, Theme.smallSize - 1, Theme.muted)
            sub.setPadding(0, dpD(2f), 0, 0)
            col.addView(sub)
        }
        holder.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val visible = Prefs.forumVisible(forum.fid)
        holder.addView(
            Ui.text(
                host,
                if (visible) "显示" else "隐藏",
                Theme.smallSize + 0.5f,
                if (visible) Theme.ink else Theme.muted,
                bold = visible,
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
            )
        )
        holder.isClickable = true
        holder.setOnClickListener {
            Prefs.toggleForumVisible(forum.fid)
            render()
            chrome()
        }

        val wrapper = LinearLayout(host)
        wrapper.orientation = LinearLayout.VERTICAL
        wrapper.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dpD(7f) }
        wrapper.addView(
            holder,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        return wrapper
    }

    private fun hint(text: String): View {
        val tv = Ui.text(host, text, Theme.smallSize - 1, Theme.muted)
        tv.setPadding(dpD(2f), dpD(8f), dpD(2f), dpD(2f))
        return tv
    }

    private fun row(label: String, value: String, action: () -> Unit): View {
        val holder = Ui.row(host)
        holder.background = Ui.card(host, stroke = true, fill = false)
        holder.setPadding(dpD(14f), 0, dpD(12f), 0)

        val name = Ui.text(host, label, Theme.bodySize, Theme.body)
        Ui.singleLine(name)
        holder.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val tv = Ui.text(host, value, Theme.smallSize + 0.5f, Theme.muted, gravity = Gravity.END or Gravity.CENTER_VERTICAL)
        holder.addView(tv)

        val wrapper = LinearLayout(host)
        wrapper.orientation = LinearLayout.VERTICAL
        wrapper.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dpD(7f) }
        wrapper.addView(
            holder,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.rowHeight(host))
        )
        holder.isClickable = true
        holder.setOnClickListener { action() }
        return wrapper
    }

    override fun pageText(): String = ""

    override fun canNext(): Boolean {
        val content = body.height
        if (content <= 0) return false
        return content - scroller.height - scroller.scrollY > dpD(4f)
    }
}
