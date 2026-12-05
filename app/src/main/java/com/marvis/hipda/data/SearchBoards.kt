package com.marvis.hipda.data

/**
 * 高级搜索可选的版块表。
 *
 * <p>数据来源：登录态 search.php 高级搜索表单里的 <select name="srchfid[]" multiple>，
 * 2026-12 实测共 22 个真实版块（另有一个 option value="all" 表示全部版块）。
 * 站点首页 / 「跳转到」菜单只列 19 个，Hello Foleo(54)、巨硬拼音输入法(53)、
 * 1·26来电门(52) 三个老版块只出现在搜索表单里，所以这里按搜索表单单独维护，
 * 不与 Forums.CATALOG 混用，避免影响发帖选版块。</p>
 *
 * <p>fid 全部为站点真实值，禁止臆造；分组顺序按论坛实际版区排列。</p>
 */
object SearchBoards {

    class Item(
        val fid: String,
        val name: String,
        val group: String,
        /** 缩进层级：1 表示子版（如「已完成交易」挂在交易服务区下） */
        val level: Int = 0
    )

    const val G_TECH = "技术版区"
    const val G_LIFE = "生活版区"
    const val G_TRADE = "交易服务区"

    /** 分组显示顺序 */
    val GROUP_ORDER = listOf(G_TECH, G_LIFE, G_TRADE)

    val ALL: List<Item> = listOf(
        // 技术版区
        Item("7", "Geek Talks · 奇客怪谈", G_TECH),
        Item("62", "Joggler", G_TECH),
        Item("9", "Smartphone", G_TECH),
        Item("56", "iPhone, iPod Touch，iPad", G_TECH),
        Item("60", "Android, Chrome, & Google", G_TECH),
        Item("12", "PalmOS ，Treo", G_TECH),
        Item("54", "Hello Foleo", G_TECH),
        Item("53", "巨硬拼音输入法", G_TECH),
        Item("40", "Palm芝麻宝典", G_TECH),
        Item("52", "1·26来电门", G_TECH),
        Item("22", "麦客爱苹果", G_TECH),
        Item("14", "Windows Mobile，PocketPC，HPC", G_TECH),
        Item("50", "DC,NB,MP3,Gadgets...", G_TECH),
        // 生活版区
        Item("2", "Discovery", G_LIFE),
        Item("70", "俄乌战争", G_LIFE),
        Item("64", "只讨论2.0", G_LIFE),
        Item("24", "意欲蔓延", G_LIFE),
        Item("23", "随笔与个人文集", G_LIFE),
        Item("25", "吃喝玩乐", G_LIFE),
        Item("51", "La Femme", G_LIFE),
        // 交易服务区（含子版）
        Item("6", "Buy & Sell 交易服务区", G_TRADE),
        Item("63", "已完成交易", G_TRADE, level = 1)
    )

    fun grouped(): List<Pair<String, List<Item>>> =
        GROUP_ORDER.map { group -> group to ALL.filter { it.group == group } }
            .filter { it.second.isNotEmpty() }

    /** 按站点表单顺序（fid 升序不适用，保持抓取顺序）：这里返回 fid 集合供选版块校验 */
    val FIDS: Set<String> = ALL.map { it.fid }.toSet()
}
