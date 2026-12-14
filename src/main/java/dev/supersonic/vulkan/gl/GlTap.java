package dev.supersonic.vulkan.gl;

import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;

/**
 * Listener twins of the GL calls that VulkanMod already emulates itself (see GlShimTransformer.VULKANMOD_COVERED).
 *
 * VulkanMod's own code keeps running unchanged; GlShimTransformer only adds
 *     if (GlBridge.active()) GlTap.<same name>(<same arguments>);
 * in front of it, so the GL emulation knows which buffer / texture is bound without owning the call.
 *
 * Name AND descriptor must match LWJGL's method (that is how the transformer finds the twin), and every
 * method must be void. A tap runs outside the safety net of GlShim, so it must never throw into the game.
 */
public final class GlTap {
    private GlTap() {}

    private static void quiet(Throwable t) {
        if (t instanceof VirtualMachineError e) throw e;   // never hide OutOfMemoryError, StackOverflowError ...
        // anything else: the emulation is only a listener, the game must not notice
    }

    // ------------------------------------------------------------------ buffers
    public static void glBindBuffer(int target, int buffer) {
        try {
            GlBridge.emu().bindBuffer(target, buffer);
        } catch (Throwable t) {
            quiet(t);
        }
    }

    public static void glBufferData(int target, ByteBuffer data, int usage) {
        try {
            if (data != null) GlBridge.emu().bufferData(target, GlBridge.bytes(data), data.remaining());
        } catch (Throwable t) {
            quiet(t);
        }
    }

    public static void glBufferData(int target, ShortBuffer data, int usage) {
        try {
            if (data != null) GlBridge.emu().bufferData(target, GlBridge.bytes(data), (long) data.remaining() * 2);
        } catch (Throwable t) {
            quiet(t);
        }
    }

    public static void glBufferData(int target, IntBuffer data, int usage) {
        try {
            if (data != null) GlBridge.emu().bufferData(target, GlBridge.bytes(data), (long) data.remaining() * 4);
        } catch (Throwable t) {
            quiet(t);
        }
    }

    public static void glBufferData(int target, FloatBuffer data, int usage) {
        try {
            if (data != null) GlBridge.emu().bufferData(target, GlBridge.bytes(data), (long) data.remaining() * 4);
        } catch (Throwable t) {
            quiet(t);
        }
    }

    public static void glBufferData(int target, DoubleBuffer data, int usage) {
        try {
            if (data != null) GlBridge.emu().bufferData(target, GlBridge.bytes(data), (long) data.remaining() * 8);
        } catch (Throwable t) {
            quiet(t);
        }
    }

    /** glBufferData(target, size, usage): storage without data. */
    public static void glBufferData(int target, long size, int usage) {
        try {
            GlBridge.emu().bufferData(target, null, size);
        } catch (Throwable t) {
            quiet(t);
        }
    }

    public static void glDeleteBuffers(int buffer) {
        try {
            GlBridge.emu().deleteBuffer(buffer);
        } catch (Throwable t) {
            quiet(t);
        }
    }

    public static void glDeleteBuffers(IntBuffer buffers) {
        try {
            if (buffers == null) return;
            IntBuffer d = buffers.duplicate();
            while (d.hasRemaining()) GlBridge.emu().deleteBuffer(d.get());
        } catch (Throwable t) {
            quiet(t);
        }
    }

    // ------------------------------------------------------------------ textures
    public static void glBindTexture(int target, int texture) {
        try {
            GlBridge.emu().bindTexture(target, texture);
        } catch (Throwable t) {
            quiet(t);
        }
    }
}
