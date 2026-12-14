package dev.supersonic.vulkan;

import net.fabricmc.loader.api.FabricLoader;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;

/**
 * Glue between VulkanMod's shader compiler and our separate SPIR-V cache.
 * VulkanMod compiles EVERY shader (vanilla, resource packs, mods) through one method, compileShader(name, glsl, kind).
 * Mixin calls load() before it (hit = no compile, instant) and store() after it (miss = keep the result).
 * Any problem switches the cache off for the session; the game itself is never affected.
 */
public final class SpirvHooks {
    private static final String[] SPIRV_CLASSES = {
            "net.vulkanmod.vulkan.shader.SPIRVUtils$SPIRV",    // VulkanMod releases up to 0.6.x
            "net.vulkanmod.vulkan.shader.SpirvCompiler$SPIRV"  // VulkanMod dev branch
    };
    private static volatile boolean disabled;
    private static volatile VulkanCache cache;
    private static volatile String salt;
    private static Constructor<?> ctor;
    private static Method bytecode;

    private SpirvHooks() {}

    private static boolean on() {
        return !disabled && "vulkan".equalsIgnoreCase(System.getProperty("supersonic.renderer", "opengl"));
    }

    private static VulkanCache cache() throws Exception {
        VulkanCache c = cache;
        if (c == null) {
            synchronized (SpirvHooks.class) {
                if (cache == null) {
                    String dir = System.getProperty("supersonic.cache");
                    Path root = dir != null ? Path.of(dir) : FabricLoader.getInstance().getGameDir().resolve("supersonic-vulkan-cache");
                    salt = FabricLoader.getInstance().getModContainer("vulkanmod")
                            .map(m -> m.getMetadata().getVersion().getFriendlyString()).orElse("?");
                    cache = new VulkanCache(root);
                }
                c = cache;
            }
        }
        return c;
    }

    /** The one SPIR-V cache of this session (also used by the GL emulation for translated programs). */
    static VulkanCache sharedCache() throws Exception {
        return cache();
    }

    private static String key(String source, Object kind) {
        return VulkanCache.sha256(source + "|" + kind + "|vulkanmod=" + salt + "|vm1");
    }

    private static void init(Object sample) throws Exception {
        if (ctor != null) return;
        Class<?> spirv = null;
        for (String n : SPIRV_CLASSES) {
            try {
                spirv = Class.forName(n, false, SpirvHooks.class.getClassLoader());
                break;
            } catch (ClassNotFoundException ignored) {
                // try the next layout
            }
        }
        if (spirv == null) throw new ClassNotFoundException("VulkanMod SPIRV class");
        Method b = spirv.getMethod("bytecode");
        Constructor<?> c = spirv.getConstructor(long.class, ByteBuffer.class);
        bytecode = b;
        ctor = c;
    }

    /** @return a VulkanMod SPIRV object built from the cache, or null (= let VulkanMod compile). */
    public static Object load(String source, Object kind) {
        try {
            if (!on() || source == null) return null;
            VulkanCache c = cache();
            byte[] spv = c.get(key(source, kind));
            if (spv == null || spv.length < 20 || spv.length % 4 != 0
                    || (spv[0] & 0xFF) != 0x03 || spv[1] != 0x02 || spv[2] != 0x23 || spv[3] != 0x07) {
                return null;                              // missing, or not a SPIR-V binary (little-endian magic)
            }
            init(null);
            ByteBuffer bb = ByteBuffer.allocateDirect(spv.length).order(ByteOrder.nativeOrder());
            bb.put(spv).flip();
            c.hits.incrementAndGet();
            return ctor.newInstance(0L, bb);
        } catch (Throwable t) {
            disable(t);
            return null;
        }
    }

    /** Called with VulkanMod's own compile result when load() found nothing. */
    public static void store(String source, Object kind, Object result) {
        try {
            if (!on() || source == null || result == null) return;
            init(result);
            ByteBuffer bb = ((ByteBuffer) bytecode.invoke(result)).duplicate();
            byte[] spv = new byte[bb.remaining()];
            bb.get(spv);
            VulkanCache c = cache();
            c.put(key(source, kind), spv);
            c.compiled.incrementAndGet();
        } catch (Throwable t) {
            disable(t);
        }
    }

    private static void disable(Throwable t) {
        if (!disabled) {
            disabled = true;
            SupersonicVulkan.LOG.warn("SPIR-V cache switched off for this session: {}", t.toString());
        }
    }
}
