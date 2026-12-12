/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * MathML 排版壳归一（容错口径对齐 Brailix 前端 normalizer）。
 *
 * 从网页、Word、latex2mathml 复制出来的 MathML 经常带着纯排版的壳：
 * `<mstyle displaystyle="true">`、`<mpadded>`、`<mspace width="1em">`、
 * 不可见的 `<mphantom>`。这些标签在纸面上有意义，在盲文里没有任何对应物；
 * 此前编码器一律按「不支持的标签」抛异常，用户粘一条正常公式却得到「转换失败」。
 *
 * 这里的处理分成两类，和 Brailix 一致：
 * - **透明**：`mstyle` / `mpadded` 只带排版提示，剥掉壳、把子节点提升到原位置；
 * - **丢弃**：`mspace` / `mphantom` 只占纸面位置，整棵删掉（含 `linebreak="newline"`，
 *   盲文这一侧本来就没有换行排版的概念）。
 *
 * 其余标签一个不动：真正的结构（`mstack`、`menclose` 之类）仍然抛异常带标签名，
 * 宁可不转换，也不静默产出一条意思不对的盲文。
 */

package com.linxi.brailleback.math

import org.w3c.dom.Element
import org.w3c.dom.Node

internal object MathmlNormalizer {

    /** 只带排版含义的壳：剥掉，子节点就地提升。 */
    private val transparent = setOf("mstyle", "mpadded")

    /** 只在纸面上占位的元素：整棵丢掉。 */
    private val dropped = setOf("mspace", "mphantom")

    /** 就地改造 [root]（会增删它的子节点），返回值就是它本身，便于链式书写。 */
    fun normalize(root: Element): Element {
        flatten(root)
        return root
    }

    /**
     * 深度优先扫一遍：剥壳的位置不前进下标——提升上来的子节点可能还是壳，得就地看着。
     * 文本节点原样跳过（归一化只管结构与标签，文本归一由 [MathFullwidth] 另做）。
     */
    private fun flatten(parent: Element) {
        var index = 0
        while (index < parent.childNodes.length) {
            val node = parent.childNodes.item(index)
            if (node == null || node.nodeType != Node.ELEMENT_NODE) {
                index++
                continue
            }
            val child = node as Element
            when (localName(child)) {
                in transparent -> hoist(parent, child)
                in dropped -> parent.removeChild(child)
                else -> {
                    flatten(child)
                    index++
                }
            }
        }
    }

    /** 把 [shell] 的子节点全部搬到它前面，再删掉壳本身。 */
    private fun hoist(parent: Element, shell: Element) {
        while (shell.firstChild != null) {
            parent.insertBefore(shell.firstChild, shell)
        }
        parent.removeChild(shell)
    }

    /** `<m:mstyle>` 这类带命名空间前缀的写法按本地名判（编码器同样只看本地名）。 */
    private fun localName(elem: Element): String =
        elem.tagName.substringAfter(':').lowercase()
}
