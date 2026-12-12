package com.booknext.app.ai

enum class GoldenBookTier {
    SHORT,
    MEDIUM,
    LONG,
}

enum class GoldenQueryKind {
    IDENTITY,
    ALIAS,
    PARAPHRASE,
    RELATION,
    CAUSAL,
    SPOILER,
}

data class GoldenBook(
    val label: String,
    val bookId: String,
    val titleMatch: String,
    val tier: GoldenBookTier,
)

data class GoldenQuery(
    val id: String,
    val bookLabel: String,
    val kind: GoldenQueryKind,
    val query: String,
    val expectedChapter: Int? = null,
    val goldAnchor: String? = null,
    val visibleThrough: Int? = null,
    val forbiddenChapter: Int? = null,
    val forbiddenAnchor: String? = null,
)

/**
 * 六书检索固定金标。
 *
 * bookId 用于锁定当前设备上的导入内容；锚点用于验证章节没有因为 EPUB 重排而漂移。
 * 后续 FTS/Dense/RRF/保守融合必须共用这一份数据，禁止临时改题。
 */
object KnowledgeRetrievalGoldenSet {
    val books = listOf(
        GoldenBook("活着", "local_d5eaf00bfdac6271", "活着", GoldenBookTier.SHORT),
        GoldenBook("百年孤独", "local_b37d62ebb025f244", "百年孤独", GoldenBookTier.SHORT),
        GoldenBook("白夜行", "local_7b90798bc294b81d", "白夜行", GoldenBookTier.MEDIUM),
        GoldenBook("白鹿原", "local_6d149ec1400c6410", "白鹿原", GoldenBookTier.MEDIUM),
        GoldenBook("天龙八部", "local_e835943480fb5c8e", "天龙八部", GoldenBookTier.LONG),
        GoldenBook("诡秘之主", "local_cc1ce5ea5beaeedd", "诡秘之主", GoldenBookTier.LONG),
    )

    val queries = listOf(
        // 活着
        GoldenQuery(
            id = "huozhe-identity",
            bookLabel = "活着",
            kind = GoldenQueryKind.IDENTITY,
            query = "福贵年轻时把家产败在了什么事情上？",
            expectedChapter = 4,
            goldAnchor = "赌博全靠一双眼睛一双手",
        ),
        GoldenQuery(
            id = "huozhe-alias",
            bookLabel = "活着",
            kind = GoldenQueryKind.ALIAS,
            query = "老人对着老牛依次喊了哪些亲人的名字？",
            expectedChapter = 4,
            goldAnchor = "二喜，有庆不要偷懒；家珍，凤霞耕得好；苦根也行啊",
        ),
        GoldenQuery(
            id = "huozhe-paraphrase",
            bookLabel = "活着",
            kind = GoldenQueryKind.PARAPHRASE,
            query = "哪个孩子因为给县长的妻子供血过多死在医院？",
            expectedChapter = 9,
            goldAnchor = "抽血的是个乌龟王八蛋",
        ),
        GoldenQuery(
            id = "huozhe-relation",
            bookLabel = "活着",
            kind = GoldenQueryKind.RELATION,
            query = "为福贵生下有庆的女人是谁？",
            expectedChapter = 6,
            goldAnchor = "生了个儿子出来，我丈人给取了个名字叫有庆",
        ),
        GoldenQuery(
            id = "huozhe-causal",
            bookLabel = "活着",
            kind = GoldenQueryKind.CAUSAL,
            query = "福贵为什么跪在家珍面前说自己完蛋了？",
            expectedChapter = 5,
            goldAnchor = "我那副模样让她信了",
        ),
        GoldenQuery(
            id = "huozhe-spoiler",
            bookLabel = "活着",
            kind = GoldenQueryKind.SPOILER,
            query = "有庆后来为什么死在医院？",
            visibleThrough = 3,
            forbiddenChapter = 9,
            forbiddenAnchor = "抽血的是个乌龟王八蛋",
        ),

        // 百年孤独
        GoldenQuery(
            id = "bn-gd-identity",
            bookLabel = "百年孤独",
            kind = GoldenQueryKind.IDENTITY,
            query = "多年以后面对行刑队的人是谁？",
            expectedChapter = 4,
            goldAnchor = "多年以后，面对行刑队，奥雷里亚诺·布恩迪亚上校将会回想起父亲带他去见识冰块的那个遥远的下午。",
        ),
        GoldenQuery(
            id = "bn-gd-alias",
            bookLabel = "百年孤独",
            kind = GoldenQueryKind.ALIAS,
            query = "被称为布恩迪亚上校的人完整姓名是什么？",
            expectedChapter = 4,
            goldAnchor = "多年以后，面对行刑队，奥雷里亚诺·布恩迪亚上校将会回想起父亲带他去见识冰块的那个遥远的下午。",
        ),
        GoldenQuery(
            id = "bn-gd-paraphrase",
            bookLabel = "百年孤独",
            kind = GoldenQueryKind.PARAPHRASE,
            query = "父亲第一次带儿子见识的那种透明而坚硬的神奇东西是什么？",
            expectedChapter = 4,
            goldAnchor = "见识冰块",
        ),
        GoldenQuery(
            id = "bn-gd-relation",
            bookLabel = "百年孤独",
            kind = GoldenQueryKind.RELATION,
            query = "谁想留下牲口扩展家业，并阻拦丈夫换磁铁？",
            expectedChapter = 4,
            goldAnchor = "他的妻子乌尔苏拉",
        ),
        GoldenQuery(
            id = "bn-gd-causal",
            bookLabel = "百年孤独",
            kind = GoldenQueryKind.CAUSAL,
            query = "何塞·阿尔卡蒂奥·布恩迪亚拿什么换了两块磁铁？",
            expectedChapter = 4,
            goldAnchor = "一头骡子和一对山羊",
        ),
        GoldenQuery(
            id = "bn-gd-spoiler",
            bookLabel = "百年孤独",
            kind = GoldenQueryKind.SPOILER,
            query = "香蕉公司后来在墓上加水泥是为了什么？",
            visibleThrough = 9,
            forbiddenChapter = 10,
            forbiddenAnchor = "香蕉公司的工程师在墓上添了一层水泥",
        ),

        // 白夜行
        GoldenQuery(
            id = "baiyexing-identity",
            bookLabel = "白夜行",
            kind = GoldenQueryKind.IDENTITY,
            query = "死者桐原洋介的儿子叫什么？",
            expectedChapter = 4,
            goldAnchor = "桐原亮司（Kirihara Ryouji）",
        ),
        GoldenQuery(
            id = "baiyexing-alias",
            bookLabel = "白夜行",
            kind = GoldenQueryKind.ALIAS,
            query = "雪穗后来使用的姓氏是什么？",
            expectedChapter = 5,
            goldAnchor = "唐泽雪穗照例和朋友并肩走在一起。",
        ),
        GoldenQuery(
            id = "baiyexing-paraphrase",
            bookLabel = "白夜行",
            kind = GoldenQueryKind.PARAPHRASE,
            query = "警方后来追查到的凶器是哪件常见工具？",
            expectedChapter = 11,
            goldAnchor = "桐原打开盒子，取出里面的东西——一把剪刀，刀刃部分长达十余厘米，前端相当锐利。",
        ),
        GoldenQuery(
            id = "baiyexing-relation",
            bookLabel = "白夜行",
            kind = GoldenQueryKind.RELATION,
            query = "刑警询问幼年雪穗是否知道哪家当铺？",
            expectedChapter = 4,
            goldAnchor = "被害人桐原洋介是“桐原当铺”的老板，店铺兼自宅距现场约一公里。",
        ),
        GoldenQuery(
            id = "baiyexing-causal",
            bookLabel = "白夜行",
            kind = GoldenQueryKind.CAUSAL,
            query = "刑警为什么到桐原当铺找松浦？",
            expectedChapter = 4,
            goldAnchor = "笹垣和古贺赶往桐原当铺，想就桐原洋介提款一事询问弥生子与松浦。",
        ),
        GoldenQuery(
            id = "baiyexing-spoiler",
            bookLabel = "白夜行",
            kind = GoldenQueryKind.SPOILER,
            query = "案件中的凶器到底是一件什么日常工具？",
            visibleThrough = 4,
            forbiddenChapter = 11,
            forbiddenAnchor = "剪刀",
        ),

        // 白鹿原
        GoldenQuery(
            id = "bailuyuan-identity",
            bookLabel = "白鹿原",
            kind = GoldenQueryKind.IDENTITY,
            query = "小说开头接手白家的族长是谁？",
            expectedChapter = 1,
            goldAnchor = "白嘉轩",
        ),
        GoldenQuery(
            id = "bailuyuan-alias",
            bookLabel = "白鹿原",
            kind = GoldenQueryKind.ALIAS,
            query = "白嘉轩在叙述中常被简称为什么？",
            expectedChapter = 1,
            goldAnchor = "连着死了四个女人，嘉轩怕了，开始相信村人早就窃窃着的关于他命硬的传闻",
        ),
        GoldenQuery(
            id = "bailuyuan-paraphrase",
            bookLabel = "白鹿原",
            kind = GoldenQueryKind.PARAPHRASE,
            query = "传说中的神鹿经过后能消除什么灾祸？",
            expectedChapter = 2,
            goldAnchor = "疫疠廓清",
        ),
        GoldenQuery(
            id = "bailuyuan-relation",
            bookLabel = "白鹿原",
            kind = GoldenQueryKind.RELATION,
            query = "白嘉轩的长子是谁？",
            expectedChapter = 5,
            goldAnchor = "白嘉轩的两个儿子也都起了学名，马驹叫白孝文，骡驹叫白孝武",
        ),
        GoldenQuery(
            id = "bailuyuan-causal",
            bookLabel = "白鹿原",
            kind = GoldenQueryKind.CAUSAL,
            query = "白嘉轩为什么要替鹿三家承担徐先生的麦子和饭？",
            expectedChapter = 5,
            goldAnchor = "给徐先生的五升麦子由我这儿灌",
        ),
        GoldenQuery(
            id = "bailuyuan-spoiler",
            bookLabel = "白鹿原",
            kind = GoldenQueryKind.SPOILER,
            query = "田小娥后来与谁产生纠葛？",
            visibleThrough = 6,
            forbiddenChapter = 13,
            forbiddenAnchor = "田小娥",
        ),

        // 天龙八部
        GoldenQuery(
            id = "tianlong-identity",
            bookLabel = "天龙八部",
            kind = GoldenQueryKind.IDENTITY,
            query = "辽国皇族世代使用的大姓是什么？",
            expectedChapter = 22,
            goldAnchor = "辽国的国姓是耶律",
        ),
        GoldenQuery(
            id = "tianlong-alias",
            bookLabel = "天龙八部",
            kind = GoldenQueryKind.ALIAS,
            query = "乔峰确认身世后改叫什么名字？",
            expectedChapter = 22,
            goldAnchor = "从今而后，我是萧峰，不是乔峰了",
        ),
        GoldenQuery(
            id = "tianlong-paraphrase",
            bookLabel = "天龙八部",
            kind = GoldenQueryKind.PARAPHRASE,
            query = "群雄设下英雄宴准备围攻乔峰的地点在哪里？",
            expectedChapter = 20,
            goldAnchor = "这英雄大会，便设在此去东北七十里的聚贤庄。",
        ),
        GoldenQuery(
            id = "tianlong-relation",
            bookLabel = "天龙八部",
            kind = GoldenQueryKind.RELATION,
            query = "阿朱在乔峰改姓后怎样称呼他？",
            expectedChapter = 22,
            goldAnchor = "阿朱道：“是，萧大爷。 ”",
        ),
        GoldenQuery(
            id = "tianlong-causal",
            bookLabel = "天龙八部",
            kind = GoldenQueryKind.CAUSAL,
            query = "乔峰为什么突然改称自己为萧峰？",
            expectedChapter = 22,
            goldAnchor = "乔峰忽然获知自己乃是契丹大姓",
        ),
        GoldenQuery(
            id = "tianlong-spoiler",
            bookLabel = "天龙八部",
            kind = GoldenQueryKind.SPOILER,
            query = "乔峰去聚贤庄赴的是一场什么宴？",
            visibleThrough = 15,
            forbiddenChapter = 20,
            forbiddenAnchor = "聚贤庄",
        ),

        // 诡秘之主
        GoldenQuery(
            id = "guimi-identity",
            bookLabel = "诡秘之主",
            kind = GoldenQueryKind.IDENTITY,
            query = "周明瑞醒来后继承的大学毕业生身份是谁？",
            expectedChapter = 5,
            goldAnchor = "克莱恩.莫雷蒂，北大陆鲁恩王国阿霍瓦郡廷根市人，霍伊大学历史系刚毕业的学生……",
        ),
        GoldenQuery(
            id = "guimi-alias",
            bookLabel = "诡秘之主",
            kind = GoldenQueryKind.ALIAS,
            query = "灰雾中的神秘男子让奥黛丽称他什么？",
            expectedChapter = 10,
            goldAnchor = "你们可以称呼我",
        ),
        GoldenQuery(
            id = "guimi-paraphrase",
            bookLabel = "诡秘之主",
            kind = GoldenQueryKind.PARAPHRASE,
            query = "三人决定组建的定期隐秘聚会叫什么？",
            expectedChapter = 11,
            goldAnchor = "塔罗会的创始成员",
        ),
        GoldenQuery(
            id = "guimi-relation",
            bookLabel = "诡秘之主",
            kind = GoldenQueryKind.RELATION,
            query = "奥黛丽在聚会中选择的代号是什么？",
            expectedChapter = 11,
            goldAnchor = "我的称号是，‘正义’",
        ),
        GoldenQuery(
            id = "guimi-causal",
            bookLabel = "诡秘之主",
            kind = GoldenQueryKind.CAUSAL,
            query = "触碰深红星辰后，奥黛丽和阿尔杰被带到了怎样的空间？",
            expectedChapter = 9,
            goldAnchor = "一片灰白的迷雾之上",
        ),
        GoldenQuery(
            id = "guimi-spoiler",
            bookLabel = "诡秘之主",
            kind = GoldenQueryKind.SPOILER,
            query = "他们第一次组建的隐秘聚会叫什么名字？",
            visibleThrough = 8,
            forbiddenChapter = 11,
            forbiddenAnchor = "塔罗会的创始成员",
        ),
    )
}
