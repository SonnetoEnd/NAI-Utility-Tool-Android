package com.sonneto.naitoolandroid

import ai.onnxruntime.*
import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer
import java.nio.channels.FileChannel

// Only used in :tagger. Single-file graphs are memory-mapped from the verified descriptor,
// with no external tensor files, custom-op libraries, or filename-based model discovery.
internal class OnnxWorker(model: ParcelFileDescriptor, val signature: String) : Closeable {
    private val env = OrtEnvironment.getEnvironment()
    private val session = OrtSession.SessionOptions().use { opts ->
        opts.setIntraOpNumThreads(4)
        opts.setInterOpNumThreads(1)
        opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
        opts.addConfigEntry("session.disable_prepacking", "1")
        opts.setCPUArenaAllocator(false)
        ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(model.fileDescriptor)).use { input ->
            val length = input.channel.size()
            require(length in 1..MAX_ONNX_BYTES) { "模型大小超出限制" }
            env.createSession(input.channel.map(FileChannel.MapMode.READ_ONLY, 0, length), opts)
        }
    }

    private fun input(): Pair<String, LongArray> {
        val node = requireNotNull(session.inputInfo.entries.singleOrNull()) { "只支持单一图片输入的 ONNX 模型" }
        val tensor = node.value.info as? TensorInfo
        require(tensor != null && tensor.type == OnnxJavaType.FLOAT) { "仅支持 FP32 输入" }
        return node.key to tensor.shape
    }

    private fun outputs() = session.outputInfo.entries.mapNotNull { (name, node) ->
        val tensor = node.info as? TensorInfo
        if (tensor?.type == OnnxJavaType.FLOAT) name to tensor.shape else null
    }

    private fun <T> evaluate(name: String, shape: LongArray, pixels: FloatBuffer, output: String,
                             consume: (OnnxTensor) -> T): T =
        OnnxTensor.createTensor(env, pixels, shape).use { tensor ->
            session.run(mapOf(name to tensor), setOf(output)).use { result ->
                consume(result[0] as OnnxTensor)
            }
        }

    fun classify(image: File, count: Int): FloatArray {
        val (inputName, shape) = input()
        val spec = TagInput.resolve(shape)
        val labels = outputs().filter { (_, dims) ->
            dims.isNotEmpty() && dims.size <= 4 && dims.all { it <= count } &&
                dims.count { it > 1 } <= 1 && dims.any { it == count.toLong() || it <= 0 }
        }.sortedWith(compareByDescending<Pair<String, LongArray>> { it.second.contains(count.toLong()) }
            .thenByDescending { it.first in listOf("prediction", "probabilities", "predictions") })
        require(labels.isNotEmpty()) { "找不到与 $count 个标签对应的 FP32 输出" }
        val data = pixels(image, spec)
        for ((name, _) in labels.take(8)) {
            data.rewind()
            val scores = evaluate(inputName, spec.shape, data, name) { result ->
                if (result.info.numElements == count.toLong()) {
                    val buffer = result.floatBuffer
                    FloatArray(count).also { buffer.get(it) }
                } else null
            }
            if (scores != null) return predictionScores(scores, count)
        }
        throw IllegalArgumentException("模型输出数量与标签表不一致")
    }

    fun upscale(image: File, output: File, target: SrSize, progress: (Float) -> Boolean): Int {
        val (inputName, shape) = input()
        val spec = TileInput.resolve(shape)
        val outputName = requireNotNull(outputs().firstOrNull { (_, dims) ->
            dims.size == 4 && dims[0] <= 1 && (dims[1] == 3L || dims[1] <= 0) &&
                dims[2] <= spec.height * 4L && dims[3] <= spec.width * 4L
        }?.first) { "找不到 NCHW 三通道 FP32 超分输出" }
        val engine = OnnxTiler(spec) { pixels ->
            evaluate(inputName, spec.shape, pixels, outputName) { tensor ->
                val scale = spec.scale(tensor.info.shape)
                ScaledTile(scale, tensor.floatBuffer)
            }
        }
        return engine.run(image, target, output, progress)
    }

    override fun close() = session.close()
}
