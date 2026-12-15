package dev.supersonic.vulkan;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Shader pack settings (shaderpacks/&lt;pack&gt;.txt, lines KEY=value) applied to the pack's own "#define KEY value"
 * lines BEFORE translation, so the SPIR-V in the cache matches the settings the player chose.
 * Change a setting -> the GLSL text changes -> a new cache key -> the shader is translated again.
 *   KEY=true   enables  "//#define KEY"        KEY=false  disables "#define KEY"        KEY=7  sets "#define KEY 7"
 */
final class ShaderPackOptions {
    private static final Pattern DEFINE = Pattern.compile(
            "^([ \\t]*)(//[ \\t]*)?#define[ \\t]+([A-Za-z_]\\w*)([ \\t]+[^\\n/]*?)?([ \\t]*//[^\\n]*)?[ \\t]*$");

    private ShaderPackOptions() {}

    static Map<String, String> parse(String text) {
        Map<String, String> out = new HashMap<>();
        if (text == null) return out;
        for (String line : text.replace("\r\n", "\n").split("\n")) {
            line = line.strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            out.put(line.substring(0, eq).strip(), line.substring(eq + 1).strip());
        }
        return out;
    }

    static String apply(String src, Map<String, String> options) {
        if (src == null || options == null || options.isEmpty()) return src;
        String[] lines = src.split("\n", -1);
        StringBuilder sb = new StringBuilder(src.length() + 16);
        for (int i = 0; i < lines.length; i++) {
            Matcher m = DEFINE.matcher(lines[i]);
            String value = m.matches() ? options.get(m.group(3)) : null;
            if (value == null) {
                sb.append(lines[i]);
            } else {
                String indent = m.group(1), name = m.group(3);
                String oldValue = m.group(4) == null ? "" : m.group(4);
                String comment = m.group(5) == null ? "" : m.group(5);
                if (value.equalsIgnoreCase("false")) {
                    sb.append(indent).append("//#define ").append(name).append(oldValue).append(comment);
                } else if (value.equalsIgnoreCase("true")) {
                    sb.append(indent).append("#define ").append(name).append(oldValue).append(comment);
                } else {
                    sb.append(indent).append("#define ").append(name).append(' ').append(value).append(comment);
                }
            }
            if (i < lines.length - 1) sb.append('\n');
        }
        return sb.toString();
    }
}
