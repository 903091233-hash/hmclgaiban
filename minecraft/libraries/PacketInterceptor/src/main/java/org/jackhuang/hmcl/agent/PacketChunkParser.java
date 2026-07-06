/*
 * HMCL Packet Interceptor — Chunk/Block Parser for X-Ray
 * Copyright (C) 2026
 *
 * Parses chunk, block-update, and player-position packets to extract
 * ore locations for X-ray (矿透) visualization.
 *
 * Strategy:
 *   BlockUpdate packets → direct pos + BlockState
 *   SectionBlocksUpdate → arrays of positions + states
 *   LevelChunk packets   → decompress & parse PalettedContainer sections
 *   Player position      → x, y, z, yaw, pitch
 *
 * All ore discoveries are forwarded as JSON via PacketSocket.forward().
 */
package org.jackhuang.hmcl.agent;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.*;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/// Scans Minecraft packets for ore blocks, chunk data, and player position.
/// Uses a background queue for heavy chunk processing to avoid blocking Netty threads.
/// Generates compact JSON messages: {"type":"Ore","x":...,"y":...,"z":...,"ore":"diamond_ore"}
public final class PacketChunkParser {

    /// Ore block name patterns (checked via contains).
    private static final String[] ORE_PATTERNS = {
        "_ore", "ancient_debris"
    };

    /// Block names that look like ore but aren't valuable (we still show them dimmed).
    private static final Set<String> LOW_VALUE_ORES = Set.of(
        "coal_ore", "deepslate_coal_ore",
        "copper_ore", "deepslate_copper_ore",
        "nether_quartz_ore"
    );

    /// Maximum ores to emit per chunk (guard against DoS from corrupted packets).
    private static final int MAX_ORES_PER_CHUNK = 500;

    private static int totalOresFound = 0;
    private static int chunksScanned = 0;

    /// Background queue for chunk processing (avoids blocking Netty thread).
    private static final java.util.concurrent.BlockingQueue<ChunkWorkItem> chunkQueue
        = new java.util.concurrent.LinkedBlockingQueue<>(64);

    private static int enqueuedChunks = 0;
    private static int processedChunks = 0;

    static {
        Thread worker = new Thread(() -> {
            while (true) {
                try {
                    ChunkWorkItem item = chunkQueue.take();
                    processChunkWork(item);
                    processedChunks++;
                    if (processedChunks <= 5 || processedChunks % 20 == 0) {
                        System.out.println("[PacketAgent] Chunk processed #" + processedChunks
                            + " (q=" + chunkQueue.size() + ", ores=" + totalOresFound + ")");
                    }
                } catch (InterruptedException e) { break; }
                catch (Throwable t) {
                    System.err.println("[PacketAgent] Chunk worker error: " + t.getMessage());
                }
            }
        }, "PacketAgent-chunk-worker");
        worker.setDaemon(true);
        worker.start();
    }

    // ─── Public entry point ───────────────────────────────────────────

    /// Called from PacketSerializer.serialize() for every intercepted packet.
    /// Lightweight dispatch: block updates are processed inline;
    /// chunk packets are queued for background processing.
    private static int scanCallCount = 0;
    public static void scan(Object packet) {
        if (packet == null) return;
        String type;
        try {
            type = packet.getClass().getSimpleName();
        } catch (Throwable t) { return; }

        scanCallCount++;

        try {
            if (type.contains("BlockUpdate") && !type.contains("Section")) {
                if (scanCallCount <= 5) System.out.println("[PacketAgent] scan blockUpdate: " + type);
                scanBlockUpdate(packet);
            }
            else if (type.contains("SectionBlocksUpdate")) {
                if (scanCallCount <= 5) System.out.println("[PacketAgent] scan sectionUpdate: " + type);
                scanSectionUpdate(packet);
            }
            else if (type.contains("LevelChunk")) {
                enqueueChunk(packet);
            }
            else if (type.contains("PlayerPosition") || type.contains("MovePlayerPosRot")) {
                if (scanCallCount <= 5) System.out.println("[PacketAgent] scan playerPos: " + type);
                scanPlayerPos(packet);
            }
            else if (type.contains("EntityPositionSync") || type.contains("TeleportEntity")) {
                scanEntityPos(packet);
            }
        } catch (Throwable t) {
            System.err.println("[PacketAgent] Scan error (" + type + "): " + t);
        }
    }

    // ─── Block Update ─────────────────────────────────────────────────

    /// ClientboundBlockUpdatePacket: { BlockPos pos, BlockState blockState }
    private static void scanBlockUpdate(Object packet) {
        BlockPosInfo pos = extractBlockPos(packet, "pos");
        if (pos == null) return;
        String ore = extractOreName(getField(packet, "blockState", "state"));
        if (ore != null) {
            forwardOre(pos.x, pos.y, pos.z, ore);
        }
    }

    // ─── Section Blocks Update ────────────────────────────────────────

    /// ClientboundSectionBlocksUpdatePacket: has short[] positions + Object[] states
    private static void scanSectionUpdate(Object packet) {
        // Try to get positions array (short[] packed) and states (Object[])
        short[] positions = null;
        Object statesObj = null;

        for (Field f : getAllFields(packet.getClass())) {
            try {
                f.setAccessible(true);
                Object v = f.get(packet);
                if (v instanceof short[]) {
                    positions = (short[]) v;
                } else if (v != null && v.getClass().isArray() && !v.getClass().getComponentType().isPrimitive()) {
                    Object[] arr = (Object[]) v;
                    if (arr.length > 0 && arr[0] != null) {
                        String cn = arr[0].getClass().getSimpleName();
                        if (cn.contains("BlockState") || cn.contains("State"))
                            statesObj = arr;
                    }
                }
            } catch (Exception ignored) {}
        }

        if (positions == null) return;

        // Also get sectionX, sectionZ for calculating world coordinates
        int secX = 0, secZ = 0;
        try {
            Object secPos = getField(packet, "sectionPos");
            if (secPos != null) {
                secX = getIntField(secPos, "x") << 4;  // section → block coords
                secZ = getIntField(secPos, "z") << 4;
            }
        } catch (Exception ignored) {}

        // Fallback: try "x", "z" directly
        if (secX == 0 && secZ == 0) {
            secX = getIntField(packet, "x") << 4;
            secZ = getIntField(packet, "z") << 4;
        }

        Object[] states = (statesObj instanceof Object[]) ? (Object[]) statesObj : null;
        int count = Math.min(positions.length, states != null ? states.length : positions.length);

        for (int i = 0; i < count; i++) {
            short packed = positions[i];
            // Packed format: (sectionX << 12) | (sectionZ << 8) | (sectionY << 4) | index
            // Actually for section block updates, it's local positions within the section
            int lx = (packed >> 8) & 0xF;
            int ly = packed & 0xF;
            int lz = (packed >> 4) & 0xF;

            int wx = secX + lx;
            int wz = secZ + lz;

            String ore = null;
            if (states != null && i < states.length && states[i] != null) {
                ore = extractOreName(states[i]);
            }
            if (ore != null) {
                forwardOre(wx, ly, wz, ore);
            }
        }
    }

    // ─── Chunk Packet (queued for background processing) ─────────────

    /// Capture chunk data and enqueue for background processing.
    /// This avoids blocking the Netty thread with decompression + section scanning.
    private static void enqueueChunk(Object packet) {
        int chunkX, chunkZ;
        byte[] chunkBytes;
        try {
            chunkX = getIntField(packet, "x");
            chunkZ = getIntField(packet, "z");
            chunkBytes = getChunkBytes(packet);
        } catch (Throwable t) { return; }

        enqueuedChunks++;
        if (enqueuedChunks <= 5 || chunkBytes == null) {
            System.out.println("[PacketAgent] Chunk enqueue #" + enqueuedChunks
                + " (" + chunkX + "," + chunkZ + ") bytes="
                + (chunkBytes != null ? chunkBytes.length : "NULL")
                + " q=" + chunkQueue.size());
        }
        if (chunkBytes == null || chunkBytes.length < 10) return;

        ChunkWorkItem item = new ChunkWorkItem(chunkX, chunkZ, chunkBytes);
        chunkQueue.offer(item);
    }

    /// Background worker: decompress chunk data and scan for ores.
    private static void processChunkWork(ChunkWorkItem item) {
        chunksScanned++;
        // MC 1.18+ sends chunk sections uncompressed within the packet.
        // Try raw bytes first; fall back to Zlib decompression for older versions.
        byte[] data = item.data;
        if (scanSections(data, item.chunkX, item.chunkZ) == 0) {
            // No ores found with raw bytes — try decompression for older MC
            byte[] decompressed = decompressZlib(data);
            if (decompressed != null) {
                scanSections(decompressed, item.chunkX, item.chunkZ);
            }
        }
        if (chunksScanned <= 3) {
            System.out.println("[PacketAgent] Chunk #" + chunksScanned
                + " (" + item.chunkX + "," + item.chunkZ + ")"
                + " raw=" + item.data.length + "B");
        }
    }

    /// Try to extract raw chunk bytes from the packet via reflection.
    private static int getChunkBytesCalls = 0;
    private static byte[] getChunkBytes(Object packet) {
        getChunkBytesCalls++;
        // Debug: print available fields for first few chunks
        if (getChunkBytesCalls <= 2) {
            System.out.print("[PacketAgent] Chunk fields: ");
            for (Field f : getAllFields(packet.getClass())) {
                try {
                    f.setAccessible(true);
                    Object v = f.get(packet);
                    String desc = v == null ? "null" : v.getClass().getSimpleName() + "[" + (v instanceof byte[] ? ((byte[])v).length + "B" : v.toString().length() > 40 ? v.toString().substring(0,40)+"..." : v.toString()) + "]";
                    System.out.print(f.getName() + "=" + desc + ", ");
                } catch (Exception e) { System.out.print(f.getName() + "=err, "); }
            }
            System.out.println();
        }
        // Try common field names for chunk data
        for (String name : List.of("chunkData", "data", "buffer", "chunkDataBuf")) {
            Object val = getField(packet, name);
            if (val instanceof byte[]) return (byte[]) val;
            if (val != null) {
                // Try to get bytes from wrapper objects
                // FriendlyByteBuf, ByteBuf, etc.
                byte[] buf = tryExtractBytes(val);
                if (buf != null) return buf;
            }
        }

        // Try nested: chunkData.getBuffer() or similar
        Object chunkData = getField(packet, "chunkData");
        if (chunkData != null) {
            for (String name : List.of("buffer", "data", "buf", "bytes")) {
                Object val = getField(chunkData, name);
                if (val instanceof byte[]) return (byte[]) val;
                if (val != null) {
                    byte[] buf = tryExtractBytes(val);
                    if (buf != null) return buf;
                }
            }
        }
        return null;
    }

    /// Try to get byte array from various wrapper types
    private static byte[] tryExtractBytes(Object obj) {
        if (obj instanceof byte[]) return (byte[]) obj;
        // Try array() method (Netty ByteBuf)
        try {
            Method m = obj.getClass().getMethod("array");
            Object result = m.invoke(obj);
            if (result instanceof byte[]) return (byte[]) result;
        } catch (Exception ignored) {}
        // Try toBytes() / getBytes()
        for (String methodName : List.of("toBytes", "getBytes", "readAllBytes", "toByteArray")) {
            try {
                Method m = obj.getClass().getMethod(methodName);
                Object result = m.invoke(obj);
                if (result instanceof byte[]) return (byte[]) result;
            } catch (Exception ignored) {}
        }
        return null;
    }

    /// Decompress Zlib (deflate) data. Minecraft uses raw deflate for chunk sections.
    private static byte[] decompressZlib(byte[] data) {
        // Skip Minecraft's custom header if present (the first byte might be a marker)
        int offset = 0;
        // Some versions have a leading 0-byte for no compression marker
        // Try multiple decompression strategies

        // Strategy 1: raw Inflater from offset
        for (int off : new int[]{0, 1, 2}) {
            byte[] result = tryInflate(data, off, data.length - off);
            if (result != null && result.length > 100) return result;
        }

        // Strategy 2: Zlib (with header)
        try {
            InflaterInputStream iis = new InflaterInputStream(
                new ByteArrayInputStream(data), new Inflater());
            byte[] out = iis.readAllBytes();
            if (out.length > 100) return out;
        } catch (Exception ignored) {}

        // Strategy 3: nowrap inflate
        try {
            Inflater inf = new Inflater(true);
            inf.setInput(data);
            byte[] buf = new byte[data.length * 5]; // generous estimate
            int len = inf.inflate(buf);
            if (len > 100) {
                return Arrays.copyOf(buf, len);
            }
        } catch (Exception ignored) {}

        return null;
    }

    private static byte[] tryInflate(byte[] data, int off, int len) {
        try {
            Inflater inf = new Inflater();
            inf.setInput(data, off, len);
            byte[] out = new byte[len * 5];
            int resultLen = inf.inflate(out);
            inf.end();
            if (resultLen > 0) return Arrays.copyOf(out, resultLen);
        } catch (Exception ignored) {}
        return null;
    }

    /// Parse decompressed chunk sections looking for ore blocks.
    /// Returns number of ores found.
    private static int scanSections(byte[] data, int chunkX, int chunkZ) {
        int oreCount = 0;
        try {
            int pos = 0;
            int sectionY = -4; // 1.18+ starts at Y=-4, 24 sections

            while (pos < data.length - 4 && sectionY < 20 && oreCount < MAX_ORES_PER_CHUNK) {
                // Read blockCount (short, big-endian or little-endian)
                if (pos + 2 > data.length) break;
                int blockCount = ((data[pos] & 0xFF) << 8) | (data[pos + 1] & 0xFF);
                // Try little-endian too
                if (blockCount > 4096) {
                    blockCount = ((data[pos + 1] & 0xFF) << 8) | (data[pos] & 0xFF);
                }
                pos += 2;

                if (blockCount == 0) {
                    // Empty section — skip to next
                    // But first try to find the next section header
                    sectionY++;
                    continue;
                }

                // Parse PalettedContainer
                if (pos >= data.length) break;
                int bitsPerEntry = data[pos] & 0xFF;
                pos++;

                if (bitsPerEntry == 0) {
                    // Single-valued palette: one block state fills entire section
                    // Read palette size (varint)
                    VarIntResult paletteSize = readVarInt(data, pos);
                    pos = paletteSize.newPos;
                    if (paletteSize.value != 1 || pos >= data.length) {
                        sectionY++;
                        continue;
                    }
                    // Read the single block state ID (varint)
                    VarIntResult stateId = readVarInt(data, pos);
                    pos = stateId.newPos;

                    // Read data array size (varint)
                    VarIntResult dataSize = readVarInt(data, pos);
                    pos = dataSize.newPos;
                    // Skip data array
                    pos += dataSize.value * 8; // longs

                    // Check if the single block is an ore
                    String blockName = lookupBlockName(stateId.value);
                    if (isOre(blockName)) {
                        // Fill entire section with this ore
                        // But we only emit a few representative positions
                        for (int lx = 0; lx < 16 && oreCount < MAX_ORES_PER_CHUNK; lx += 4) {
                            for (int lz = 0; lz < 16 && oreCount < MAX_ORES_PER_CHUNK; lz += 4) {
                                for (int ly = 0; ly < 16 && oreCount < MAX_ORES_PER_CHUNK; ly += 4) {
                                    int wx = (chunkX << 4) + lx;
                                    int wy = (sectionY << 4) + ly;
                                    int wz = (chunkZ << 4) + lz;
                                    forwardOre(wx, wy, wz, blockName);
                                    oreCount++;
                                }
                            }
                        }
                    }
                    sectionY++;
                    continue;
                }

                // Multi-valued palette
                if (pos >= data.length) break;
                VarIntResult paletteLen = readVarInt(data, pos);
                pos = paletteLen.newPos;

                // Read palette entries (block state IDs as varints)
                int[] palette = new int[Math.min(paletteLen.value, 4096)];
                boolean hasOre = false;
                for (int i = 0; i < palette.length && pos < data.length; i++) {
                    VarIntResult id = readVarInt(data, pos);
                    pos = id.newPos;
                    palette[i] = id.value;
                    if (isOre(lookupBlockName(id.value))) hasOre = true;
                }

                if (!hasOre) {
                    // Skip data array
                    if (pos < data.length) {
                        VarIntResult ds = readVarInt(data, pos);
                        pos = ds.newPos + ds.value * 8;
                    }
                    sectionY++;
                    continue;
                }

                if (chunksScanned <= 2) {
                    System.out.print("[PacketAgent] Palette samples: ");
                    for (int i = 0; i < Math.min(palette.length, 5); i++) {
                        String name = lookupBlockName(palette[i]);
                        System.out.print(palette[i] + "=" + (name != null ? name : "NULL") + " ");
                    }
                    System.out.println();
                }

                // Read data array size
                if (pos >= data.length) break;
                VarIntResult dataArrayLen = readVarInt(data, pos);
                pos = dataArrayLen.newPos;

                // Read data array (packed longs)
                int entriesPerSection = 16 * 16 * 16; // 4096
                long[] packedData = new long[Math.min(dataArrayLen.value, 512)];
                for (int i = 0; i < packedData.length && pos + 8 <= data.length; i++) {
                    packedData[i] = readLongBE(data, pos);
                    pos += 8;
                }

                // Extract individual entries and check for ores
                long mask = (1L << bitsPerEntry) - 1;
                for (int idx = 0; idx < entriesPerSection && oreCount < MAX_ORES_PER_CHUNK; idx++) {
                    int bitPos = idx * bitsPerEntry;
                    int longIdx = bitPos / 64;
                    int bitOffset = bitPos % 64;

                    if (longIdx >= packedData.length) break;
                    long value = packedData[longIdx] >>> bitOffset;
                    if (bitOffset + bitsPerEntry > 64 && longIdx + 1 < packedData.length) {
                        value |= packedData[longIdx + 1] << (64 - bitOffset);
                    }
                    int paletteIdx = (int) (value & mask);

                    if (paletteIdx >= 0 && paletteIdx < palette.length) {
                        int stateId = palette[paletteIdx];
                        String blockName = lookupBlockName(stateId);
                        if (isOre(blockName)) {
                            int lx = idx & 0xF;
                            int ly = (idx >> 8) & 0xF;
                            int lz = (idx >> 4) & 0xF;
                            int wx = (chunkX << 4) + lx;
                            int wy = (sectionY << 4) + ly;
                            int wz = (chunkZ << 4) + lz;
                            forwardOre(wx, wy, wz, blockName);
                            oreCount++;
                        }
                    }
                }
                sectionY++;
            }
        } catch (Exception e) {
            System.err.println("[PacketAgent] Chunk scan error: " + e.getMessage());
        }

        if (oreCount > 0) {
            System.out.println("[PacketAgent] Chunk (" + chunkX + "," + chunkZ
                + ") → " + oreCount + " ores (total: " + totalOresFound
                + ", chunks: " + chunksScanned + ")");
        }
        return oreCount;
    }

    // ─── Player Position ──────────────────────────────────────────────

    private static void scanPlayerPos(Object packet) {
        double x = getDoubleField(packet, "x", "xa");
        double y = getDoubleField(packet, "y", "ya");
        double z = getDoubleField(packet, "z", "za");
        float yaw = (float) getDoubleField(packet, "yRot", "yaw", "rotation");
        float pitch = (float) getDoubleField(packet, "xRot", "pitch");

        StringBuilder sb = new StringBuilder(128);
        sb.append("{\"type\":\"PlayerPos\",\"x\":").append(x)
          .append(",\"y\":").append(y)
          .append(",\"z\":").append(z)
          .append(",\"yaw\":").append(yaw)
          .append(",\"pitch\":").append(pitch)
          .append("}");
        PacketSocket.forward(sb.toString());
    }

    // ─── Entity Position (for player tracking) ───────────────────────

    /// Parse entity position/teleport packets and forward to Python client.
    /// The Python side uses this to track the player entity's position in real time.
    private static void scanEntityPos(Object packet) {
        int eid = getIntField(packet, "entityId", "id");
        double x = getDoubleField(packet, "x", "xa");
        double y = getDoubleField(packet, "y", "ya");
        double z = getDoubleField(packet, "z", "za");
        float yaw = (float) getDoubleField(packet, "yRot", "yaw", "rotation");
        float pitch = (float) getDoubleField(packet, "xRot", "pitch");
        boolean onGround = getIntField(packet, "onGround") != 0;

        StringBuilder sb = new StringBuilder(128);
        sb.append("{\"type\":\"EntityPos\",\"id\":").append(eid)
          .append(",\"x\":").append(x)
          .append(",\"y\":").append(y)
          .append(",\"z\":").append(z)
          .append(",\"yaw\":").append(yaw)
          .append(",\"pitch\":").append(pitch)
          .append(",\"ground\":").append(onGround)
          .append("}");
        PacketSocket.forward(sb.toString());
    }

    // ─── Helpers ──────────────────────────────────────────────────────

    /// Valid Y range for overworld ores (1.18+). Ignores air/void impossible heights.
    private static boolean isValidOreY(int y) {
        return y >= -64 && y <= 320; // Overworld build limits; actual ores are mostly -64..32
    }

    /// Forward a single ore discovery as JSON.
    private static void forwardOre(int x, int y, int z, String oreName) {
        if (oreName == null) return;
        if (!isValidOreY(y)) return; // Skip impossible Y
        totalOresFound++;
        String tier = LOW_VALUE_ORES.contains(oreName) ? "low" : "high";
        String json = "{\"type\":\"Ore\",\"x\":" + x + ",\"y\":" + y
            + ",\"z\":" + z + ",\"ore\":\"" + oreName
            + "\",\"tier\":\"" + tier + "\"}";
        if (totalOresFound <= 5) {
            System.out.println("[PacketAgent] Ore #" + totalOresFound + ": " + oreName + " at " + x + "," + y + "," + z);
        }
        PacketSocket.forward(json);
    }

    /// Extract ore name from a BlockState-like object.
    /// Returns null if it's not an ore block.
    private static String extractOreName(Object blockState) {
        if (blockState == null) return null;
        String str = blockState.toString();

        // Pattern: Block{minecraft:diamond_ore} or {minecraft:diamond_ore}[...]
        // Extract "minecraft:xxx_ore"
        java.util.regex.Matcher m = java.util.regex.Pattern
            .compile("minecraft:([a-z_]+)")
            .matcher(str);
        if (m.find()) {
            String name = m.group(1);
            for (String pat : ORE_PATTERNS) {
                if (name.contains(pat)) return name;
            }
        }

        // Check if _str contains ore (for wrapper objects)
        if (str.contains("minecraft:")) {
            for (String pat : ORE_PATTERNS) {
                int idx = str.indexOf(pat);
                if (idx > 0) {
                    // Extract the full name
                    int start = str.lastIndexOf("minecraft:", idx);
                    if (start >= 0) {
                        int end = str.indexOf(",", start);
                        if (end < 0) end = str.indexOf("]", start);
                        if (end < 0) end = str.indexOf("}", start);
                        if (end < 0) end = str.length();
                        return str.substring(start + 10, end).trim();
                    }
                }
            }
        }
        return null;
    }

    /// Check if a block name represents an ore.
    private static boolean isOre(String name) {
        if (name == null) return false;
        for (String pat : ORE_PATTERNS) {
            if (name.contains(pat)) return true;
        }
        return false;
    }

    // ─── Block Name Lookup (with warm-up cache) ──────────────────────

    /// Cache: block state integer ID → ore name (or null if not an ore).
    private static final Map<Integer, String> blockNameCache = new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile boolean cacheWarmed = false;

    /// Called once on first chunk to build the full ID→name cache from MC registry.
    private static void warmBlockCache() {
        if (cacheWarmed) return;
        synchronized (blockNameCache) {
            if (cacheWarmed) return;
            try {
                // Try all known registry paths across MC versions
                Object registry = getBlockRegistry();
                if (registry == null) {
                    System.err.println("[PacketAgent] ⚠ Cannot access block registry — ore names will be unavailable");
                } else {
                    Method getIterator = registry.getClass().getMethod("iterator");
                    @SuppressWarnings("unchecked")
                    java.util.Iterator<Object> iter = (java.util.Iterator<Object>) getIterator.invoke(registry);
                    // Find getId method on the registry
                    Method getId = null;
                    for (Method m : registry.getClass().getMethods()) {
                        if (m.getName().equals("getId") && m.getParameterCount() == 1) {
                            getId = m;
                            break;
                        }
                    }
                    if (getId == null) {
                        System.err.println("[PacketAgent] ⚠ Registry does not have getId() method");
                    } else {
                        int count = 0;
                        while (iter.hasNext()) {
                            Object block = iter.next();
                            try {
                                int id = (int) getId.invoke(registry, block);
                                String descId = (String) block.getClass().getMethod("getDescriptionId").invoke(block);
                                String name;
                                if (descId != null && descId.contains(".")) {
                                    name = descId.substring(descId.lastIndexOf('.') + 1);
                                } else {
                                    name = block.toString();
                                }
                                blockNameCache.put(id, isOre(name) ? name : null);
                                count++;
                            } catch (Exception ignored) {}
                        }
                        System.out.println("[PacketAgent] Block cache warmed: " + count + " blocks, "
                            + blockNameCache.values().stream().filter(Objects::nonNull).count() + " ores");
                    }
                }
            } catch (Exception e) {
                System.err.println("[PacketAgent] Block cache warm failed: " + e.getMessage());
            }
            cacheWarmed = true;
        }
    }

    /// Get the block registry object via reflection, trying multiple paths.
    private static Object getBlockRegistry() {
        // Path 1: BuiltInRegistries.BLOCK (pre-1.20.5)
        try {
            Class<?> builtIn = Class.forName("net.minecraft.core.registries.BuiltInRegistries");
            return builtIn.getField("BLOCK").get(null);
        } catch (Exception ignored) {}

        // Path 2: Registries.BLOCK (1.20.5+)
        try {
            Class<?> registries = Class.forName("net.minecraft.core.registries.Registries");
            return registries.getField("BLOCK").get(null);
        } catch (Exception ignored) {}

        // Path 3: BuiltInRegistries.BLOCK via get() method
        try {
            Class<?> regClass = Class.forName("net.minecraft.core.Registry");
            Class<?> builtIn = Class.forName("net.minecraft.core.registries.BuiltInRegistries");
            // Try to find any static field of Registry type
            for (Field f : builtIn.getFields()) {
                if (regClass.isAssignableFrom(f.getType())) {
                    return f.get(null);
                }
            }
        } catch (Exception ignored) {}

        return null;
    }

    /// Look up block name from numeric state ID using the warm-up cache.
    /// Returns ore name like "diamond_ore", or null if not an ore.
    private static String lookupBlockName(int stateId) {
        if (!cacheWarmed) warmBlockCache();
        return blockNameCache.get(stateId);
    }

    // ─── Reflection Utilities ─────────────────────────────────────────

    private static Object getField(Object obj, String... names) {
        for (String name : names) {
            try {
                for (Field f : getAllFields(obj.getClass())) {
                    if (f.getName().equals(name)) {
                        f.setAccessible(true);
                        return f.get(obj);
                    }
                }
            } catch (Exception ignored) {}
        }
        return null;
    }

    private static int getIntField(Object obj, String... names) {
        Object v = getField(obj, names);
        if (v instanceof Number) return ((Number) v).intValue();
        return 0;
    }

    private static double getDoubleField(Object obj, String... names) {
        Object v = getField(obj, names);
        if (v instanceof Number) return ((Number) v).doubleValue();
        return 0;
    }

    private static BlockPosInfo extractBlockPos(Object obj, String fieldName) {
        Object bp = getField(obj, fieldName);
        if (bp == null) return null;
        // BlockPos has getX(), getY(), getZ() methods
        try {
            Method getX = bp.getClass().getMethod("getX");
            Method getY = bp.getClass().getMethod("getY");
            Method getZ = bp.getClass().getMethod("getZ");
            return new BlockPosInfo(
                ((Number) getX.invoke(bp)).intValue(),
                ((Number) getY.invoke(bp)).intValue(),
                ((Number) getZ.invoke(bp)).intValue()
            );
        } catch (Exception ignored) {}
        // Fallback: try field access
        int x = getIntField(bp, "x", "a");
        int y = getIntField(bp, "y", "b");
        int z = getIntField(bp, "z", "c");
        return new BlockPosInfo(x, y, z);
    }

    private static List<Field> getAllFields(Class<?> clazz) {
        List<Field> fields = new ArrayList<>();
        while (clazz != null && clazz != Object.class) {
            fields.addAll(Arrays.asList(clazz.getDeclaredFields()));
            clazz = clazz.getSuperclass();
        }
        return fields;
    }

    // ─── VarInt / Data helpers ────────────────────────────────────────

    private static VarIntResult readVarInt(byte[] data, int pos) {
        int value = 0;
        int shift = 0;
        while (pos < data.length) {
            int b = data[pos++] & 0xFF;
            value |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) break;
            shift += 7;
        }
        return new VarIntResult(value, pos);
    }

    private static long readLongBE(byte[] data, int pos) {
        long value = 0;
        for (int i = 0; i < 8; i++) {
            value = (value << 8) | (data[pos + i] & 0xFF);
        }
        return value;
    }

    // ─── Records ──────────────────────────────────────────────────────

    private record BlockPosInfo(int x, int y, int z) {}
    private record VarIntResult(int value, int newPos) {}
    private record ChunkWorkItem(int chunkX, int chunkZ, byte[] data) {}

    /// Statistics for debugging.
    public static int getTotalOres() { return totalOresFound; }
    public static int getChunksScanned() { return chunksScanned; }
    public static int getQueueSize() { return chunkQueue.size(); }
}
