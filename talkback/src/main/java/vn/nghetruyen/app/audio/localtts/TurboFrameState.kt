package vn.nghetruyen.app.audio.localtts

import java.util.ArrayDeque

internal object TurboFrameState {
    const val GENERATED_CODEBOOKS = 14
    const val REFERENCE_FRAMES = 16

    fun validatePolicy(generatedCodebooks: Int, referenceFrames: Int) {
        require(
            ((generatedCodebooks == 8 || generatedCodebooks == 10) && referenceFrames == 10) ||
                ((generatedCodebooks == 14 || generatedCodebooks == 16) && referenceFrames in 16..128)
        )
    }

    fun update(codes: IntArray, histories: Array<IntArray>, queues: Array<ArrayDeque<Int>>, pad: Int,
               generatedCodebooks: Int = GENERATED_CODEBOOKS) {
        require(generatedCodebooks == 8 || generatedCodebooks == 10 ||
            generatedCodebooks == 14 || generatedCodebooks == 16)
        require(codes.size == 16 && histories.size == 16 && queues.size == 16)
        require(codes.take(generatedCodebooks).all { it in 0 until pad })
        require(codes.drop(generatedCodebooks).all { it == pad })
        for (channel in 0 until generatedCodebooks) {
            val code = codes[channel]
            histories[channel][code]++
            queues[channel].addLast(code)
            if (queues[channel].size > 64) histories[channel][queues[channel].removeFirst()]--
        }
    }
}
