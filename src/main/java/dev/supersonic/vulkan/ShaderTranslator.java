package dev.supersonic.vulkan;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * OpenGL GLSL  ->  Vulkan GLSL  ->  SPIR-V (via shaderc), cached on disk by content hash.
 *
 * Steps: resolve #moj_import / #include, force #version 450, move loose "uniform vec4 X;" into one std140 block
 * (Vulkan forbids loose uniforms), let shaderc auto-assign bindings/locations, compile to SPIR-V 1.5 (Vulkan 1.2).
 * Legacy shaders (GLSL 110/120: attribute/varying/gl_FragColor/texture2D) are reported as failures, never crash.
 */
final class ShaderTranslator {
    enum Stage {
        VERT, FRAG, GEOM, COMP;

        static Stage of(String fileName) {
            String n = fileName.toLowerCase();
            if (n.endsWith(".vsh") || n.endsWith(".vert")) return VERT;
            if (n.endsWith(".fsh") || n.endsWith(".frag")) return FRAG;
            if (n.endsWith(".gsh") || n.endsWith(".geom")) return GEOM;
            if (n.endsWith(".csh") || n.endsWith(".comp")) return COMP;
            return null;
        }
    }

    record Result(byte[] spirv, String error, boolean fromCache) {}

    private static final Pattern VERSION = Pattern.compile("(?m)^[ \\t]*#version[^\\n]*");
    private static final Pattern LOOSE = Pattern.compile(
            "(?m)^[ \\t]*uniform[ \\t]+(?!(?:sampler|isampler|usampler|image|iimage|uimage|texture|atomic_uint|subpassInput)\\w*\\b)"
                    + "((?:highp|mediump|lowp)[ \\t]+)?([A-Za-z_]\\w*)[ \\t]+([A-Za-z_]\\w*(?:\\[[^\\]]*\\])?)[ \\t]*;[ \\t]*(?://[^\\n]*)?$");
    private static final Pattern MOJ_IMPORT = Pattern.compile("#moj_import\\s*<(?:([\\w.-]+):)?([\\w./-]+)>");
    private static final Pattern INCLUDE = Pattern.compile("#include\\s+\"([^\"]+)\"");

    private final VulkanCache cache;

    ShaderTranslator(VulkanCache cache) {
        this.cache = cache;
    }

    /** True when LWJGL shaderc (shipped inside VulkanMod) can really compile on this machine. */
    boolean available() {
        try {
            Backend.compile("#version 450\nvoid main() {}\n", Stage.FRAG, "selftest");
            return true;
        } catch (Throwable t) {
            SupersonicVulkan.LOG.warn("shaderc is not available ({}): shader translation disabled", t.toString());
            return false;
        }
    }

    /** Full pipeline for one file of a pack: includes -> Vulkan GLSL -> SPIR-V (cached). */
    Result translateFile(Map<String, String> files, String key) {
        Stage stage = Stage.of(key);
        if (stage == null) return new Result(null, "not a shader stage file", false);
        return translate(expand(files, key, files.get(key), 0), stage, key);
    }

    Result translate(String source, Stage stage, String name) {
        String glsl = toVulkanGlsl(source);
        String hash = VulkanCache.sha256(glsl + "|" + stage + "|spv1.5|v1");
        byte[] hit = cache.get(hash);
        if (hit != null) {
            cache.hits.incrementAndGet();
            return new Result(hit, null, true);
        }
        try {
            byte[] spv = Backend.compile(glsl, stage, name);
            cache.put(hash, spv);
            cache.compiled.incrementAndGet();
            return new Result(spv, null, false);
        } catch (Throwable t) {
            cache.failed.incrementAndGet();
            return new Result(null, String.valueOf(t.getMessage()), false);
        }
    }

    // ---------------------------------------------------------------- GLSL rewriting
    static String toVulkanGlsl(String src) {
        String s = src.replace("\r\n", "\n");
        Matcher v = VERSION.matcher(s);
        s = v.find() ? v.replaceFirst("#version 450") : "#version 450\n" + s;

        List<String> decls = new ArrayList<>();
        Matcher m = LOOSE.matcher(s);
        StringBuilder out = new StringBuilder();
        boolean first = true;
        while (m.find()) {
            decls.add("    " + (m.group(1) == null ? "" : m.group(1)) + m.group(2) + " " + m.group(3) + ";");
            m.appendReplacement(out, first ? "@@SUPERSONIC_UBO@@" : "");
            first = false;
        }
        m.appendTail(out);
        s = out.toString();
        if (!decls.isEmpty()) {
            String block = "layout(std140) uniform SupersonicLoose {\n" + String.join("\n", decls) + "\n};";
            s = s.replace("@@SUPERSONIC_UBO@@", Matcher.quoteReplacement(block));
        }
        return s;
    }

    /** Inline #moj_import <ns:file> and #include "file" from the files of the same pack. */
    static String expand(Map<String, String> files, String key, String src, int depth) {
        if (src == null || depth > 8) return src == null ? "" : src;
        int at = key.lastIndexOf("/shaders/");
        String shadersRoot = at >= 0 ? key.substring(0, at + "/shaders".length()) : "shaders";
        String dir = key.contains("/") ? key.substring(0, key.lastIndexOf('/')) : "";

        Matcher m = MOJ_IMPORT.matcher(src);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String ns = m.group(1), file = m.group(2);
            String inc = ns != null ? "assets/" + ns + "/shaders/include/" + file : shadersRoot + "/include/" + file;
            String body = files.containsKey(inc) ? files.get(inc) : files.get(shadersRoot + "/include/" + file);
            m.appendReplacement(sb, Matcher.quoteReplacement(body == null ? "// missing include " + file
                    : expand(files, inc, body, depth + 1)));
        }
        m.appendTail(sb);

        m = INCLUDE.matcher(sb.toString());
        StringBuilder sb2 = new StringBuilder();
        while (m.find()) {
            String file = m.group(1);
            String rel = file.startsWith("/") ? shadersRoot + file : dir + "/" + file;
            String body = files.get(normalize(rel));
            m.appendReplacement(sb2, Matcher.quoteReplacement(body == null ? "// missing include " + file
                    : expand(files, normalize(rel), body, depth + 1)));
        }
        m.appendTail(sb2);
        return sb2.toString();
    }

    private static String normalize(String path) {
        List<String> parts = new ArrayList<>();
        for (String p : path.split("/")) {
            if (p.isEmpty() || p.equals(".")) continue;
            if (p.equals("..")) {
                if (!parts.isEmpty()) parts.remove(parts.size() - 1);
            } else parts.add(p);
        }
        return String.join("/", parts);
    }

    // ---------------------------------------------------------------- shaderc (only touched when really used)
    private static final class Backend {
        static byte[] compile(String glsl, Stage stage, String name) {
            int kind = switch (stage) {
                case VERT -> org.lwjgl.util.shaderc.Shaderc.shaderc_glsl_vertex_shader;
                case FRAG -> org.lwjgl.util.shaderc.Shaderc.shaderc_glsl_fragment_shader;
                case GEOM -> org.lwjgl.util.shaderc.Shaderc.shaderc_glsl_geometry_shader;
                case COMP -> org.lwjgl.util.shaderc.Shaderc.shaderc_glsl_compute_shader;
            };
            long compiler = org.lwjgl.util.shaderc.Shaderc.shaderc_compiler_initialize();
            long options = org.lwjgl.util.shaderc.Shaderc.shaderc_compile_options_initialize();
            if (compiler == 0 || options == 0) throw new IllegalStateException("shaderc init failed");
            try {
                org.lwjgl.util.shaderc.Shaderc.shaderc_compile_options_set_target_env(options,
                        org.lwjgl.util.shaderc.Shaderc.shaderc_target_env_vulkan,
                        org.lwjgl.util.shaderc.Shaderc.shaderc_env_version_vulkan_1_2);
                org.lwjgl.util.shaderc.Shaderc.shaderc_compile_options_set_target_spirv(options,
                        org.lwjgl.util.shaderc.Shaderc.shaderc_spirv_version_1_5);
                org.lwjgl.util.shaderc.Shaderc.shaderc_compile_options_set_auto_bind_uniforms(options, true);
                org.lwjgl.util.shaderc.Shaderc.shaderc_compile_options_set_auto_map_locations(options, true);
                long result = org.lwjgl.util.shaderc.Shaderc.shaderc_compile_into_spv(compiler, glsl, kind, name, "main", options);
                try {
                    if (org.lwjgl.util.shaderc.Shaderc.shaderc_result_get_compilation_status(result)
                            != org.lwjgl.util.shaderc.Shaderc.shaderc_compilation_status_success) {
                        throw new IllegalStateException(org.lwjgl.util.shaderc.Shaderc.shaderc_result_get_error_message(result));
                    }
                    ByteBuffer bytes = org.lwjgl.util.shaderc.Shaderc.shaderc_result_get_bytes(result);
                    byte[] spv = new byte[bytes.remaining()];
                    bytes.get(spv);
                    return spv;
                } finally {
                    org.lwjgl.util.shaderc.Shaderc.shaderc_result_release(result);
                }
            } finally {
                org.lwjgl.util.shaderc.Shaderc.shaderc_compile_options_release(options);
                org.lwjgl.util.shaderc.Shaderc.shaderc_compiler_release(compiler);
            }
        }
    }
}
