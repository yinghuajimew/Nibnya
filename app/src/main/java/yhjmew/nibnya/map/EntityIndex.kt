package yhjmew.nibnya.map

import yhjmew.nibnya.db.LevelDb
import yhjmew.nibnya.nbt.BedrockParser
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 扫描存档里保存的实体（2026-12-09）。
 *
 * ## 键格式（和直觉不一样，踩过一次坑）
 *
 *   · 实体本体：`"actorprefix"`（11 字节）+ 8 字节 uid = **19 字节**
 *     键里**没有区块坐标**，所以不能像子区块那样按 key 算位置。
 *   · 维度摘要：`"digp"`（4 字节）+ x:i32 + z:i32 [+ dim:i32]
 *     值是若干个 8 字节 uid，一个区块一条。
 *
 * 也就是说：实体属于哪个维度、哪个区块，只能通过 digp 反查。
 * （参考 BedrockMap 的 bedrock-level：actor_key / actor_digest_key。）
 *
 * ## uid 怎么对上
 * actor 键的后 8 字节与 digp 值里的 8 字节是**同一串字节**，
 * 所以这里直接按原始字节比较，不碰大小端转换 —— 转错一次就全对不上。
 */
class EntityIndex(private val db: LevelDb) {

    private companion object {
        val ACTOR_PREFIX = "actorprefix".toByteArray(Charsets.UTF_8)   // 11
        val DIGEST_PREFIX = "digp".toByteArray(Charsets.UTF_8)         // 4
        const val UID_LEN = 8
        const val ACTOR_KEY_LEN = 11 + UID_LEN
        const val DIGEST_KEY_LEN = 4 + 8          // 主世界
        const val DIGEST_KEY_LEN_DIM = 4 + 12     // 下界 / 末地
        const val SANE_LIMIT = 1_000_000
    }

    /** @return 指定维度里保存的实体；读不动就返回空列表。 */
    fun scan(dim: Int): List<MapEntity> {
        val dimByUid = readDigests()

        val out = ArrayList<MapEntity>(256)
        val all = ArrayList<MapEntity>(256)
        try {
            db.iterator().use { it ->
                it.seekToFirst()
                while (it.isValid()) {
                    val key = it.key
                    val value = it.value
                    if (key != null && value != null &&
                        key.size == ACTOR_KEY_LEN &&
                        startsWith(key, ACTOR_PREFIX)
                    ) {
                        val uid = bytesToLong(key, ACTOR_PREFIX.size, UID_LEN)

                        /*
                         * 有摘要表就按维度过滤；一条摘要都没读到的话
                         * 说明格式和预期不同 —— 这时不过滤，至少能看见东西，
                         * 总比整层图空着好。
                         */
                        val inDim = dimByUid.isEmpty() || dimByUid[uid] == dim
                        val e = parse(value)
                        if (e != null) {
                            all.add(e)
                            if (inDim) out.add(e)
                        }
                    }
                    it.next()
                }
            }
        } catch (_: Throwable) {
            // 读不动当作没有实体，不影响地形
        }

        /*
         * 兜底：摘要表读到了，但一个都对不上。
         *
         * 说明 uid 的编码方式和预期不同（不同版本写过不同的摘要键），
         * 这时**宁可不过滤**也不能让整层图空着 —— 顶多是别的维度的
         * 实体也混进来，比「功能看起来没做」好。
         */
        val result = if (out.isEmpty() && all.isNotEmpty()) all else out

        yhjmew.nibnya.util.AppLogger.info(
            "EntityIndex",
            "dim=$dim 摘要=${dimByUid.size} 实体键=${all.size} 命中=${out.size} 输出=${result.size}"
        )
        return result
    }

    /** uid → 维度。全库扫一遍 digp。 */
    private fun readDigests(): Map<Long, Int> {
        val map = HashMap<Long, Int>(1024)
        try {
            db.iterator().use { it ->
                it.seekToFirst()
                while (it.isValid()) {
                    val key = it.key
                    val value = it.value
                    if (key != null && value != null &&
                        (key.size == DIGEST_KEY_LEN || key.size == DIGEST_KEY_LEN_DIM) &&
                        startsWith(key, DIGEST_PREFIX)
                    ) {
                        val buf = ByteBuffer.wrap(key).order(ByteOrder.LITTLE_ENDIAN)
                        val cx = buf.getInt(DIGEST_PREFIX.size)
                        val cz = buf.getInt(DIGEST_PREFIX.size + 4)
                        val d = if (key.size == DIGEST_KEY_LEN_DIM) {
                            buf.getInt(DIGEST_PREFIX.size + 8)
                        } else 0

                        if (cx in -SANE_LIMIT..SANE_LIMIT && cz in -SANE_LIMIT..SANE_LIMIT) {
                            var off = 0
                            while (off + UID_LEN <= value.size) {
                                map[bytesToLong(value, off, UID_LEN)] = d
                                off += UID_LEN
                            }
                        }
                    }
                    it.next()
                }
            }
        } catch (_: Throwable) {
        }
        return map
    }

    private fun startsWith(key: ByteArray, prefix: ByteArray): Boolean {
        if (key.size < prefix.size) return false
        for (i in prefix.indices) {
            if (key[i] != prefix[i]) return false
        }
        return true
    }

    /** 8 字节按小端读成 Long —— 只用来当 map 的键，不参与业务计算。 */
    private fun bytesToLong(arr: ByteArray, offset: Int, len: Int): Long {
        var v = 0L
        for (i in 0 until len) {
            v = v or ((arr[offset + i].toLong() and 0xFFL) shl (8 * i))
        }
        return v
    }

    private fun parse(raw: ByteArray): MapEntity? = try {
        val json = BedrockParser.parseBytes(raw) ?: return null

        val typeId = strOf(json.get("identifier")) ?: return null
        val v = json.get("Pos")?.takeIf { it.isJsonObject }
            ?.asJsonObject?.get("v") ?: return null
        if (!v.isJsonArray) return null
        val arr = v.asJsonArray
        if (arr.size() < 3) return null
        if (!arr[0].isJsonPrimitive || !arr[2].isJsonPrimitive) return null

        MapEntity(
            x = arr[0].asDouble,
            y = arr[1].takeIf { it.isJsonPrimitive }?.asDouble ?: 0.0,
            z = arr[2].asDouble,
            typeId = typeId,
        )
    } catch (_: Throwable) {
        null
    }

    /** 字段可能是裸字符串，也可能是 `{t:8, v:"..."}` 的包装。 */
    private fun strOf(el: com.google.gson.JsonElement?): String? {
        if (el == null) return null
        if (el.isJsonPrimitive) return el.asString
        if (el.isJsonObject) {
            val v = el.asJsonObject.get("v") ?: return null
            if (v.isJsonPrimitive) return v.asString
        }
        return null
    }
}
