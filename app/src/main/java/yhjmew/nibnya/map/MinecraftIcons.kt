package yhjmew.nibnya.map

import yhjmew.nibnya.R

/**
 * Minecraft 图标查找表（2026-12-09）。
 *
 * ## 图标从哪来
 * `res/drawable-nodpi/ic_entity_*.png` 与 `ic_bentity_*.png`，
 * 取自 BedrockMap 的同名资源（其 README 注明图标来自 Minecraft Wiki）。
 * 尺寸统一 16×16，放大时请关掉抗锯齿插值，否则会糊成一团棕色。
 *
 * ## 为什么是显式映射而不是 getIdentifier()
 * 反射查资源名在 R8 精简后可能查不到 —— 资源被判定「没人引用」会直接删掉。
 * 写死引用能保证它们被真正用到，也不会在混淆后失效。
 */
object MinecraftIcons {

    /** 玩家默认头像（Steve）。 */
    val playerAvatar: Int = R.drawable.ic_entity_player

    /** 实体 id → 图标。传 `minecraft:zombie` 这种带命名空间的也行。 */
    fun entity(typeId: String?): Int? {
        val id = normalize(typeId) ?: return null
        return ENTITY[aliasOf(id)]
    }

    /** 方块实体 id → 图标（箱子、熔炉、信标……）。 */
    fun blockEntity(typeId: String?): Int? {
        val id = normalize(typeId) ?: return null
        return BLOCK_ENTITY[aliasOf(id)]
    }

    /** 去掉命名空间并转小写。 */
    private fun normalize(typeId: String?): String? {
        val s = typeId?.trim()?.lowercase() ?: return null
        if (s.isEmpty()) return null
        return s.substringAfter(':')
    }

    /**
     * 游戏里的 id 与资源名不完全一致的地方。
     *
     * 只列真正对不上的：多版本实体在资源里带 `_v2`，
     * 而存档里写的还是老名字。
     */
    private fun aliasOf(id: String): String = when (id) {
        "villager" -> "villager_v2"
        "zombie_villager" -> "zombie_villager_v2"
        "evoker" -> "evocation_illager"
        "illusioner" -> "illusioner"
        else -> id
    }

    private val ENTITY: Map<String, Int> = mapOf(
        "agent" to R.drawable.ic_entity_agent,
        "alex" to R.drawable.ic_entity_alex,
        "allay" to R.drawable.ic_entity_allay,
        "anvil" to R.drawable.ic_entity_anvil,
        "area_effect_cloud" to R.drawable.ic_entity_area_effect_cloud,
        "armadillo" to R.drawable.ic_entity_armadillo,
        "armor_stand" to R.drawable.ic_entity_armor_stand,
        "armorer" to R.drawable.ic_entity_armorer,
        "arrow" to R.drawable.ic_entity_arrow,
        "axolotl" to R.drawable.ic_entity_axolotl,
        "balloon" to R.drawable.ic_entity_balloon,
        "barnacle" to R.drawable.ic_entity_barnacle,
        "bat" to R.drawable.ic_entity_bat,
        "bee" to R.drawable.ic_entity_bee,
        "blaze" to R.drawable.ic_entity_blaze,
        "boat" to R.drawable.ic_entity_boat,
        "bogged" to R.drawable.ic_entity_bogged,
        "breeze" to R.drawable.ic_entity_breeze,
        "butcher" to R.drawable.ic_entity_butcher,
        "camel" to R.drawable.ic_entity_camel,
        "camera" to R.drawable.ic_entity_camera,
        "cartographer" to R.drawable.ic_entity_cartographer,
        "cat" to R.drawable.ic_entity_cat,
        "cave_spider" to R.drawable.ic_entity_cave_spider,
        "chest_boat" to R.drawable.ic_entity_chest_boat,
        "chest_minecart" to R.drawable.ic_entity_chest_minecart,
        "chicken" to R.drawable.ic_entity_chicken,
        "cleric" to R.drawable.ic_entity_cleric,
        "cluckshroom" to R.drawable.ic_entity_cluckshroom,
        "cod" to R.drawable.ic_entity_cod,
        "command_block_minecart" to R.drawable.ic_entity_command_block_minecart,
        "copper_golem" to R.drawable.ic_entity_copper_golem,
        "cow" to R.drawable.ic_entity_cow,
        "creaking" to R.drawable.ic_entity_creaking,
        "creeper" to R.drawable.ic_entity_creeper,
        "dolphin" to R.drawable.ic_entity_dolphin,
        "donkey" to R.drawable.ic_entity_donkey,
        "dragon_fireball" to R.drawable.ic_entity_dragon_fireball,
        "drowned" to R.drawable.ic_entity_drowned,
        "efe" to R.drawable.ic_entity_efe,
        "elder_guardian" to R.drawable.ic_entity_elder_guardian,
        "ender_crystal" to R.drawable.ic_entity_ender_crystal,
        "enderman" to R.drawable.ic_entity_enderman,
        "endermite" to R.drawable.ic_entity_endermite,
        "evocation_illager" to R.drawable.ic_entity_evocation_illager,
        "falling_block" to R.drawable.ic_entity_falling_block,
        "farmer" to R.drawable.ic_entity_farmer,
        "fireball" to R.drawable.ic_entity_fireball,
        "firefly" to R.drawable.ic_entity_firefly,
        "fireworks_rocket" to R.drawable.ic_entity_fireworks_rocket,
        "fisherman" to R.drawable.ic_entity_fisherman,
        "fletcher" to R.drawable.ic_entity_fletcher,
        "fox" to R.drawable.ic_entity_fox,
        "frog" to R.drawable.ic_entity_frog,
        "ghast" to R.drawable.ic_entity_ghast,
        "glow_squid" to R.drawable.ic_entity_glow_squid,
        "goat" to R.drawable.ic_entity_goat,
        "guardian" to R.drawable.ic_entity_guardian,
        "happy_ghast" to R.drawable.ic_entity_happy_ghast,
        "herobrine" to R.drawable.ic_entity_herobrine,
        "hoglin" to R.drawable.ic_entity_hoglin,
        "hopper_minecart" to R.drawable.ic_entity_hopper_minecart,
        "horse" to R.drawable.ic_entity_horse,
        "husk" to R.drawable.ic_entity_husk,
        "ice_bomb" to R.drawable.ic_entity_ice_bomb,
        "iceologer" to R.drawable.ic_entity_iceologer,
        "illusioner" to R.drawable.ic_entity_illusioner,
        "iron_golem" to R.drawable.ic_entity_iron_golem,
        "item" to R.drawable.ic_entity_item,
        "jeb_" to R.drawable.ic_entity_jeb_,
        "jellie" to R.drawable.ic_entity_jellie,
        "johnny" to R.drawable.ic_entity_johnny,
        "kai" to R.drawable.ic_entity_kai,
        "leash_knot" to R.drawable.ic_entity_leash_knot,
        "leatherworker" to R.drawable.ic_entity_leatherworker,
        "librarian" to R.drawable.ic_entity_librarian,
        "lightning" to R.drawable.ic_entity_lightning,
        "llama" to R.drawable.ic_entity_llama,
        "magma_cube" to R.drawable.ic_entity_magma_cube,
        "makena" to R.drawable.ic_entity_makena,
        "mars" to R.drawable.ic_entity_mars,
        "meerkat" to R.drawable.ic_entity_meerkat,
        "merl" to R.drawable.ic_entity_merl,
        "minecart" to R.drawable.ic_entity_minecart,
        "moobloom" to R.drawable.ic_entity_moobloom,
        "moolip" to R.drawable.ic_entity_moolip,
        "mooshroom" to R.drawable.ic_entity_mooshroom,
        "mule" to R.drawable.ic_entity_mule,
        "nautilus" to R.drawable.ic_entity_nautilus,
        "noor" to R.drawable.ic_entity_noor,
        "npc" to R.drawable.ic_entity_npc,
        "ocelot" to R.drawable.ic_entity_ocelot,
        "ominous_item_spawner" to R.drawable.ic_entity_ominous_item_spawner,
        "ostrich" to R.drawable.ic_entity_ostrich,
        "painting" to R.drawable.ic_entity_painting,
        "panda" to R.drawable.ic_entity_panda,
        "parrot" to R.drawable.ic_entity_parrot,
        "phantom" to R.drawable.ic_entity_phantom,
        "pig" to R.drawable.ic_entity_pig,
        "piglin" to R.drawable.ic_entity_piglin,
        "piglin_brute" to R.drawable.ic_entity_piglin_brute,
        "pillager" to R.drawable.ic_entity_pillager,
        "player" to R.drawable.ic_entity_player,
        "polar_bear" to R.drawable.ic_entity_polar_bear,
        "pufferfish" to R.drawable.ic_entity_pufferfish,
        "rabbit" to R.drawable.ic_entity_rabbit,
        "rana" to R.drawable.ic_entity_rana,
        "rascal" to R.drawable.ic_entity_rascal,
        "ravager" to R.drawable.ic_entity_ravager,
        "salmon" to R.drawable.ic_entity_salmon,
        "scaffolding" to R.drawable.ic_entity_scaffolding,
        "sheep" to R.drawable.ic_entity_sheep,
        "shepherd" to R.drawable.ic_entity_shepherd,
        "shulker" to R.drawable.ic_entity_shulker,
        "shulker_bullet" to R.drawable.ic_entity_shulker_bullet,
        "silverfish" to R.drawable.ic_entity_silverfish,
        "skeleton" to R.drawable.ic_entity_skeleton,
        "skeleton_horse" to R.drawable.ic_entity_skeleton_horse,
        "slime" to R.drawable.ic_entity_slime,
        "small_fireball" to R.drawable.ic_entity_small_fireball,
        "sniffer" to R.drawable.ic_entity_sniffer,
        "snow_golem" to R.drawable.ic_entity_snow_golem,
        "snowball" to R.drawable.ic_entity_snowball,
        "spider" to R.drawable.ic_entity_spider,
        "squid" to R.drawable.ic_entity_squid,
        "stray" to R.drawable.ic_entity_stray,
        "strider" to R.drawable.ic_entity_strider,
        "sunny" to R.drawable.ic_entity_sunny,
        "tadpole" to R.drawable.ic_entity_tadpole,
        "thrown_trident" to R.drawable.ic_entity_thrown_trident,
        "tnt" to R.drawable.ic_entity_tnt,
        "tnt_minecart" to R.drawable.ic_entity_tnt_minecart,
        "toast" to R.drawable.ic_entity_toast,
        "trader_llama" to R.drawable.ic_entity_trader_llama,
        "tripod_camera" to R.drawable.ic_entity_tripod_camera,
        "tropicalfish" to R.drawable.ic_entity_tropicalfish,
        "turtle" to R.drawable.ic_entity_turtle,
        "vex" to R.drawable.ic_entity_vex,
        "villager_v2" to R.drawable.ic_entity_villager_v2,
        "vindicator" to R.drawable.ic_entity_vindicator,
        "vulture" to R.drawable.ic_entity_vulture,
        "wandering_trader" to R.drawable.ic_entity_wandering_trader,
        "warden" to R.drawable.ic_entity_warden,
        "wind_charge_projectile" to R.drawable.ic_entity_wind_charge_projectile,
        "witch" to R.drawable.ic_entity_witch,
        "wither" to R.drawable.ic_entity_wither,
        "wither_skeleton" to R.drawable.ic_entity_wither_skeleton,
        "wither_skull" to R.drawable.ic_entity_wither_skull,
        "wither_skull_dangerous" to R.drawable.ic_entity_wither_skull_dangerous,
        "wolf" to R.drawable.ic_entity_wolf,
        "xp_orb" to R.drawable.ic_entity_xp_orb,
        "zoglin" to R.drawable.ic_entity_zoglin,
        "zombie" to R.drawable.ic_entity_zombie,
        "zombie_horse" to R.drawable.ic_entity_zombie_horse,
        "zombie_pigman" to R.drawable.ic_entity_zombie_pigman,
        "zombie_villager_v2" to R.drawable.ic_entity_zombie_villager_v2,
    )

    private val BLOCK_ENTITY: Map<String, Int> = mapOf(
        "banner" to R.drawable.ic_bentity_banner,
        "barrel" to R.drawable.ic_bentity_barrel,
        "beacon" to R.drawable.ic_bentity_beacon,
        "bed" to R.drawable.ic_bentity_bed,
        "bee_nest" to R.drawable.ic_bentity_bee_nest,
        "bell" to R.drawable.ic_bentity_bell,
        "blastfurnace" to R.drawable.ic_bentity_blastfurnace,
        "brewingstand" to R.drawable.ic_bentity_brewingstand,
        "calibratedsculksensor" to R.drawable.ic_bentity_calibratedsculksensor,
        "campfire" to R.drawable.ic_bentity_campfire,
        "chest" to R.drawable.ic_bentity_chest,
        "commandblock" to R.drawable.ic_bentity_commandblock,
        "comparator" to R.drawable.ic_bentity_comparator,
        "conduit" to R.drawable.ic_bentity_conduit,
        "crafter" to R.drawable.ic_bentity_crafter,
        "daylightdetector" to R.drawable.ic_bentity_daylightdetector,
        "dispenser" to R.drawable.ic_bentity_dispenser,
        "dropper" to R.drawable.ic_bentity_dropper,
        "enchanttable" to R.drawable.ic_bentity_enchanttable,
        "enderchest" to R.drawable.ic_bentity_enderchest,
        "endgateway" to R.drawable.ic_bentity_endgateway,
        "flowerpot" to R.drawable.ic_bentity_flowerpot,
        "furnace" to R.drawable.ic_bentity_furnace,
        "glowitemframe" to R.drawable.ic_bentity_glowitemframe,
        "hopper" to R.drawable.ic_bentity_hopper,
        "itemframe" to R.drawable.ic_bentity_itemframe,
        "jigsaw" to R.drawable.ic_bentity_jigsaw,
        "jukebox" to R.drawable.ic_bentity_jukebox,
        "lectern" to R.drawable.ic_bentity_lectern,
        "lodestone" to R.drawable.ic_bentity_lodestone,
        "mobspawner" to R.drawable.ic_bentity_mobspawner,
        "movingblock" to R.drawable.ic_bentity_movingblock,
        "netherreactorcore" to R.drawable.ic_bentity_netherreactorcore,
        "piston" to R.drawable.ic_bentity_piston,
        "pistonarm" to R.drawable.ic_bentity_pistonarm,
        "sand" to R.drawable.ic_bentity_sand,
        "sculksensor" to R.drawable.ic_bentity_sculksensor,
        "shulkerbox" to R.drawable.ic_bentity_shulkerbox,
        "sign" to R.drawable.ic_bentity_sign,
        "skeletonskull" to R.drawable.ic_bentity_skeletonskull,
        "smoker" to R.drawable.ic_bentity_smoker,
        "spore_blossom" to R.drawable.ic_bentity_spore_blossom,
        "trialspawner" to R.drawable.ic_bentity_trialspawner,
        "vault" to R.drawable.ic_bentity_vault,
    )
}
