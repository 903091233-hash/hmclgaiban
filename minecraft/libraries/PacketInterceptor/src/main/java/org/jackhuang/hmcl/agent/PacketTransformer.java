/*
 * HMCL Packet Interceptor Agent
 * Copyright (C) 2026
 *
 * ASM ClassFileTransformer — hooks into Minecraft's Connection to capture packets.
 */
package org.jackhuang.hmcl.agent;

import org.objectweb.asm.*;
import org.objectweb.asm.commons.AdviceAdapter;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;

/// Transforms net.minecraft.network.Connection to intercept all packets.
public final class PacketTransformer implements ClassFileTransformer {

    private static final String TARGET_CLASS = "net/minecraft/network/Connection";

    /// Method names to try hooking (Mojang → Yarn → SRG mappings).
    private static final String[] HOOK_METHODS = {
        "channelRead0",   // Yarn / official mapping
        "m_7027_",        // SRG / Mojang mapping (1.20.5+)
        "func_151245_c"   // Legacy SRG (pre-1.17)
    };

    @Override
    public byte[] transform(ClassLoader loader, String className,
                            Class<?> classBeingRedefined, ProtectionDomain protectionDomain,
                            byte[] classfileBuffer) {
        if (!TARGET_CLASS.equals(className)) return null;

        System.out.println("[PacketAgent] Transforming: " + className);

        try {
            ClassReader cr = new ClassReader(classfileBuffer);
            ClassWriter cw = new ClassWriter(cr, ClassWriter.COMPUTE_MAXS);
            cr.accept(new ConnectionVisitor(Opcodes.ASM9, cw), ClassReader.EXPAND_FRAMES);
            byte[] transformed = cw.toByteArray();
            System.out.println("[PacketAgent] ✓ Connection hooked");
            return transformed;
        } catch (Exception e) {
            System.err.println("[PacketAgent] Transform failed: " + e.getMessage());
            e.printStackTrace();
            return null;
        }
    }

    /// Visits Connection class and modifies channelRead0 method.
    private static class ConnectionVisitor extends ClassVisitor {
        private boolean hookedRead = false;

        public ConnectionVisitor(int api, ClassWriter cw) {
            super(api, cw);
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor,
                                          String signature, String[] exceptions) {
            MethodVisitor mv = super.visitMethod(access, name, descriptor, signature, exceptions);

            // Hook channelRead0 — clientbound packets
            if (!hookedRead) {
                for (String hookName : HOOK_METHODS) {
                    if (name.equals(hookName) && descriptor.contains("Packet")) {
                        System.out.println("[PacketAgent] Hooking clientbound: " + name + descriptor);
                        hookedRead = true;
                        return new PacketHookAdapter(Opcodes.ASM9, mv, access, name, descriptor);
                    }
                }
            }

            return mv;
        }

        @Override
        public void visitEnd() {
            super.visitEnd();
            if (!hookedRead) {
                System.err.println("[PacketAgent] ⚠ WARNING: No packet-read method hooked!");
                System.err.println("[PacketAgent] This Minecraft version may use an unrecognized mapping.");
                System.err.println("[PacketAgent] Tried: " + String.join(", ", HOOK_METHODS));
            }
        }
    }

    /// Injects packet forwarding after channelRead0 returns.
    /// Packet is at local var 2 (0=this, 1=ctx, 2=packet).
    private static class PacketHookAdapter extends AdviceAdapter {
        public PacketHookAdapter(int api, MethodVisitor mv, int access,
                                  String name, String descriptor) {
            super(api, mv, access, name, descriptor);
        }

        @Override
        protected void onMethodExit(int opcode) {
            // channelRead0(ctx, packet) → packet is var 2
            mv.visitVarInsn(ALOAD, 2);
            mv.visitMethodInsn(INVOKESTATIC,
                    "org/jackhuang/hmcl/agent/PacketSerializer", "serialize",
                    "(Ljava/lang/Object;)Ljava/lang/String;", false);
            mv.visitMethodInsn(INVOKESTATIC,
                    "org/jackhuang/hmcl/agent/PacketSocket", "forward",
                    "(Ljava/lang/String;)V", false);
        }
    }
}
