package dev.supersonic.vulkan.gl;

/** std140 layout of GLSL types (what a Vulkan uniform block needs). */
final class Std140 {
    private Std140() {}

    /** {baseAlignment, sizeOfOneElement, arrayStride} for a GLSL type name, or null when unsupported. */
    static int[] of(String type) {
        return switch (type) {
            case "float", "int", "uint", "bool" -> new int[]{4, 4, 16};
            case "vec2", "ivec2", "uvec2", "bvec2" -> new int[]{8, 8, 16};
            case "vec3", "ivec3", "uvec3", "bvec3" -> new int[]{16, 12, 16};
            case "vec4", "ivec4", "uvec4", "bvec4" -> new int[]{16, 16, 16};
            case "mat2" -> new int[]{16, 32, 32};
            case "mat3" -> new int[]{16, 48, 48};
            case "mat4" -> new int[]{16, 64, 64};
            default -> null;
        };
    }

    static int align(int offset, int alignment) {
        return (offset + alignment - 1) / alignment * alignment;
    }
}
