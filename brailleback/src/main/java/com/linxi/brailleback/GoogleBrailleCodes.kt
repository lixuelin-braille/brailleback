/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import android.content.Context
import com.google.android.accessibility.braille.common.translate.BrailleLanguages
import com.linxi.brailleback.compose.BrailleTableCatalog
import java.util.Locale

/**
 * 谷歌读屏 `BrailleLanguages.Code` 的方案清单，一一对应到本项目的 liblouis 表条目。
 *
 * 为什么要有这一层：项目原先按 liblouis 的 `tablelist.xml` 直接铺 121 张表，
 * 名字是「语言（地区）+ 等级」拼出来的，和谷歌读屏里同一种盲文的名字对不上。
 * 这里把谷歌的 92 个方案（`STUB` 不对外）当作清单的唯一口径：
 * - 名字直接取 `BrailleLanguages.Code.getUserFacingName()`，与谷歌读屏同一套中文翻译；
 * - 每个方案对应一条 `google-*` 表（`tablelist.xml` 里登记），一级/二级由缩写开关切换，
 *   不再把同一个方案的 grade 1 / grade 2 拆成两行；
 * - 旧的 121 条表条目保留在清单里，只为老用户存量的 `braille_table` 还能解析，
 *   页面不再列出它们。
 */
object GoogleBrailleCodes {

    /** 新条目的 id 前缀，TranslatorManager 用它判断「这是谷歌方案表」。 */
    const val ID_PREFIX = "google-"

    /**
     * 一个谷歌方案。
     *
     * [key] 是 `BrailleLanguages.Code` 的枚举名（名字与语言的唯一来源）；
     * [tableId] 是 `tablelist.xml` 里的基础表条目；[contractedTableId] 是同一方案的二级表。
     */
    data class Entry(
        val key: String,
        val localeTag: String,
        val eightDot: Boolean,
        val supportsContracted: Boolean,
        val tableId: String,
        val contractedTableId: String? = null,
    ) {
        val locale: Locale get() = Locale.forLanguageTag(localeTag)
    }

    /** 92 个方案，顺序照 `BrailleLanguages.Code` 的枚举声明顺序。 */
    val entries: List<Entry> = listOf(
        Entry("ARABIC", "ar", false, true, "google-arabic", "google-arabic-g2"),
        Entry("ARABIC_COMP8", "ar", true, false, "google-arabic-comp8"),
        Entry("BULGARIAN", "bg", false, false, "google-bulgarian"),
        Entry("BULGARIAN_COMP8", "bg", true, false, "google-bulgarian-comp8"),
        Entry("CANTONESE", "yue", false, false, "google-cantonese"),
        Entry("CATALAN", "ca", false, false, "google-catalan"),
        Entry("CHINESE_CHINA_CURRENT_WITH_TONES", "zh-CN", false, false, "google-chinese-china-current-with-tones"),
        Entry("CHINESE_CHINA_CURRENT_WITHOUT_TONES", "zh-CN", false, false, "google-chinese-china-current-without-tones"),
        Entry("CHINESE_CHINA_TWO_CELLS", "zh-CN", false, false, "google-chinese-china-two-cells"),
        Entry("CHINESE_CHINA_COMMON", "zh-CN", false, false, "google-chinese-china-common"),
        Entry("CHINESE_TAIWAN", "zh-TW", false, false, "google-chinese-taiwan"),
        Entry("CROATIAN", "hr", false, false, "google-croatian"),
        Entry("CROATIAN_COMP8", "hr", true, false, "google-croatian-comp8"),
        Entry("CZECH", "cs", false, false, "google-czech"),
        Entry("CZECH_COMP8", "cs", true, false, "google-czech-comp8"),
        Entry("DANISH", "da", false, true, "google-danish", "google-danish-g2"),
        Entry("DANISH_8", "da", true, true, "google-danish-8", "google-danish-8-g2"),
        Entry("DANISH_COMP8", "da", true, false, "google-danish-comp8"),
        Entry("DUTCH_NL", "nl-NL", false, false, "google-dutch-nl"),
        Entry("DUTCH_COMP8", "nl", true, false, "google-dutch-comp8"),
        Entry("EN_IN", "en-IN", false, false, "google-en-in"),
        Entry("UEB", "en", false, true, "google-ueb", "google-ueb-g2"),
        Entry("EN_UK", "en-GB", false, true, "google-en-uk", "google-en-uk-g2"),
        Entry("EN_US_EBAE", "en-US", false, true, "google-en-us-ebae", "google-en-us-ebae-g2"),
        Entry("EN_NABCC", "en", true, false, "google-en-nabcc"),
        Entry("EN_COMP6", "en-US", false, false, "google-en-comp6"),
        Entry("ESTONIAN", "et", true, false, "google-estonian"),
        Entry("FINNISH", "fi", false, false, "google-finnish"),
        Entry("FINNISH_COMP8", "fi", true, false, "google-finnish-comp8"),
        Entry("FRENCH", "fr", false, true, "google-french", "google-french-g2"),
        Entry("FRENCH_COMP8", "fr", true, false, "google-french-comp8"),
        Entry("GREEK", "el", false, false, "google-greek"),
        Entry("GREEK_INTERNATIONAL", "grc", false, false, "google-greek-international"),
        Entry("GERMAN", "de", false, true, "google-german", "google-german-g2"),
        Entry("GERMAN_COMP8", "de", true, false, "google-german-comp8"),
        Entry("GUJARATI", "gu-IN", false, false, "google-gujarati"),
        Entry("HEBREW", "he-IL", false, false, "google-hebrew"),
        Entry("HEBREW_COMP8", "he-IL", true, false, "google-hebrew-comp8"),
        Entry("HINDI", "hi-IN", false, false, "google-hindi"),
        Entry("HUNGARIAN", "hu", false, true, "google-hungarian", "google-hungarian-g2"),
        Entry("HUNGARIAN_COMP8", "hu", true, false, "google-hungarian-comp8"),
        Entry("ICELANDIC", "is", false, false, "google-icelandic"),
        Entry("ICELANDIC_COMP8", "is", true, false, "google-icelandic-comp8"),
        Entry("ITALIAN_COMP6", "it", false, false, "google-italian-comp6"),
        Entry("ITALIAN_COMP8", "it", true, false, "google-italian-comp8"),
        Entry("JAPANESE", "ja", true, false, "google-japanese"),
        Entry("KANNADA", "kn", false, false, "google-kannada"),
        Entry("KHMER", "km", false, false, "google-khmer"),
        Entry("KOREAN_2006", "ko", false, true, "google-korean-2006", "google-korean-2006-g2"),
        Entry("KURDISH", "ckb", false, false, "google-kurdish"),
        Entry("LATVIAN", "lv", false, false, "google-latvian"),
        Entry("LITHUANIAN", "lt", false, false, "google-lithuanian"),
        Entry("LITHUANIAN_8", "lt", true, false, "google-lithuanian-8"),
        Entry("MALAYALAM_IN", "ml-IN", false, false, "google-malayalam-in"),
        Entry("MARATHI_IN", "mr-IN", false, false, "google-marathi-in"),
        Entry("NEPALI", "ne", true, false, "google-nepali"),
        Entry("NEPALI_IN", "ne-IN", false, false, "google-nepali-in"),
        Entry("NORWEGIAN", "no", false, true, "google-norwegian", "google-norwegian-g2"),
        Entry("NORWEGIAN_8_NO", "no", true, false, "google-norwegian-8-no"),
        Entry("NORWEGIAN_COMP8", "no", true, false, "google-norwegian-comp8"),
        Entry("NORWEGIAN_8", "no", true, false, "google-norwegian-8"),
        Entry("NORWEGIAN_8_6FALLBACK", "no", true, false, "google-norwegian-8-6fallback"),
        Entry("POLISH", "pl", false, false, "google-polish"),
        Entry("POLISH_COMP8", "pl", true, false, "google-polish-comp8"),
        Entry("PORTUGUESE", "pt", false, true, "google-portuguese", "google-portuguese-g2"),
        Entry("PORTUGUESE_COMP8", "pt", true, false, "google-portuguese-comp8"),
        Entry("PUNJABI", "pa", false, false, "google-punjabi"),
        Entry("ROMANIAN_COMP8", "ro", true, false, "google-romanian-comp8"),
        Entry("RUSSIAN", "ru", false, false, "google-russian"),
        Entry("RUSSIAN_DETAILED", "ru", false, false, "google-russian-detailed"),
        Entry("RUSSIAN_COMP8", "ru", true, false, "google-russian-comp8"),
        Entry("SERBIAN", "sr", false, false, "google-serbian"),
        Entry("SINDHI_IN", "sd-IN", false, false, "google-sindhi-in"),
        Entry("SINHALA", "si", false, false, "google-sinhala"),
        Entry("SLOVAK", "sk", false, false, "google-slovak"),
        Entry("SPANISH", "es", false, true, "google-spanish", "google-spanish-g2"),
        Entry("SPANISH_COMP8", "es", true, false, "google-spanish-comp8"),
        Entry("SWEDEN", "sv", false, true, "google-sweden", "google-sweden-g2"),
        // 谷歌给 SWEDEN_8 挂的是 LOCALE_SE（"se" 实为北萨米语），方案名却是「瑞典 8 点式盲文」。
        // 分组若照抄 "se" 会把它放进「北萨米语」，故这里按名字归属改到 "sv"，名字仍是谷歌原名。
        Entry("SWEDEN_8", "sv", true, false, "google-sweden-8"),
        Entry("SWEDISH_COMP8_1996", "sv", true, false, "google-swedish-comp8-1996"),
        Entry("SWEDISH_COMP8_1989", "sv", true, false, "google-swedish-comp8-1989"),
        Entry("TAMIL", "ta", false, false, "google-tamil"),
        Entry("TELUGU_IN", "te-IN", false, false, "google-telugu-in"),
        Entry("TURKISH", "tr", false, true, "google-turkish", "google-turkish-g2"),
        Entry("TURKISH_COMP8", "tr", true, false, "google-turkish-comp8"),
        Entry("UKRAINIAN", "uk", false, false, "google-ukrainian"),
        Entry("UKRAINIAN_COMP8", "uk", true, false, "google-ukrainian-comp8"),
        Entry("URDU", "ur", false, true, "google-urdu", "google-urdu-g2"),
        Entry("VIETNAMESE", "vi", false, true, "google-vietnamese", "google-vietnamese-g2"),
        Entry("VIETNAMESE_COMP8", "vi", true, false, "google-vietnamese-comp8"),
        Entry("WELSH", "cy", false, true, "google-welsh", "google-welsh-g2"),
    )

    /** 表 id（含二级表）→ 方案。 */
    private val byTableId: Map<String, Entry> = entries
        .flatMap { entry ->
            listOfNotNull(entry.tableId, entry.contractedTableId).map { it to entry }
        }
        .toMap()

    /** 是否是谷歌方案表（自动选表时优先取这一批）。 */
    fun isCodeTable(tableId: String?): Boolean =
        tableId != null && tableId.startsWith(ID_PREFIX)

    /** 表 id 对应的方案；旧表 id 返回 null。 */
    fun entryForTable(tableId: String?): Entry? = tableId?.let { byTableId[it] }

/**
     * 旧表 id（121 条里能对上的）→ 等价的谷歌方案表 id。
     *
     * 老用户的 `braille_table` 存的是旧 id；直接按「同语言第一个方案」归一，
     * `en-US-g1` 会被悄悄换成 UEB。这里按 locale / 点数 / 等级（必要时按表文件）
     * 精确对上，迁移只换 id 不换表内容。对不上的（谷歌未收录的语言）不在表里，
     * 归一逻辑会原样保留它。
     */
    private val legacyEquivalents: Map<String, String> = mapOf(
        "ar-g1" to "google-arabic",
        "bg-comp8" to "google-bulgarian-comp8",
        "ca-g1" to "google-catalan",
        "cs-g1" to "google-czech",
        "cy-g1" to "google-welsh",
        "cy-g2" to "google-welsh-g2",
        "da-comp8" to "google-danish-8",
        "da-g1" to "google-danish",
        "da-g2" to "google-danish-g2",
        "de-CH-g0" to "google-german",
        "de-CH-g1" to "google-german",
        "de-CH-g2" to "google-german-g2",
        "de-comp8" to "google-german-comp8",
        "de-DE-g0" to "google-german",
        "de-DE-g1" to "google-german",
        "de-DE-g2" to "google-german-g2",
        "el-g1" to "google-greek",
        "en-CA-comp8" to "google-en-nabcc",
        "en-GB-g1" to "google-en-uk",
        "en-GB-g2" to "google-en-uk-g2",
        "en-UEB-g1" to "google-ueb",
        "en-UEB-g2" to "google-ueb-g2",
        "en-US-comp8" to "google-en-nabcc",
        "en-US-g1" to "google-en-us-ebae",
        "en-US-g2" to "google-en-us-ebae-g2",
        "es-comp8" to "google-spanish-comp8",
        "es-g1" to "google-spanish",
        "et-comp8" to "google-estonian",
        "fi-comp8" to "google-finnish-comp8",
        "fr-CA-g1" to "google-french",
        "fr-CA-g2" to "google-french-g2",
        "fr-comp8" to "google-french-comp8",
        "fr-FR-g1" to "google-french",
        "fr-FR-g2" to "google-french-g2",
        "he-comp8" to "google-hebrew-comp8",
        "he-g1" to "google-hebrew",
        "hi-g1" to "google-hindi",
        "hr-comp8" to "google-croatian-comp8",
        "hu-comp8" to "google-hungarian-comp8",
        "hu-g1" to "google-hungarian",
        "is-comp8" to "google-icelandic-comp8",
        "it-comp8" to "google-italian-comp8",
        "it-g1" to "google-italian-comp6",
        "km-g1" to "google-khmer",
        "ko-g1" to "google-korean-2006",
        "ko-g2" to "google-korean-2006-g2",
        "lt-comp8" to "google-lithuanian-8",
        "lv-g1" to "google-latvian",
        "nb-g0" to "google-norwegian",
        "nb-g1" to "google-norwegian",
        "nb-g2" to "google-norwegian-g2",
        "nb-g3" to "google-norwegian-g2",
        "nl-g1" to "google-dutch-nl",
        "pl-g1" to "google-polish",
        "pt-comp8" to "google-portuguese-comp8",
        "pt-g1" to "google-portuguese",
        "pt-g2" to "google-portuguese-g2",
        "ro-comp8" to "google-romanian-comp8",
        "ru-comp8" to "google-russian-comp8",
        "ru-g1" to "google-russian",
        "sk-g1" to "google-slovak",
        "sr-g1" to "google-serbian",
        "sv-comp8" to "google-swedish-comp8-1996",
        "sv-g1" to "google-sweden",
        "ta-g1" to "google-tamil",
        "tr-comp8" to "google-turkish-comp8",
        "uk-g1" to "google-ukrainian",
        "ur-g1" to "google-urdu",
        "ur-g2" to "google-urdu-g2",
        "vi-comp8" to "google-vietnamese-comp8",
        "zh-CN-cbs" to "google-chinese-china-common",
        "zh-CN-current" to "google-chinese-china-current-without-tones",
        "zh-CN-g1" to "google-chinese-china-current-with-tones",
        "zh-CN-g2" to "google-chinese-china-two-cells",
    )

    /** 旧表 id 的等价谷歌方案表 id；对不上（谷歌未收录的语言）返回 null。 */
    fun legacyEquivalent(tableId: String): String? = legacyEquivalents[tableId]

    /**
     * 当前方案在给定缩写开关下真正要用的表 id：
     * 只有该方案确实有二级表、且用户开了缩写模式时才切到二级。
     */
    fun resolveTableId(tableId: String, contracted: Boolean): String {
        val entry = byTableId[tableId] ?: return tableId
        return if (contracted && entry.contractedTableId != null) {
            entry.contractedTableId
        } else {
            entry.tableId
        }
    }

    /** 方案的本地化名字，直接复用谷歌读屏的字符串资源。 */
    fun displayName(context: Context, key: String): String =
        runCatching { BrailleLanguages.Code.valueOf(key).getUserFacingName(context) }
            .getOrDefault("")

    /**
     * 表清单就绪后，把谷歌方案铺成页面种子。
     *
     * [availableTableIds] 是服务真实登记的表 id：方案的基础表不在其中就不列，
     * 避免出现「界面上能选、点显器没反应」。名字已经本地化好，[BrailleTableCatalog]
     * 的模板不再参与拼名（`TableSeed.displayName` 优先）。
     *
     * 谷歌没有的旧表（泰语、老挝语等 47 张）不在这个函数里拼：它们名字走旧模板、
     * 等级结构与谷歌方案不同，由调用方单独成组（见 `UNSUPPORTED_GROUP_KEY`）。
     */
    fun seeds(
        context: Context,
        availableTableIds: Set<String>,
    ): List<BrailleTableCatalog.TableSeed> =
        entries
            .filter { it.tableId in availableTableIds }
            .map { entry ->
                val locale = entry.locale
                val name = displayName(context, entry.key)
                BrailleTableCatalog.TableSeed(
                    id = entry.tableId,
                    language = locale.language,
                    country = locale.country,
                    localeName = name,
                    languageName = Locale(locale.language).getDisplayLanguage(),
                    countryName = if (locale.country.isEmpty()) {
                        ""
                    } else {
                        BrailleTableCatalog.regionName(
                            locale.country,
                            Locale("", locale.country).getDisplayCountry(),
                            Locale.getDefault().language.equals("zh", ignoreCase = true),
                        )
                    },
                    isEightDot = entry.eightDot,
                    grade = 1,
                    variant = "",
                    displayName = name,
                )
            }
}

