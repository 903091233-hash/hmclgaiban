/*
 * HMCL Packet Interceptor Agent — X-Ray Block Visibility Checker
 *
 * Determines which blocks should remain visible in X-Ray mode.
 * Ore blocks render normally; stone/dirt/gravel etc. become invisible.
 */
package org.jackhuang.hmcl.agent;

import java.util.HashSet;
import java.util.Set;

/// Utility for checking block visibility in X-Ray mode.
/// Three tiers:
///   1. ORE       → always visible (shows through any block)
///   2. ROCK      → glass-textured (semi-transparent, helps with navigation)
///   3. NORMAL    → rendered with original texture (dirt, logs, grass, etc.)
public final class XRayChecker {

    private XRayChecker() {}

    /// Ore block IDs — always fully visible.
    private static final Set<String> ORE_NAMES = new HashSet<>();

    /// Rock/stone block IDs — rendered with glass texture (semi-transparent).
    private static final Set<String> ROCK_NAMES = new HashSet<>();

    static {
        // ─── Ores ───
        ORE_NAMES.add("minecraft:diamond_ore");
        ORE_NAMES.add("minecraft:deepslate_diamond_ore");
        ORE_NAMES.add("minecraft:emerald_ore");
        ORE_NAMES.add("minecraft:deepslate_emerald_ore");
        ORE_NAMES.add("minecraft:iron_ore");
        ORE_NAMES.add("minecraft:deepslate_iron_ore");
        ORE_NAMES.add("minecraft:gold_ore");
        ORE_NAMES.add("minecraft:deepslate_gold_ore");
        ORE_NAMES.add("minecraft:copper_ore");
        ORE_NAMES.add("minecraft:deepslate_copper_ore");
        ORE_NAMES.add("minecraft:lapis_ore");
        ORE_NAMES.add("minecraft:deepslate_lapis_ore");
        ORE_NAMES.add("minecraft:redstone_ore");
        ORE_NAMES.add("minecraft:deepslate_redstone_ore");
        ORE_NAMES.add("minecraft:coal_ore");
        ORE_NAMES.add("minecraft:deepslate_coal_ore");
        ORE_NAMES.add("minecraft:nether_gold_ore");
        ORE_NAMES.add("minecraft:nether_quartz_ore");
        ORE_NAMES.add("minecraft:ancient_debris");
        // Valuable blocks
        ORE_NAMES.add("minecraft:spawner");
        ORE_NAMES.add("minecraft:chest");
        ORE_NAMES.add("minecraft:trapped_chest");
        ORE_NAMES.add("minecraft:ender_chest");
        ORE_NAMES.add("minecraft:furnace");
        ORE_NAMES.add("minecraft:blast_furnace");
        ORE_NAMES.add("minecraft:smithing_table");
        ORE_NAMES.add("minecraft:enchanting_table");
        ORE_NAMES.add("minecraft:anvil");
        ORE_NAMES.add("minecraft:crafting_table");
        ORE_NAMES.add("minecraft:beacon");
        ORE_NAMES.add("minecraft:conduit");

        // ─── Rocks (glass-textured, semi-transparent) ───
        ROCK_NAMES.add("minecraft:stone");
        ROCK_NAMES.add("minecraft:cobblestone");
        ROCK_NAMES.add("minecraft:mossy_cobblestone");
        ROCK_NAMES.add("minecraft:andesite");
        ROCK_NAMES.add("minecraft:diorite");
        ROCK_NAMES.add("minecraft:granite");
        ROCK_NAMES.add("minecraft:deepslate");
        ROCK_NAMES.add("minecraft:tuff");
        ROCK_NAMES.add("minecraft:calcite");
        ROCK_NAMES.add("minecraft:dripstone_block");
        ROCK_NAMES.add("minecraft:gravel");
        ROCK_NAMES.add("minecraft:sandstone");
        ROCK_NAMES.add("minecraft:red_sandstone");
        ROCK_NAMES.add("minecraft:netherrack");
        ROCK_NAMES.add("minecraft:end_stone");
        ROCK_NAMES.add("minecraft:obsidian");
        ROCK_NAMES.add("minecraft:basalt");
        ROCK_NAMES.add("minecraft:blackstone");
        ROCK_NAMES.add("minecraft:bedrock");
    }

    /// Extracts block ID from a BlockState via BuiltInRegistries.
    private static String getBlockId(Object state) throws Exception {
        Object block = state.getClass().getMethod("getBlock").invoke(state);
        Class<?> registryClass = Class.forName("net.minecraft.core.registries.BuiltInRegistries");
        Object blockRegistry = registryClass.getField("BLOCK").get(null);
        Object key = blockRegistry.getClass().getMethod("getKey", Object.class).invoke(blockRegistry, block);
        return key.toString();
    }

    /// Returns true if the block is an ore (should shine through everything).
    public static boolean isOre(Object state) {
        if (state == null) return false;
        try {
            String id = getBlockId(state);
            boolean ore = ORE_NAMES.contains(id);
            if (counterOre++ % 200 == 0)
                System.out.println("[XRay] isOre: " + id + " → " + ore);
            return ore;
        } catch (Exception e) {
            return false;
        }
    }

    /// Returns true if the block is a rock (should use glass texture).
    public static boolean isRock(Object state) {
        if (state == null) return false;
        try {
            String id = getBlockId(state);
            return ROCK_NAMES.contains(id);
        } catch (Exception e) {
            return false;
        }
    }

    /// Returns true if the block should glow (ores + bedrock).
    public static boolean shouldGlow(Object state) {
        if (state == null) return false;
        try {
            String id = getBlockId(state);
            return ORE_NAMES.contains(id) || "minecraft:bedrock".equals(id);
        } catch (Exception e) {
            return false;
        }
    }

    private static int counterOre = 0;
}
