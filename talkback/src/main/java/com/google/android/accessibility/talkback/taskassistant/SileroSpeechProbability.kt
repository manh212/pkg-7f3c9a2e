package com.google.android.accessibility.talkback.taskassistant

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

internal class SileroSpeechProbability private constructor(
  open: (OrtEnvironment, OrtSession.SessionOptions) -> OrtSession,
) : SpeechProbability {
  constructor(file: File) : this({ env, options -> env.createSession(file.absolutePath, options) })
  constructor(model: ByteArray) : this({ env, options -> env.createSession(model, options) })

  private val environment = OrtEnvironment.getEnvironment()
  private val session = OrtSession.SessionOptions().use { options ->
    options.setIntraOpNumThreads(1)
    options.setInterOpNumThreads(1)
    open(environment, options)
  }
  private val context = FloatArray(64)
  private val state = FloatArray(256)
  private val input = FloatArray(576)

  override fun predict(samples: FloatArray): Float {
    require(samples.size == 512)
    context.copyInto(input)
    samples.copyInto(input, context.size)
    OnnxTensor.createTensor(environment, FloatBuffer.wrap(input), longArrayOf(1, 576)).use { audio ->
      OnnxTensor.createTensor(environment, FloatBuffer.wrap(state), longArrayOf(2, 1, 128)).use { memory ->
        OnnxTensor.createTensor(environment, LongBuffer.wrap(longArrayOf(16000)), longArrayOf()).use { rate ->
          session.run(mapOf("input" to audio, "state" to memory, "sr" to rate)).use { result ->
            val probability = (result[0] as OnnxTensor).floatBuffer.get(0)
            (result[1] as OnnxTensor).floatBuffer.get(state)
            samples.copyInto(context, 0, 448, 512)
            return probability
          }
        }
      }
    }
  }

  override fun close() = session.close()
}
