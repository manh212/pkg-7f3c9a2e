package vn.nghetruyen.app.audio.localtts

internal class NeuralTtsMetrics {
    private data class Stage(var nanos: Long = 0, var calls: Int = 0)
    private val stages = linkedMapOf<String, Stage>()
    private val details = linkedMapOf<String, String>()
    fun value(name: String, value: Any) { details[name] = value.toString() }
    fun <T> measure(name: String, block: () -> T): T {
        val start = System.nanoTime()
        try { return block() }
        finally {
            val stage = stages.getOrPut(name) { Stage() }
            stage.nanos += System.nanoTime() - start
            stage.calls++
        }
    }
    fun record(name: String, nanos: Long) {
        val stage = stages.getOrPut(name) { Stage() }
        stage.nanos += nanos
        stage.calls++
    }
    val onnxMs: Double get() = stages.filterKeys { it.startsWith("onnx_") }.values.sumOf { it.nanos } / 1_000_000.0
    val nativeGraphMs: Double get() = details["nativeGraphMs"]?.toDoubleOrNull() ?: 0.0
    fun attributes(): Map<String, String> = buildMap {
        putAll(details)
        put("onnxTotalMs", onnxMs.toString())
        put("onnxTotalCalls", stages.filterKeys { it.startsWith("onnx_") }.values.sumOf { it.calls }.toString())
        stages.forEach { (name, stage) ->
            put("${name}Ms", (stage.nanos / 1_000_000.0).toString())
            put("${name}Calls", stage.calls.toString())
        }
    }
}
