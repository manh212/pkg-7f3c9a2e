package vn.nghetruyen.app.audio.localtts

internal object TurboInt8Variants {
    const val ORIGINAL_ID = "vieneu-turbo"

    const val ROUND2_ID = "vieneu-turbo-int8-r2"

    const val INT4_ID = "vieneu-turbo-int4"

    const val FP32_ORIGINAL_ID = "vieneu-turbo-fp32-original"

    const val FP32_ID = "vieneu-turbo-fp32"

    fun usesRound2Policy(modelId: String?): Boolean =
        modelId == ROUND2_ID || modelId == FP32_ID

    fun projectionAsset(modelId: String): String =
        if (usesRound2Policy(modelId)) "aitts/turbo_projection_gemm.onnx"
        else "aitts/turbo_projection.onnx"

    fun executionTag(modelId: String?): String = when (modelId) {
        ORIGINAL_ID -> ":turbo-int8-ab-v1-matmul"
        ROUND2_ID -> ":turbo-int8-r2-v2-cpu-balance"
        INT4_ID -> ":turbo-int4-v2-shared-stage-policy"
        FP32_ID -> ":turbo-fp32-r2-v1-cpu-balance"
        FP32_ORIGINAL_ID -> ":turbo-fp32-original-v1-matmul"
        else -> ""
    }
}
