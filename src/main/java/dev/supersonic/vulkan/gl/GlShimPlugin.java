package dev.supersonic.vulkan;

import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Mixin config plugin of Supersonic Vulkan.
 *
 * GlShimMixin is only a marker: it makes Mixin hand every LWJGL GLxx class to postApply() below, after
 * VulkanMod's own GL mixins (priority 3000), where GlShimTransformer wraps the gl* methods.
 *
 * The GL shim is OFF unless the game runs with  -Dsupersonic.renderer=vulkan  AND  -Dsupersonic.glshim=true.
 * With OpenGL (or without the second flag) the marker mixin is not applied and no LWJGL class is touched.
 * If the transformer fails for a class, that class stays exactly as it was (the game is never affected).
 */
public final class GlShimPlugin implements IMixinConfigPlugin {
    private static final Logger LOG = LoggerFactory.getLogger("SupersonicVulkan");
    private static final String SHIM_MIXIN = "GlShimMixin";

    static boolean enabled() {
        return "vulkan".equals(System.getProperty("supersonic.renderer", "opengl").toLowerCase(Locale.ROOT))
                && Boolean.getBoolean("supersonic.glshim");
    }

    private static boolean isShim(String mixinClassName) {
        return mixinClassName != null && mixinClassName.endsWith(SHIM_MIXIN);
    }

    @Override
    public void onLoad(String mixinPackage) {
        if (enabled()) LOG.info("GL shim enabled: direct LWJGL GL calls get a safety net and are routed to the GL emulation");
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return !isShim(mixinClassName) || enabled();       // every other mixin of this config: as before
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
        if (!isShim(mixinClassName) || !enabled()) return;
        try {
            // work on a copy: a half-finished transformation must never reach the game
            ClassNode copy = new ClassNode();
            targetClass.accept(copy);
            int wrapped = GlShimTransformer.transform(copy);
            if (wrapped > 0) {
                targetClass.methods.clear();
                targetClass.methods.addAll(copy.methods);
            }
            LOG.debug("GL shim: {} methods of {} wrapped", wrapped, targetClassName);
        } catch (Throwable t) {
            LOG.warn("GL shim skipped for {}: {}", targetClassName, t.toString());
        }
    }
}
