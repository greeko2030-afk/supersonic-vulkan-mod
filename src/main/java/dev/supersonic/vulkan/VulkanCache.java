package dev.supersonic.vulkan;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Separate cache for everything the Vulkan profile translates.
 * Location: -Dsupersonic.cache=... (set by the launcher), never inside the main mods folder.
 *   <cache>/spirv/ab/ab12...ef.spv     compiled SPIR-V, named by the hash of the translated GLSL
 *   <cache>/report.txt                 what was translated / what failed
 */
final class VulkanCache {
    final Path root;
    final AtomicInteger hits = new AtomicInteger(), compiled = new AtomicInteger(), failed = new AtomicInteger();

    VulkanCache(Path root) throws IOException {
        this.root = root;
        Files.createDirectories(root.resolve("spirv"));
    }

    Path file(String key) {
        return root.resolve("spirv").resolve(key.substring(0, 2)).resolve(key + ".spv");
    }

    byte[] get(String key) {
        try {
            Path f = file(key);
            return Files.isRegularFile(f) ? Files.readAllBytes(f) : null;
        } catch (IOException e) {
            return null;
        }
    }

    void put(String key, byte[] spirv) {
        try {
            Path f = file(key);
            Files.createDirectories(f.getParent());
            Path tmp = f.resolveSibling(f.getFileName() + ".tmp" + Thread.currentThread().threadId());
            Files.write(tmp, spirv);
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);   // atomic enough: never a half-written .spv
        } catch (IOException ignored) {
            // cache is optional
        }
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
