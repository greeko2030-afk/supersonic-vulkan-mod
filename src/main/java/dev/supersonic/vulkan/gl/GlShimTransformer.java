package dev.supersonic.vulkan;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.util.ArrayList;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Wraps public static gl* methods of LWJGL's GLxx classes with the GlShim safety net (bytecode level). */
final class GlShimTransformer {
    private static final String HOOK = "dev/supersonic/vulkan/GlShim";

    /** What VulkanMod itself emulates; these stay exactly as VulkanMod left them. */
    static final Map<String, Set<String>> VULKANMOD_COVERED = Map.of(
            "GL11", Set.of("glBindTexture", "glBlendFunc", "glClear", "glClearColor", "glClearDepth", "glCopyTexSubImage2D",
                    "glDeleteTextures", "glDepthFunc", "glDepthMask", "glDisable", "glEnable", "glFinish", "glGenTextures",
                    "glGetError", "glGetInteger", "glGetTexImage", "glGetTexLevelParameteri", "glGetTexParameteri", "glHint",
                    "glIsEnabled", "glLineWidth", "glPixelStorei", "glPolygonOffset", "glScissor", "glTexImage2D",
                    "glTexParameterf", "glTexParameteri", "glTexSubImage2D", "glViewport"),
            "GL14", Set.of("glBlendFuncSeparate"),
            "GL15", Set.of("glBindBuffer", "glBufferData", "glDeleteBuffers", "glGenBuffers", "glMapBuffer", "glUnmapBuffer"),
            "GL30", Set.of("glBindFramebuffer", "glBindRenderbuffer", "glBlitFramebuffer", "glCheckFramebufferStatus",
                    "glDeleteFramebuffers", "glDeleteRenderbuffers", "glFramebufferRenderbuffer", "glFramebufferTexture2D",
                    "glGenFramebuffers", "glGenRenderbuffers", "glGenerateMipmap", "glRenderbufferStorage"));

    private static final String BRIDGE = "dev/supersonic/vulkan/gl/GlBridge";
    private static final String TAP = "dev/supersonic/vulkan/gl/GlTap";
    private static Set<String> bridgeKeys, tapKeys;

    private GlShimTransformer() {}

    /** name + descriptor of every public static method of a class (what an LWJGL method must look like to have a twin). */
    private static Set<String> keysOf(Class<?> c) {
        Set<String> keys = new HashSet<>();
        for (Method m : c.getDeclaredMethods()) {
            if (Modifier.isPublic(m.getModifiers()) && Modifier.isStatic(m.getModifiers()) && m.getName().startsWith("gl")) {
                keys.add(m.getName() + Type.getMethodDescriptor(m));
            }
        }
        return keys;
    }

    private static synchronized void loadKeys() throws ClassNotFoundException {
        if (bridgeKeys == null) {
            bridgeKeys = keysOf(Class.forName("dev.supersonic.vulkan.gl.GlBridge"));
            tapKeys = keysOf(Class.forName("dev.supersonic.vulkan.gl.GlTap"));
        }
    }

    /** @return how many methods were wrapped */
    static int transform(ClassNode cn) {
        String simple = cn.name.substring(cn.name.lastIndexOf('/') + 1);
        String family = simple.endsWith("C") ? simple.substring(0, simple.length() - 1) : simple;
        Set<String> covered = VULKANMOD_COVERED.getOrDefault(family, Set.of());
        try {
            loadKeys();
        } catch (ClassNotFoundException e) {
            bridgeKeys = Set.of();
            tapKeys = Set.of();
        }
        int wrapped = 0;
        for (MethodNode m : cn.methods) {
            int need = Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC;
            if ((m.access & need) != need || (m.access & (Opcodes.ACC_NATIVE | Opcodes.ACC_ABSTRACT)) != 0) continue;
            if (!m.name.startsWith("gl") || m.instructions.size() == 0) continue;
            String key = m.name + m.desc;
            if (covered.contains(m.name)) {                       // VulkanMod's own: untouched, only listened to
                if (tapKeys.contains(key)) {
                    tap(m);
                    wrapped++;
                }
                continue;
            }
            int id = GlShim.register(family + "." + m.name);
            if (id < 0) break;
            wrap(m, id, bridgeKeys.contains(key));
            wrapped++;
        }
        return wrapped;
    }

    private static boolean isCompressed(MethodNode m) {
        for (var insn : m.instructions) {
            if (insn instanceof FrameNode f && f.type != Opcodes.F_NEW) return true;
        }
        return false;
    }

    private static List<Object> frameLocals(MethodNode m) {
        List<Object> locals = new ArrayList<>();
        for (Type t : Type.getArgumentTypes(m.desc)) {
            locals.add(switch (t.getSort()) {
                case Type.BOOLEAN, Type.CHAR, Type.BYTE, Type.SHORT, Type.INT -> Opcodes.INTEGER;
                case Type.FLOAT -> Opcodes.FLOAT;
                case Type.LONG -> Opcodes.LONG;
                case Type.DOUBLE -> Opcodes.DOUBLE;
                default -> t.getInternalName();
            });
        }
        return locals;
    }

    private static void loadArgs(InsnList l, Type[] args) {
        int slot = 0;
        for (Type t : args) {
            l.add(new VarInsnNode(t.getOpcode(Opcodes.ILOAD), slot));
            slot += t.getSize();
        }
    }

    private static FrameNode sameFrame(MethodNode m, boolean compressed) {
        List<Object> locals = frameLocals(m);
        return compressed ? new FrameNode(Opcodes.F_SAME, 0, null, 0, null)
                : new FrameNode(Opcodes.F_NEW, locals.size(), locals.toArray(), 0, null);
    }

    /** Listener: if (GlBridge.active()) GlTap.name(args);  then the original body runs unchanged. */
    private static void tap(MethodNode m) {
        boolean compressed = isCompressed(m);
        Type[] args = Type.getArgumentTypes(m.desc);
        LabelNode skip = new LabelNode();
        InsnList pre = new InsnList();
        pre.add(new MethodInsnNode(Opcodes.INVOKESTATIC, BRIDGE, "active", "()Z", false));
        pre.add(new JumpInsnNode(Opcodes.IFEQ, skip));
        loadArgs(pre, args);
        pre.add(new MethodInsnNode(Opcodes.INVOKESTATIC, TAP, m.name, m.desc, false));   // same name, same arguments, void
        pre.add(skip);
        pre.add(sameFrame(m, compressed));
        m.instructions.insert(pre);
        m.maxStack = Math.max(m.maxStack, 4 + Type.getArgumentsAndReturnSizes(m.desc) / 4);
    }

    private static void wrap(MethodNode m, int id, boolean bridged) {
        Type[] args = Type.getArgumentTypes(m.desc);
        Type ret = Type.getReturnType(m.desc);
        List<Object> locals = new ArrayList<>();
        for (Type t : args) {
            locals.add(switch (t.getSort()) {
                case Type.BOOLEAN, Type.CHAR, Type.BYTE, Type.SHORT, Type.INT -> Opcodes.INTEGER;
                case Type.FLOAT -> Opcodes.FLOAT;
                case Type.LONG -> Opcodes.LONG;
                case Type.DOUBLE -> Opcodes.DOUBLE;
                default -> t.getInternalName();
            });
        }
        LabelNode cont = new LabelNode(), start = new LabelNode(), end = new LabelNode(), handler = new LabelNode();
        // ASM cannot mix expanded (F_NEW) and compressed frames inside one method: follow what the method already uses
        boolean compressed = false;
        for (var insn : m.instructions) {
            if (insn instanceof FrameNode f && f.type != Opcodes.F_NEW) {
                compressed = true;
                break;
            }
        }

        InsnList pre = new InsnList();
        pre.add(pushInt(id));
        pre.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOK, "dead", "(I)Z", false));
        pre.add(new JumpInsnNode(Opcodes.IFEQ, cont));
        pre.add(defaultReturn(ret));
        pre.add(cont);
        pre.add(compressed ? new FrameNode(Opcodes.F_SAME, 0, null, 0, null)
                : new FrameNode(Opcodes.F_NEW, locals.size(), locals.toArray(), 0, null));
        pre.add(start);
        if (bridged) {                                           // if (GlBridge.active()) return GlBridge.name(args);
            LabelNode original = new LabelNode();
            pre.add(new MethodInsnNode(Opcodes.INVOKESTATIC, BRIDGE, "active", "()Z", false));
            pre.add(new JumpInsnNode(Opcodes.IFEQ, original));
            loadArgs(pre, args);
            pre.add(new MethodInsnNode(Opcodes.INVOKESTATIC, BRIDGE, m.name, m.desc, false));
            pre.add(new InsnNode(ret.getSort() == Type.VOID ? Opcodes.RETURN : ret.getOpcode(Opcodes.IRETURN)));
            pre.add(original);
            pre.add(sameFrame(m, compressed));
        }
        m.instructions.insert(pre);

        m.instructions.add(end);
        m.instructions.add(handler);
        m.instructions.add(new FrameNode(compressed ? Opcodes.F_FULL : Opcodes.F_NEW, locals.size(), locals.toArray(),
                1, new Object[]{"java/lang/Throwable"}));
        InsnList h = new InsnList();
        h.add(pushInt(id));
        h.add(new InsnNode(Opcodes.SWAP));
        h.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOK, "fail", "(ILjava/lang/Throwable;)V", false));
        h.add(defaultReturn(ret));
        m.instructions.add(h);

        m.tryCatchBlocks.add(new TryCatchBlockNode(start, end, handler, "java/lang/Throwable"));   // last = lowest priority
        m.maxStack = Math.max(m.maxStack, 4 + Type.getArgumentsAndReturnSizes(m.desc) / 4);
    }

    private static InsnList pushInt(int v) {
        InsnList l = new InsnList();
        if (v >= -1 && v <= 5) l.add(new InsnNode(Opcodes.ICONST_0 + v));
        else if (v <= Short.MAX_VALUE) l.add(new IntInsnNode(Opcodes.SIPUSH, v));
        else l.add(new LdcInsnNode(v));
        return l;
    }

    private static InsnList defaultReturn(Type ret) {
        InsnList l = new InsnList();
        switch (ret.getSort()) {
            case Type.VOID -> l.add(new InsnNode(Opcodes.RETURN));
            case Type.BOOLEAN, Type.CHAR, Type.BYTE, Type.SHORT, Type.INT -> { l.add(new InsnNode(Opcodes.ICONST_0)); l.add(new InsnNode(Opcodes.IRETURN)); }
            case Type.FLOAT -> { l.add(new InsnNode(Opcodes.FCONST_0)); l.add(new InsnNode(Opcodes.FRETURN)); }
            case Type.LONG -> { l.add(new InsnNode(Opcodes.LCONST_0)); l.add(new InsnNode(Opcodes.LRETURN)); }
            case Type.DOUBLE -> { l.add(new InsnNode(Opcodes.DCONST_0)); l.add(new InsnNode(Opcodes.DRETURN)); }
            default -> { l.add(new InsnNode(Opcodes.ACONST_NULL)); l.add(new InsnNode(Opcodes.ARETURN)); }
        }
        return l;
    }
}
