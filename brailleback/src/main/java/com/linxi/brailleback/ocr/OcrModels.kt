package com.linxi.brailleback.ocr

/**
 * 拍照识字的固定参数，集中在一处便于标定。
 *
 * 模型是百度 PP-OCRv6 small（Apache-2.0；检测 9.88 MB、识别 21.16 MB），
 * 放在 assets/ocr 下。2026-12-05 拍板只保留这一档，不再提供 tiny 回退（见 docs/195）；
 * 换模型只换这三个文件。下面的尺寸与阈值全部取自官方 Android Demo 的默认值，并经本机实测确认
 * （见 docs/183 §2、§9）。阈值调高会漏行，调低会把版面噪点当文字，改前先在样张上回归。
 */
internal object OcrModels {
    const val DET_MODEL = "ocr/det/inference.onnx"
    const val REC_MODEL = "ocr/rec/inference.onnx"

    /** 识别字典内嵌在这份配置的 PostProcess.character_dict 里，不单独存 txt。 */
    const val REC_DICT = "ocr/rec/inference.yml"

    /** 检测输入：短边不短于 64，长边不超过 960，宽高各自对齐到 32。 */
    const val DET_MIN_SIDE = 64
    const val DET_MAX_SIDE = 960
    const val DET_ALIGN = 32

    /** 识别输入：高固定 48，宽按宽高比推算；长行不再压扁到 320（最多 640，实测再宽字不再变准）。 */
    const val REC_HEIGHT = 48
    const val REC_MAX_WIDTH = 640

    /** DB 后处理三个默认值：二值化、框均分、外扩比例。 */
    const val DET_THRESHOLD = 0.3f
    const val BOX_THRESHOLD = 0.6f
    const val UNCLIP_RATIO = 1.5f

    /** 小于这么多像素的连通域按噪点丢掉（JPEG 斑点、纸面脏点）。 */
    const val MIN_AREA = 10
}
