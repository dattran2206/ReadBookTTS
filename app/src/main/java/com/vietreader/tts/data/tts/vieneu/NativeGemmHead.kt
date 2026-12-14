package com.vietreader.tts.data.tts.vieneu

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Native ONNX Runtime projection head (`[1, H] @ [V, H]^T -> [1, V]`) backed by persistent
 * direct native buffers. Uses pre-packed per-column INT8 (`DynamicQuantizeLinear` +
 * `MatMulInteger` with static `Initializer` weights) so ONNX Runtime fuses `DynamicQuantizeMatMul`
 * into ARM64 SDOT/I8MM kernels (~4x lower RAM bandwidth than dynamic FP32 `Gemm`), with automatic
 * fallback to dynamic FP32 `Gemm(transB=1)` if INT8 init fails.
 */
class NativeGemmHead(
    private val env: OrtEnvironment,
    private val hiddenSize: Int,
    private val audioVocabSize: Int,
    private val textVocabSize: Int,
    nVq: Int,
    private val audioEmbFlat: FloatArray,
    textEmbFlat: FloatArray
) : Closeable {

    companion object {
        private const val TAG = "NativeGemmHead"
        private const val ONNX_IR_VERSION = 8
        private const val ONNX_OPSET_VERSION = 17
        private const val ONNX_TENSOR_FLOAT = 1
        private const val ONNX_TENSOR_INT8 = 3
        private const val ONNX_ATTR_INT = 2

        /**
         * Builds a self-contained (~220-byte) ONNX `ModelProto` with one `Gemm` (`transB=1`) node
         * taking dynamic `A: float32[1, K]`, `B: float32[N, K]` and returning `Y: float32[1, N]`.
         */
        internal fun buildGemmTransBOnnxModel(): ByteArray {
            val transBAttr = pbBytes { out ->
                writeStringField(out, 1, "transB")
                writeVarintField(out, 3, 1L) // i = 1
                writeVarintField(out, 20, ONNX_ATTR_INT.toLong())
            }
            val nodeBytes = pbBytes { out ->
                writeStringField(out, 1, "A")
                writeStringField(out, 1, "B")
                writeStringField(out, 2, "Y")
                writeStringField(out, 4, "Gemm")
                writeBytesField(out, 5, transBAttr)
            }
            val inputA = buildValueInfo("A", dimValue = 1L, dimParam = "K")
            val inputB = buildValueInfo("B", dimParam0 = "N", dimParam1 = "K")
            val outputY = buildValueInfo("Y", dimValue = 1L, dimParam = "N")

            val graphBytes = pbBytes { out ->
                writeBytesField(out, 1, nodeBytes)
                writeStringField(out, 2, "gemm_head")
                writeBytesField(out, 11, inputA)
                writeBytesField(out, 11, inputB)
                writeBytesField(out, 12, outputY)
            }
            val opsetBytes = pbBytes { out ->
                writeStringField(out, 1, "")
                writeVarintField(out, 2, ONNX_OPSET_VERSION.toLong())
            }
            return pbBytes { out ->
                writeVarintField(out, 1, ONNX_IR_VERSION.toLong())
                writeBytesField(out, 7, graphBytes)
                writeBytesField(out, 8, opsetBytes)
            }
        }

        /**
         * Builds a self-contained ONNX `ModelProto` computing `A[1, K] @ W[N, K]^T` via
         * `DynamicQuantizeLinear` -> `MatMulInteger(u8s8)` -> `Cast(FLOAT)` -> `Mul(scale_a * scale_b)`
         * with `B_q: int8[K, N]`, `B_zp: int8[] = 0`, and `B_scale: float32[1, N]` baked as static
         * initializers so ONNX Runtime pre-packs the weight matrix into ARM64 SDOT panels at init.
         */
        internal fun buildQuantizedInt8HeadOnnxModel(
            weightsRowMajor: FloatArray,
            offset: Int,
            outDim: Int,
            hiddenSize: Int
        ): ByteArray {
            val bQuant = ByteArray(hiddenSize * outDim)
            val bScaleBytes = ByteArray(outDim * 4)
            val scaleBb = ByteBuffer.wrap(bScaleBytes).order(ByteOrder.LITTLE_ENDIAN)

            for (j in 0 until outDim) {
                val rowBase = offset + j * hiddenSize
                var maxAbs = 0.0f
                for (k in 0 until hiddenSize) {
                    val v = abs(weightsRowMajor[rowBase + k])
                    if (v > maxAbs) maxAbs = v
                }
                val scale = if (maxAbs > 1e-8f) maxAbs / 127.0f else 1e-8f
                val invScale = 1.0f / scale
                scaleBb.putFloat(j * 4, scale)
                for (k in 0 until hiddenSize) {
                    val q = (weightsRowMajor[rowBase + k] * invScale).roundToInt().coerceIn(-127, 127)
                    bQuant[k * outDim + j] = q.toByte()
                }
            }

            val nDql = pbBytes { out ->
                writeStringField(out, 1, "A")
                writeStringField(out, 2, "A_q")
                writeStringField(out, 2, "A_scale")
                writeStringField(out, 2, "A_zp")
                writeStringField(out, 4, "DynamicQuantizeLinear")
            }
            val nMmi = pbBytes { out ->
                writeStringField(out, 1, "A_q")
                writeStringField(out, 1, "B_q")
                writeStringField(out, 1, "A_zp")
                writeStringField(out, 1, "B_zp")
                writeStringField(out, 2, "Y_i32")
                writeStringField(out, 4, "MatMulInteger")
            }
            val castToAttr = pbBytes { out ->
                writeStringField(out, 1, "to")
                writeVarintField(out, 3, ONNX_TENSOR_FLOAT.toLong())
                writeVarintField(out, 20, ONNX_ATTR_INT.toLong())
            }
            val nCast = pbBytes { out ->
                writeStringField(out, 1, "Y_i32")
                writeStringField(out, 2, "Y_f32")
                writeStringField(out, 4, "Cast")
                writeBytesField(out, 5, castToAttr)
            }
            val nMulScale = pbBytes { out ->
                writeStringField(out, 1, "A_scale")
                writeStringField(out, 1, "B_scale")
                writeStringField(out, 2, "AB_scale")
                writeStringField(out, 4, "Mul")
            }
            val nMulOut = pbBytes { out ->
                writeStringField(out, 1, "Y_f32")
                writeStringField(out, 1, "AB_scale")
                writeStringField(out, 2, "Y")
                writeStringField(out, 4, "Mul")
            }

            val initBq = buildTensorProto(
                name = "B_q",
                dataType = ONNX_TENSOR_INT8,
                dims = longArrayOf(hiddenSize.toLong(), outDim.toLong()),
                rawData = bQuant
            )
            val initBzp = buildTensorProto(
                name = "B_zp",
                dataType = ONNX_TENSOR_INT8,
                dims = LongArray(0),
                rawData = byteArrayOf(0)
            )
            val initBscale = buildTensorProto(
                name = "B_scale",
                dataType = ONNX_TENSOR_FLOAT,
                dims = longArrayOf(1L, outDim.toLong()),
                rawData = bScaleBytes
            )

            val inputA = buildStaticValueInfo("A", 1L, hiddenSize.toLong())
            val outputY = buildStaticValueInfo("Y", 1L, outDim.toLong())

            val graphBytes = pbBytes { out ->
                writeBytesField(out, 1, nDql)
                writeBytesField(out, 1, nMmi)
                writeBytesField(out, 1, nCast)
                writeBytesField(out, 1, nMulScale)
                writeBytesField(out, 1, nMulOut)
                writeStringField(out, 2, "gemm_head_int8")
                writeBytesField(out, 5, initBq)
                writeBytesField(out, 5, initBzp)
                writeBytesField(out, 5, initBscale)
                writeBytesField(out, 11, inputA)
                writeBytesField(out, 12, outputY)
            }
            val opsetBytes = pbBytes { out ->
                writeStringField(out, 1, "")
                writeVarintField(out, 2, ONNX_OPSET_VERSION.toLong())
            }
            return pbBytes { out ->
                writeVarintField(out, 1, ONNX_IR_VERSION.toLong())
                writeBytesField(out, 7, graphBytes)
                writeBytesField(out, 8, opsetBytes)
            }
        }

        private fun buildTensorProto(
            name: String,
            dataType: Int,
            dims: LongArray,
            rawData: ByteArray
        ): ByteArray = pbBytes { out ->
            for (d in dims) {
                writeVarintField(out, 1, d)
            }
            writeVarintField(out, 2, dataType.toLong())
            writeStringField(out, 8, name)
            writeBytesField(out, 9, rawData)
        }

        private fun buildStaticValueInfo(name: String, d0: Long, d1: Long): ByteArray {
            val dim0 = pbBytes { writeVarintField(it, 1, d0) }
            val dim1 = pbBytes { writeVarintField(it, 1, d1) }
            val shapeBytes = pbBytes { out ->
                writeBytesField(out, 1, dim0)
                writeBytesField(out, 1, dim1)
            }
            val tensorTypeBytes = pbBytes { out ->
                writeVarintField(out, 1, ONNX_TENSOR_FLOAT.toLong())
                writeBytesField(out, 2, shapeBytes)
            }
            val typeBytes = pbBytes { out ->
                writeBytesField(out, 1, tensorTypeBytes)
            }
            return pbBytes { out ->
                writeStringField(out, 1, name)
                writeBytesField(out, 2, typeBytes)
            }
        }

        private fun buildValueInfo(
            name: String,
            dimValue: Long? = null,
            dimParam0: String? = null,
            dimParam: String? = null,
            dimParam1: String? = null
        ): ByteArray {
            val dims = ArrayList<ByteArray>(2)
            if (dimValue != null) {
                dims.add(pbBytes { writeVarintField(it, 1, dimValue) })
            }
            if (dimParam0 != null) {
                dims.add(pbBytes { writeStringField(it, 2, dimParam0) })
            }
            if (dimParam != null) {
                dims.add(pbBytes { writeStringField(it, 2, dimParam) })
            }
            if (dimParam1 != null) {
                dims.add(pbBytes { writeStringField(it, 2, dimParam1) })
            }
            val shapeBytes = pbBytes { out ->
                for (d in dims) writeBytesField(out, 1, d)
            }
            val tensorTypeBytes = pbBytes { out ->
                writeVarintField(out, 1, ONNX_TENSOR_FLOAT.toLong())
                writeBytesField(out, 2, shapeBytes)
            }
            val typeBytes = pbBytes { out ->
                writeBytesField(out, 1, tensorTypeBytes)
            }
            return pbBytes { out ->
                writeStringField(out, 1, name)
                writeBytesField(out, 2, typeBytes)
            }
        }

        private inline fun pbBytes(block: (ByteArrayOutputStream) -> Unit): ByteArray {
            val out = ByteArrayOutputStream()
            block(out)
            return out.toByteArray()
        }

        private fun writeVarintField(out: ByteArrayOutputStream, fieldNum: Int, value: Long) {
            writeVarint(out, ((fieldNum shl 3) or 0).toLong())
            writeVarint(out, value)
        }

        private fun writeStringField(out: ByteArrayOutputStream, fieldNum: Int, value: String) {
            writeBytesField(out, fieldNum, value.toByteArray(Charsets.UTF_8))
        }

        private fun writeBytesField(out: ByteArrayOutputStream, fieldNum: Int, bytes: ByteArray) {
            writeVarint(out, ((fieldNum shl 3) or 2).toLong())
            writeVarint(out, bytes.size.toLong())
            out.write(bytes)
        }

        private fun writeVarint(out: ByteArrayOutputStream, rawValue: Long) {
            var v = rawValue
            while ((v and 0x7FL.inv()) != 0L) {
                out.write(((v and 0x7FL) or 0x80L).toInt())
                v = v ushr 7
            }
            out.write((v and 0x7FL).toInt())
        }
    }

    private val sessOptions: OrtSession.SessionOptions
    private val vecBuffer: FloatBuffer
    private val vecTensor: OnnxTensor
    private val singleInputFeed: Map<String, OnnxTensor>

    // Fast path: pre-packed per-head INT8 sessions
    private val int8AudioSessions: Array<OrtSession>?
    private val int8TextSession: OrtSession?
    val isQuantized: Boolean

    // Fallback path: dynamic FP32 Gemm session (only initialized if INT8 creation fails)
    private val fp32Session: OrtSession?
    private val fp32AudioBuffers: Array<FloatBuffer>?
    private val fp32AudioTensors: Array<OnnxTensor>?
    private val fp32TextBuffer: FloatBuffer?
    private val fp32TextTensor: OnnxTensor?
    private val fp32AudioFeeds: Array<Map<String, OnnxTensor>>?
    private val fp32TextFeed: Map<String, OnnxTensor>?

    init {
        val created = ArrayList<AutoCloseable>()
        try {
            sessOptions = OrtSession.SessionOptions().apply {
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                setInterOpNumThreads(1)
                setIntraOpNumThreads(1)
            }.also { created.add(it) }

            vecBuffer = ByteBuffer.allocateDirect(hiddenSize * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
            vecTensor = OnnxTensor.createTensor(
                env,
                vecBuffer,
                longArrayOf(1L, hiddenSize.toLong())
            ).also { created.add(it) }
            singleInputFeed = mapOf("A" to vecTensor)

            val audioMatSize = audioVocabSize * hiddenSize
            var builtInt8Audio: Array<OrtSession>? = null
            var builtInt8Text: OrtSession? = null
            val int8Created = ArrayList<AutoCloseable>()
            try {
                builtInt8Audio = Array(nVq) { ch ->
                    val proto = buildQuantizedInt8HeadOnnxModel(
                        weightsRowMajor = audioEmbFlat,
                        offset = ch * audioMatSize,
                        outDim = audioVocabSize,
                        hiddenSize = hiddenSize
                    )
                    env.createSession(proto, sessOptions).also { int8Created.add(it) }
                }
                val textProto = buildQuantizedInt8HeadOnnxModel(
                    weightsRowMajor = textEmbFlat,
                    offset = 0,
                    outDim = textVocabSize,
                    hiddenSize = hiddenSize
                )
                builtInt8Text = env.createSession(textProto, sessOptions).also { int8Created.add(it) }
                created.addAll(int8Created)
            } catch (err: Throwable) {
                for (c in int8Created.asReversed()) {
                    runCatching { c.close() }
                }
                Log.w(TAG, "Pre-packed INT8 head init failed, falling back to FP32 Gemm: ${err.message}")
                builtInt8Audio = null
                builtInt8Text = null
            }

            if (builtInt8Audio != null && builtInt8Text != null) {
                int8AudioSessions = builtInt8Audio
                int8TextSession = builtInt8Text
                isQuantized = true
                fp32Session = null
                fp32AudioBuffers = null
                fp32AudioTensors = null
                fp32TextBuffer = null
                fp32TextTensor = null
                fp32AudioFeeds = null
                fp32TextFeed = null
            } else {
                int8AudioSessions = null
                int8TextSession = null
                isQuantized = false
                fp32Session = env.createSession(buildGemmTransBOnnxModel(), sessOptions)
                    .also { created.add(it) }
                val audioShape = longArrayOf(audioVocabSize.toLong(), hiddenSize.toLong())
                val aBufs = Array(nVq) { ch ->
                    val buf = ByteBuffer.allocateDirect(audioMatSize * 4)
                        .order(ByteOrder.nativeOrder())
                        .asFloatBuffer()
                    buf.put(audioEmbFlat, ch * audioMatSize, audioMatSize)
                    buf.rewind()
                    buf
                }
                val aTensors = Array(nVq) { ch ->
                    OnnxTensor.createTensor(env, aBufs[ch], audioShape)
                        .also { created.add(it) }
                }
                fp32AudioBuffers = aBufs
                fp32AudioTensors = aTensors
                fp32AudioFeeds = Array(nVq) { ch ->
                    mapOf("A" to vecTensor, "B" to aTensors[ch])
                }

                val textMatSize = textVocabSize * hiddenSize
                val tBuf = ByteBuffer.allocateDirect(textMatSize * 4)
                    .order(ByteOrder.nativeOrder())
                    .asFloatBuffer()
                tBuf.put(textEmbFlat, 0, textMatSize)
                tBuf.rewind()
                val tTensor = OnnxTensor.createTensor(
                    env,
                    tBuf,
                    longArrayOf(textVocabSize.toLong(), hiddenSize.toLong())
                ).also { created.add(it) }
                fp32TextBuffer = tBuf
                fp32TextTensor = tTensor
                fp32TextFeed = mapOf("A" to vecTensor, "B" to tTensor)
            }
        } catch (t: Throwable) {
            for (c in created.asReversed()) {
                runCatching { c.close() }
            }
            throw t
        }
    }

    fun copyAudioRow(ch: Int, code: Int, dst: FloatArray) {
        val rowOff = (ch * audioVocabSize + code) * hiddenSize
        System.arraycopy(audioEmbFlat, rowOff, dst, 0, hiddenSize)
    }

    fun addAudioRowTo(ch: Int, code: Int, dst: FloatArray, dstOff: Int) {
        val rowOff = (ch * audioVocabSize + code) * hiddenSize
        val src = audioEmbFlat
        val hLen = hiddenSize
        for (h in 0 until hLen) {
            dst[dstOff + h] += src[rowOff + h]
        }
    }

    fun projectAudio(ch: Int, vec: FloatArray, outLogits: FloatArray) {
        val int8Sessions = int8AudioSessions
        if (int8Sessions != null) {
            runSession(int8Sessions[ch], vec, singleInputFeed, outLogits, audioVocabSize)
        } else {
            runSession(fp32Session!!, vec, fp32AudioFeeds!![ch], outLogits, audioVocabSize)
        }
    }

    fun projectText(vec: FloatArray, outLogits: FloatArray) {
        val int8Text = int8TextSession
        if (int8Text != null) {
            runSession(int8Text, vec, singleInputFeed, outLogits, textVocabSize)
        } else {
            runSession(fp32Session!!, vec, fp32TextFeed!!, outLogits, textVocabSize)
        }
    }

    private fun runSession(
        targetSession: OrtSession,
        vec: FloatArray,
        feed: Map<String, OnnxTensor>,
        outLogits: FloatArray,
        outDim: Int
    ) {
        vecBuffer.clear()
        vecBuffer.put(vec, 0, hiddenSize)
        vecBuffer.rewind()
        targetSession.run(feed).use { result ->
            val yTensor = result.get(0) as OnnxTensor
            val yBuf = yTensor.floatBuffer
            yBuf.position(0)
            yBuf.get(outLogits, 0, outDim)
        }
    }

    override fun close() {
        runCatching { vecTensor.close() }
        int8AudioSessions?.forEach { runCatching { it.close() } }
        runCatching { int8TextSession?.close() }
        fp32AudioTensors?.forEach { runCatching { it.close() } }
        runCatching { fp32TextTensor?.close() }
        runCatching { fp32Session?.close() }
        runCatching { sessOptions.close() }
    }
}
