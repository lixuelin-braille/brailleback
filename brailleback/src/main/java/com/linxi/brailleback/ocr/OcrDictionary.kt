package com.linxi.brailleback.ocr

/**
 * 识别模型用的字符表。
 *
 * 表藏在 assets 里那份 inference.yml 的 `PostProcess.character_dict:` 段，条目数由
 * 文件决定（tiny 档 6904 条、small 档 18708 条）。模型输出比表多两类：0 是 CTC 的
 * blank，最后多出的一类是空格（Paddle 的 use_space_char 补在表尾，但没写进 yml 的
 * 列表里）。
 *
 * 解析只用逐行读，不引 YAML 库：这一段固定是「两个空格 + `- ` + 值」的列表，
 * 值可能是单引号包裹（内部 `''` 表示一个单引号），也可能裸写。
 *
 * 注意值里可能有全角空格（U+3000，small 表的第 1749 项）：去空白只认半角空格和
 * 制表符，不能用 `trim()`——`trim()` 会把全角空格一起吃掉，那一类就退化成空串。
 */
internal class OcrDictionary(private val chars: List<String>) {

    val size: Int get() = chars.size

    /** 下标越界（模型输出比表多出来的那一类）按空格处理。 */
    fun charAt(index: Int): String = when {
        index <= 0 -> ""
        index <= chars.size -> chars[index - 1]
        else -> " "
    }

    companion object {
        private const val SECTION = "character_dict:"

        fun parse(yaml: String): OcrDictionary {
            val lines = yaml.lines()
            val start = lines.indexOfFirst { it.trimStart().startsWith(SECTION) }
            require(start >= 0) { "inference.yml 里没找到 character_dict" }
            val items = ArrayList<String>(7000)
            var index = start + 1
            while (index < lines.size) {
                val body = lines[index].trimStart(' ', '\t')
                if (body.startsWith("- ")) {
                    // 值里可能是全角空格（small 表第 1749 项），只去半角空白。
                    items += unquote(body.substring(2).trim(' ', '\t'))
                } else if (body.isNotEmpty()) {
                    // 列表到头了：下面是非空、非列表项的另一段配置（或主键）。
                    break
                }
                index++
            }
            require(items.isNotEmpty()) { "character_dict 是空的" }
            return OcrDictionary(items)
        }

        private fun unquote(value: String): String {
            if (value.length >= 2 && value.startsWith("'") && value.endsWith("'")) {
                return value.substring(1, value.length - 1).replace("''", "'")
            }
            if (value.length >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                return value.substring(1, value.length - 1)
            }
            return value
        }
    }
}
