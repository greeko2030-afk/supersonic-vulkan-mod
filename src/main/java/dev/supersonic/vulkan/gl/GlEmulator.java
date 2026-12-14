package dev.supersonic.vulkan.gl;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The OpenGL state machine, in pure Java (no GL context needed): shaders, programs, buffers, vertex arrays, textures
 * units and uniforms. A draw call is resolved against that state and handed to the GlBackend as a DrawCall.
 */
public final class GlEmulator {
    /** GLSL (Vulkan flavour, already rewritten by GlslLinker) -> SPIR-V. */
    public interface Compiler {
        byte[] compile(String glsl, boolean vertexStage, String name) throws Exception;
    }

    private static final class Shader {
        int type;
        String source = "";
        boolean compiled;
        String log = "";
        boolean deleted;
    }

    private static final class Program {
        final List<Integer> shaders = new ArrayList<>();
        final Map<String, Integer> attribBindings = new HashMap<>();
        boolean linked;
        String log = "";
        GlslLinker.Result link;
        byte[] vertSpv, fragSpv;
        ByteBuffer ubo;
        int[] samplerUnits = new int[0];
        Map<String, Integer> locations = new HashMap<>();
        boolean deleted;
    }

    private static final class Buf {
        byte[] data = new byte[0];
    }

    private static final class Pointer {
        boolean enabled, normalized, integer;
        int size = 4, type = GlConst.FLOAT, stride, buffer, divisor;
        long offset;
        byte[] client;
    }

    private static final class Vao {
        final Pointer[] ptr = new Pointer[16];
        int elementBuffer;
        Vao() { for (int i = 0; i < ptr.length; i++) ptr[i] = new Pointer(); }
    }

    private final Compiler compiler;
    private volatile GlBackend backend;
    private final Map<Integer, Shader> shaders = new HashMap<>();
    private final Map<Integer, Program> programs = new HashMap<>();
    private final Map<Integer, Buf> buffers = new HashMap<>();
    private final Map<Integer, Vao> vaos = new HashMap<>();
    private int nextObject = 1, nextVao = 1;
    private int currentProgram, boundArray, boundVao, activeUnit;
    private final int[] unitTexture = new int[96];
    private final Vao defaultVao = new Vao();
    public String lastError = "";

    public GlEmulator(Compiler compiler, GlBackend backend) {
        this.compiler = compiler;
        this.backend = backend;
    }

    public void setBackend(GlBackend backend) {
        this.backend = backend;
    }

    // ------------------------------------------------------------------ shaders
    public synchronized int createShader(int type) {
        Shader s = new Shader();
        s.type = type;
        int id = nextObject++;
        shaders.put(id, s);
        return id;
    }

    public synchronized void shaderSource(int id, String src) {
        Shader s = shaders.get(id);
        if (s != null) s.source = src == null ? "" : src;
    }

    public synchronized void compileShader(int id) {
        Shader s = shaders.get(id);
        if (s == null) return;
        String problem = GlslLinker.unsupportedFeature(s.source);
        s.compiled = problem == null && !s.source.isBlank();
        s.log = s.compiled ? "" : problem != null ? problem : "empty shader source";
    }

    public synchronized int getShaderi(int id, int pname) {
        Shader s = shaders.get(id);
        if (s == null) return 0;
        return switch (pname) {
            case GlConst.COMPILE_STATUS -> s.compiled ? 1 : 0;
            case GlConst.SHADER_TYPE -> s.type;
            case GlConst.INFO_LOG_LENGTH -> s.log.isEmpty() ? 0 : s.log.length() + 1;
            case GlConst.SHADER_SOURCE_LENGTH -> s.source.length() + 1;
            case GlConst.DELETE_STATUS -> s.deleted ? 1 : 0;
            default -> 0;
        };
    }

    public synchronized String getShaderInfoLog(int id) {
        Shader s = shaders.get(id);
        return s == null ? "" : s.log;
    }

    public synchronized void deleteShader(int id) {
        Shader s = shaders.get(id);
        if (s != null) s.deleted = true;     // kept until no program uses it; memory is trivial
    }

    // ------------------------------------------------------------------ programs
    public synchronized int createProgram() {
        int id = nextObject++;
        programs.put(id, new Program());
        return id;
    }

    public synchronized void attachShader(int program, int shader) {
        Program p = programs.get(program);
        if (p != null && shaders.containsKey(shader) && !p.shaders.contains(shader)) p.shaders.add(shader);
    }

    public synchronized void detachShader(int program, int shader) {
        Program p = programs.get(program);
        if (p != null) p.shaders.remove((Integer) shader);
    }

    public synchronized void bindAttribLocation(int program, int index, String name) {
        Program p = programs.get(program);
        if (p != null) p.attribBindings.put(name, index);
    }

    public synchronized void linkProgram(int id) {
        Program p = programs.get(id);
        if (p == null) return;
        p.linked = false;
        String vs = null, fs = null;
        for (int sid : p.shaders) {
            Shader s = shaders.get(sid);
            if (s == null) continue;
            if (s.type == GlConst.VERTEX_SHADER) vs = s.source;
            else if (s.type == GlConst.FRAGMENT_SHADER) fs = s.source;
            else { p.log = "only vertex and fragment shaders are supported"; return; }
        }
        if (vs == null || fs == null) { p.log = "program needs a vertex and a fragment shader"; return; }
        GlslLinker.Result r = GlslLinker.link(vs, fs, p.attribBindings);
        if (r.error != null) { p.log = r.error; return; }
        try {
            p.vertSpv = compiler.compile(r.vertex, true, "program" + id + ".vert");
            p.fragSpv = compiler.compile(r.fragment, false, "program" + id + ".frag");
        } catch (Exception e) {
            p.log = String.valueOf(e.getMessage());
            return;
        }
        p.link = r;
        p.ubo = ByteBuffer.allocate(Math.max(r.uboSize, 0)).order(ByteOrder.LITTLE_ENDIAN);
        p.samplerUnits = new int[r.samplers.size()];
        p.locations.clear();
        for (GlslLinker.Uniform u : r.uniforms) p.locations.put(u.name(), u.index() << 8);
        for (int i = 0; i < r.samplers.size(); i++) p.locations.put(r.samplers.get(i).name(), (r.uniforms.size() + i) << 8);
        p.log = "";
        p.linked = true;
    }

    public synchronized int getProgrami(int id, int pname) {
        Program p = programs.get(id);
        if (p == null) return 0;
        return switch (pname) {
            case GlConst.LINK_STATUS -> p.linked ? 1 : 0;
            case GlConst.VALIDATE_STATUS -> p.linked ? 1 : 0;
            case GlConst.INFO_LOG_LENGTH -> p.log.isEmpty() ? 0 : p.log.length() + 1;
            case GlConst.ATTACHED_SHADERS -> p.shaders.size();
            case GlConst.ACTIVE_UNIFORMS -> p.link == null ? 0 : p.link.uniforms.size() + p.link.samplers.size();
            case GlConst.ACTIVE_ATTRIBUTES -> p.link == null ? 0 : p.link.attribs.size();
            case GlConst.DELETE_STATUS -> p.deleted ? 1 : 0;
            default -> 0;
        };
    }

    public synchronized String getProgramInfoLog(int id) {
        Program p = programs.get(id);
        return p == null ? "" : p.log;
    }

    public synchronized void useProgram(int id) {
        currentProgram = programs.containsKey(id) ? id : 0;
    }

    public synchronized void deleteProgram(int id) {
        Program p = programs.get(id);
        if (p != null) p.deleted = true;
        if (currentProgram == id) currentProgram = 0;
    }

    public synchronized int getUniformLocation(int id, String name) {
        Program p = programs.get(id);
        if (p == null || !p.linked) return -1;
        int elem = 0;
        int br = name.indexOf('[');
        if (br >= 0) {
            try { elem = Integer.parseInt(name.substring(br + 1, name.indexOf(']')).strip()); } catch (RuntimeException e) { return -1; }
            name = name.substring(0, br);
        }
        Integer base = p.locations.get(name);
        return base == null ? -1 : base + elem;
    }

    public synchronized int getAttribLocation(int id, String name) {
        Program p = programs.get(id);
        if (p == null || p.link == null) return -1;
        for (GlslLinker.Attrib a : p.link.attribs) if (a.name().equals(name)) return a.location();
        return -1;
    }

    // ------------------------------------------------------------------ uniforms
    /** glUniform{1..4}{f,i}[v]: 'values' are floats or ints (as float bits irrelevant: ints are passed separately). */
    public synchronized void uniform(int loc, int comps, float[] f, int[] i) {
        Program p = programs.get(currentProgram);
        if (p == null || !p.linked || loc < 0) return;
        int idx = loc >> 8, elem = loc & 0xFF;
        GlslLinker.Result r = p.link;
        if (idx >= r.uniforms.size()) {                                 // sampler: value = texture unit
            int s = idx - r.uniforms.size();
            if (s < p.samplerUnits.length) p.samplerUnits[s] = i != null ? i[0] : (int) f[0];
            return;
        }
        GlslLinker.Uniform u = r.uniforms.get(idx);
        int[] std = Std140.of(u.type());
        int stride = u.arraySize() > 0 ? std[2] : std[1];
        int n = (f != null ? f.length : i.length) / comps;
        boolean floatKind = u.type().startsWith("float") || u.type().startsWith("vec") || u.type().startsWith("mat");
        for (int e = 0; e < n; e++) {
            if (elem + e >= Math.max(1, u.arraySize())) break;
            int base = u.offset() + (elem + e) * stride;
            for (int c = 0; c < comps; c++) {
                if (base + c * 4 + 4 > p.ubo.capacity()) return;
                if (floatKind) p.ubo.putFloat(base + c * 4, f != null ? f[e * comps + c] : i[e * comps + c]);
                else p.ubo.putInt(base + c * 4, i != null ? i[e * comps + c] : f[e * comps + c] != 0 ? (int) f[e * comps + c] : 0);
            }
        }
    }

    public synchronized void uniformMatrix(int loc, int dim, boolean transpose, float[] v) {
        Program p = programs.get(currentProgram);
        if (p == null || !p.linked || loc < 0) return;
        int idx = loc >> 8, elem = loc & 0xFF;
        if (idx >= p.link.uniforms.size()) return;
        GlslLinker.Uniform u = p.link.uniforms.get(idx);
        int[] std = Std140.of(u.type());
        int stride = u.arraySize() > 0 ? std[2] : std[1];
        int n = v.length / (dim * dim);
        for (int e = 0; e < n; e++) {
            if (elem + e >= Math.max(1, u.arraySize())) break;
            int base = u.offset() + (elem + e) * stride;
            for (int col = 0; col < dim; col++) {
                for (int row = 0; row < dim; row++) {
                    float val = transpose ? v[e * dim * dim + row * dim + col] : v[e * dim * dim + col * dim + row];
                    int at = base + col * 16 + row * 4;
                    if (at + 4 <= p.ubo.capacity()) p.ubo.putFloat(at, val);
                }
            }
        }
    }

    // ------------------------------------------------------------------ buffers
    public synchronized void bindBuffer(int target, int id) {
        if (id != 0) buffers.computeIfAbsent(id, k -> new Buf());
        if (target == GlConst.ARRAY_BUFFER) boundArray = id;
        else if (target == GlConst.ELEMENT_ARRAY_BUFFER) vao().elementBuffer = id;
    }

    public synchronized void bufferData(int target, byte[] data, long size) {
        Buf b = target == GlConst.ARRAY_BUFFER ? buffers.get(boundArray) : buffers.get(vao().elementBuffer);
        if (b == null) return;
        b.data = data != null ? data : new byte[(int) Math.min(size, Integer.MAX_VALUE - 8)];
    }

    public synchronized void bufferSubData(int target, long offset, byte[] data) {
        Buf b = target == GlConst.ARRAY_BUFFER ? buffers.get(boundArray) : buffers.get(vao().elementBuffer);
        if (b == null || offset < 0 || offset + data.length > b.data.length) return;
        System.arraycopy(data, 0, b.data, (int) offset, data.length);
    }

    public synchronized void deleteBuffer(int id) {
        buffers.remove(id);
        if (boundArray == id) boundArray = 0;
    }

    // ------------------------------------------------------------------ vertex arrays
    private Vao vao() {
        return boundVao == 0 ? defaultVao : vaos.get(boundVao);
    }

    public synchronized int genVertexArray() {
        int id = nextVao++;
        vaos.put(id, new Vao());
        return id;
    }

    public synchronized void bindVertexArray(int id) {
        boundVao = vaos.containsKey(id) ? id : 0;
    }

    public synchronized void deleteVertexArray(int id) {
        vaos.remove(id);
        if (boundVao == id) boundVao = 0;
    }

    public synchronized void enableAttrib(int index, boolean on) {
        if (index >= 0 && index < 16) vao().ptr[index].enabled = on;
    }

    public synchronized void attribPointer(int index, int size, int type, boolean normalized, int stride, long offset,
                                           boolean integer, byte[] client) {
        if (index < 0 || index >= 16) return;
        Pointer p = vao().ptr[index];
        p.size = size; p.type = type; p.normalized = normalized; p.stride = stride; p.offset = offset;
        p.integer = integer; p.buffer = client == null ? boundArray : 0; p.client = client;
    }

    public synchronized void attribDivisor(int index, int divisor) {
        if (index >= 0 && index < 16) vao().ptr[index].divisor = divisor;
    }

    // ------------------------------------------------------------------ textures
    public synchronized void activeTexture(int unitEnum) {
        activeUnit = Math.max(0, Math.min(unitTexture.length - 1, unitEnum - GlConst.TEXTURE0));
    }

    public synchronized void bindTexture(int target, int id) {
        if (target == 0x0DE1 || target == 0x8513 || target == 0x806F) unitTexture[activeUnit] = id;   // 2D, cube, 3D
    }

    // ------------------------------------------------------------------ drawing
    public synchronized void drawArrays(int mode, int first, int count, int instances) {
        draw(mode, first, count, instances, 0, 0, null);
    }

    public synchronized void drawElements(int mode, int count, int type, long offset, int instances) {
        draw(mode, 0, count, instances, type, offset, null);
    }

    public synchronized void drawElementsClient(int mode, int count, int type, byte[] indices, int instances) {
        draw(mode, 0, count, instances, type, 0, indices);
    }

    private void draw(int mode, int first, int count, int instances, int indexType, long indexOffset, byte[] clientIndices) {
        try {
            DrawCall c = build(mode, first, count, instances, indexType, indexOffset, clientIndices);
            if (c != null && backend != null) backend.draw(c);
        } catch (Exception e) {
            lastError = String.valueOf(e);
        }
    }

    private DrawCall build(int mode, int first, int count, int instances, int indexType, long indexOffset, byte[] clientIndices) {
        Program p = programs.get(currentProgram);
        if (p == null || !p.linked || count <= 0) {
            lastError = "draw without a linked program";
            return null;
        }
        Vao vao = vao();
        List<DrawCall.VertexBuffer> bufs = new ArrayList<>();
        Map<String, Integer> bufIndex = new LinkedHashMap<>();
        List<DrawCall.VertexAttrib> attribs = new ArrayList<>();
        for (GlslLinker.Attrib a : p.link.attribs) {
            Pointer ptr = a.location() < 16 ? vao.ptr[a.location()] : null;
            if (ptr == null || !ptr.enabled) continue;                       // constant attribute: not supported
            int fmt = GlConst.vkFormat(ptr.type, ptr.size, ptr.normalized, ptr.integer);
            if (fmt < 0) {
                lastError = "vertex format not supported by Vulkan (type 0x" + Integer.toHexString(ptr.type) + ", size " + ptr.size + ")";
                return null;
            }
            int packed = ptr.size * GlConst.typeSize(ptr.type);
            int stride = ptr.stride == 0 ? packed : ptr.stride;
            byte[] data = ptr.client != null ? ptr.client : buffers.getOrDefault(ptr.buffer, new Buf()).data;
            // attributes of one interleaved buffer share one Vulkan binding
            String key = (ptr.client != null ? "c" + System.identityHashCode(ptr.client) : "b" + ptr.buffer) + "/" + stride + "/" + (ptr.divisor > 0);
            int binding = bufIndex.computeIfAbsent(key, k -> { bufs.add(new DrawCall.VertexBuffer(ptr.buffer, data, stride, ptr.divisor > 0)); return bufs.size() - 1; });
            int maxLoc = a.slots();
            for (int s = 0; s < maxLoc; s++) {
                attribs.add(new DrawCall.VertexAttrib(a.location() + s, binding, fmt,
                        (int) ptr.offset + s * packed, ptr.divisor, a.name()));
            }
        }
        // indices (and topology conversion for modes Vulkan lacks)
        int[] idx = null;
        int outType = indexType, outFirst = first, outCount = count, topo = GlConst.topology(mode);
        byte[] outIndices = null;
        if (indexType != 0) {
            byte[] src = clientIndices != null ? clientIndices : buffers.getOrDefault(vao.elementBuffer, new Buf()).data;
            int sz = GlConst.typeSize(indexType);
            int from = clientIndices != null ? 0 : (int) indexOffset;
            if (from + (long) count * sz > src.length) {
                lastError = "glDrawElements reads past the end of the index buffer";
                return null;
            }
            idx = new int[count];
            ByteBuffer bb = ByteBuffer.wrap(src).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < count; i++) {
                idx[i] = switch (sz) {
                    case 1 -> bb.get(from + i) & 0xFF;
                    case 2 -> bb.getShort(from + i * 2) & 0xFFFF;
                    default -> bb.getInt(from + i * 4);
                };
            }
            outFirst = 0;
        }
        if (topo < 0) {                                                       // LINE_LOOP, TRIANGLE_FAN, QUADS
            int[] base = idx;
            if (base == null) { base = new int[count]; for (int i = 0; i < count; i++) base[i] = first + i; }
            idx = convert(mode, base);
            topo = mode == 2 ? 2 : 3;
            indexType = GlConst.UNSIGNED_INT;
            outType = indexType;
            outFirst = 0;
            outCount = idx.length;
        }
        if (idx != null) {
            outCount = idx.length;
            if (outType == GlConst.UNSIGNED_INT) {
                outType = GlConst.UNSIGNED_INT;
                ByteBuffer ib = ByteBuffer.allocate(idx.length * 4).order(ByteOrder.LITTLE_ENDIAN);
                for (int v : idx) ib.putInt(v);
                outIndices = ib.array();
            } else {
                ByteBuffer ib = ByteBuffer.allocate(idx.length * GlConst.typeSize(outType)).order(ByteOrder.LITTLE_ENDIAN);
                for (int v : idx) { if (outType == GlConst.UNSIGNED_BYTE) ib.put((byte) v); else ib.putShort((short) v); }
                outIndices = ib.array();
            }
        }
        List<DrawCall.SamplerBinding> samplers = new ArrayList<>();
        for (int i = 0; i < p.link.samplers.size(); i++) {
            GlslLinker.Sampler s = p.link.samplers.get(i);
            int unit = p.samplerUnits[i];
            samplers.add(new DrawCall.SamplerBinding(s.name(), s.type(), s.binding(), unit, unit < unitTexture.length ? unitTexture[unit] : 0));
        }
        return new DrawCall(currentProgram, p.vertSpv, p.fragSpv, p.ubo.array().clone(), samplers, attribs, bufs,
                topo, mode, outFirst, outCount, Math.max(1, instances), outIndices == null ? 0 : outType, outIndices);
    }

    private static int[] convert(int mode, int[] b) {
        List<Integer> out = new ArrayList<>();
        switch (mode) {
            case 7 -> {                                                        // GL_QUADS
                for (int i = 0; i + 3 < b.length; i += 4) {
                    out.add(b[i]); out.add(b[i + 1]); out.add(b[i + 2]);
                    out.add(b[i]); out.add(b[i + 2]); out.add(b[i + 3]);
                }
            }
            case 6 -> {                                                        // GL_TRIANGLE_FAN
                for (int i = 1; i + 1 < b.length; i++) { out.add(b[0]); out.add(b[i]); out.add(b[i + 1]); }
            }
            default -> {                                                       // GL_LINE_LOOP -> LINE_STRIP
                for (int v : b) out.add(v);
                if (b.length > 0) out.add(b[0]);
            }
        }
        int[] r = new int[out.size()];
        for (int i = 0; i < r.length; i++) r[i] = out.get(i);
        return r;
    }

    static byte[] bytesOf(CharSequence cs) {
        return cs.toString().getBytes(StandardCharsets.UTF_8);
    }
}
