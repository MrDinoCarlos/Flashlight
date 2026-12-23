package es.mrdino.flashlight.pack;

import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Objects;
import java.util.zip.ZipInputStream;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/** Installs FlashLight as an external pack; Nexo owns hosting and delivery. */
final class NexoPackInstaller {
    static final String PACK_NAME = "FlashLight-ResourcePack.zip";
    private static final String LEGACY_TEMPLATE = "templates.flashlight";
    private static final String LEGACY_PACK = "pack/template_packs/" + PACK_NAME;
    private static final String EXTERNAL_PACK = "pack/external_packs/" + PACK_NAME;
    private static final String OLD_BACKUP_SUFFIX = ".before-flashlight.bak";

    record Result(Path file, boolean changed) { }

    static Result install(Path data, byte[] pack) throws IOException {
        validate(pack);
        Path root = data.toAbsolutePath().normalize();
        Path configuration = root.resolve("multipack.yml");
        String original = readConfiguration(configuration);
        byte[] migrated = withoutLegacyTemplate(original);
        Path target = root.resolve(EXTERNAL_PACK);
        byte[] previous = Files.isRegularFile(target) ? Files.readAllBytes(target) : null;
        boolean replaced = !Arrays.equals(pack, previous);
        if (replaced) atomicWrite(root, target, pack);

        if (migrated != null) {
            try {
                writeConfiguration(configuration, original, migrated);
            } catch (IOException failure) {
                // Keep the previous layout if the template registration could not be removed.
                try {
                    if (replaced && Arrays.equals(pack, Files.readAllBytes(target))) {
                        if (previous == null) Files.delete(target);
                        else atomicWrite(root, target, previous);
                    }
                } catch (IOException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                throw failure;
            }
        }
        boolean removedLegacyPack = removeOwnedPack(root.resolve(LEGACY_PACK));
        removeLegacyImportBackups(root);
        return new Result(target, replaced || migrated != null || removedLegacyPack);
    }

    static void uninstall(Path data) throws IOException {
        Path root = data.toAbsolutePath().normalize();
        Path configuration = root.resolve("multipack.yml");
        String original = readConfiguration(configuration);
        byte[] migrated = withoutLegacyTemplate(original);
        if (migrated != null) writeConfiguration(configuration, original, migrated);
        removeOwnedPack(root.resolve(EXTERNAL_PACK));
        removeOwnedPack(root.resolve(LEGACY_PACK));
        removeLegacyImportBackups(root);
    }

    private static String readConfiguration(Path file) throws IOException {
        return Files.exists(file) ? Files.readString(file) : null;
    }

    private static byte[] withoutLegacyTemplate(String original) throws IOException {
        if (original == null) return null;
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.options().parseComments(true);
        try {
            yaml.loadFromString(original);
        } catch (InvalidConfigurationException failure) {
            throw new IOException("Nexo multipack.yml is invalid; existing pack/config preserved", failure);
        }
        if (!PACK_NAME.equals(yaml.getString(LEGACY_TEMPLATE + ".path"))) return null;
        yaml.set(LEGACY_TEMPLATE, null);
        return yaml.saveToString().getBytes(StandardCharsets.UTF_8);
    }

    private static void writeConfiguration(Path file, String original, byte[] migrated) throws IOException {
        if (!Objects.equals(original, readConfiguration(file))) {
            throw new IOException("Nexo multipack.yml changed during migration; existing configuration preserved");
        }
        atomicWrite(file.getParent(), file, migrated);
    }

    private static boolean removeOwnedPack(Path pack) throws IOException {
        if (!Files.isRegularFile(pack)) return false;
        byte[] bytes = Files.readAllBytes(pack);
        try {
            validate(bytes);
        } catch (IOException unrelated) {
            return false;
        }
        return Files.deleteIfExists(pack);
    }

    private static void removeLegacyImportBackups(Path root) throws IOException {
        removeOwnedPack(root.resolve(EXTERNAL_PACK + OLD_BACKUP_SUFFIX));
        removeOwnedPack(root.resolve(LEGACY_PACK + OLD_BACKUP_SUFFIX));
    }

    private static void atomicWrite(Path root,Path target,byte[] bytes) throws IOException {
        Files.createDirectories(target.getParent());
        // Keep partial ZIPs outside Nexo's watched import folders as well.
        Path temporary=Files.createTempFile(root,".flashlight-",".tmp");
        try {
            Files.write(temporary,bytes);
            Files.move(temporary,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary); }
    }

    private static void validate(byte[] pack) throws IOException {
        var entries=new HashSet<String>(); long size=0;
        try(var zip=new ZipInputStream(new ByteArrayInputStream(pack))) {
            java.util.zip.ZipEntry entry;
            while((entry=zip.getNextEntry())!=null) {
                String name=entry.getName();
                if(name.startsWith("/") || name.contains("\\") || name.contains("../") || !entries.add(name))
                    throw new IOException("Invalid FlashLight ZIP entry: "+name);
                byte[] bytes=zip.readNBytes(8*1024*1024+1); size+=bytes.length;
                if(bytes.length>8*1024*1024 || size>128*1024*1024) throw new IOException("Invalid FlashLight ZIP size");
                if(name.equals("pack.mcmeta")) {
                    try {
                        var metadata=JsonParser.parseString(new String(bytes,StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonObject("pack");
                        int format=PackCompatibility.major(metadata.has("min_format") ? metadata.get("min_format") : metadata.get("pack_format"));
                        if(!java.util.Set.of(46,55,63,64,69,75,84,88,97,104).contains(format))
                            throw new IOException("Unsupported FlashLight resource pack format: " + format);
                    } catch(RuntimeException failure) { throw new IOException("Invalid FlashLight pack.mcmeta",failure); }
                }
                zip.closeEntry();
            }
        }
        for(String required:new String[]{"pack.mcmeta","assets/flashlight/items/flashlight_on.json",
                "assets/flashlight/shaders/include/beam_fragment.glsl","assets/minecraft/shaders/core/entity.vsh"})
            if(!entries.contains(required)) throw new IOException("FlashLight ZIP is missing "+required);
    }
}
