package yhjmew.nibnya.map

import com.google.gson.JsonObject
import yhjmew.nibnya.db.PlayerDbManager
import yhjmew.nibnya.nbt.BedrockParser
import yhjmew.nibnya.util.AppLogger

/**
 * 从存档里读出「玩家在哪里」（U5-1，2026-12-08）。
 *
 * ## 数据从哪来
 * Bedrock 把每个玩家存成 db 里的一个键 `~local_player`，
 * 内容是标准 NBT。位置在 `Pos` 里是一个 3 元素 List：
 * ```
 * Pos: [x, y, z]        // 三个 float
 * DimensionId: 0        // 0 主世界 / 1 下界 / 2 末地
 * ```
 *
 * ## 为什么单独一个类
 * 这件事和「画地图」没有关系 —— 地图是只读地形，玩家位置是**存档数据**。
 * 混进 MapSession 会让那个类继续膨胀（它已经快 550 行了）。
 *
 * ## 容错
 * 所有失败都返回 null：没有玩家数据、Pos 不是 3 个数、db 打不开。
 * **绝不抛异常** —— 地图页不能因为「这个存档还没玩家」就整个打不开。
 */
object MapPlayerPos {

    private const val TAG = "MapPlayerPos"

    /**
     * 玩家位置。
     *
     * @param x  方块 X（可以是小数，Bedrock 用 float）
     * @param z  方块 Z
     * @param y  高度，暂未使用（地图是俯视图）
     * @param dimension 维度（0/1/2）
     */
    data class Pos(val x: Double, val z: Double, val y: Double = 0.0, val dimension: Int = 0)

    /**
     * 从已打开的库读玩家位置。
     *
     * @return null = 没有玩家数据或读不出来
     */
    fun read(db: PlayerDbManager): Pos? {
        return try {
            val raw = db.readLocalPlayer() ?: return null
            parse(raw)
        } catch (e: Throwable) {
            /*
             * catch Throwable：NBT 解析在 native 层，损坏数据可能
             * 抛的不是 Exception。地图页不该因为这个崩掉。
             */
            AppLogger.debug(TAG, "读玩家位置失败：${e.message}")
            null
        }
    }

    /**
     * 解析 `~local_player` 的原始 NBT 字节。
     *
     * 抽成单独函数是为了能单独测试 —— 不需要真的打开一个 db。
     */
    fun parse(raw: ByteArray): Pos? {
        val json: JsonObject = try {
            BedrockParser.parseBytes(raw) ?: return null
        } catch (_: Throwable) {
            return null
        }

        /*
         * ⚠️ Pos 在解析结果里是**包装对象**，不是裸数组（2026-12-08 修）。
         *
         * BedrockParser 把每个 NBT 值都包成 `{t:类型, v:值}`：
         *   List  → {t:9, itemType:5, v:[x, y, z]}
         *   Float → {t:5, v:1.5}
         *
         * 早先直接 getAsJsonArray("Pos")，拿到的是那个对象，
         * 一 cast 就抛：
         *   JsonObject cannot be cast to JsonArray
         *
         * 所以要先取 v，再取数组元素。
         */
        val posEl = json.get("Pos") ?: return null
        val posArr = when {
            posEl.isJsonArray -> posEl.asJsonArray
            posEl.isJsonObject -> posEl.asJsonObject.get("v")?.takeIf { it.isJsonArray }?.asJsonArray
            else -> null
        } ?: return null

        if (posArr.size() < 3) return null

        val x = numOf(posArr.get(0)) ?: return null
        val y = numOf(posArr.get(1)) ?: return null
        val z = numOf(posArr.get(2)) ?: return null

        return Pos(x = x, z = z, y = y, dimension = intOf(json, "DimensionId") ?: 0)
    }

    /**
     * 取一个数值。
     *
     * BedrockParser 解析出来的结构有两种形态：
     *   · 原始数值（Gson 的 JsonPrimitive）
     *   · `{"t": 5, "v": 1.5}` 这种带类型标记的包装
     * 两种都要能吃。
     */
    private fun numOf(el: com.google.gson.JsonElement): Double? {
        return try {
            if (el.isJsonPrimitive) {
                el.asDouble
            } else if (el.isJsonObject) {
                val v = el.asJsonObject.get("v") ?: return null
                if (v.isJsonPrimitive) v.asDouble else null
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun intOf(json: JsonObject, key: String): Int? {
        val el = json.get(key) ?: return null
        return try {
            when {
                el.isJsonPrimitive -> el.asInt
                el.isJsonObject -> el.asJsonObject.get("v")?.takeIf { it.isJsonPrimitive }?.asInt
                else -> null
            }
        } catch (_: Throwable) {
            null
        }
    }
}
