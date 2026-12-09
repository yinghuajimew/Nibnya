package yhjmew.nibnya.map

/**
 * 地图上的一个实体（2026-12-09）。
 *
 * 只保留俯视地图需要的三个字段。Y 不参与绘制，但保留下来，
 * 将来做「按高度分层」时直接可用。
 */
data class MapEntity(
    val x: Double,
    val y: Double,
    val z: Double,
    /** `minecraft:zombie` 这种完整 id。 */
    val typeId: String,
)
