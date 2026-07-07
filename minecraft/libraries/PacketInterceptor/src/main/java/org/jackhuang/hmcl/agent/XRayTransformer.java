/*
 * HMCL Packet Interceptor Agent — X-Ray Transformer
 *
 * ASM ClassFileTransformer that hooks Block.shouldRenderFace()
 * to hide faces of non-ore blocks and reveal ore faces through stone.
 *
 * Block.shouldRenderFace(BlockState current, BlockState neighbor, Direction)
 * is a STATIC method called by the renderer to check if a face between
 * two blocks should be rendered.
 *
 * We inject at method entry:
 *   if (!isVisible(current)) return false;   // hide non-ore blocks
 *   if (!isVisible(neighbor)) return true;    // show ore even through stone
 *   // else fall through to original logic
 */
package org.jackhuang.hmcl.agent;

import org.objectweb.asm.*;
import org.objectweb.asm.commons.AdviceAdapter;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;

public final class XRayTransformer implements ClassFileTransformer {

    private static final String TARGET_BLOCK = "net/minecraft/world/level/block/Block";
    private static final String TARGET_STATE = "net/minecraft/world/level/block/state/BlockBehaviour$BlockStateBase";
    private static final String TARGET_OPTIONS = "net/minecraft/client/Options";

    @Override
    public byte[] transform(ClassLoader loader, String className,
                            Class<?> classBeingRedefined, ProtectionDomain protectionDomain,
                            byte[] classfileBuffer) {
        if (TARGET_BLOCK.equals(className)) {
            return transformBlock(classfileBuffer);
        }
        if (TARGET_STATE.equals(className)) {
            return transformState(classfileBuffer);
        }
        if (TARGET_OPTIONS.equals(className)) {
            return transformOptions(classfileBuffer);
        }
        return null;
    }

    /// Hook Block.shouldRenderFace() for X-Ray face visibility.
    private byte[] transformBlock(byte[] classfileBuffer) {
        System.out.println("[XRay] Transforming: " + TARGET_BLOCK);
        try {
            ClassReader cr = new ClassReader(classfileBuffer);
            ClassWriter cw = new ClassWriter(cr, ClassWriter.COMPUTE_MAXS | ClassWriter.COMPUTE_FRAMES);
            cr.accept(new ClassVisitor(Opcodes.ASM9, cw) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc,
                                                  String signature, String[] exceptions) {
                    MethodVisitor mv = super.visitMethod(access, name, desc, signature, exceptions);
                    if (name.equals("shouldRenderFace") && desc.contains("BlockState;Lnet/minecraft/world/level/block/state/BlockState;")) {
                        System.out.println("[XRay] Hooking: " + name + desc);
                        return new ShouldRenderFaceHook(api, mv, access, name, desc);
                    }
                    return mv;
                }
            }, ClassReader.EXPAND_FRAMES);
            byte[] result = cw.toByteArray();
            System.out.println("[XRay] ✅ Block.shouldRenderFace hooked");
            return result;
        } catch (Exception e) {
            System.err.println("[XRay] Failed: " + e.getMessage());
            e.printStackTrace();
            return null;
        }
    }

    /// Hook BlockStateBase.getLightEmission() for ore glowing.
    /// If the block is an ore, return 15 (max light) to make it glow.
    private byte[] transformState(byte[] classfileBuffer) {
        System.out.println("[XRay] Transforming: " + TARGET_STATE);
        try {
            ClassReader cr = new ClassReader(classfileBuffer);
            ClassWriter cw = new ClassWriter(cr, ClassWriter.COMPUTE_MAXS | ClassWriter.COMPUTE_FRAMES);
            cr.accept(new ClassVisitor(Opcodes.ASM9, cw) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc,
                                                  String signature, String[] exceptions) {
                    MethodVisitor mv = super.visitMethod(access, name, desc, signature, exceptions);
                    if (name.equals("getLightEmission") && desc.equals("()I")) {
                        System.out.println("[XRay] Hooking getLightEmission");
                        return new LightEmissionHook(api, mv, access, name, desc);
                    }
                    return mv;
                }
            }, ClassReader.EXPAND_FRAMES);
            byte[] result = cw.toByteArray();
            System.out.println("[XRay] ✅ getLightEmission hooked");
            return result;
        } catch (Exception e) {
            System.err.println("[XRay] Failed: " + e.getMessage());
            e.printStackTrace();
            return null;
        }
    }

    /// Hook Options.<init>(Minecraft, File) to force gamma to 1000 for fullbright / night vision.
    private byte[] transformOptions(byte[] classfileBuffer) {
        System.out.println("[XRay] Transforming: " + TARGET_OPTIONS);
        try {
            ClassReader cr = new ClassReader(classfileBuffer);
            ClassWriter cw = new ClassWriter(cr, ClassWriter.COMPUTE_MAXS | ClassWriter.COMPUTE_FRAMES);
            cr.accept(new ClassVisitor(Opcodes.ASM9, cw) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc,
                                                  String signature, String[] exceptions) {
                    MethodVisitor mv = super.visitMethod(access, name, desc, signature, exceptions);
                    if (name.equals("<init>") && desc.equals("(Lnet/minecraft/client/Minecraft;Ljava/io/File;)V")) {
                        System.out.println("[XRay] Hooking Options.<init>");
                        return new GammaHook(api, mv, access, name, desc);
                    }
                    return mv;
                }
            }, ClassReader.EXPAND_FRAMES);
            byte[] result = cw.toByteArray();
            System.out.println("[XRay] ✅ Options gamma forced to 1000");
            return result;
        } catch (Exception e) {
            System.err.println("[XRay] Gamma hook failed: " + e.getMessage());
            e.printStackTrace();
            return null;
        }
    }

    /**
     * Hooks static method Block.shouldRenderFace(BlockState, BlockState, Direction).
     *
     * Three-tier visibility:
     *   Tier 1 (Ore):      face always visible, even through rock
     *   Tier 2 (Rock):     face uses default logic (glass texture makes it semi-transparent)
     *   Tier 3 (Normal):   face uses default logic (dirt, logs, etc. render normally)
     *
     * Inject at entry:
     *   if (isOre(current) && !isOre(neighbor)) return true;  // ore shines through rock
     *   // else fall through to default Block.shouldRenderFace logic
     */
    private static class ShouldRenderFaceHook extends AdviceAdapter {
        protected ShouldRenderFaceHook(int api, MethodVisitor mv, int access, String name, String desc) {
            super(api, mv, access, name, desc);
        }

        @Override
        protected void onMethodEnter() {
            // Check if current block is an ore
            mv.visitVarInsn(ALOAD, 0);
            mv.visitMethodInsn(INVOKESTATIC,
                    "org/jackhuang/hmcl/agent/XRayChecker",
                    "isOre",
                    "(Ljava/lang/Object;)Z",
                    false);
            Label currentNotOre = new Label();
            mv.visitJumpInsn(IFEQ, currentNotOre);  // if not ore, skip

            // Current is ore: check neighbor
            mv.visitVarInsn(ALOAD, 1);
            mv.visitMethodInsn(INVOKESTATIC,
                    "org/jackhuang/hmcl/agent/XRayChecker",
                    "isOre",
                    "(Ljava/lang/Object;)Z",
                    false);
            Label neighborAlsoOre = new Label();
            mv.visitJumpInsn(IFNE, neighborAlsoOre);  // neighbor also ore → default logic
            mv.visitInsn(ICONST_1);                    // ore through non-ore → show face
            mv.visitInsn(IRETURN);

            mv.visitLabel(neighborAlsoOre);
            mv.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
            // Both ore → fall through to default (normal rendering)

            mv.visitLabel(currentNotOre);
            mv.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
            // Non-ore → fall through to default logic
            // (rocks use glass textures from PNG replacement, dirt/logs render normally)
        }
    }

    /**
     * Hooks BlockStateBase.getLightEmission() to make ores and bedrock glow.
     *
     * Original:
     *   aload_0
     *   getfield lightEmission:I
     *   ireturn
     *
     * Inject at entry:
     *   if (XRayChecker.shouldGlow(this)) return 15;
     */
    private static class LightEmissionHook extends AdviceAdapter {
        protected LightEmissionHook(int api, MethodVisitor mv, int access, String name, String desc) {
            super(api, mv, access, name, desc);
        }

        @Override
        protected void onMethodEnter() {
            mv.visitVarInsn(ALOAD, 0);                       // this (BlockState)
            mv.visitMethodInsn(INVOKESTATIC,
                    "org/jackhuang/hmcl/agent/XRayChecker",
                    "shouldGlow",
                    "(Ljava/lang/Object;)Z",
                    false);
            Label notGlow = new Label();
            mv.visitJumpInsn(IFEQ, notGlow);                 // if should not glow → original
            mv.visitIntInsn(BIPUSH, 15);                     // return 15 (max light)
            mv.visitInsn(IRETURN);
            mv.visitLabel(notGlow);
            mv.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
        }
    }

    /**
     * Hooks Options.<init>(Minecraft, File) to force gamma to 1000.
     *
     * Injected at constructor exit:
     *   this.gamma().set(1000.0);
     *   // => aload_0; invokevirtual gamma(); ldc2_w 1000.0; invokestatic Double.valueOf; invokevirtual set
     */
    private static class GammaHook extends AdviceAdapter {
        protected GammaHook(int api, MethodVisitor mv, int access, String name, String desc) {
            super(api, mv, access, name, desc);
        }

        @Override
        protected void onMethodExit(int opcode) {
            // this.gamma().set(1000.0)
            mv.visitVarInsn(ALOAD, 0);                       // this
            mv.visitMethodInsn(INVOKEVIRTUAL,
                    "net/minecraft/client/Options",
                    "gamma",
                    "()Lnet/minecraft/client/OptionInstance;",
                    false);
            mv.visitLdcInsn(1000.0);                          // push double 1000.0
            mv.visitMethodInsn(INVOKESTATIC,
                    "java/lang/Double",
                    "valueOf",
                    "(D)Ljava/lang/Double;",
                    false);
            mv.visitMethodInsn(INVOKEVIRTUAL,
                    "net/minecraft/client/OptionInstance",
                    "set",
                    "(Ljava/lang/Object;)V",
                    false);
        }
    }
}
