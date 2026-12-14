package dev.supersonic.vulkan.gl;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * glLinkProgram: turns a pair of OpenGL GLSL shaders into a pair of Vulkan GLSL 4.50 shaders.
 *  - all loose uniforms of both stages become ONE std140 block (binding 0) with identical layout in both stages
 *  - samplers get explicit bindings 1..n (sorted by name, same in both stages)
 *  - in/out variables get explicit locations (attributes honour glBindAttribLocation, varyings are matched by name)
 *  - GLSL 1.10/1.20 (attribute, varying, gl_FragColor, texture2D) is upgraded
 *  - vertex shader output z is converted from OpenGL [-w,w] to Vulkan [0,w]. No y flip: VulkanMod draws with a
 *    negative-height viewport, which already turns OpenGL's "y up" into Vulkan's framebuffer space.
 * Fixed-function built-ins (gl_Vertex, gl_ModelViewMatrix, ...) cannot be translated and are reported as an error.
 */
final class GlslLinker {
    record Uniform(String name, String type, int arraySize, int offset, int index) {}
    record Sampler(String name, String type, int binding) {}
    record Attrib(String name, String type, int location, int slots) {}

    static final class Result {
        String vertex, fragment, error;
        final List<Uniform> uniforms = new ArrayList<>();
        int uboSize;
        final List<Sampler> samplers = new ArrayList<>();
        final List<Attrib> attribs = new ArrayList<>();
    }

    private static final Pattern COMMENTS = Pattern.compile("//[^\\n]*|/\\*.*?\\*/", Pattern.DOTALL);
    private static final Pattern VERSION = Pattern.compile("(?m)^[ \\t]*#version[ \\t]+(\\d+)[^\\n]*\\n?");
    private static final Pattern EXT_DROP = Pattern.compile(
            "(?m)^[ \\t]*#extension[ \\t]+GL_(?:ARB|EXT)_(?:separate_shader_objects|explicit_attrib_location|explicit_uniform_location"
                    + "|shading_language_420pack|uniform_buffer_object|gpu_shader4|texture_rectangle)[^\\n]*\\n?");
    private static final Pattern EXT_KEEP = Pattern.compile("(?m)^[ \\t]*#extension[^\\n]*\\n?");
    private static final Pattern FIXED = Pattern.compile(
            "\\bgl_(ModelViewMatrix|ProjectionMatrix|ModelViewProjectionMatrix|NormalMatrix|Vertex|Color|Normal|MultiTexCoord\\d"
                    + "|TexCoord|FogCoord|FogFragCoord|SecondaryColor|TextureMatrix|FrontColor|BackColor|ClipVertex)\\b");
    private static final Pattern UNIFORM = Pattern.compile(
            "(?<![\\w])uniform[ \\t]+(?:(?:highp|mediump|lowp)[ \\t]+)?([A-Za-z_]\\w*)[ \\t]+"
                    + "([A-Za-z_]\\w*(?:[ \\t]*\\[[ \\t]*\\d+[ \\t]*\\])?(?:[ \\t]*,[ \\t]*[A-Za-z_]\\w*(?:[ \\t]*\\[[ \\t]*\\d+[ \\t]*\\])?)*)[ \\t]*;");
    private static final Pattern INOUT = Pattern.compile(
            "(?<![\\w])(layout[ \\t]*\\([^)]*\\)[ \\t]*)?((?:(?:flat|smooth|noperspective|centroid)[ \\t]+)*)(in|out)[ \\t]+"
                    + "(?:(?:highp|mediump|lowp)[ \\t]+)?([A-Za-z_]\\w*)[ \\t]+([A-Za-z_]\\w*)([ \\t]*\\[[^\\]]*\\])?[ \\t]*;");
    private static final Pattern LOCATION = Pattern.compile("location[ \\t]*=[ \\t]*(\\d+)");
    private static final Pattern MAIN = Pattern.compile("\\bvoid[ \\t]+main[ \\t]*\\([ \\t]*(?:void)?[ \\t]*\\)");

    private static final class Decl {
        String type;
        List<String> names = new ArrayList<>();
        List<Integer> sizes = new ArrayList<>();    // 0 = not an array
    }

    private static final class Stage {
        final boolean vertex;
        String text;
        int version = 110;
        final StringBuilder extensions = new StringBuilder();
        final List<Decl> uniformDecls = new ArrayList<>();
        boolean usesFragColor;
        Stage(boolean vertex) { this.vertex = vertex; }
    }

    private GlslLinker() {}

    static Result link(String vertexSrc, String fragmentSrc, Map<String, Integer> attribBindings) {
        Result r = new Result();
        try {
            Stage vs = new Stage(true), fs = new Stage(false);
            prepare(vs, vertexSrc);
            prepare(fs, fragmentSrc);

            // ---- uniforms: one union, identical in both stages
            Map<String, Uniform> union = new LinkedHashMap<>();
            Map<String, String> samplerTypes = new TreeMap<>();
            Map<String, int[]> sizes = new LinkedHashMap<>();
            int offset = 0;
            for (Stage st : new Stage[]{vs, fs}) {
                for (Decl d : st.uniformDecls) {
                    for (int i = 0; i < d.names.size(); i++) {
                        String n = d.names.get(i), t = d.type;
                        int arr = d.sizes.get(i);
                        if (t.startsWith("sampler") || t.startsWith("isampler") || t.startsWith("usampler")) {
                            String old = samplerTypes.put(n, t);
                            if (old != null && !old.equals(t)) return fail(r, "sampler '" + n + "' has different types in the two stages");
                            continue;
                        }
                        int[] std = Std140.of(t);
                        if (std == null) return fail(r, "unsupported uniform type '" + t + "' (" + n + ")");
                        Uniform have = union.get(n);
                        if (have != null) {
                            if (!have.type().equals(t) || have.arraySize() != arr) return fail(r, "uniform '" + n + "' declared differently in the two stages");
                            continue;
                        }
                        int align = arr > 0 ? 16 : std[0];
                        offset = Std140.align(offset, align);
                        union.put(n, new Uniform(n, t, arr, offset, union.size()));
                        offset += arr > 0 ? arr * std[2] : std[1];
                    }
                }
            }
            r.uniforms.addAll(union.values());
            r.uboSize = Std140.align(offset, 16);
            int b = 1;
            Map<String, Integer> samplerBinding = new LinkedHashMap<>();
            for (Map.Entry<String, String> e : samplerTypes.entrySet()) {
                samplerBinding.put(e.getKey(), b);
                r.samplers.add(new Sampler(e.getKey(), e.getValue(), b++));
            }
            StringBuilder block = new StringBuilder();
            if (!union.isEmpty()) {
                block.append("layout(std140, binding = 0) uniform SupersonicLoose {\n");
                for (Uniform u : union.values()) {
                    block.append("    ").append(u.type()).append(' ').append(u.name());
                    if (u.arraySize() > 0) block.append('[').append(u.arraySize()).append(']');
                    block.append(";\n");
                }
                block.append("};\n");
            }

            // ---- in/out locations
            Map<String, Integer> varyings = new LinkedHashMap<>();
            vs.text = rewriteInOut(vs, attribBindings, varyings, r.attribs);
            fs.text = rewriteInOut(fs, attribBindings, varyings, null);

            r.vertex = assemble(vs, block.toString(), samplerBinding);
            r.fragment = assemble(fs, block.toString(), samplerBinding);
        } catch (IllegalArgumentException e) {
            return fail(r, e.getMessage());
        }
        return r;
    }


    /** Quick check used by glCompileShader: null = fine, otherwise why the shader can never run on Vulkan. */
    static String unsupportedFeature(String source) {
        Matcher f = FIXED.matcher(COMMENTS.matcher(source).replaceAll(" "));
        return f.find() ? "fixed-function built-in '" + f.group() + "' cannot be translated to Vulkan" : null;
    }

    private static Result fail(Result r, String msg) {
        r.error = msg;
        return r;
    }

    // ------------------------------------------------------------------------------------------ per stage
    private static void prepare(Stage st, String source) {
        String s = COMMENTS.matcher(source.replace("\r\n", "\n")).replaceAll(m -> m.group().startsWith("//") ? "" : " ");
        Matcher v = VERSION.matcher(s);
        if (v.find()) {
            st.version = Integer.parseInt(v.group(1));
            s = v.replaceFirst("");
        }
        s = EXT_DROP.matcher(s).replaceAll("");
        Matcher e = EXT_KEEP.matcher(s);
        while (e.find()) st.extensions.append(e.group().strip()).append('\n');
        s = EXT_KEEP.matcher(s).replaceAll("");

        Matcher f = FIXED.matcher(s);
        if (f.find()) throw new IllegalArgumentException("fixed-function built-in '" + f.group() + "' cannot be translated to Vulkan");

        if (st.version < 130) {
            s = s.replaceAll("\\battribute\\b", "in");
            s = s.replaceAll("\\bvarying\\b", st.vertex ? "out" : "in");
        }
        s = s.replaceAll("\\btexture(?:2D|3D|Cube)Lod[ \\t]*\\(", "textureLod(")
                .replaceAll("\\btexture2DProj[ \\t]*\\(", "textureProj(")
                .replaceAll("\\btexture(?:2D|3D|Cube)[ \\t]*\\(", "texture(")
                .replaceAll("\\bgl_VertexID\\b", "gl_VertexIndex")
                .replaceAll("\\bgl_InstanceID\\b", "gl_InstanceIndex");
        if (!st.vertex) {
            String t = s.replaceAll("\\bgl_FragData[ \\t]*\\[[ \\t]*0[ \\t]*\\]", "supersonic_FragColor").replaceAll("\\bgl_FragColor\\b", "supersonic_FragColor");
            st.usesFragColor = !t.equals(s);
            s = t;
        }

        // loose uniforms -> markers (filled in by assemble())
        Matcher u = UNIFORM.matcher(s);
        StringBuilder out = new StringBuilder();
        while (u.find()) {
            int back = u.start() - 1;
            while (back >= 0 && Character.isWhitespace(s.charAt(back))) back--;
            if (back >= 0 && s.charAt(back) == ')') continue;       // layout(...) uniform ...: already Vulkan style
            Decl d = new Decl();
            d.type = u.group(1);
            for (String part : u.group(2).split(",")) {
                part = part.strip();
                int br = part.indexOf('[');
                if (br < 0) {
                    d.names.add(part);
                    d.sizes.add(0);
                } else {
                    d.names.add(part.substring(0, br).strip());
                    d.sizes.add(Integer.parseInt(part.substring(br + 1, part.indexOf(']')).strip()));
                }
            }
            u.appendReplacement(out, "@@U" + st.uniformDecls.size() + "@@");
            st.uniformDecls.add(d);
        }
        u.appendTail(out);
        st.text = out.toString();
    }

    private static int slots(String type, String arr) {
        int n = switch (type) {
            case "mat2", "mat2x2", "mat2x3", "mat2x4" -> 2;
            case "mat3", "mat3x2", "mat3x3", "mat3x4" -> 3;
            case "mat4", "mat4x2", "mat4x3", "mat4x4" -> 4;
            default -> 1;
        };
        if (arr != null && !arr.isBlank()) {
            String digits = arr.replaceAll("[^0-9]", "");
            if (digits.isEmpty()) throw new IllegalArgumentException("array size of an in/out variable must be a number");
            n *= Integer.parseInt(digits);
        }
        return n;
    }

    private static String rewriteInOut(Stage st, Map<String, Integer> bound, Map<String, Integer> varyings, List<Attrib> attribsOut) {
        Matcher m = INOUT.matcher(st.text);
        List<int[]> spans = new ArrayList<>();      // {start, end, kind} kind: 0 attribute, 1 vertex out, 2 fragment in, 3 fragment out
        List<String[]> info = new ArrayList<>();    // {layout, quals, dir, type, name, arr}
        java.util.BitSet used = new java.util.BitSet();
        // first pass: explicit locations
        while (m.find()) {
            String lay = m.group(1);
            String dir = m.group(3), name = m.group(5);
            int kind = st.vertex ? (dir.equals("in") ? 0 : 1) : (dir.equals("in") ? 2 : 3);
            spans.add(new int[]{m.start(), m.end(), kind});
            info.add(new String[]{lay, m.group(2), dir, m.group(4), name, m.group(6) == null ? "" : m.group(6)});
            if (lay != null) {
                Matcher l = LOCATION.matcher(lay);
                if (l.find() && (kind == 0 || kind == 3)) used.set(Integer.parseInt(l.group(1)), Integer.parseInt(l.group(1)) + slots(m.group(4), m.group(6)));
            }
        }
        if (st.vertex) {                                              // glBindAttribLocation wins over source order
            for (int i = 0; i < info.size(); i++) {
                if (spans.get(i)[2] == 0 && bound.containsKey(info.get(i)[4])) {
                    int loc = bound.get(info.get(i)[4]);
                    used.set(loc, loc + slots(info.get(i)[3], info.get(i)[5]));
                }
            }
        }
        StringBuilder out = new StringBuilder();
        int pos = 0;
        int nextOut = 0;
        java.util.BitSet usedVar = new java.util.BitSet();
        if (!st.vertex) varyings.values().forEach(usedVar::set);
        for (int i = 0; i < spans.size(); i++) {
            int[] sp = spans.get(i);
            String[] f = info.get(i);
            int kind = sp[2], loc, n = slots(f[3], f[5]);
            Matcher l = f[0] == null ? null : LOCATION.matcher(f[0]);
            boolean explicit = l != null && l.find();
            int exp = explicit ? Integer.parseInt(l.group(1)) : -1;
            switch (kind) {
                case 0 -> {
                    if (bound.containsKey(f[4])) loc = bound.get(f[4]);
                    else if (explicit) loc = exp;
                    else { loc = used.nextClearBit(0); while (!fits(used, loc, n)) loc = used.nextClearBit(loc + 1); used.set(loc, loc + n); }
                    attribsOut.add(new Attrib(f[4], f[3], loc, n));
                }
                case 1 -> {
                    loc = explicit ? exp : nextFree(usedVar, n);
                    usedVar.set(loc, loc + n);
                    varyings.put(f[4], loc);
                }
                case 2 -> {
                    Integer match = varyings.get(f[4]);
                    loc = match != null ? match : explicit ? exp : nextFree(usedVar, n);
                    usedVar.set(loc, loc + n);
                }
                default -> {
                    loc = explicit ? exp : nextFree(used, n);
                    used.set(loc, loc + n);
                }
            }
            out.append(st.text, pos, sp[0]);
            out.append("layout(location = ").append(loc).append(") ").append(f[1]).append(f[2]).append(' ')
                    .append(f[3]).append(' ').append(f[4]).append(f[5]).append(';');
            pos = sp[1];
        }
        out.append(st.text.substring(pos));
        return out.toString();
    }

    private static boolean fits(java.util.BitSet used, int loc, int n) {
        return used.nextSetBit(loc) < 0 || used.nextSetBit(loc) >= loc + n;
    }

    private static int nextFree(java.util.BitSet used, int n) {
        int loc = used.nextClearBit(0);
        while (!fits(used, loc, n)) loc = used.nextClearBit(loc + 1);
        return loc;
    }

    private static String assemble(Stage st, String block, Map<String, Integer> samplerBinding) {
        String body = st.text;
        for (int i = 0; i < st.uniformDecls.size(); i++) {
            Decl d = st.uniformDecls.get(i);
            StringBuilder repl = new StringBuilder();
            for (int k = 0; k < d.names.size(); k++) {
                Integer bind = samplerBinding.get(d.names.get(k));
                if (bind != null && !d.type.isEmpty() && d.type.contains("sampler")) {
                    repl.append("layout(binding = ").append(bind).append(") uniform ").append(d.type).append(' ').append(d.names.get(k)).append(";\n");
                }
            }
            body = body.replace("@@U" + i + "@@", repl.toString());
        }
        StringBuilder sb = new StringBuilder("#version 450\n").append(st.extensions).append(block);
        if (!st.vertex && st.usesFragColor) sb.append("layout(location = 0) out vec4 supersonic_FragColor;\n");
        if (st.vertex) {
            Matcher m = MAIN.matcher(body);
            if (!m.find()) throw new IllegalArgumentException("vertex shader has no main()");
            body = m.replaceFirst("void supersonic_main()");
            sb.append(body).append("\nvoid main() {\n    supersonic_main();\n"
                    + "    gl_Position.z = (gl_Position.z + gl_Position.w) * 0.5;\n}\n");
        } else {
            sb.append(body);
        }
        return sb.toString();
    }
}
