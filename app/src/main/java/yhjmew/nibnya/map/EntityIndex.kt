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

    /**
     * uid -> (维度, 区块坐标)。
     *
     * 原来只记维度。编辑实体需要知道「这个实体属于哪个区块」——
     * 长按某个区块时才列得出它下面的实体。
     */
    private data class Digest(val dim: Int, val cx: Int, val cz: Int)

    /**
     * 一条实体记录（2026-12-19 加）。
     *
     * [MapEntity] 只有画图要的三个字段；编辑实体需要 uid（定位数据库里的
     * 那条记录）和区块坐标（决定「这个区块里有哪些实体」），
     * 所以单独包一层，而不是往 [MapEntity] 里塞。
     */
    data class Record(
        val uid: Long,
        val entity: MapEntity,
        val chunkX: Int,
        val chunkZ: Int,
        val dim: Int,
    )

    /** @return 指定维度里保存的实体；读不动就返回空列表。 */
    fun scan(dim: Int): List<MapEntity> = scanRecords(dim).map { it.entity }

    /**
     * 带 uid / 区块信息的扫描（2026-12-19）。
     *
     * 与 [scan] 同一趟遍历，只是多留下几样东西。
     * 「编辑实体」要靠 uid 找到数据库里那条 actorprefix 记录。
     */
    fun scanRecords(dim: Int): List<Record> {
        val dimByUid = HashMap<Long, Digest>(1024)
        val all = ArrayList<Pair<Long, MapEntity>>(256)
        var digestKeys = 0
        var actorKeys = 0

        /*
         * 一次遍历同时收两类键（2026-12-09）。
         *
         * 之前分两趟：先扫 digp 建表，再扫 actorprefix。这个库有 150 万个键，
         * 每趟都是全遍历，白白多花一倍时间 —— 而且用户看到的就是
         * 「区块索引都好了，实体一直不出来」。
         */
        try {
            db.iterator().use { it ->
                it.seekToFirst()
                while (it.isValid()) {
                    val key = it.key
                    val value = it.value

                    if (key != null && value != null) {
                        if ((key.size == DIGEST_KEY_LEN || key.size == DIGEST_KEY_LEN_DIM) &&
                            startsWith(key, DIGEST_PREFIX)
                        ) {
                            digestKeys++
                            readDigestEntry(key, value, dimByUid)
                        } else if (key.size == ACTOR_KEY_LEN &&
                            startsWith(key, ACTOR_PREFIX)
                        ) {
                            actorKeys++
                            val uid = bytesToLong(key, ACTOR_PREFIX.size, UID_LEN)
                            parse(value)?.let { all.add(uid to it) }
                        }
                    }
                    it.next()
                }
            }
        } catch (e: Throwable) {
            yhjmew.nibnya.util.AppLogger.warn("EntityIndex", "扫描中断：${e.message}")
        }

        /*
         * 输出带 uid / 区块的记录（2026-12-19）。
         *
         * 区块坐标从摘要表拿；摘要表没命中时退回「用世界坐标算区块」——
         * 那本来就是实体的真实位置，比不填好。
         */
        val out = ArrayList<Record>(all.size)
        for ((uid, e) in all) {
            val d = dimByUid[uid]
            if (d != null && d.dim != dim) continue
            out.add(
                Record(
                    uid = uid,
                    entity = e,
                    chunkX = d?.cx ?: Math.floorDiv(e.x.toInt(), 16),
                    chunkZ = d?.cz ?: Math.floorDiv(e.z.toInt(), 16),
                    dim = d?.dim ?: dim,
                )
            )
        }

        /*
         * 兜底（2026-12-20 修 bug）。
         *
         * 上一版是 `if (out.isEmpty()) 全量返回 all` —— 只要本维度一条都对上，
         * 就把**所有维度**的实体全塞进来。后果：自定义维度（3、4…）里
         * 能看到主世界的恶魂、下界的猪灵、末地的末影人。
         * 用户截图里维度 3 那一堆东西就是这么来的。
         *
         * 摘要表编码对不上时确实不该让地图空着，但兜底也得**认维度**：
         *   · 能查到 dim 的 → 只留 dim 相符的
         *   · 查不到的     → 只在主世界兜底（拿不到维度信息时，
         *                     主世界是最可能的归属）
         */
        val result = if (out.isEmpty() && all.isNotEmpty()) {
            all.mapNotNull { (uid, e) ->
                val d = dimByUid[uid]
                // 有摘要按摘要过滤；没摘要只在主世界收
                if (d != null) {
                    if (d.dim != dim) return@mapNotNull null
                } else if (dim != 0) {
                    return@mapNotNull null
                }
                Record(
                    uid = uid, entity = e,
                    chunkX = d?.cx ?: Math.floorDiv(e.x.toInt(), 16),
                    chunkZ = d?.cz ?: Math.floorDiv(e.z.toInt(), 16),
                    dim = d?.dim ?: dim,
                )
            }
        } else {
            out
        }

        yhjmew.nibnya.util.AppLogger.info(
            "EntityIndex",
            "dim=$dim digp键=$digestKeys 摘要=${dimByUid.size} " +
                "actor键=$actorKeys 解析成功=${all.size} 命中=${out.size} 输出=${result.size}"
        )
        return result
    }

    /**
     * 某区块里的实体（2026-12-19）。
     *
     * 长按区块 →「编辑实体」用它。全量扫一遍再按区块过滤 ——
     * 摘要表本来就是全库扫的产物，没有更省的路。
     */
    fun entitiesInChunk(cx: Int, cz: Int, dim: Int): List<Record> {
        val all = scanRecords(dim)
        val hit = all.filter { it.chunkX == cx && it.chunkZ == cz }
        if (hit.isNotEmpty()) return hit

        /*
         * 兜底：空实体（2026-12-20）。
         *
         * 「添加实体」建的空壳没有 Pos，坐标读成 0,0,0，
         * 区块归属由 digp 决定 —— 但如果 digp 还没写（新建的记录），
         * chunkX/chunkZ 会按 floorDiv(0,16) 算成 0,0，
         * 用户长按别的区块就永远看不到它。
         *
         * 这里把「没有任何内容的记录」在本维度全部收进来，
         * 让用户至少能在某个区块里找到它并开始填字段。
         */
        return all.filter {
            it.entity.typeId.isBlank() &&
                Math.floorDiv(it.entity.x.toInt(), 16) == 0 &&
                Math.floorDiv(it.entity.z.toInt(), 16) == 0
        }
    }

    /** 把一条 digp 的键/值并进 uid→(维度,区块) 表。 */
    private fun readDigestEntry(
        key: ByteArray,
        value: ByteArray,
        into: MutableMap<Long, Digest>,
    ) {
        val buf = ByteBuffer.wrap(key).order(ByteOrder.LITTLE_ENDIAN)
        val cx = buf.getInt(DIGEST_PREFIX.size)
        val cz = buf.getInt(DIGEST_PREFIX.size + 4)
        if (cx !in -SANE_LIMIT..SANE_LIMIT || cz !in -SANE_LIMIT..SANE_LIMIT) return

        val d = if (key.size == DIGEST_KEY_LEN_DIM) {
            buf.getInt(DIGEST_PREFIX.size + 8)
        } else 0

        var off = 0
        while (off + UID_LEN <= value.size) {
            into[bytesToLong(value, off, UID_LEN)] = Digest(d, cx, cz)
            off += UID_LEN
        }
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

    /**
     * 解析一条实体 NBT。
     *
     * 允许「空壳」（2026-12-20）：用户点「添加实体」时建的是一条
     * 什么都没有的记录，等着他自己长按根节点往里加字段。
     *
     * 这种记录没有 identifier / Pos，按老逻辑会被 return null 直接
     * 丢掉 —— 结果就是「建了但列表里看不到」。
     * 现在缺字段就给默认值：
     *   · identifier 缺失 → 空串（列表显示成「»？」）
     *   · Pos 缺失       → 0,0,0（排序时排在最后，见 entitiesInChunk）
     */
    private fun parse(raw: ByteArray): MapEntity? = try {
        val json = BedrockParser.parseBytes(raw) ?: return null

        val typeId = strOf(json.get("identifier")) ?: ""
        val v = json.get("Pos")?.takeIf { it.isJsonObject }?.asJsonObject?.get("v")
        val arr = if (v != null && v.isJsonArray) v.asJsonArray else null
        val ok = arr != null && arr.size() >= 3 &&
            arr[0].isJsonPrimitive && arr[2].isJsonPrimitive

        MapEntity(
            x = if (ok) arr!![0].asDouble else 0.0,
            y = if (ok) (arr!![1].takeIf { it.isJsonPrimitive }?.asDouble ?: 0.0) else 0.0,
            z = if (ok) arr!![2].asDouble else 0.0,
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
