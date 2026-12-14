package dev.supersonic.vulkan.gl;

import dev.supersonic.vulkan.GlGlue;
import dev.supersonic.vulkan.SupersonicVulkan;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.Locale;

/**
 * Entry points with exactly the signatures of LWJGL's GL20/GL30/GL11/... methods.
 * GlShimTransformer rewrites the LWJGL methods that have a twin here so that, in the Vulkan profile, they call
 * the twin instead of OpenGL. (Name + descriptor must match LWJGL; the family GL20/GL30/... does not matter.)
 */
public final class GlBridge {
    private static final boolean ACTIVE = "vulkan".equals(System.getProperty("supersonic.renderer", "opengl").toLowerCase(Locale.ROOT));
    private static volatile GlEmulator emulator;

    private GlBridge() {}

    public static boolean active() {
        return ACTIVE;
    }

    /** Swap in another emulator / backend (the future Vulkan renderer, or a test). */
    public static void install(GlEmulator e) {
        emulator = e;
    }

    public static GlEmulator emu() {
        GlEmulator e = emulator;
        if (e == null) {
            synchronized (GlBridge.class) {
                if (emulator == null) {
                    emulator = new GlEmulator(GlGlue::compile, new RecordingBackend(GlGlue.cacheDir().resolve("gl_draws.log")));
                    SupersonicVulkan.LOG.info("OpenGL -> Vulkan translation active for direct GL calls (log: gl_draws.log)");
                }
                e = emulator;
            }
        }
        return e;
    }

    // ------------------------------------------------------------------ buffer helpers
    static byte[] bytes(ByteBuffer b) {
        ByteBuffer d = b.duplicate();
        byte[] r = new byte[d.remaining()];
        d.get(r);
        return r;
    }

    static byte[] bytes(ShortBuffer b) {
        ShortBuffer d = b.duplicate();
        ByteBuffer o = ByteBuffer.allocate(d.remaining() * 2).order(ByteOrder.LITTLE_ENDIAN);
        o.asShortBuffer().put(d);
        return o.array();
    }

    static byte[] bytes(IntBuffer b) {
        IntBuffer d = b.duplicate();
        ByteBuffer o = ByteBuffer.allocate(d.remaining() * 4).order(ByteOrder.LITTLE_ENDIAN);
        o.asIntBuffer().put(d);
        return o.array();
    }

    static byte[] bytes(FloatBuffer b) {
        FloatBuffer d = b.duplicate();
        ByteBuffer o = ByteBuffer.allocate(d.remaining() * 4).order(ByteOrder.LITTLE_ENDIAN);
        o.asFloatBuffer().put(d);
        return o.array();
    }

    static byte[] bytes(DoubleBuffer b) {
        DoubleBuffer d = b.duplicate();
        ByteBuffer o = ByteBuffer.allocate(d.remaining() * 8).order(ByteOrder.LITTLE_ENDIAN);
        o.asDoubleBuffer().put(d);
        return o.array();
    }

    private static float[] floats(FloatBuffer b) {
        FloatBuffer d = b.duplicate();
        float[] r = new float[d.remaining()];
        d.get(r);
        return r;
    }

    private static int[] ints(IntBuffer b) {
        IntBuffer d = b.duplicate();
        int[] r = new int[d.remaining()];
        d.get(r);
        return r;
    }

    // ------------------------------------------------------------------ GL20: shaders and programs
    public static int glCreateShader(int type) { return emu().createShader(type); }
    public static void glShaderSource(int shader, CharSequence string) { emu().shaderSource(shader, string.toString()); }
    public static void glShaderSource(int shader, CharSequence... strings) {
        StringBuilder sb = new StringBuilder();
        for (CharSequence s : strings) sb.append(s);
        emu().shaderSource(shader, sb.toString());
    }
    public static void glCompileShader(int shader) { emu().compileShader(shader); }
    public static int glGetShaderi(int shader, int pname) { return emu().getShaderi(shader, pname); }
    public static String glGetShaderInfoLog(int shader) { return emu().getShaderInfoLog(shader); }
    public static String glGetShaderInfoLog(int shader, int maxLength) { return trim(emu().getShaderInfoLog(shader), maxLength); }
    public static void glDeleteShader(int shader) { emu().deleteShader(shader); }
    public static int glCreateProgram() { return emu().createProgram(); }
    public static void glAttachShader(int program, int shader) { emu().attachShader(program, shader); }
    public static void glDetachShader(int program, int shader) { emu().detachShader(program, shader); }
    public static void glLinkProgram(int program) { emu().linkProgram(program); }
    public static void glValidateProgram(int program) { /* link status already says it */ }
    public static int glGetProgrami(int program, int pname) { return emu().getProgrami(program, pname); }
    public static String glGetProgramInfoLog(int program) { return emu().getProgramInfoLog(program); }
    public static String glGetProgramInfoLog(int program, int maxLength) { return trim(emu().getProgramInfoLog(program), maxLength); }
    public static void glUseProgram(int program) { emu().useProgram(program); }
    public static void glDeleteProgram(int program) { emu().deleteProgram(program); }
    public static int glGetUniformLocation(int program, CharSequence name) { return emu().getUniformLocation(program, name.toString()); }
    public static int glGetAttribLocation(int program, CharSequence name) { return emu().getAttribLocation(program, name.toString()); }
    public static void glBindAttribLocation(int program, int index, CharSequence name) { emu().bindAttribLocation(program, index, name.toString()); }

    private static String trim(String s, int max) { return max > 0 && s.length() > max ? s.substring(0, max) : s; }

    // ------------------------------------------------------------------ GL20: uniforms
    public static void glUniform1f(int l, float x) { emu().uniform(l, 1, new float[]{x}, null); }
    public static void glUniform2f(int l, float x, float y) { emu().uniform(l, 2, new float[]{x, y}, null); }
    public static void glUniform3f(int l, float x, float y, float z) { emu().uniform(l, 3, new float[]{x, y, z}, null); }
    public static void glUniform4f(int l, float x, float y, float z, float w) { emu().uniform(l, 4, new float[]{x, y, z, w}, null); }
    public static void glUniform1i(int l, int x) { emu().uniform(l, 1, null, new int[]{x}); }
    public static void glUniform2i(int l, int x, int y) { emu().uniform(l, 2, null, new int[]{x, y}); }
    public static void glUniform3i(int l, int x, int y, int z) { emu().uniform(l, 3, null, new int[]{x, y, z}); }
    public static void glUniform4i(int l, int x, int y, int z, int w) { emu().uniform(l, 4, null, new int[]{x, y, z, w}); }
    public static void glUniform1fv(int l, FloatBuffer v) { emu().uniform(l, 1, floats(v), null); }
    public static void glUniform2fv(int l, FloatBuffer v) { emu().uniform(l, 2, floats(v), null); }
    public static void glUniform3fv(int l, FloatBuffer v) { emu().uniform(l, 3, floats(v), null); }
    public static void glUniform4fv(int l, FloatBuffer v) { emu().uniform(l, 4, floats(v), null); }
    public static void glUniform1fv(int l, float[] v) { emu().uniform(l, 1, v, null); }
    public static void glUniform2fv(int l, float[] v) { emu().uniform(l, 2, v, null); }
    public static void glUniform3fv(int l, float[] v) { emu().uniform(l, 3, v, null); }
    public static void glUniform4fv(int l, float[] v) { emu().uniform(l, 4, v, null); }
    public static void glUniform1iv(int l, IntBuffer v) { emu().uniform(l, 1, null, ints(v)); }
    public static void glUniform2iv(int l, IntBuffer v) { emu().uniform(l, 2, null, ints(v)); }
    public static void glUniform3iv(int l, IntBuffer v) { emu().uniform(l, 3, null, ints(v)); }
    public static void glUniform4iv(int l, IntBuffer v) { emu().uniform(l, 4, null, ints(v)); }
    public static void glUniform1iv(int l, int[] v) { emu().uniform(l, 1, null, v); }
    public static void glUniform2iv(int l, int[] v) { emu().uniform(l, 2, null, v); }
    public static void glUniform3iv(int l, int[] v) { emu().uniform(l, 3, null, v); }
    public static void glUniform4iv(int l, int[] v) { emu().uniform(l, 4, null, v); }
    public static void glUniformMatrix2fv(int l, boolean t, FloatBuffer v) { emu().uniformMatrix(l, 2, t, floats(v)); }
    public static void glUniformMatrix3fv(int l, boolean t, FloatBuffer v) { emu().uniformMatrix(l, 3, t, floats(v)); }
    public static void glUniformMatrix4fv(int l, boolean t, FloatBuffer v) { emu().uniformMatrix(l, 4, t, floats(v)); }
    public static void glUniformMatrix2fv(int l, boolean t, float[] v) { emu().uniformMatrix(l, 2, t, v); }
    public static void glUniformMatrix3fv(int l, boolean t, float[] v) { emu().uniformMatrix(l, 3, t, v); }
    public static void glUniformMatrix4fv(int l, boolean t, float[] v) { emu().uniformMatrix(l, 4, t, v); }

    // ------------------------------------------------------------------ vertex arrays and attributes
    public static void glEnableVertexAttribArray(int i) { emu().enableAttrib(i, true); }
    public static void glDisableVertexAttribArray(int i) { emu().enableAttrib(i, false); }
    public static void glVertexAttribPointer(int index, int size, int type, boolean normalized, int stride, long pointer) {
        emu().attribPointer(index, size, type, normalized, stride, pointer, false, null);
    }
    public static void glVertexAttribPointer(int index, int size, int type, boolean normalized, int stride, ByteBuffer pointer) {
        emu().attribPointer(index, size, type, normalized, stride, 0, false, bytes(pointer));
    }
    public static void glVertexAttribIPointer(int index, int size, int type, int stride, long pointer) {
        emu().attribPointer(index, size, type, false, stride, pointer, true, null);
    }
    public static void glVertexAttribDivisor(int index, int divisor) { emu().attribDivisor(index, divisor); }
    public static int glGenVertexArrays() { return emu().genVertexArray(); }
    public static void glBindVertexArray(int id) { emu().bindVertexArray(id); }
    public static void glDeleteVertexArrays(int id) { emu().deleteVertexArray(id); }
    public static void glDeleteVertexArrays(IntBuffer ids) { for (int id : ints(ids)) emu().deleteVertexArray(id); }

    // ------------------------------------------------------------------ buffers (glBufferSubData is not emulated by VulkanMod)
    public static void glBufferSubData(int target, long offset, ByteBuffer d) { emu().bufferSubData(target, offset, bytes(d)); }
    public static void glBufferSubData(int target, long offset, ShortBuffer d) { emu().bufferSubData(target, offset, bytes(d)); }
    public static void glBufferSubData(int target, long offset, IntBuffer d) { emu().bufferSubData(target, offset, bytes(d)); }
    public static void glBufferSubData(int target, long offset, FloatBuffer d) { emu().bufferSubData(target, offset, bytes(d)); }

    // ------------------------------------------------------------------ textures
    public static void glActiveTexture(int unit) { emu().activeTexture(unit); }

    // ------------------------------------------------------------------ drawing
    public static void glDrawArrays(int mode, int first, int count) { emu().drawArrays(mode, first, count, 1); }
    public static void glDrawElements(int mode, int count, int type, long offset) { emu().drawElements(mode, count, type, offset, 1); }
    public static void glDrawElements(int mode, ByteBuffer indices) { emu().drawElementsClient(mode, indices.remaining(), GlConst.UNSIGNED_BYTE, bytes(indices), 1); }
    public static void glDrawElements(int mode, int type, ByteBuffer indices) { emu().drawElementsClient(mode, indices.remaining() / GlConst.typeSize(type), type, bytes(indices), 1); }
    public static void glDrawElements(int mode, ShortBuffer indices) { emu().drawElementsClient(mode, indices.remaining(), GlConst.UNSIGNED_SHORT, bytes(indices), 1); }
    public static void glDrawElements(int mode, IntBuffer indices) { emu().drawElementsClient(mode, indices.remaining(), GlConst.UNSIGNED_INT, bytes(indices), 1); }
    public static void glDrawArraysInstanced(int mode, int first, int count, int instances) { emu().drawArrays(mode, first, count, instances); }
    public static void glDrawElementsInstanced(int mode, int count, int type, long offset, int instances) { emu().drawElements(mode, count, type, offset, instances); }
}
