package com.marvis.hipda.net

import com.marvis.hipda.data.Prefs
import com.marvis.hipda.model.LoginResult
import com.marvis.hipda.model.PostPage
import com.marvis.hipda.model.ThreadPage
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.security.MessageDigest

/** 登录态快照：由页面 HTML 直接判定，不依赖本地标记 */
data class LoginState(val loggedIn: Boolean, val uid: String, val name: String)

/** 论坛业务接口 */
object HiApi {

    fun md5(input: String): String {
        val digest = MessageDigest.getInstance("MD5")
        val bytes = digest.digest(input.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder()
        for (b in bytes) sb.append(String.format("%02x", b))
        return sb.toString()
    }

    fun loadDocument(url: String, referer: String? = HiUrls.baseUrl): Document {
        val result = HiHttp.get(url, referer)
        return Jsoup.parse(result.body, result.url)
    }

    /** 页面里是否夹带 Cloudflare 挑战脚本 */
    fun isChallengeHtml(html: String): Boolean =
        html.contains("cf-chl-widget") ||
            html.contains("_cf_chl_opt") ||
            html.contains("challenge-platform") ||
            html.contains("Just a moment", true) ||
            html.contains("Attention Required", true)

    fun fetchThreadList(fid: String, page: Int): ThreadPage {
        val result = HiHttp.get(HiUrls.threadList(fid, page), HiUrls.baseUrl)
        return threadListFromHtml(result.body, result.url)
    }

    /** 解析板块帖子列表：OkHttp 与 WebView 两条通道共用同一套解析 */
    fun threadListFromHtml(html: String, url: String): ThreadPage {
        val doc = Jsoup.parse(html, url)
        val uid = HiParser.parseUid(doc)
        if (uid.isNotBlank() && uid != Prefs.uid) Prefs.uid = uid
        if (HiParser.isNoAuth(doc)) {
            throw NotLoggedInException("该版块需要登录后才能浏览")
        }
        return HiParser.parseThreadList(doc)
    }

    fun fetchThreadDetail(tid: String, page: Int): PostPage {
        val result = HiHttp.get(HiUrls.threadDetail(tid, page), HiUrls.baseUrl)
        return threadDetailFromHtml(result.body, result.url, tid)
    }

    /**
     * 解析帖子正文 HTML。[opAuthor] / [opUid] 是调用方已知道的楼主身份：
     * 首页解析后由 ThreadDetailPage 记住，翻到第 2 页及以后回传，用来继续给楼主的回帖打「楼主」标签。
     */
    fun threadDetailFromHtml(
        html: String,
        url: String,
        tid: String,
        opAuthor: String = "",
        opUid: String = ""
    ): PostPage {
        val doc = Jsoup.parse(html, url)
        val uid = HiParser.parseUid(doc)
        if (uid.isNotBlank() && uid != Prefs.uid) Prefs.uid = uid
        return HiParser.parseThreadDetail(doc, tid, opAuthor, opUid)
            ?: PostPage(tid, "", emptyList(), 1, 1, "")
    }

    /**
     * 从任意页面 HTML 判定登录态 —— 这是"登录后仍显示未登录"的核心修复点。
     * 之前的实现只认 OkHttp 通道的结果，手机网络下 OkHttp 常被 Cloudflare 挡住，
     * 于是浏览器里明明登录成功，软件却报未登录。现在 WebView 拿到的同一份 HTML
     * 也能判定，两条通道任一成功即视为已登录。
     */
    fun loginStateFromHtml(html: String, url: String): LoginState {
        if (isChallengeHtml(html)) return LoginState(false, "", "")
        val doc = Jsoup.parse(html, url)
        if (HiParser.isNoAuth(doc)) return LoginState(false, "", "")
        // Discuz 桌面模板：已登录才有 #umenu（cite a 为用户名）与「退出」链接
        val name = doc.select("#umenu cite a").text().trim()
            .ifBlank { doc.select(".postinfo a[href*=uid]").firstOrNull()?.text()?.trim().orEmpty() }
        val uid = HiParser.parseUid(doc)
        val hasLogout = doc.select("a[href*=action=logout]").isNotEmpty()
        val logged = name.isNotBlank() || uid.isNotBlank() || hasLogout
        if (logged) {
            if (uid.isNotBlank()) Prefs.uid = uid
            if (name.isNotBlank()) Prefs.username = name
            Prefs.webSession = true
        }
        return LoginState(logged, uid, name)
    }

    /** OkHttp 通道快速探测登录态；网络异常 / 被挑战时抛异常，由调用方降级到 WebView */
    fun probeLogin(): Boolean {
        val result = HiHttp.get(HiUrls.myThreads, HiUrls.baseUrl)
        if (isChallengeHtml(result.body)) throw CfChallengeException("Cloudflare 挑战")
        return loginStateFromHtml(result.body, result.url).loggedIn
    }

    /**
     * 当前会话是否仍是登录态。
     * 用「我的主题」这类必须登录的页面判定：站点首页常年被 Cloudflare 拦在 403，
     * 而且游客访问时不带 umenu，只能靠 NOAUTH 提示页反推。
     */
    fun checkLogin(): Boolean {
        val doc = loadDocument(HiUrls.myThreads)
        if (HiParser.isNoAuth(doc)) {
            Prefs.uid = ""
            return false
        }
        val uid = HiParser.parseUid(doc)
        val name = doc.select("#umenu cite a").firstOrNull()?.text()?.trim().orEmpty()
        if (uid.isBlank() && !HiHttp.cookies.hasCookie("cdb_auth")) return false
        if (uid.isNotBlank()) Prefs.uid = uid
        if (name.isNotBlank() && Prefs.username.isBlank()) Prefs.username = name
        return true
    }

    /**
     * 内嵌浏览器返回后调用：把 WebView 里的 Cookie 同步进 OkHttp，再验证一次登录态。
     * 这里的"完成"必须真正校验，否则会出现"浏览器里登了、软件里还是未登录"。
     */
    fun adoptWebSession(currentUrl: String? = null): Boolean {
        HiHttp.cookies.syncFromWebView(currentUrl ?: HiUrls.baseUrl)
        HiHttp.cookies.flushCookieManager()
        val doc = runCatching { loadDocument(HiUrls.myThreads) }.getOrNull() ?: return false
        if (HiParser.isNoAuth(doc)) return false
        val uid = HiParser.parseUid(doc)
        val name = doc.select("#umenu cite a").firstOrNull()?.text()?.trim().orEmpty()
        if (uid.isBlank() && !HiHttp.cookies.hasCookie("cdb_auth")) return false
        if (uid.isNotBlank()) Prefs.uid = uid
        if (name.isNotBlank()) Prefs.username = name
        Prefs.webSession = true
        return true
    }

    /**
     * Discuz 登录：先取 formhash，再提交 MD5 后的密码。
     * 注意站点被 Cloudflare 拦截时，logging.php 会直接返回挑战页，取不到 formhash，
     * 此时明确提示改走内嵌浏览器，不再含糊报"未获取到登录参数"。
     */
    fun login(username: String, rawPassword: String): LoginResult {
        val loginPage = try {
            HiHttp.get(HiUrls.loginFormHash, HiUrls.baseUrl)
        } catch (e: CfChallengeException) {
            return LoginResult(false, "站点要求 Cloudflare 验证，请改用「用内嵌浏览器登录」")
        }
        if (isChallengeHtml(loginPage.body)) {
            return LoginResult(false, "登录页被 Cloudflare 拦截，请点下方「用内嵌浏览器登录」")
        }
        val doc = Jsoup.parse(loginPage.body, loginPage.url)
        val formhash = doc.select("input[name=formhash]").attr("value").ifBlank {
            doc.select("input[name=m_formhash]").attr("value")
        }
        if (formhash.isBlank()) {
            return LoginResult(false, "登录页结构异常，未取到 formhash，请改用「用内嵌浏览器登录」")
        }
        val needSecCode = doc.select("input[name=seccodeverify]").size > 0 ||
            doc.select("img[src*=seccode]").size > 0
        if (needSecCode) {
            return LoginResult(false, "该站登录需要图形验证码，请改用「用内嵌浏览器登录」")
        }
        val sid = doc.select("input[name=sid]").attr("value")

        val fields = mutableMapOf(
            "formhash" to formhash,
            "referer" to HiUrls.baseUrl,
            "loginfield" to "username",
            "username" to username,
            "password" to md5(rawPassword),
            "questionid" to "0",
            "answer" to "",
            "cookietime" to "2592000"
        )
        if (sid.isNotBlank()) fields["sid"] = sid
        val resp = HiHttp.post(HiUrls.loginSubmit, fields, HiUrls.loginFormHash)
        val body = resp.body
        val ok = body.contains("login_success") ||
            body.contains("欢迎您回来") ||
            body.contains("现在将转入登录前页面")
        if (!ok) {
            val msg = when {
                body.contains("密码错误") || body.contains("用户名或密码") -> "用户名或密码不正确"
                body.contains("验证码") || body.contains("seccode") -> "需要验证码，请改用内嵌浏览器登录"
                body.contains("尝试次数") -> "登录失败次数过多，请稍后再试或改用内嵌浏览器"
                isChallengeHtml(body) -> "登录请求被 Cloudflare 拦截，请改用内嵌浏览器登录"
                else -> "登录未成功，建议改用「用内嵌浏览器登录」"
            }
            return LoginResult(false, msg)
        }
        Prefs.username = username
        Prefs.password = md5(rawPassword)
        // 让 WebView 也带上刚拿到的会话，避免两边状态不一致
        HiHttp.cookies.pushToWebView(HiUrls.baseUrl)
        val uid = runCatching { HiParser.parseUid(loadDocument(HiUrls.myThreads)) }.getOrDefault("")
        if (uid.isNotBlank()) Prefs.uid = uid
        Prefs.webSession = false
        return LoginResult(true, "登录成功")
    }


    // ────────────────────────────────────────────────────────────────
    // 登录态判定：本地 Cookie 优先，联网复核兜底
    // 「内嵌浏览器里登录成功、回到软件还显示未登录」的根因是只认 OkHttp 联网结果，
    // 而手机网络下 OkHttp 常被 Cloudflare 挡回挑战页。现在改为先看 Cookie。
    // ────────────────────────────────────────────────────────────────

    /** Discuz 的 cdb_uid Cookie 值形如 "12345" 或 "12345%09username" */
    fun uidFromCookie(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val head = raw.split("%09", "\t").firstOrNull().orEmpty()
        return Regex("(\\d{1,9})").find(head)?.groupValues?.get(1).orEmpty()
    }

    fun nameFromCookie(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val parts = raw.split("%09", "\t")
        return if (parts.size > 1) parts[1].trim() else ""
    }

    /** 纯本地判定：只看 Cookie，不联网，不会因为 Cloudflare 而误判 */
    fun localLoginState(url: String? = null): LoginState {
        val target = url ?: HiUrls.baseUrl
        HiHttp.cookies.syncFromWebView(target)
        HiHttp.cookies.flushCookieManager()

        val auth = HiHttp.cookies.cookieValue("cdb_auth")
        val uidCookie = HiHttp.cookies.cookieValue("cdb_uid")
        val uid = uidFromCookie(uidCookie).ifBlank { Prefs.uid }
        val name = nameFromCookie(uidCookie).ifBlank { Prefs.username }

        if (auth.isNullOrBlank()) return LoginState(false, "", "")
        if (uid.isNotBlank()) Prefs.uid = uid
        if (name.isNotBlank()) Prefs.username = name
        Prefs.webSession = true
        return LoginState(true, uid, name)
    }

    /**
     * 内嵌浏览器「完成」后的综合判定：
     * 1) 本地 Cookie 判定（离线也能成立）；
     * 2) Still 不成立就联网复核（能过 Cloudflare 时）；
     * 3) 仍不成立时由调用方再走 WebView 抓一次页面复核。
     */
    fun resolveLoginState(url: String? = null): LoginState {
        val local = localLoginState(url)
        if (local.loggedIn) return local
        return runCatching {
            val r = HiHttp.get(HiUrls.myThreads, HiUrls.baseUrl)
            loginStateFromHtml(r.body, r.url)
        }.getOrDefault(LoginState(false, "", ""))
    }

    /** 直接把一段页面 HTML 当作登录态依据（WebView 通道复核定用） */
    fun applyLoginHtml(html: String, url: String): LoginState {
        return loginStateFromHtml(html, url)
    }

    /** 站点首页 → 板块清单 */
    fun forumIndexFromHtml(html: String, url: String): List<Pair<String, List<com.marvis.hipda.model.Forum>>> {
        return HiParser.parseForumIndex(Jsoup.parse(html, url))
    }

    /**
     * 联网取当前账号昵称并落库。
     * 内嵌浏览器登录时只能拿到 Cookie，cdb_uid 里不一定带昵称（站点会做编码），
     * 所以菜单页打开时用 my.php 复核一次，把真实账号名写进 Prefs。
     */
    fun refreshAccountName(): String {
        if (!Prefs.isLoggedIn() && !hasSessionCookie()) return Prefs.username
        val html = runCatching {
            val r = HiHttp.get(HiUrls.myThreads, HiUrls.baseUrl)
            r.body
        }.getOrNull() ?: return Prefs.username
        val (name, uid) = HiParser.parseAccountName(Jsoup.parse(html))
        if (uid.isNotBlank()) Prefs.uid = uid
        if (name.isNotBlank()) Prefs.username = name
        return Prefs.username
    }

    fun accountNameFromHtml(html: String, url: String): String {
        val (name, uid) = HiParser.parseAccountName(Jsoup.parse(html, url))
        if (uid.isNotBlank()) Prefs.uid = uid
        if (name.isNotBlank()) Prefs.username = name
        return Prefs.username
    }

    /** 用已保存的凭据尝试静默恢复登录态（内嵌浏览器登录没有保存密码，只能靠 Cookie） */
    fun ensureLogin(): Boolean {
        if (!Prefs.isLoggedIn()) return false
        // 注意：Prefs.password 里存的是 MD5，不能再喂给 login()（会二次加密导致必然失败）。
        // 登录态只靠 Cookie 判断，Cookie 失效时引导用户重新登录。
        if (hasSessionCookie()) return true
        return runCatching { checkLogin() }.getOrDefault(false)
    }

    /** 本地是否持有论坛会话 Cookie */
    fun hasSessionCookie(): Boolean = !HiHttp.cookies.cookieValue("cdb_auth").isNullOrBlank()

    // ────────────────────────────────────────────────────────────────
    // 「我的」系列 / 搜索 / 短消息：都是站点网页表格，解析后交给单列界面渲染
    // ────────────────────────────────────────────────────────────────

    fun feed(url: String, tidFromPid: Boolean = false): com.marvis.hipda.model.FeedPage {
        val r = HiHttp.get(url, HiUrls.baseUrl)
        return feedFromHtml(r.body, r.url, tidFromPid)
    }

    fun feedFromHtml(html: String, url: String, tidFromPid: Boolean = false) =
        HiParser.parseFeedList(Jsoup.parse(html, url), tidFromPid)

    fun pmList(page: Int): com.marvis.hipda.model.PmPage {
        val r = HiHttp.get(HiUrls.sms(page), HiUrls.baseUrl)
        return pmFromHtml(r.body, r.url)
    }

    fun pmFromHtml(html: String, url: String) =
        HiParser.parsePmList(Jsoup.parse(html, url))

    fun pmChat(uid: String): com.marvis.hipda.model.PmChat {
        val r = HiHttp.get(HiUrls.pmChat(uid), HiUrls.baseUrl)
        return pmChatFromHtml(r.body, r.url, uid)
    }

    fun pmChatFromHtml(html: String, url: String, uid: String) =
        HiParser.parsePmChat(Jsoup.parse(html, url), uid)

    /** 抓发帖/回帖表单页，取出 formhash 与 posttime */
    fun formSpec(url: String): com.marvis.hipda.model.FormSpec {
        val r = HiHttp.get(url, HiUrls.baseUrl)
        return HiParser.parseFormSpec(Jsoup.parse(r.body, r.url), r.url)
    }

    fun formSpecFromHtml(html: String, url: String) =
        HiParser.parseFormSpec(Jsoup.parse(html, url), url)

    /**
     * 提交发帖 / 回帖。
     * 站点要求：formhash、posttime、message 必填；subject 仅发新帖需要；typeid 可空。
     */
    fun submitPost(
        spec: com.marvis.hipda.model.FormSpec,
        subject: String,
        message: String,
        typeId: String = ""
    ): com.marvis.hipda.model.PostResult {
        if (spec.formhash.isBlank()) return com.marvis.hipda.model.PostResult(false, "没取到 formhash，请重试")
        if (message.isBlank()) return com.marvis.hipda.model.PostResult(false, "内容不能为空")
        // 先原样带回站点表单的全部隐藏域（formhash/posttime/wysiwyg/notice* 等），再覆盖正文
        val fields = LinkedHashMap<String, String>(spec.hidden)
        fields["formhash"] = spec.formhash
        if (spec.posttime.isNotBlank()) fields["posttime"] = spec.posttime
        fields["wysiwyg"] = "0"
        fields["message"] = message
        fields["usesig"] = "1"
        if (spec.isNewThread) {
            fields["subject"] = subject.ifBlank { "无标题" }
            if (typeId.isNotBlank()) fields["typeid"] = typeId
            fields["topicsubmit"] = "发新话题"
        } else {
            fields["replysubmit"] = "回复帖子"
        }
        val action = spec.action.ifBlank {
            if (spec.isNewThread) HiUrls.newThreadSubmit(spec.fid) else HiUrls.replySubmit(spec.fid, spec.tid)
        }
        return try {
            val resp = HiHttp.post(action, fields, HiUrls.baseUrl)
            // 刚发的内容必须让缓存失效，否则回到列表/帖子页还会看到旧页面
            HiHttp.clearPageCache()
            HiParser.parsePostResult(resp.body, message)
        } catch (e: Exception) {
            com.marvis.hipda.model.PostResult(false, "提交失败：" + (e.message ?: "网络异常"))
        }
    }

    /** 抓楼层编辑表单页（post.php?action=edit&fid=..&tid=..&pid=..） */
    fun editSpec(url: String): com.marvis.hipda.model.FormSpec {
        val r = HiHttp.get(url, HiUrls.baseUrl)
        return HiParser.parseFormSpec(Jsoup.parse(r.body, r.url), r.url)
    }

    fun editSpecFromHtml(html: String, url: String) =
        HiParser.parseFormSpec(Jsoup.parse(html, url), url)

    /**
     * 提交楼层编辑。
     *
     * 站点实况（实测 post.php?action=edit）：
     *   action = post.php?action=edit&extra=&editsubmit=yes&mod=
     *   hidden  = formhash / posttime / wysiwyg / fid / tid / pid / page / iconid 等
     *   提交按钮 = name=editsubmit value=true，标题 input[name=subject]，正文 textarea[name=message]
     * 做法与发帖一致：整表隐藏域原样带回，只覆盖 subject / message，并显式补上 editsubmit。
     */
    fun submitEdit(
        spec: com.marvis.hipda.model.FormSpec,
        subject: String,
        message: String
    ): com.marvis.hipda.model.PostResult {
        if (spec.formhash.isBlank()) return com.marvis.hipda.model.PostResult(false, "没取到 formhash，请重试")
        if (message.isBlank()) return com.marvis.hipda.model.PostResult(false, "内容不能为空")
        val fields = LinkedHashMap<String, String>(spec.hidden)
        fields["formhash"] = spec.formhash
        if (spec.posttime.isNotBlank()) fields["posttime"] = spec.posttime
        fields["wysiwyg"] = "0"
        if (subject.isNotBlank()) fields["subject"] = subject
        fields["message"] = message
        fields["usesig"] = "1"
        fields["editsubmit"] = "true"
        val action = spec.action.ifBlank { spec.hint }
        if (action.isBlank()) return com.marvis.hipda.model.PostResult(false, "编辑表单地址缺失，请重试")
        return try {
            val resp = HiHttp.post(action, fields, HiUrls.baseUrl)
            // 楼层正文变了，帖子页与离线包都不能再给旧内容
            HiHttp.clearPageCache()
            HiParser.parseEditResult(resp.body)
        } catch (e: Exception) {
            com.marvis.hipda.model.PostResult(false, "提交失败：" + (e.message ?: "网络异常"))
        }
    }

    /** 抓报告表单页 */
    fun reportSpec(url: String): com.marvis.hipda.model.ReportSpec {
        val r = HiHttp.get(url, HiUrls.baseUrl)
        return HiParser.parseReportSpec(Jsoup.parse(r.body, r.url), r.url)
    }

    fun reportSpecFromHtml(html: String, url: String) =
        HiParser.parseReportSpec(Jsoup.parse(html, url), url)

    /**
     * 提交报告（举报）。整表隐藏域原样带回，再盖上理由与说明；
     * 成功与否按站点返回的提示文字判断（Discuz 成功页是「感谢您的报告…」一类文案）。
     */
    fun submitReport(
        spec: com.marvis.hipda.model.ReportSpec,
        reason: String,
        message: String
    ): com.marvis.hipda.model.PostResult {
        if (spec.formhash.isBlank()) return com.marvis.hipda.model.PostResult(false, "没取到 formhash，请重试")
        if (reason.isBlank() && message.isBlank()) {
            return com.marvis.hipda.model.PostResult(false, "请先选「推荐」或「举报」")
        }
        val fields = LinkedHashMap<String, String>(spec.hidden)
        fields["formhash"] = spec.formhash
        // 理由写在单选组字段（本站 name=type），意见写在多行框（本站 name=reason）
        if (reason.isNotBlank()) fields[spec.reasonField] = reason
        fields[spec.messageField] = message
        // 提交按钮的 name/value，Discuz 用它识别「提交」而不是预览
        fields["reportsubmit"] = "提交"
        val action = spec.action.ifBlank { return com.marvis.hipda.model.PostResult(false, "表单地址缺失，请重试") }
        return try {
            val resp = HiHttp.post(action, fields, action)
            val doc = Jsoup.parse(resp.body, action)
            // 站点提示页会把「[ 点击这里返回上一页 ]」「如果浏览器没有自动跳转，请点此链接」
            // 一起塞进提示块，客户端里点了没用，统一剔掉只留正文
            fun clean(t: String) = t.replace(Regex("\\[\\s*点击这里返回上一页\\s*\\]"), "")
                .replace(Regex("(如果|若)[^。！!]*?(自动跳转|没有跳转|无法跳转|没有反应)[^。！!]*[。！!]?"), "")
                .replace(Regex("(请|可)?(点此|点击此)(链接|跳转)[。！!]?"), "")
                .replace("4D4Y 提示信息", "")
                .replace(Regex("\\s+"), " ")
                .trim()
            val err = doc.select("div.alert_error").text().trim()
                .ifBlank {
                    Regex("id=\"ajaxerror\"[^>]*>(.*?)<", RegexOption.DOT_MATCHES_ALL)
                        .find(resp.body)?.groupValues?.get(1)?.trim().orEmpty()
                }
            if (err.isNotBlank()) {
                com.marvis.hipda.model.PostResult(false, clean(err))
            } else {
                // 成功页把站点原文（如「感谢您的报告，我们会尽快处理」）直接反馈给用户；
                // 正文优先取 #messageleft，其余先摘掉跳转按钮块与链接再取文本
                val okDoc = doc.clone()
                okDoc.select("p.alert_btnleft, a").remove()
                val body = doc.select("#messageleft").text().trim()
                val okText = body.ifBlank {
                    okDoc.select("div.alert_right, div.alert_info, div.fcontent").text().trim()
                }
                com.marvis.hipda.model.PostResult(true, clean(okText).ifBlank { "报告已提交" })
            }
        } catch (e: Exception) {
            com.marvis.hipda.model.PostResult(false, "提交失败：" + (e.message ?: "网络异常"))
        }
    }

    // ────────────────────────────────────────────────────────────────
    // 收藏帖子（Discuz! 7.2 的 my.php?item=favorites）
    // ────────────────────────────────────────────────────────────────

    /**
     * 收藏所需的信息。
     * formhash 从帖子详情页取（登录后每页都有，快速回复表单里就带着）。
     * addUrl / deleteUrl 是页面里真实的「收藏 / 取消收藏」链接：
     * 各站模板的地址写法不完全一样，优先照抄站点给的链接，没有才按 7.2 的规则拼。
     */
    class FavSpec(
        val addUrl: String,
        val deleteUrl: String,
        val formhash: String,
        val favorited: Boolean
    )

    fun favoriteSpec(tid: String): FavSpec {
        val pageUrl = HiUrls.threadDetail(tid, 1)
        val r = HiHttp.get(pageUrl, HiUrls.baseUrl)
        val doc = Jsoup.parse(r.body, r.url)
        var addUrl = ""
        var delUrl = ""
        doc.select("a[href]").forEach { a ->
            val href = a.attr("href").trim()
            if (!href.contains("item=favorites")) return@forEach
            val full = when {
                href.startsWith("http") -> href
                href.startsWith("/forum/") -> HiUrls.baseUrl + href.removePrefix("/forum/")
                href.startsWith("/") -> r.url.substringBefore("/forum/") + href
                else -> HiUrls.baseUrl + href
            }
            if (href.contains("action=delete") || href.contains("op=delete")) {
                if (delUrl.isBlank()) delUrl = full
            } else if (href.contains("action=add")) {
                if (addUrl.isBlank()) addUrl = full
            }
        }
        var formhash = doc.select("input[name=formhash]").attr("value").trim()
        if (formhash.isBlank()) {
            formhash = Regex("formhash=([0-9A-Za-z]{8})").find(r.body)?.groupValues?.get(1).orEmpty()
        }
        val text = doc.text()
        val favorited = delUrl.isNotBlank() || text.contains("取消收藏")
        return FavSpec(addUrl, delUrl, formhash, favorited)
    }

    /** 收藏本帖 */
    fun addFavorite(spec: FavSpec, tid: String): com.marvis.hipda.model.PostResult {
        val pageUrl = HiUrls.threadDetail(tid, 1)
        var url = spec.addUrl
        if (url.isBlank()) {
            if (spec.formhash.isBlank()) {
                return com.marvis.hipda.model.PostResult(false, "没取到 formhash，请先刷新帖子再试")
            }
            url = HiUrls.favoriteAdd(tid, spec.formhash)
        }
        return try {
            val resp = HiHttp.get(url, pageUrl)
            HiHttp.clearPageCache()
            val body = resp.body
            val saidOk = body.contains("收藏成功") || body.contains("favorite_succeed") ||
                body.contains("succeedhandle_favorite") || body.contains("showDialog")
            // 站点提示页形态不稳定（inajax 片段 / 跳转页 / 静默成功），必要时回查收藏列表
            if (saidOk || rereadFavorited(tid)) {
                com.marvis.hipda.model.PostResult(true, "已收藏本帖")
            } else {
                com.marvis.hipda.model.PostResult(false, "收藏没成功：" + tipOf(body))
            }
        } catch (e: Exception) {
            com.marvis.hipda.model.PostResult(false, "收藏失败：" + (e.message ?: "网络异常"))
        }
    }

    /** 取消收藏 */
    fun removeFavorite(spec: FavSpec, tid: String): com.marvis.hipda.model.PostResult {
        var url = spec.deleteUrl
        if (url.isBlank()) {
            if (spec.formhash.isBlank()) {
                return com.marvis.hipda.model.PostResult(false, "没取到 formhash，请先刷新帖子再试")
            }
            url = HiUrls.favoriteDelete(tid, spec.formhash)
        }
        return try {
            val resp = HiHttp.get(url, HiUrls.threadDetail(tid, 1))
            HiHttp.clearPageCache()
            val body = resp.body
            val saidOk = body.contains("删除成功") || body.contains("操作成功") ||
                body.contains("succeedhandle_favorite") || body.contains("showDialog")
            if (saidOk || !rereadFavorited(tid)) {
                com.marvis.hipda.model.PostResult(true, "已取消收藏")
            } else {
                com.marvis.hipda.model.PostResult(false, "取消收藏没成功：" + tipOf(body))
            }
        } catch (e: Exception) {
            com.marvis.hipda.model.PostResult(false, "取消收藏失败：" + (e.message ?: "网络异常"))
        }
    }

    /**
     * 站点失败时都给一句人话（提示页 / inajax 片段里）：
     * 抠出来直接给用户看，比固定的「请稍后重试」有用得多。
     */
    private fun tipOf(body: String): String {
        val patterns = listOf(
            Regex("id=\"ajaxerror\"[^>]*>(.*?)</", RegexOption.DOT_MATCHES_ALL),
            Regex("id=\"messagetext\"[^>]*>(.*?)</p>", RegexOption.DOT_MATCHES_ALL),
            Regex("class=\"alert_error\"[^>]*>(.*?)</div>", RegexOption.DOT_MATCHES_ALL)
        )
        for (re in patterns) {
            val t = re.find(body)?.groupValues?.get(1)
                ?.replace(Regex("<[^>]+>"), "")?.trim()
            if (!t.isNullOrBlank()) return t.take(60)
        }
        return "站点没有返回成功，请稍后重试"
    }

    /** 收藏页回查：第一页里看得到该 tid 即视为已收藏 */
    private fun rereadFavorited(tid: String): Boolean {
        return try {
            val r = HiHttp.get(HiUrls.myFavorites(1), HiUrls.baseUrl)
            Regex("tid=" + Regex.escape(tid) + "(?!\\d)").containsMatchIn(r.body)
        } catch (e: Exception) {
            false
        }
    }

    // ────────────────────────────────────────────────────────────────
    // 短消息回复 + 帖子预取
    // ────────────────────────────────────────────────────────────────

    /**
     * 回复短消息。
     * 站点链路（已实测会话页 form#pmform）：POST 到
     * pm.php?action=send&uid=<对方uid>&pmsubmit=yes&infloat=yes，
     * 必带 formhash / handlekey=pmreply / lastdaterange / message，收件人由 uid 承载。
     *
     * <p>成功/失败的判定依据来自 2026-12 对真实 pm.php 响应的抓取核对：</p>
     * <ul>
     *   <li>发送成功：HTTP 200 + XML/CDATA，CDATA 里就是新插入的那条消息节点
     *       <code>&lt;li id="pm_10431074" class="s_clear self"&gt;…&lt;div class="summary"&gt;消息正文&lt;/div&gt;</code>，
     *       全篇没有 ajaxerror / alert_error / messagehandle_pmreply，也<b>不会</b>出现
     *       pm_send_succeed、appendpmnode —— 那两个只在会话页模板 JS 里，POST 响应里没有。</li>
     *   <li>发送失败：站点回调 <code>messagehandle_pmreply('0', '原因')</code>，
     *       整页模式还带 <code>class="alert_error"</code>；给自己发消息时返回
     *       「您不能给自己发消息，请返回修改。」。</li>
     * </ul>
     *
     * <p>所以老代码只认 pm_send_succeed / appendpmnode，真实成功的响应一个都不匹配，
     * 就会掉进「站点没有返回成功标志」——这正是用户遇到的「明明发出去了却报失败」。
     * 现在的顺序是：站点给出的失败原因优先 → 已知限制文案 → 新消息节点等成功特征 →
     * 都没命中时回读会话页核对正文是否真的落库。</p>
     */
    fun sendPm(
        uid: String,
        formhash: String,
        message: String,
        hidden: Map<String, String> = emptyMap()
    ): com.marvis.hipda.model.PostResult {
        if (uid.isBlank()) return com.marvis.hipda.model.PostResult(false, "收件人 uid 缺失")
        if (message.isBlank()) return com.marvis.hipda.model.PostResult(false, "内容不能为空")
        if (formhash.isBlank()) return com.marvis.hipda.model.PostResult(false, "没取到 formhash，请重试")
        // 原表单隐藏域先铺底，再盖上必须项 —— 站点要求的字段一个都不落
        val fields = LinkedHashMap<String, String>(hidden)
        fields["formhash"] = formhash
        fields["handlekey"] = "pmreply"
        if (!fields.containsKey("lastdaterange")) fields["lastdaterange"] = ""
        fields["message"] = message
        return try {
            // Referer 用会话页本身：与浏览器里点「发送」时发出的请求一致
            val resp = HiHttp.post(HiUrls.pmReplySubmit(uid), fields, HiUrls.pmChat(uid))
            val body = resp.body
            val reason = pmReplyFailReason(body)
            when {
                // 站点明确说了失败原因（权限 / 频繁 / 验证码 / 不能发给自己…），直接转成人话
                reason != null -> com.marvis.hipda.model.PostResult(false, reason)
                // 成功判定放在关键词之前：成功响应会把刚发的正文回显在 CDATA 里，
                // 正文里恰好有「太快」「验证码」这类词时不能误判成失败
                pmReplySucceeded(body) -> {
                    HiHttp.clearPageCache()
                    com.marvis.hipda.model.PostResult(true, "已发送")
                }
                else -> {
                    val hint = pmReplyLimitHint(body)
                    if (hint != null) {
                        com.marvis.hipda.model.PostResult(false, hint)
                    } else {
                        // 响应既无失败证据也无成功特征（站点换模板、被中间页拦住等）：
                        // 回读会话页核对这条消息在不在，避免把已发送误判成失败
                        val landed = pmReplyLanded(uid, message)
                        if (landed) {
                            HiHttp.clearPageCache()
                            com.marvis.hipda.model.PostResult(true, "已发送")
                        } else {
                            com.marvis.hipda.model.PostResult(
                                false,
                                "站点没给出明确结果，会话里也没看到这条消息。稍后刷新看看，或改用浏览器确认。"
                            )
                        }
                    }
                }
            }
        } catch (e: CfChallengeException) {
            com.marvis.hipda.model.PostResult(false, "站点要求 Cloudflare 验证，请先完成验证。")
        } catch (e: Exception) {
            com.marvis.hipda.model.PostResult(false, "发送失败：" + (e.message ?: "网络异常"))
        }
    }

    /**
     * 从 pm.php 的回复响应里提取站点**明确给出**的失败原因，没有失败证据时返回 null。
     * 覆盖两种真实形态：inajax 的 XML/CDATA 回调 messagehandle_pmreply('0', 原因)、
     * 整页模式的 class="alert_error" / id="ajaxerror"。
     */
    private fun pmReplyFailReason(body: String): String? {
        // ① messagehandle_pmreply('0', '原因') —— 站点失败回调用法（实测给自己发消息返回的就是它）
        Regex("""messagehandle_pmreply\(\s*['"]0['"]\s*,\s*'([^']*)'""")
            .find(body)?.groupValues?.get(1)
            ?.let { return pmFriendly(it) }
        Regex("""messagehandle_pmreply\(\s*['"]0['"]\s*,\s*"([^"]*)"""")
            .find(body)?.groupValues?.get(1)
            ?.let { return pmFriendly(it) }
        // ② class="alert_error" 里的整段文字
        Regex("""<div class="alert_error">(.*?)</div>""", RegexOption.DOT_MATCHES_ALL)
            .find(body)?.groupValues?.get(1)
            ?.let { pmText(it) }?.takeIf { it.isNotBlank() }
            ?.let { return pmFriendly(it) }
        // ③ id="ajaxerror"（Discuz 老版 ajax 错误容器）
        Regex("""id="ajaxerror"[^>]*>(.*?)</""", RegexOption.DOT_MATCHES_ALL)
            .find(body)?.groupValues?.get(1)
            ?.let { pmText(it) }?.takeIf { it.isNotBlank() }
            ?.let { return pmFriendly(it) }
        return null
    }

    /**
     * 站点没走回调、直接把限制文案吐在页面上时的兜底识别（频率 / 验证码 / 登录失效 / 权限）。
     * 只在响应里没有成功特征时才调用，避免把回显正文里的词误判成失败。
     */
    private fun pmReplyLimitHint(body: String): String? {
        val plain = pmText(body)
        if (plain.contains("太快") || plain.contains("两次发送短消息")) return "两次发送间隔太短，请稍后再试。"
        if (plain.contains("验证码") || plain.contains("seccode")) return "站点要求填验证码，请到网页端发送这条消息。"
        if (plain.contains("没有登录") || plain.contains("请先登录") || plain.contains("登录后才能")) {
            return "登录状态失效了，请重新登录后再发。"
        }
        if (plain.contains("不能给自己发消息")) return "不能给自己发消息。"
        if (plain.contains("权限") || plain.contains("不允许") || plain.contains("禁止")) {
            return "站点不允许这次发送：" + plain.take(80)
        }
        return null
    }

    /** 响应里是否出现了「这条消息已经进会话」的成功特征 */
    private fun pmReplySucceeded(body: String): Boolean {
        // 实测成功响应：CDATA 中的新消息节点 <li id="pm_10431074" class="s_clear self">
        if (Regex("""<li id="pm_\d+"[^>]*class="[^"]*s_clear""").containsMatchIn(body)) return true
        // 其他站点模板下可能出现过的标志，保留兼容
        if (body.contains("pm_send_succeed") || body.contains("appendpmnode")) return true
        if (body.contains("succeedhandle_pm")) return true
        if (Regex("""messagehandle_pmreply\(\s*['"]1['"]""").containsMatchIn(body)) return true
        // 整页模式：站点把会话重新渲染出来，且里面已经带上了刚发的这条
        if (body.contains("id=\"pmform\"") && body.contains("class=\"s_clear self\"")) return true
        return false
    }

    /** 回读会话页，核对刚发的正文是否真的落库（只用于响应无法判定时的兜底） */
    private fun pmReplyLanded(uid: String, message: String): Boolean {
        return try {
            val html = HiHttp.get(HiUrls.pmChat(uid), HiUrls.baseUrl).body
            pmLanded(html, message)
        } catch (e: Exception) {
            false
        }
    }

    private fun pmLanded(html: String, message: String): Boolean {
        val raw = message.trim()
        if (raw.isEmpty()) return false
        val escaped = raw.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\"", "&quot;").replace("'", "&#39;")
        val probe = if (raw.length > 24) raw.substring(0, 24) else raw
        val probeEscaped = if (escaped.length > 24) escaped.substring(0, 24) else escaped
        val flat = html.replace(Regex("\\s+"), " ")
        return flat.contains(probe) || flat.contains(probeEscaped)
    }

    /** 去标签 + 反转义 + 去掉 CDATA 包裹，得到可读文字 */
    private fun pmText(html: String): String = html
        .replace("<![CDATA[", " ")
        .replace("]]>", " ")
        .replace(Regex("(?is)<script.*?</script>"), " ")
        .replace(Regex("<[^>]+>"), " ")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace(Regex("\\s+"), " ")
        .trim()

    /** 把站点原话收敛成一句人话；站点原话本身够清楚时原样用 */
    private fun pmFriendly(reason: String): String {
        val text = reason.trim().trimEnd('。', '.', '!', '！')
        if (text.isEmpty()) return "发送失败，请稍后重试。"
        return when {
            text.contains("太快") || text.contains("两次发送") -> "两次发送间隔太短，请稍后再试。"
            text.contains("验证码") -> "站点要求填验证码，请到网页端发送这条消息。"
            text.contains("没有登录") || text.contains("请先登录") -> "登录状态失效了，请重新登录后再发。"
            else -> text + "。"
        }
    }

    /**
     * 预取帖子第 1 页 HTML 到页面短缓存：列表上停留的这几秒把前几个帖子先拉下来，
     * 用户点进去时 loadHtml 直接命中缓存，省掉一次完整往返。
     * 只下载不解析，失败（含 Cloudflare 挑战）静默放弃，不影响当前页面。
     */
    fun prefetchHtml(url: String) {
        if (HiHttp.cachedPage(url) != null) return
        if (HiHttp.justChallenged() && !HiHttp.hasCfClearance()) return
        try {
            // quiet：预取撞到挑战就静默放弃，不影响主流程的 OkHttp / WebView 选择
            val r = HiHttp.get(url, HiUrls.baseUrl, quiet = true)
            if (r.code == 200 && r.body.length > 600 && !isChallengeHtml(r.body)) {
                HiHttp.putPage(url, r.body)
            }
        } catch (ignored: Throwable) {
        }
    }
}
