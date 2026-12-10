package yhjmew.nibnya.map

/**
 * Bedrock 版史莱姆区块判定（2026-12-10）。
 *
 * ## 算法来源
 * 与存档种子**无关**，只由区块坐标决定：
 *
 *     seed = (x * 0x1f1f1f1f) ^ z        // uint32 运算
 *     mt19937(seed)() % 10 == 0          // 十分之一的区块是史莱姆
 *
 * 两份独立实现互相印证：
 *   · Blocktopograph `SlimeChunkRenderer.isSlimeChunk`
 *     （@protolambda / @jocopa3 逆向）
 *   · BedrockMap 的 `chunk_pos::is_slime`
 *
 * 后者用的是 `std::mt19937(seed)() % 10 == 0`，前者是同一算法的
 * 位运算优化版（把 `% 10` 展开成 umull + 移位）。两者结果一致。
 *
 * ## 为什么不用世界种子
 * 逆向结论是 Bedrock 的史莱姆区块不掺种子 —— 所有世界的史莱姆
 * 区块位置相同。这一点和 Java 版不同，容易被想当然写错。
 */
object SlimeChunks {

    fun isSlime(chunkX: Int, chunkZ: Int): Boolean {
        val seed = ((chunkX.toLong() * 0x1f1f1f1fL) and 0xFFFFFFFFL) xor
            (chunkZ.toLong() and 0xFFFFFFFFL)
        val r = Mt19937(seed)
        return (r.nextInt().toLong() and 0xFFFFFFFFL) % 10L == 0L
    }

    /** 标准 MT19937，只取第一个输出。 */
    private class Mt19937(seed: Long) {
        private val mt = IntArray(624)
        private var index = 624

        init {
            mt[0] = seed.toInt()
            for (i in 1 until 624) {
                mt[i] = 1812433253 * (mt[i - 1] xor (mt[i - 1] ushr 30)) + i
            }
        }

        fun nextInt(): Int {
            if (index >= 624) twist()
            var y = mt[index++]
            y = y xor (y ushr 11)
            y = y xor ((y shl 7) and 0x9d2c5680.toInt())
            y = y xor ((y shl 15) and 0xefc60000.toInt())
            y = y xor (y ushr 18)
            return y
        }

        private fun twist() {
            for (i in 0 until 624) {
                val y = (mt[i] and 0x80000000.toInt()) or
                    (mt[(i + 1) % 624] and 0x7fffffff)
                mt[i] = mt[(i + 397) % 624] xor (y ushr 1) xor
                    (if (y and 1 != 0) 0x9908b0df.toInt() else 0)
            }
            index = 0
        }
    }
}
