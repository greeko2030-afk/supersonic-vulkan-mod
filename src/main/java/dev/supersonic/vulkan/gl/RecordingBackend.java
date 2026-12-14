package dev.supersonic.vulkan.gl;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Default backend: draws nothing, but writes one line per distinct (program, topology, attribute layout) to a log.
 * That log is the exact list of OpenGL drawing a mod does, already translated to Vulkan terms.
 */
public final class RecordingBackend implements GlBackend {
    private final Path log;
    private final Set<String> seen = new HashSet<>();
    public final AtomicLong total = new AtomicLong();
    public volatile DrawCall last;

    public RecordingBackend(Path log) {
        this.log = log;
    }

    @Override
    public void draw(DrawCall c) {
        total.incrementAndGet();
        last = c;
        StringBuilder sb = new StringBuilder("program ").append(c.program()).append(" topology=").append(c.topology())
                .append(c.indexType() != 0 ? " indexed" : " arrays").append(" attribs=[");
        for (DrawCall.VertexAttrib a : c.attributes()) {
            sb.append(a.location()).append(':').append(a.name()).append("/fmt").append(a.vkFormat()).append("@b").append(a.binding()).append(' ');
        }
        sb.append("] samplers=").append(c.samplers().size()).append(" ubo=").append(c.uniformBlock().length).append("B");
        String line = sb.toString();
        if (log != null && seen.size() < 500 && seen.add(line)) {
            try {
                Files.createDirectories(log.getParent());
                Files.writeString(log, line + System.lineSeparator(), StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException ignored) {
                // log is optional
            }
        }
    }
}
