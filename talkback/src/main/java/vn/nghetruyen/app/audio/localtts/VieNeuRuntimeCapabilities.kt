package vn.nghetruyen.app.audio.localtts

internal object VieNeuRuntimeCapabilities {
    enum class Family { TURBO, NANO, OTHER }
    enum class Stage { CODEC, SMALL_ITERATIVE, PROJECTION, COMPUTE }

    fun family(model: LocalTtsModel): Family = when (model.familyId) {
        "vieneu-turbo" -> Family.TURBO
        "vieneu-nano" -> Family.NANO
        else -> Family.OTHER
    }

    fun family(profile: LocalTtsRuntimeProfile): Family = when {
        profile.engine == "local:vieneu-nano" -> Family.NANO
        profile.engine == "local:vieneu-turbo" || profile.engine.startsWith("local:vieneu-turbo-") -> Family.TURBO
        else -> Family.OTHER
    }

    fun stage(profile: LocalTtsRuntimeProfile, path: String): Stage = when (family(profile)) {
        Family.TURBO -> when {
            path.startsWith("codec/") -> Stage.CODEC
            path == "vieneu_acoustic_cached.onnx" || path == "vieneu_frame.onnx" -> Stage.SMALL_ITERATIVE
            path == "projection" -> Stage.PROJECTION
            else -> Stage.COMPUTE
        }
        Family.NANO -> when (path) {
            "codec_decoder.onnx" -> Stage.CODEC
            "vector_estimator.onnx" -> Stage.COMPUTE
            else -> Stage.COMPUTE
        }
        Family.OTHER -> Stage.COMPUTE
    }

    fun trimsEveryRun(profile: LocalTtsRuntimeProfile, label: String): Boolean {
        if (profile.backend == LocalTtsRuntimeBackend.HYBRID_CPU_XNNPACK) return false
        return when (family(profile)) {
            Family.TURBO -> label == "vieneu_prefill" || label == "moss_audio_tokenizer_decode_full"
            Family.NANO -> label == "text_encoder" || label == "duration_predictor" || label == "codec_decoder"
            Family.OTHER -> false
        }
    }

    fun trimsFirstRun(profile: LocalTtsRuntimeProfile, label: String): Boolean = when (family(profile)) {
        Family.TURBO -> label == "vieneu_decode_step" || label == "vieneu_acoustic_cached" || label == "vieneu_frame"
        Family.NANO -> label == "vector_estimator"
        Family.OTHER -> false
    }
}
