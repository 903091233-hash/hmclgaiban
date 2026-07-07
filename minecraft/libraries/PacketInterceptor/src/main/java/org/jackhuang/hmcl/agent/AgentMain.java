/*
 * HMCL Packet Interceptor Agent
 * Copyright (C) 2026
 *
 * Java Agent entry point. Injects packet interception into Minecraft.
 * Usage: -javaagent:PacketInterceptor.jar
 */
package org.jackhuang.hmcl.agent;

import java.lang.instrument.Instrumentation;

public final class AgentMain {

    /// JVM calls this before the application starts.
    public static void premain(String agentArgs, Instrumentation inst) {
        System.out.println("[PacketAgent] Agent loaded");
        inst.addTransformer(new PacketTransformer(), true);
        inst.addTransformer(new XRayTransformer(), true);

        // Start TCP server for AI to connect
        PacketSocket.start(25580);

        // Shutdown hook
        Runtime.getRuntime().addShutdownHook(new Thread(PacketSocket::stop));
    }

    /// For runtime attach (optional).
    public static void agentmain(String agentArgs, Instrumentation inst) {
        premain(agentArgs, inst);
    }
}
