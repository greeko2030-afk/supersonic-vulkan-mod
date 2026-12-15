package dev.supersonic.vulkan;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Supersonic Vulkan (official Supersonic Client mod).
 *
 * The launcher starts the game with -Dsupersonic.renderer=vulkan only when Settings > Renderer = Vulkan.
 * With OpenGL this mod does nothing at all.
 *
 * Stage 1 (this file): while the game starts, every GLSL shader we can find (vanilla jar, resource packs,
 * shader packs of the Vulkan profile) is translated to SPIR-V into the separate cache folder.
 * The renderer itself is VulkanMod (installed next to this mod by the launcher).
 */
public final class SupersonicVulkan implements ClientModInitializer {
    public static final Logger LOG = LoggerFactory.getLogger("SupersonicVulkan");

    @Override
    public void onInitializeClient() {
        String mode = System.getProperty("supersonic.renderer", "opengl").toLowerCase(Locale.ROOT);
        if (!mode.equals("vulkan")) {
            LOG.info("Renderer: OpenGL - Supersonic Vulkan stays idle");
            return;
        }
        FabricLoader loader = FabricLoader.getInstance();
        if (!loader.isModLoaded("vulkanmod")) {
            LOG.error("Renderer is set to Vulkan but VulkanMod is not installed in this profile");
            return;
        }
        if (!Boolean.getBoolean("supersonic.prescan")) {
            LOG.info("Vulkan profile active: SPIR-V cache is filled while VulkanMod compiles shaders");
            return;                                      // pre-scan of all packs is opt-in: -Dsupersonic.prescan=true
        }
        String cacheDir = System.getProperty("supersonic.cache");
        Path root = cacheDir != null ? Path.of(cacheDir) : loader.getGameDir().resolve("supersonic-vulkan-cache");
        Thread t = new Thread(() -> run(root, loader), "supersonic-vulkan-translate");
        t.setDaemon(true);                               // never delays the game, never blocks exit
        t.start();
    }

    private static void run(Path root, FabricLoader loader) {
        long start = System.currentTimeMillis();
        try {
            VulkanCache cache = new VulkanCache(root);
            ShaderTranslator tr = new ShaderTranslator(cache);
            if (!tr.available()) return;

            List<String> report = new ArrayList<>();
            int sources = 0;

            // 1) vanilla shaders inside the Minecraft jar
            for (Path r : loader.getModContainer("minecraft").map(c -> c.getRootPaths()).orElse(List.of())) {
                sources += translatePack("minecraft", r, tr, report, Map.of());
            }
            // 2) resource packs + shader packs (folders and .zip) of the Vulkan profile
            for (String folder : new String[]{"resourcepacks", "shaderpacks"}) {
                Path dir = loader.getGameDir().resolve(folder);
                if (!Files.isDirectory(dir)) continue;
                try (Stream<Path> list = Files.list(dir)) {
                    for (Path p : (Iterable<Path>) list::iterator) {
                        if (Files.isDirectory(p)) {
                            sources += translatePack(folder + "/" + p.getFileName(), p, tr, report, packOptions(dir, p));
                        } else if (p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip")) {
                            try (FileSystem zip = FileSystems.newFileSystem(p)) {
                                sources += translatePack(folder + "/" + p.getFileName(), zip.getPath("/"), tr, report, packOptions(dir, p));
                            } catch (Exception e) {
                                report.add("cannot open " + p.getFileName() + ": " + e);
                            }
                        }
                    }
                }
            }
            report.add(0, String.format("packs=%d translated=%d cached=%d failed=%d time=%dms",
                    sources, cache.compiled.get(), cache.hits.get(), cache.failed.get(), System.currentTimeMillis() - start));
            Files.write(root.resolve("report.txt"), report, StandardCharsets.UTF_8);
            LOG.info("Shaders -> SPIR-V: {} (cache: {})", report.get(0), root);
        } catch (Throwable t) {
            LOG.warn("Shader translation stopped: {}", t.toString());   // optional layer: never breaks the game
        }
    }

    /** Reads all shader text files of one pack into memory, then translates every stage file. */
    /** shaderpacks/&lt;pack&gt;.txt (or &lt;pack&gt;.zip.txt): the player's settings for this pack; empty for other folders. */
    private static Map<String, String> packOptions(Path dir, Path pack) {
        if (!"shaderpacks".equals(String.valueOf(dir.getFileName()))) return Map.of();
        try {
            Path txt = dir.resolve(pack.getFileName() + ".txt");
            if (Files.isRegularFile(txt)) return ShaderPackOptions.parse(Files.readString(txt, StandardCharsets.UTF_8));
        } catch (IOException ignored) {
            // no readable option file: translate the pack with its default settings
        }
        return Map.of();
    }

    private static int translatePack(String label, Path root, ShaderTranslator tr, List<String> report,
                                     Map<String, String> options) throws IOException {
        Map<String, String> files = new HashMap<>();
        try (Stream<Path> walk = Files.walk(root, 12, FileVisitOption.FOLLOW_LINKS)) {
            for (Path p : (Iterable<Path>) walk::iterator) {
                String name = p.getFileName() == null ? "" : p.getFileName().toString().toLowerCase(Locale.ROOT);
                if (!(name.endsWith(".vsh") || name.endsWith(".fsh") || name.endsWith(".gsh") || name.endsWith(".csh")
                        || name.endsWith(".glsl") || name.endsWith(".vert") || name.endsWith(".frag"))) continue;
                try {
                    if (!Files.isRegularFile(p) || Files.size(p) > 1_000_000) continue;
                    String key = root.relativize(p).toString().replace('\\', '/');
                    String text = Files.readString(p, StandardCharsets.UTF_8);
                    files.put(key.startsWith("/") ? key.substring(1) : key, ShaderPackOptions.apply(text, options));
                } catch (IOException ignored) {
                    // unreadable / not UTF-8: skip this file only
                }
            }
        }
        int stages = 0;
        for (String key : new ArrayList<>(files.keySet())) {
            if (ShaderTranslator.Stage.of(key) == null || key.endsWith(".glsl")) continue;
            stages++;
            ShaderTranslator.Result r = tr.translateFile(files, key);
            if (r.error() != null && report.size() < 200) {
                String msg = r.error().strip();
                report.add("FAIL " + label + " :: " + key + " :: " + msg.substring(0, Math.min(200, msg.length())).replace('\n', ' '));
            }
        }
        return stages > 0 ? 1 : 0;
    }
}
