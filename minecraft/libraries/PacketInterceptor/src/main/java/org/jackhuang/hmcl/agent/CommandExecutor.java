/*
 * HMCL Packet Interceptor — Remote Command Executor
 * Copyright (C) 2026
 *
 * Receives JSON from PacketSocket clients and executes Minecraft commands
 * via reflection on Minecraft's ClientPacketListener.sendChat().
 *
 * Protocol:
 *   {"type":"Command","command":"/sell diamond"}
 */
package org.jackhuang.hmcl.agent;

import java.lang.reflect.Method;

/// Executes in-game commands received from Python/TCP clients.
/// Uses reflection to call Minecraft's internal sendChat API.
public final class CommandExecutor {

    /// Called from PacketSocket client thread for each line received.
    public static void execute(String line) {
        if (line == null || line.isBlank()) return;
        line = line.trim();

        // Parse JSON: {"type":"Command","command":"..."}
        if (!line.startsWith("{")) return;
        try {
            // Simple JSON parsing without dependencies
            String type = extractJsonString(line, "type");
            if (type == null || !type.equals("Command")) return;

            String command = extractJsonString(line, "command");
            if (command == null || command.isBlank()) return;

            System.out.println("[PacketAgent] Executing: " + command);
            sendChat(command);
        } catch (Exception e) {
            System.err.println("[PacketAgent] Command error: " + e.getMessage());
        }
    }

    /// Send a chat/command message via Minecraft's ClientPacketListener.
    @SuppressWarnings("unchecked")
    private static void sendChat(String message) {
        try {
            // Path A: Minecraft.getInstance().player.connection.sendChat(text)
            Class<?> mcClass = Class.forName("net.minecraft.client.Minecraft");
            Method getInstance = mcClass.getMethod("getInstance");
            Object mc = getInstance.invoke(null);
            if (mc == null) return;

            Object player = mcClass.getMethod("getPlayer").invoke(mc);
            if (player == null) return;

            Object connection = player.getClass().getMethod("getConnection").invoke(player);
            if (connection == null) return;

            // sendChat(String) — modern MC
            try {
                Method sendChat = connection.getClass().getMethod("sendChat", String.class);
                sendChat.invoke(connection, message);
                System.out.println("[PacketAgent] Command sent: " + message);
                return;
            } catch (NoSuchMethodException ignored) {}

            // sendCommand(String) — alternative name
            try {
                Method sendCmd = connection.getClass().getMethod("sendCommand", String.class);
                sendCmd.invoke(connection, message);
                return;
            } catch (NoSuchMethodException ignored) {}

            System.err.println("[PacketAgent] No sendChat/sendCommand method found on connection");

        } catch (ClassNotFoundException e) {
            // Path B: Try MinecraftClient.getInstance() (older mappings)
            try {
                Class<?> mcClass = Class.forName("net.minecraft.client.MinecraftClient");
                Method getInstance = mcClass.getMethod("getInstance");
                Object mc = getInstance.invoke(null);

                Object player = mcClass.getMethod("getPlayer").invoke(mc);
                Object networkHandler = player.getClass().getMethod("getNetworkHandler").invoke(player);
                Method sendChat = networkHandler.getClass().getMethod("sendChatMessage", String.class);
                sendChat.invoke(networkHandler, message);
            } catch (Exception e2) {
                System.err.println("[PacketAgent] Cannot send command: " + e2.getMessage());
            }
        } catch (Exception e) {
            System.err.println("[PacketAgent] sendChat reflection failed: " + e.getMessage());
        }
    }

    // ─── Minimal JSON parser ─────────────────────────────────────

    /// Extract a string value by key from a simple flat JSON object.
    private static String extractJsonString(String json, String key) {
        String search = "\"" + key + "\":\"";
        int start = json.indexOf(search);
        if (start < 0) return null;
        start += search.length();
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '\\' && i + 1 < json.length()) {
                sb.append(json.charAt(i + 1));
                i++;
            } else if (c == '"') {
                break;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
