package com.mmetem55.prytinq.driver.ipp

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/** IPP value tags (RFC 8010 §3.5.2). */
object Tag {
    const val OPERATION_GROUP = 0x01; const val JOB_GROUP = 0x02; const val END = 0x03; const val PRINTER_GROUP = 0x04
    const val UNSUPPORTED_GROUP = 0x05
    const val UNSUPPORTED = 0x10; const val UNKNOWN = 0x12; const val NO_VALUE = 0x13
    const val INTEGER = 0x21; const val BOOLEAN = 0x22; const val ENUM = 0x23
    const val OCTETS = 0x30; const val DATETIME = 0x31; const val RESOLUTION = 0x32; const val RANGE = 0x33
    const val BEG_COLLECTION = 0x34; const val TEXT_LANG = 0x35; const val NAME_LANG = 0x36; const val END_COLLECTION = 0x37
    const val TEXT = 0x41; const val NAME = 0x42; const val KEYWORD = 0x44; const val URI = 0x45; const val URI_SCHEME = 0x46
    const val CHARSET = 0x47; const val LANGUAGE = 0x48; const val MIME = 0x49; const val MEMBER_NAME = 0x4A
}

object Op {
    const val PRINT_JOB = 0x0002; const val VALIDATE_JOB = 0x0004; const val CANCEL_JOB = 0x0008
    const val GET_JOB_ATTRIBUTES = 0x0009; const val GET_PRINTER_ATTRIBUTES = 0x000B
}

data class IppResolution(val x: Int, val y: Int, val units: Int)
data class IppRange(val lo: Int, val hi: Int)
class IppCollection(val members: Map<String, IppAttribute>) {
    fun int(name: String) = members[name]?.ints()?.firstOrNull()
    fun string(name: String) = members[name]?.strings()?.firstOrNull()
    fun collection(name: String) = members[name]?.values?.firstOrNull() as? IppCollection
}

/** One attribute with one or more values. Value classes: Int, Boolean, String, ByteArray, IppResolution, IppRange, IppCollection. */
class IppAttribute(val name: String, val tag: Int, val values: MutableList<Any> = mutableListOf()) {
    fun strings(): List<String> = values.filterIsInstance<String>()
    fun ints(): List<Int> = values.filterIsInstance<Int>()
    fun bools(): List<Boolean> = values.filterIsInstance<Boolean>()
    fun collections(): List<IppCollection> = values.filterIsInstance<IppCollection>()
    fun ranges(): List<IppRange> = values.filterIsInstance<IppRange>()
    fun resolutions(): List<IppResolution> = values.filterIsInstance<IppResolution>()
}

class IppGroup(val tag: Int, val attributes: LinkedHashMap<String, IppAttribute> = LinkedHashMap()) {
    operator fun get(name: String): IppAttribute? = attributes[name]
}

class IppMessage(
    val versionMajor: Int = 1,
    val versionMinor: Int = 1,
    /** Operation id (request) or status code (response). */
    val code: Int,
    val requestId: Int,
    val groups: MutableList<IppGroup> = mutableListOf(),
    /** Bytes after the end-of-attributes tag (document data in requests, usually empty in responses). */
    val trailing: ByteArray = ByteArray(0),
) {
    val isSuccess get() = code < 0x0100

    fun group(tag: Int): IppGroup? = groups.firstOrNull { it.tag == tag }
    fun printerAttrs(): Map<String, IppAttribute> = group(Tag.PRINTER_GROUP)?.attributes ?: emptyMap()
    fun jobAttrs(): Map<String, IppAttribute> = group(Tag.JOB_GROUP)?.attributes ?: emptyMap()
    fun operationAttrs(): Map<String, IppAttribute> = group(Tag.OPERATION_GROUP)?.attributes ?: emptyMap()

    fun encode(): ByteArray {
        val bos = ByteArrayOutputStream()
        val o = DataOutputStream(bos)
        o.writeByte(versionMajor); o.writeByte(versionMinor); o.writeShort(code); o.writeInt(requestId)
        for (g in groups) {
            o.writeByte(g.tag)
            for (a in g.attributes.values) writeAttribute(o, a)
        }
        o.writeByte(Tag.END)
        o.write(trailing)
        return bos.toByteArray()
    }

    companion object {
        fun request(op: Int, requestId: Int, major: Int = 1, minor: Int = 1) = IppMessage(major, minor, op, requestId)

        private fun writeAttribute(o: DataOutputStream, a: IppAttribute) {
            a.values.forEachIndexed { i, v ->
                val tag = if (v is IppCollection) Tag.BEG_COLLECTION else a.tag
                o.writeByte(tag)
                val nameBytes = if (i == 0) a.name.toByteArray(Charsets.UTF_8) else ByteArray(0)
                o.writeShort(nameBytes.size); o.write(nameBytes)
                writeValue(o, tag, v)
            }
        }

        private fun writeValue(o: DataOutputStream, tag: Int, v: Any) {
            when (v) {
                is Int -> { o.writeShort(4); o.writeInt(v) }
                is Boolean -> { o.writeShort(1); o.writeByte(if (v) 1 else 0) }
                is String -> { val b = v.toByteArray(Charsets.UTF_8); o.writeShort(b.size); o.write(b) }
                is ByteArray -> { o.writeShort(v.size); o.write(v) }
                is IppResolution -> { o.writeShort(9); o.writeInt(v.x); o.writeInt(v.y); o.writeByte(v.units) }
                is IppRange -> { o.writeShort(8); o.writeInt(v.lo); o.writeInt(v.hi) }
                is IppCollection -> {
                    o.writeShort(0)
                    for (m in v.members.values) {
                        // memberAttrName, then the value (with empty name), per RFC 8010 §3.1.6
                        o.writeByte(Tag.MEMBER_NAME); o.writeShort(0)
                        val n = m.name.toByteArray(Charsets.UTF_8); o.writeShort(n.size); o.write(n)
                        m.values.forEach { mv ->
                            val t = if (mv is IppCollection) Tag.BEG_COLLECTION else m.tag
                            o.writeByte(t); o.writeShort(0); writeValue(o, t, mv)
                        }
                    }
                    o.writeByte(Tag.END_COLLECTION); o.writeShort(0); o.writeShort(0)
                }
                else -> error("unsupported IPP value ${v::class}")
            }
        }

        /** Parses a full IPP message (request or response). Everything after the end tag lands in [trailing]. */
        fun decode(data: ByteArray): IppMessage {
            val r = Reader(data)
            val major = r.u8(); val minor = r.u8(); val code = r.u16(); val reqId = r.i32()
            val groups = mutableListOf<IppGroup>()
            var group: IppGroup? = null
            var last: IppAttribute? = null
            while (r.hasMore()) {
                val tag = r.u8()
                if (tag == Tag.END) break
                if (tag <= 0x0F) { // delimiter
                    group = IppGroup(tag); groups += group; last = null; continue
                }
                val nameLen = r.u16()
                val name = if (nameLen > 0) String(r.bytes(nameLen), Charsets.UTF_8) else ""
                val value = readValue(r, tag)
                val g = group ?: continue
                if (nameLen == 0 && last != null) last.values += value
                else {
                    val a = IppAttribute(name, tag, mutableListOf(value)); g.attributes[name] = a; last = a
                }
            }
            return IppMessage(major, minor, code, reqId, groups, data.copyOfRange(r.pos, data.size))
        }

        private fun readValue(r: Reader, tag: Int): Any {
            if (tag == Tag.BEG_COLLECTION) { r.u16(); return readCollection(r) }
            val len = r.u16()
            val b = r.bytes(len)
            return when (tag) {
                Tag.INTEGER, Tag.ENUM -> if (len == 4) Reader(b).i32() else 0
                Tag.BOOLEAN -> b.firstOrNull()?.toInt() == 1
                Tag.RESOLUTION -> Reader(b).let { IppResolution(it.i32(), it.i32(), it.u8()) }
                Tag.RANGE -> Reader(b).let { IppRange(it.i32(), it.i32()) }
                Tag.UNSUPPORTED, Tag.UNKNOWN, Tag.NO_VALUE, Tag.OCTETS, Tag.DATETIME -> b
                else -> String(b, Charsets.UTF_8)
            }
        }

        private fun readCollection(r: Reader): IppCollection {
            val members = LinkedHashMap<String, IppAttribute>()
            var memberName = ""
            var lastAttr: IppAttribute? = null
            while (r.hasMore()) {
                val tag = r.u8()
                if (tag == Tag.END_COLLECTION) { r.u16(); r.u16(); break }
                val nameLen = r.u16(); r.bytes(nameLen)
                if (tag == Tag.MEMBER_NAME) {
                    val len = r.u16(); memberName = String(r.bytes(len), Charsets.UTF_8); lastAttr = null; continue
                }
                val v = readValue(r, tag)
                if (lastAttr == null) { lastAttr = IppAttribute(memberName, tag, mutableListOf(v)); members[memberName] = lastAttr }
                else lastAttr.values += v
            }
            return IppCollection(members)
        }

        private class Reader(val d: ByteArray) {
            var pos = 0
            fun hasMore() = pos < d.size
            fun u8() = d[pos++].toInt() and 0xFF
            fun u16() = (u8() shl 8) or u8()
            fun i32() = (u8() shl 24) or (u8() shl 16) or (u8() shl 8) or u8()
            fun bytes(n: Int): ByteArray { val out = d.copyOfRange(pos, minOf(pos + n, d.size)); pos += n; return out }
        }
    }
}
