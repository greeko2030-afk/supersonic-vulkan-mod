package dev.supersonic.vulkan.gl;

/** Receives every translated draw call. The real Vulkan submission plugs in here (see GlBridge.setBackend). */
public interface GlBackend {
    void draw(DrawCall call) throws Exception;
}
