/*
 * HMCL Packet Interceptor — Packet Serializer
 * Copyright (C) 2026
 *
 * Uses reflection to extract structured data from Minecraft packets.
 * Outputs clean JSON for AI consumption.
 */
package org.jackhuang.hmcl.agent;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.*;

/// Serializes Minecraft packets to structured JSON via reflection.
/// Filters out uninteresting packets (ticks, keepalives).
public final class PacketSerializer {

    private static final Set<String> SKIP_TYPES = Set.of(
            "ClientboundKeepAlivePacket", "ServerboundKeepAlivePacket",
            "ClientboundPlayerChatPacket", // too verbose
            "ServerboundClientTickEndPacket" // spam
    );

    private static final Set<String> PRIORITY_TYPES = Set.of(
            "ClientboundLevelChunkPacket",
            "ClientboundLevelChunkWithLightPacket",
            "ClientboundBlockUpdatePacket",
            "ClientboundSectionBlocksUpdatePacket",
            "ClientboundSetEntityDataPacket",
            "ClientboundUpdateAttributesPacket",
            "ClientboundAddEntityPacket",
            "ClientboundRemoveEntitiesPacket",
            "ClientboundMoveEntityPacket",
            "ClientboundSetEntityMotionPacket",
            "ClientboundRotateHeadPacket",
            "ClientboundEntityPositionSyncPacket",
            "ClientboundTeleportEntityPacket",
            "ClientboundSetPlayerTeamPacket",
            "ClientboundPlayerInfoUpdatePacket",
            "ClientboundDamageEventPacket",
            "ClientboundSetHealthPacket",
            "ClientboundSetExperiencePacket",
            "ClientboundHurtAnimationPacket",
            "ClientboundSoundPacket",
            "ClientboundAnimatePacket"
    );

    /// Parse a packet object into structured JSON string.
    /// Returns null if the packet should be skipped.
    /// Also scans chunk/block packets for ore positions (X-ray).
    private static int debugPacketCount = 0;
    private static final java.util.Map<String, Integer> debugTypeCounts = new java.util.HashMap<>();

    public static String serialize(Object packet) {
        if (packet == null) return null;
        String typeName;
        try {
            typeName = packet.getClass().getSimpleName();
        } catch (Throwable t) { return null; }

        // Debug: count packet types (first 2000 packets only)
        if (debugPacketCount < 2000) {
            debugPacketCount++;
            debugTypeCounts.merge(typeName, 1, Integer::sum);
            if (debugPacketCount == 500) {
                System.out.println("[PacketAgent] DEBUG first 500 packets: " + debugTypeCounts);
            }
            if (debugPacketCount == 2000) {
                System.out.println("[PacketAgent] DEBUG first 2000 packets: " + debugTypeCounts);
            }
        }

        // Scan for ore data FIRST — must NEVER crash the caller
        try {
            PacketChunkParser.scan(packet);
        } catch (Throwable t) {
            System.err.println("[PacketAgent] scan() crashed: " + t);
        }

        // Skip boring packets
        if (SKIP_TYPES.contains(typeName)) return null;

        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"type\":\"").append(typeName).append("\"");

        // Extract fields via reflection
        try {
            serializeFields(packet, packet.getClass(), sb);
        } catch (Exception e) {
            sb.append(",\"_error\":\"").append(e.getMessage()).append("\"");
        }

        sb.append("}");

        // Forward all non-skipped packets. PRIORITY_TYPES is a best-effort
        // matching set; unknown packet names (due to version differences) still
        // pass if they have any serialized fields.
        if (sb.length() > 20) {
            return sb.toString();
        }
        return null; // completely empty
    }

    private static void serializeFields(Object obj, Class<?> clazz, StringBuilder sb) {
        if (clazz == null || clazz == Object.class) return;

        Field[] fields = clazz.getDeclaredFields();
        for (Field f : fields) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            if (Modifier.isTransient(f.getModifiers())) continue;
            if (f.getName().startsWith("this$")) continue;

            // Per-field try-catch: one bad field does not break the entire packet
            try {
                f.setAccessible(true);
                Object value = f.get(obj);
                if (value != null) {
                    sb.append(",\"").append(f.getName()).append("\":");
                    appendValue(value, sb);
                }
            } catch (Exception e) {
                sb.append(",\"").append(f.getName()).append("\":\"<error>\"");
            }
        }

        // Walk up to parent class
        serializeFields(obj, clazz.getSuperclass(), sb);
    }

    @SuppressWarnings("unchecked")
    private static void appendValue(Object value, StringBuilder sb) {
        if (value == null) {
            sb.append("null");
        } else if (value instanceof String) {
            sb.append("\"").append(escape((String) value)).append("\"");
        } else if (value instanceof Number) {
            sb.append(value);
        } else if (value instanceof Boolean) {
            sb.append(value);
        } else if (value instanceof Enum) {
            sb.append("\"").append(((Enum<?>) value).name()).append("\"");
        } else if (value instanceof List) {
            sb.append("[");
            boolean first = true;
            for (Object item : (List<?>) value) {
                if (!first) sb.append(",");
                appendValue(item, sb);
                first = false;
            }
            sb.append("]");
        } else if (value instanceof Map) {
            sb.append("{");
            boolean first = true;
            for (Map.Entry<Object, Object> e : ((Map<Object, Object>) value).entrySet()) {
                if (!first) sb.append(",");
                appendValue(e.getKey(), sb);
                sb.append(":");
                appendValue(e.getValue(), sb);
                first = false;
            }
            sb.append("}");
        } else if (value instanceof int[]) {
            int[] arr = (int[]) value;
            sb.append("[");
            for (int i = 0; i < arr.length; i++) {
                if (i > 0) sb.append(",");
                sb.append(arr[i]);
            }
            sb.append("]");
        } else if (value instanceof double[]) {
            double[] arr = (double[]) value;
            sb.append("[");
            for (int i = 0; i < arr.length; i++) {
                if (i > 0) sb.append(",");
                sb.append(arr[i]);
            }
            sb.append("]");
        } else if (value instanceof float[]) {
            float[] arr = (float[]) value;
            sb.append("[");
            for (int i = 0; i < arr.length; i++) {
                if (i > 0) sb.append(",");
                sb.append(arr[i]);
            }
            sb.append("]");
        } else if (value.getClass().isArray()) {
            sb.append("\"[array]\"");
        } else {
            // Nested object — try to extract toString() or key fields
            sb.append("{");
            try {
                sb.append("\"_class\":\"").append(value.getClass().getSimpleName()).append("\"");
                String str = value.toString();
                // Limit _str length to prevent huge JSON lines (e.g. Chunk data)
                if (str.length() > 500) {
                    str = str.substring(0, 500) + "...<truncated>";
                }
                sb.append(",\"_str\":\"").append(escape(str)).append("\"");
            } catch (Exception e) {
                sb.append("\"_unserializable\":\"").append(escape(value.getClass().getSimpleName())).append("\"");
            }
            sb.append("}");
        }
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }
}
