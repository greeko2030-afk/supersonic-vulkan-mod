package dev.supersonic.vulkan.gl;

import java.util.List;

/**
 * Everything a Vulkan backend needs for one OpenGL draw call, already translated:
 * SPIR-V for both stages, the std140 uniform block, textures per binding and the vertex layout as Vulkan formats.
 */
public record DrawCall(
        int program,
        byte[] vertexSpirv, byte[] fragmentSpirv,
        byte[] uniformBlock,                 // binding 0 (may be empty)
        List<SamplerBinding> samplers,       // bindings 1..n
        List<VertexAttrib> attributes,
        List<VertexBuffer> buffers,          // referenced by VertexAttrib.binding
        int topology,                        // VkPrimitiveTopology, or -1 = backend must convert 'glMode'
        int glMode,
        int first, int count, int instanceCount,
        int indexType,                       // 0 = non indexed, else GL_UNSIGNED_BYTE/SHORT/INT
        byte[] indices) {

    /** GLSL sampler: texture id bound on texture unit 'unit', Vulkan binding 'binding'. */
    public record SamplerBinding(String name, String glslType, int binding, int unit, int textureId) {}

    /** One vertex attribute: shader location, source buffer index, Vulkan format, byte offset inside a vertex. */
    public record VertexAttrib(int location, int binding, int vkFormat, int offset, int divisor, String name) {}

    /** Raw vertex data of one buffer and the stride between vertices (0 stride already resolved to tightly packed). */
    public record VertexBuffer(int glBuffer, byte[] data, int stride, boolean perInstance) {}
}
