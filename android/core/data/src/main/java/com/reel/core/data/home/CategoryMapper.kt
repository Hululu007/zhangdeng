package com.reel.core.data.home

import com.reel.core.model.MediaKind

data class CategoryClassification(
    val unifiedCategory: String,
    val isShortDrama: Boolean
)

/**
 * Maps heterogeneous source categories into unified Home channels (Appendix §5).
 * Short dramas / comic dramas are isolated into their own section and bypass TMDB.
 */
object CategoryMapper {
    private val ANIME_CATEGORY_KEYWORDS = listOf(
        "动漫", "动画", "国漫", "日漫", "美漫", "韩漫", "番剧", "年番", "新番", "ova",
        "国产动漫", "日本动漫", "欧美动漫", "3d动画", "3d动漫", "动态漫", "动漫电影", "动画电影", "动画片", "少儿", "卡通"
    )
    private val ANIME_TITLE_KEYWORDS = listOf(
        "年番", "剧场版", "番外篇", "特别篇ova", "国漫", "动画版", "3d动画", "动态漫",
        "开心锤锤", "火旺",
        "吞噬星空", "斗破苍穹", "斗罗大陆", "完美世界", "凡人修仙传", "仙逆", "遮天",
        "神印王座", "一念永恒", "星辰变", "武动乾坤", "沧元图", "牧神记", "师兄啊师兄",
        "大主宰", "灵笼", "画江湖", "不良人", "一人之下", "狐妖小红娘", "镇魂街",
        "秦时明月", "天行九歌", "百炼成神", "炼气十万年", "武神主宰", "灵剑尊",
        "万界独尊", "万界仙踪", "独步逍遥", "逆天邪神", "永生", "元尊", "剑来",
        "斩神", "大理寺日志", "时光代理人", "雾山五行", "刺客伍六七", "伍六七",
        "名侦探柯南", "海贼王", "航海王", "火影忍者", "蜡笔小新", "哆啦a梦",
        "熊出没", "喜羊羊", "猪猪侠", "汪汪队", "小猪佩奇", "宝宝巴士", "超级飞侠",
        "奥特曼", "假面骑士"
    )
    private val SHORT_DRAMA_KEYWORDS = listOf(
        "短剧", "微短剧", "爽剧", "爽文", "女频", "男频", "漫剧", "漫短", "ai漫", "竖屏剧",
        "甜宠短", "古装仙侠", "现代都市", "年代穿越", "脑洞悬疑", "反转爽", "都市脑洞", "重生民国",
        "女频恋爱", "萌宝", "情感短", "都市情感短"
    )
    private val SHORT_DRAMA_TITLE_TROPES = listOf(
        "闪婚", "替嫁", "休夫", "退婚", "离婚后", "真千金", "假千金", "带球跑", "追妻", "火葬场",
        "总裁", "霸总", "豪门", "娇妻", "小娇妻", "奶爸", "首富", "千亿", "战神", "龙王", "仙帝", "女帝", "下山",
        "出狱", "神医", "马甲", "团宠", "偏宠", "独宠", "娇宠", "甜宠", "穿书", "读心", "签到", "系统",
        "老太", "白月光", "协议婚姻", "先婚后爱", "京圈", "港圈", "黑莲花", "疯批", "大佬",
        "萌宝", "复仇", "逆袭", "打脸", "重生", "穿越"
    )
    private val STRONG_SHORT_DRAMA_MARKERS = listOf(
        "偏宠", "独宠", "娇宠", "闪婚", "替嫁", "带球跑", "追妻", "火葬场", "真千金", "假千金",
        "协议婚姻", "先婚后爱", "小娇妻", "霸总", "京圈", "港圈", "穿书", "读心", "休夫", "退婚",
        "离婚后", "团宠", "黑莲花", "疯批", "奶爸", "龙王", "仙帝", "短剧", "微短剧", "ai漫剧"
    )
    private val EPISODE_COUNT_REGEX = Regex("(?:全|共|更新至|第)\\s*(\\d{2,3})\\s*集")
    private val DOMESTIC_REGIONS = listOf("中国", "大陆", "内地", "国产", "香港", "台湾", "华语", "港台", "陆剧", "港剧", "台剧")
    private val OVERSEAS_REGIONS = listOf(
        "美国", "欧美", "英国", "法国", "德国", "意大利", "西班牙", "俄罗斯", "加拿大",
        "澳大利亚", "澳洲", "新西兰", "瑞士", "瑞典", "挪威", "丹麦", "荷兰", "比利时",
        "波兰", "捷克", "韩国", "日本", "泰国", "印度", "新加坡", "马来西亚", "越南",
        "印尼", "菲律宾", "巴西", "墨西哥", "阿根廷", "土耳其", "伊朗", "以色列",
        "海外", "国外", "日韩", "美剧", "韩剧", "日剧", "泰剧", "欧美剧", "海外剧", "欧美片", "日韩剧"
    )
    private val EXPLICIT_MOVIE_CATEGORIES = listOf(
        "电影", "动作片", "喜剧片", "爱情片", "科幻片", "恐怖片", "剧情片", "战争片",
        "悬疑片", "犯罪片", "灾难片", "武侠片", "奇幻片", "冒险片", "惊悚片", "传记片",
        "历史片", "家庭片", "电影片", "邵氏", "院线", "movie"
    )
    private val EXPLICIT_SERIES_CATEGORIES = listOf(
        "电视剧", "剧集", "连续剧", "国产剧", "大陆剧", "陆剧", "港剧", "香港剧",
        "台剧", "台湾剧", "韩剧", "韩国剧", "日剧", "日本剧", "美剧", "欧美剧",
        "泰剧", "泰国剧", "海外剧", "网剧", "古装剧", "现代剧", "悬疑剧"
    )

    fun isExplicitMovieCategory(rawCategory: String): Boolean {
        val lower = rawCategory.lowercase()
        return EXPLICIT_MOVIE_CATEGORIES.any { lower.contains(it) }
    }

    fun isExplicitSeriesCategory(rawCategory: String): Boolean {
        val lower = rawCategory.lowercase()
        return EXPLICIT_SERIES_CATEGORIES.any { lower.contains(it) }
    }

    fun isDomesticRegionText(region: String, rawCategory: String = ""): Boolean {
        val regLower = region.lowercase()
        val catLower = rawCategory.lowercase()
        return DOMESTIC_REGIONS.any { regLower.contains(it) || catLower.contains(it) }
    }

    fun isOverseasRegionText(region: String, rawCategory: String = ""): Boolean {
        val regLower = region.lowercase()
        val catLower = rawCategory.lowercase()
        return OVERSEAS_REGIONS.any { regLower.contains(it) || catLower.contains(it) }
    }

    private val BILIBILI_KEYWORDS = listOf("哔哩", "bilibili", "b站", "hdslb")
    private val SPORTS_CATEGORY_KEYWORDS = listOf(
        "体育", "赛事", "足球", "篮球", "球赛", "电竞", "拳击", "格斗", "排球", "网球",
        "乒乓", "羽毛球", "赛车", "台球", "斯诺克", "nba", "cba", "ufc", "wwe",
        "英超", "西甲", "意甲", "德甲", "法甲", "欧冠", "中超", "亚冠", "世界杯", "欧洲杯"
    )
    private val SPORTS_TITLE_REGEX = Regex(
        "(?:\\d{1,2}月\\d{1,2}日.*?(?:赛季|常规赛|季后赛|联赛|杯赛|总决赛|全场|录像|集锦|回放|vs|对阵))" +
            "|(?:\\d{2,4}[-–/]\\d{2,4}赛季)" +
            "|(?:(?:nba|cba|wba|ufc|wwe|f1|英超|西甲|意甲|德甲|法甲|欧冠|欧联|中超|亚冠|世预赛|世界杯|欧洲杯|美洲杯|常规赛|季后赛|总决赛|全明星赛|斯诺克|乒乓球|羽毛球|网球公开赛))" +
            "|(?:[\\u4e00-\\u9fa5a-zA-Z0-9]{2,}\\s*vs\\s*[\\u4e00-\\u9fa5a-zA-Z0-9]{2,}.*?(?:全场|录像|集锦|回放|常规赛|季后赛|联赛|杯|轮|男篮|女篮|男足|女足|女排|国足))",
        RegexOption.IGNORE_CASE
    )
    private val RANK_PLACEHOLDER_REGEX = Regex(
        "(必看榜|热播榜|新剧榜|飙升榜|人气榜|推荐榜|热搜榜|完结榜|收藏榜|口碑榜|好评榜|免费榜|畅销榜|经典榜|总榜|排行榜|榜单$|[\\-—·].*榜$)"
    )

    fun isAnimeOrDonghua(rawCategory: String, title: String = ""): Boolean {
        val catLower = rawCategory.lowercase()
        val titleLower = title.lowercase()
        // Allow genuine short-drama "漫剧" / "ai漫剧" unless title explicitly marks 年番/剧场版
        if (ANIME_TITLE_KEYWORDS.any { titleLower.contains(it) }) return true
        if (catLower.contains("漫剧") || catLower.contains("ai漫")) return false
        return ANIME_CATEGORY_KEYWORDS.any { catLower.contains(it) }
    }

    fun isLikelyShortDrama(rawCategory: String, title: String = "", remarks: String = ""): Boolean {
        val catLower = rawCategory.lowercase()
        val titleLower = title.lowercase()
        val combined = "$catLower $titleLower"
        if (isBilibiliText(combined)) return false
        if (isAnimeOrDonghua(rawCategory, title)) return false
        if (SHORT_DRAMA_KEYWORDS.any { catLower.contains(it) }) return true
        if (STRONG_SHORT_DRAMA_MARKERS.any { titleLower.contains(it) }) return true
        val epCount = EPISODE_COUNT_REGEX.find(remarks)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val hasTrope = SHORT_DRAMA_TITLE_TROPES.any { title.contains(it) }
        val isExplicitNonShortCat = catLower.contains("动漫") || catLower.contains("动画") ||
            catLower.contains("国漫") || catLower.contains("日漫") || catLower.contains("番剧") ||
            catLower.contains("少儿") || catLower.contains("综艺") ||
            catLower.contains("电视剧") || catLower.contains("国产剧") || catLower.contains("连续剧")
        // Micro-dramas are typically 50..130 episodes (never ongoing 150+ ep donghua/anime)
        if (epCount != null && epCount in 50..130 && hasTrope && !isExplicitNonShortCat) return true
        if (epCount != null && epCount in 65..130 && !isExplicitNonShortCat &&
            (remarks.contains("全") || remarks.contains("完结"))
        ) {
            return true
        }
        // Mislabeled as movie/blank category with "已完结/完结" + micro-drama title tropes
        if (hasTrope && (remarks.contains("完结") || remarks.contains("全集")) &&
            (catLower.isBlank() || catLower.contains("电影") || catLower.contains("剧情") || catLower.contains("爱情"))
        ) {
            return true
        }
        return false
    }

    fun isBilibiliText(text: String): Boolean {
        val lower = text.lowercase()
        return BILIBILI_KEYWORDS.any { lower.contains(it) }
    }

    fun isHongGuoSite(siteKey: String, siteName: String, api: String = ""): Boolean {
        val t = "$siteKey $siteName $api".lowercase()
        return t.contains("hongguo") || t.contains("红果") || t.contains("小红")
    }

    fun isShortDramaSite(siteKey: String, siteName: String): Boolean {
        val t = "$siteKey $siteName".lowercase()
        if (t.contains("听书") || isBilibiliText(t) || isHongGuoSite(siteKey, siteName)) return false
        return t.contains("短剧") || t.contains("漫剧") || t.contains("漫短") ||
            t.contains("duanju") || t.contains("manju")
    }

    fun isSportsOrLiveMatch(rawCategory: String, title: String = ""): Boolean {
        val catLower = rawCategory.lowercase()
        if (SPORTS_CATEGORY_KEYWORDS.any { catLower.contains(it) }) return true
        val t = title.trim()
        if (t.isEmpty()) return false
        return SPORTS_TITLE_REGEX.containsMatchIn(t)
    }

    fun isRankListPlaceholderTitle(title: String): Boolean {
        val t = title.trim()
        if (t.isEmpty()) return false
        return RANK_PLACEHOLDER_REGEX.containsMatchIn(t)
    }

    fun classify(rawCategory: String, region: String, kind: MediaKind, title: String = ""): CategoryClassification {
        val catLower = rawCategory.lowercase()
        val regLower = region.lowercase()
        val combined = "$catLower $title".lowercase()

        if (isSportsOrLiveMatch(rawCategory, title)) {
            return CategoryClassification(unifiedCategory = "体育赛事", isShortDrama = false)
        }
        if (isAnimeOrDonghua(rawCategory, title) || kind == MediaKind.ANIME) {
            return CategoryClassification(unifiedCategory = "动漫", isShortDrama = false)
        }
        if (!isBilibiliText(combined) && SHORT_DRAMA_KEYWORDS.any { combined.contains(it) }) {
            return CategoryClassification(unifiedCategory = "短剧漫剧", isShortDrama = true)
        }
        if (catLower.contains("综艺") || kind == MediaKind.VARIETY) {
            return CategoryClassification(unifiedCategory = "综艺", isShortDrama = false)
        }
        if (catLower.contains("纪录") || catLower.contains("记录片") || kind == MediaKind.DOCUMENTARY) {
            return CategoryClassification(unifiedCategory = "纪录片", isShortDrama = false)
        }
        val isDomestic = isDomesticRegionText(regLower, catLower)
        val isOverseas = isOverseasRegionText(regLower, catLower)

        return when {
            isDomestic && kind == MediaKind.MOVIE -> CategoryClassification("国产电影", false)
            isDomestic -> CategoryClassification("国产剧", false)
            isOverseas -> CategoryClassification("海外影视", false)
            else -> CategoryClassification("其他", false)
        }
    }
}
