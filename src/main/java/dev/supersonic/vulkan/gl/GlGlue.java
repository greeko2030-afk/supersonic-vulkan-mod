package dev.supersonic.vulkan;

import java.nio.file.Path;

/** Connects the GL emulation (package gl) to the SPIR-V compiler + cache of this mod. */
public final class GlGlue {
    private static volatile ShaderTranslator translator;

    private GlGlue() {}

    /** Vulkan-flavoured GLSL (from GlslLinker) -> SPIR-V, cached on disk by content hash. */
    public static byte[] compile(String glsl, boolean vertexStage, String name) throws Exception {
        ShaderTranslator t = translator;
        if (t == null) {
            synchronized (GlGlue.class) {
                if (translator == null) translator = new ShaderTranslator(SpirvHooks.sharedCache());
                t = translator;
            }
        }
        ShaderTranslator.Result r = t.translate(glsl, vertexStage ? ShaderTranslator.Stage.VERT : ShaderTranslator.Stage.FRAG, name);
        if (r.error() != null) throw new Exception(r.error());
        return r.spirv();
    }

    /** Where the draw log goes (same cache folder as everything else). */
    public static Path cacheDir() {
        String dir = System.getProperty("supersonic.cache");
        return dir != null ? Path.of(dir) : Path.of("supersonic-vulkan-cache");
    }
}
