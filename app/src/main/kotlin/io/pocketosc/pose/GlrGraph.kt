package io.pocketosc.pose

import com.google.protobuf.CodedOutputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Translate only the verified Google GLR v4.0 Small graph for ONNX Runtime QNN.
 * The original LiteRT file is the sole source of parameters. No second download,
 * converted model on disk, generated native code or model weights in the APK.
 * Field numbers follow schema.fbs and onnx.proto (IR 10, opset 20).
 */
internal class GlrGraph(verified: ByteBuffer) {
    private val file = verified.slice().order(ByteOrder.LITTLE_ENDIAN)
    private val model = Table(file.getInt(0))
    private val graph = model.item(2, 0)
    private fun tensor(id: Int) = graph.item(0, id)
    private fun weights(id: Int) = model.item(4, tensor(id).int(2)).bytes(0)
    private fun operator(index: Int) = graph.item(3, index)

    /** FlatBuffer table views. Missing scalar fields in this graph have default zero. */
    private inner class Table(private val pos: Int) {
        private val vtable = pos - file.getInt(pos)
        private fun field(index: Int): Int {
            val slot = 4 + index * 2
            if (slot >= file.getShort(vtable)) return 0
            val offset = file.getShort(vtable + slot).toInt()
            return if (offset == 0) 0 else pos + offset
        }
        fun int(field: Int) = field(field).let { if (it == 0) 0 else file.getInt(it) }
        fun byte(field: Int) = field(field).let { if (it == 0) 0 else file[it].toInt() }
        private fun target(i: Int) = i + file.getInt(i)
        private fun vector(i: Int) = target(field(i))
        fun count(i: Int) = file.getInt(vector(i))
        fun item(i: Int, j: Int) = Table(target(vector(i) + 4 + 4 * j))
        fun options() = Table(target(field(4)))
        fun ints(i: Int): IntArray {
            if (field(i) == 0) return intArrayOf()
            val start = vector(i)
            return IntArray(file.getInt(start)) { file.getInt(start + 4 + it * 4) }
        }
        fun bytes(i: Int): ByteBuffer {
            val start = vector(i)
            return file.duplicate().apply {
                position(start + 4)
                limit(start + 4 + file.getInt(start))
            }.slice().order(ByteOrder.LITTLE_ENDIAN)
        }
        val output get() = ints(2).single()
    }

    private fun proto(block: CodedOutputStream.() -> Unit): ByteArray {
        val bytes = ByteArrayOutputStream()
        CodedOutputStream.newInstance(bytes, 128).apply { block(); flush() }
        return bytes.toByteArray()
    }

    private fun CodedOutputStream.msg(tag: Int, body: CodedOutputStream.() -> Unit) =
        writeByteArray(tag, proto(body))

    private val initializers = linkedMapOf<String, Pair<ByteArray, ByteBuffer>>()
    private fun constant(name: String, shape: IntArray, type: Int, data: ByteBuffer): String {
        if (name !in initializers) {
            require(shape.fold(1, Int::times) * (if (type == 7) 8 else 4) == data.remaining())
            val header = proto {
                shape.forEach { writeInt64(1, it.toLong()) }
                writeInt32(2, type)
                writeString(8, name)
            }
            initializers[name] = header to data
        }
        return name
    }

    private fun name(id: Int) = "v$id"
    private fun arg(id: Int): String {
        // All initializers precede the operators' tensors, except the spatial projection.
        if (id !in 1..317 && id != 383) return name(id)
        return constant(name(id), tensor(id).ints(0), 1, weights(id))
    }

    private fun CodedOutputStream.attr(key: String, value: Any) = msg(5) {
        writeString(1, key)
        when (value) {
            is Int -> { writeInt32(20, 2); writeInt64(3, value.toLong()) }
            is IntArray -> { writeInt32(20, 7); value.forEach { writeInt64(8, it.toLong()) } }
            is Float -> { writeInt32(20, 1); writeFloat(2, value) }
            is String -> { writeInt32(20, 3); writeString(4, value) }
            else -> error(key)
        }
    }

    private fun CodedOutputStream.node(op: String, result: String, vararg inputs: String,
                                       attrs: CodedOutputStream.() -> Unit = {}): String {
        msg(1) {
            inputs.forEach { writeString(1, it) }
            writeString(2, result)
            writeString(3, "${op}_$result")
            writeString(4, op)
            attrs()
        }
        return result
    }

    private fun CodedOutputStream.transpose(id: Int, perm: IntArray): String =
        node("Transpose", "t$id", arg(id)) { attr("perm", perm) }

    private fun CodedOutputStream.matrix(id: Int, adjoint: Int): String {
        if (adjoint == 0) return arg(id)
        val rank = tensor(id).ints(0).size
        val axes = IntArray(rank) { it }
        axes[rank - 2] = rank - 1
        axes[rank - 1] = rank - 2
        return transpose(id, axes)
    }

    private fun CodedOutputStream.conv(op: Table, depthwise: Boolean) {
        val (x, w, b) = op.ints(1)
        val options = op.options()
        val stride = options.int(2)
        val pad = when {
            options.byte(0) != 0 -> intArrayOf(0, 0, 0, 0)
            stride == 2 -> intArrayOf(0, 0, 1, 1)
            else -> intArrayOf(1, 1, 1, 1)
        }
        val relu = options.byte(if (depthwise) 4 else 3) == 1
        val result = name(op.output)
        // Stay NCHW across the whole convolutional backbone, including residual adds.
        val input = if (x == 321) transpose(x, intArrayOf(0, 3, 1, 2)) else arg(x)
        val kernel = transpose(w, if (depthwise) intArrayOf(3, 0, 1, 2) else intArrayOf(0, 3, 1, 2))
        val value = node("Conv", if (relu) "c$result" else result, input, kernel, arg(b)) {
            attr("group", if (depthwise) tensor(x).ints(0).last() else 1)
            attr("strides", intArrayOf(stride, stride))
            attr("pads", pad)
            attr("kernel_shape", tensor(w).ints(0).copyOfRange(1, 3))
        }
        if (relu) node("Relu", result, value)
    }

    private fun CodedOutputStream.operations() {
        // Opcode *indices* and ranges are for the SHA-256 pinned file, not arbitrary TFLite.
        require(graph.count(3) == 577 && operator(564).output == 880)
        val normInputs = mutableMapOf<Int, Int>()
        var i = 0
        while (i <= 564) {
            val op = operator(i)
            val code = op.int(0)
            val ins = op.ints(1)
            val x = ins.first()
            val result = name(op.output)
            // Layer norm occurs as variance about the mean, or E[x²] - E[x]².
            // Some decoder heads share the normalization but have separate scale/bias.
            if (code == 11 || code == 1 && (x in normInputs || operator(i + 1).int(0) == 11)) {
                val last = i + when {
                    x in normInputs -> 2
                    code == 11 -> 9
                    else -> 12
                }
                if (x !in normInputs) normInputs[operator(last - 3).output] = x
                fun vector(k: Int): String {
                    val id = operator(k).ints(1).last()
                    return constant(name(id), intArrayOf(256), 1, weights(id))
                }
                node("LayerNormalization", name(operator(last).output), arg(normInputs[x] ?: x),
                    vector(last - 2), vector(last)) { attr("axis", -1); attr("epsilon", 1e-6f) }
                i = last + 1
                continue
            }
            when (code) {
                0 -> node("Cast", result, arg(x)) { attr("to", 1) }
                1, 2, 5 -> {
                    val kind = if (code == 1) "Mul" else if (code == 2) "Sub" else "Add"
                    val value = node(kind, if (i == 64) "nchw" else result, arg(x), arg(ins[1]))
                    if (i == 64) node("Transpose", result, value) { attr("perm", intArrayOf(0, 2, 3, 1)) }
                }
                3, 4 -> conv(op, code == 4)
                8 -> {
                    val dims = tensor(op.output).ints(0)
                    val data = ByteBuffer.allocate(8 * dims.size).order(ByteOrder.LITTLE_ENDIAN)
                    dims.forEach { data.putLong(it.toLong()) }
                    data.flip()
                    node("Reshape", result, arg(x), constant("d${ins[1]}", intArrayOf(dims.size), 7, data))
                }
                9 -> {
                    val options = op.options()
                    node("MatMul", result, matrix(x, options.byte(0)), matrix(ins[1], options.byte(1)))
                }
                10 -> node("Transpose", result, arg(x)) {
                    val data = weights(ins[1]).asIntBuffer()
                    attr("perm", IntArray(data.remaining()) { data.get() })
                }
                13 -> {
                    val bias = ins[2]
                    val weight = transpose(ins[1], intArrayOf(1, 0))
                    val value = node("MatMul", if (bias < 0) result else "m$result", arg(x), weight)
                    if (bias >= 0) node("Add", result, value, arg(bias))
                }
                14 -> node("Softmax", result, arg(x)) { attr("axis", -1) }
                15 -> node("Gelu", result, arg(x)) { attr("approximate", "tanh") }
                16 -> node("Concat", result, arg(x), arg(ins[1])) { attr("axis", 1) }
                else -> error("Unsupported GLR operator $i")
            }
            i++
        }
    }

    private fun CodedOutputStream.port(field: Int, id: Int, type: Int) = msg(field) {
        writeString(1, name(id))
        msg(2) {
            msg(1) {
                writeInt32(1, type)
                msg(2) { tensor(id).ints(0).forEach { msg(1) { writeInt64(1, it.toLong()) } } }
            }
        }
    }

    /** Stream the initializers straight into one direct ORT input, without large heap arrays. */
    fun build(): ByteBuffer {
        val topology = proto {
            writeString(2, "GLR")
            port(11, 0, 2)
            port(12, 880, 1)
            port(12, 879, 1)
            operations()
        }
        val chunks = initializers.values.map { (header, data) ->
            val prefix = proto {
                writeTag(5, 2)
                writeUInt32NoTag(header.size + CodedOutputStream.computeByteBufferSize(9, data))
                writeRawBytes(header)
                writeTag(9, 2)
                writeUInt32NoTag(data.remaining())
            }
            prefix to data
        }
        val size = topology.size + chunks.sumOf { it.first.size + it.second.remaining() }
        val start = proto {
            writeInt64(1, 10)
            msg(8) { writeInt64(2, 20) }
            writeTag(7, 2)
            writeUInt32NoTag(size)
        }
        return ByteBuffer.allocateDirect(start.size + size).order(ByteOrder.nativeOrder()).apply {
            put(start)
            put(topology)
            for ((prefix, data) in chunks) put(prefix).put(data.duplicate())
            flip()
        }
    }
}
