package vn.nghetruyen.app.audio.localtts

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

internal object OnnxFloatTensorViews {

    private val accessor = runCatching {
        OnnxTensor::class.java.getDeclaredMethod("getBuffer").apply { isAccessible = true }
    }.getOrNull()

    fun read(tensor: OnnxTensor): FloatBuffer {
        val method = accessor
        if (method != null && tensor.info.type == OnnxJavaType.FLOAT) {
            val view = runCatching {
                (method.invoke(tensor) as ByteBuffer).order(ByteOrder.nativeOrder())
                    .asFloatBuffer().asReadOnlyBuffer()
            }.getOrNull()
            if (view != null) return view
        }
        return tensor.floatBuffer
    }
}

internal object TurboFp32TensorViews {
    fun read(tensor: OnnxTensor): FloatBuffer = OnnxFloatTensorViews.read(tensor)
}
