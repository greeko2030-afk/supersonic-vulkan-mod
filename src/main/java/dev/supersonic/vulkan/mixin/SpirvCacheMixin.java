package dev.supersonic.vulkan.mixin;

import dev.supersonic.vulkan.SpirvHooks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Hooks VulkanMod's one shader entry point:  static SPIRV compileShader(String name, String glsl, ShaderKind kind)
 * Class is SPIRVUtils in releases and SpirvCompiler on the dev branch; @Pseudo skips whichever one is missing.
 * The injectors use only the method name, so they do not depend on VulkanMod's own types at compile time.
 */
@Pseudo
@Mixin(targets = {
        "net.vulkanmod.vulkan.shader.SPIRVUtils",
        "net.vulkanmod.vulkan.shader.SpirvCompiler"
}, remap = false)
public abstract class SpirvCacheMixin {

    @Inject(method = "compileShader", at = @At("HEAD"), cancellable = true, remap = false)
    private static void supersonic$fromCache(String filename, String source, @Coerce Object kind,
                                             CallbackInfoReturnable<Object> cir) {
        Object hit = SpirvHooks.load(source, kind);
        if (hit != null) {
            cir.setReturnValue(hit);
        }
    }

    @Inject(method = "compileShader", at = @At("RETURN"), remap = false)
    private static void supersonic$toCache(String filename, String source, @Coerce Object kind,
                                           CallbackInfoReturnable<Object> cir) {
        SpirvHooks.store(source, kind, cir.getReturnValue());
    }
}
