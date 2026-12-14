package dev.supersonic.vulkan.gl;

/** OpenGL enums used by the emulation + the GL vertex type -> VkFormat table. */
final class GlConst {
    static final int ARRAY_BUFFER = 0x8892, ELEMENT_ARRAY_BUFFER = 0x8893;
    static final int FRAGMENT_SHADER = 0x8B30, VERTEX_SHADER = 0x8B31;
    static final int DELETE_STATUS = 0x8B80, COMPILE_STATUS = 0x8B81, LINK_STATUS = 0x8B82, VALIDATE_STATUS = 0x8B83,
            INFO_LOG_LENGTH = 0x8B84, ATTACHED_SHADERS = 0x8B85, ACTIVE_UNIFORMS = 0x8B86, SHADER_SOURCE_LENGTH = 0x8B88,
            ACTIVE_ATTRIBUTES = 0x8B89, SHADER_TYPE = 0x8B4F;
    static final int BYTE = 0x1400, UNSIGNED_BYTE = 0x1401, SHORT = 0x1402, UNSIGNED_SHORT = 0x1403,
            INT = 0x1404, UNSIGNED_INT = 0x1405, FLOAT = 0x1406, DOUBLE = 0x140A, HALF_FLOAT = 0x140B;
    static final int TEXTURE0 = 0x84C0;

    // VkFormat values (Vulkan spec): index = components-1
    private static final int[] F_UNORM8 = {9, 16, 23, 37}, F_SNORM8 = {10, 17, 24, 38}, F_USCALED8 = {11, 18, 25, 39},
            F_SSCALED8 = {12, 19, 26, 40}, F_UINT8 = {13, 20, 27, 41}, F_SINT8 = {14, 21, 28, 42};
    private static final int[] F_UNORM16 = {70, 77, 84, 91}, F_SNORM16 = {71, 78, 85, 92}, F_USCALED16 = {72, 79, 86, 93},
            F_SSCALED16 = {73, 80, 87, 94}, F_UINT16 = {74, 81, 88, 95}, F_SINT16 = {75, 82, 89, 96}, F_SFLOAT16 = {76, 83, 90, 97};
    private static final int[] F_UINT32 = {98, 101, 104, 107}, F_SINT32 = {99, 102, 105, 108}, F_SFLOAT32 = {100, 103, 106, 109};

    private GlConst() {}

    static int typeSize(int glType) {
        return switch (glType) {
            case BYTE, UNSIGNED_BYTE -> 1;
            case SHORT, UNSIGNED_SHORT, HALF_FLOAT -> 2;
            case INT, UNSIGNED_INT, FLOAT -> 4;
            case DOUBLE -> 8;
            default -> throw new IllegalArgumentException("GL type 0x" + Integer.toHexString(glType));
        };
    }

    /**
     * glVertexAttribPointer semantics -> VkFormat. Float attributes read from integer data are converted by GL
     * (normalized -> UNORM/SNORM, otherwise plain value -> USCALED/SSCALED); glVertexAttribIPointer keeps integers.
     * @return VkFormat, or -1 when Vulkan has no matching vertex format (caller converts on the CPU)
     */
    static int vkFormat(int glType, int size, boolean normalized, boolean integer) {
        if (size < 1 || size > 4) return -1;
        int i = size - 1;
        return switch (glType) {
            case FLOAT -> integer ? -1 : F_SFLOAT32[i];
            case HALF_FLOAT -> integer ? -1 : F_SFLOAT16[i];
            case UNSIGNED_BYTE -> integer ? F_UINT8[i] : normalized ? F_UNORM8[i] : F_USCALED8[i];
            case BYTE -> integer ? F_SINT8[i] : normalized ? F_SNORM8[i] : F_SSCALED8[i];
            case UNSIGNED_SHORT -> integer ? F_UINT16[i] : normalized ? F_UNORM16[i] : F_USCALED16[i];
            case SHORT -> integer ? F_SINT16[i] : normalized ? F_SNORM16[i] : F_SSCALED16[i];
            case UNSIGNED_INT -> integer ? F_UINT32[i] : -1;
            case INT -> integer ? F_SINT32[i] : -1;
            default -> -1;
        };
    }

    /** GL primitive mode -> VkPrimitiveTopology (-1 = needs conversion: LINE_LOOP, TRIANGLE_FAN, QUADS). */
    static int topology(int mode) {
        return switch (mode) {
            case 0 -> 0;     // GL_POINTS         -> POINT_LIST
            case 1 -> 1;     // GL_LINES          -> LINE_LIST
            case 3 -> 2;     // GL_LINE_STRIP     -> LINE_STRIP
            case 4 -> 3;     // GL_TRIANGLES      -> TRIANGLE_LIST
            case 5 -> 4;     // GL_TRIANGLE_STRIP -> TRIANGLE_STRIP
            default -> -1;   // 2 LINE_LOOP, 6 TRIANGLE_FAN, 7 QUADS
        };
    }
}
