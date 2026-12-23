package es.mrdino.flashlight.pack;

import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Publishes a complete ZIP before R-PACK Merger scans its startup inputs. */
final class RPackMergerPack {
    static final String PLUGIN_NAME = "R-PACKMerger";
    private static final String INPUT = "resourcepacks/FlashLight-Managed.zip";

    private RPackMergerPack() { }

    static boolean install(Plugin merger, Path source) throws IOException {
        Path root = merger.getDataFolder().toPath();
        Path target = root.resolve(INPUT);
        if (Files.isRegularFile(target) && Files.mismatch(source, target) == -1) return false;
        Files.createDirectories(target.getParent());
        Path temporary = Files.createTempFile(root, ".flashlight-", ".tmp");
        try {
            Files.copy(source, temporary, StandardCopyOption.REPLACE_EXISTING);
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
        return true;
    }

    static void uninstall(Plugin merger) throws IOException {
        Path target = merger.getDataFolder().toPath().resolve(INPUT);
        if (Files.isRegularFile(target)) Files.deleteIfExists(target);
    }
}
