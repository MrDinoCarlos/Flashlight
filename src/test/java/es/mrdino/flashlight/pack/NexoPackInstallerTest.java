package es.mrdino.flashlight.pack;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class NexoPackInstallerTest {
    @TempDir Path directory;

    private byte[] pack() throws IOException {
        try (var stream = getClass().getResourceAsStream("/pack/FlashLight-ResourcePack.zip")) {
            assertNotNull(stream);
            return stream.readAllBytes();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.21.X", "26.1.X", "26.2.X", "26.3.X", "26.4.X"})
    void installsTheExactZipInExternalPacksAndKeepsIdenticalInstallsIdempotent(String branch) throws Exception {
        String version = YamlConfiguration.loadConfiguration(
                Path.of("build/generated/compatibility", branch, "plugin.yml").toFile()).getString("version");
        byte[] bytes = Files.readAllBytes(Path.of("build/distributions/FlashLight-ResourcePack-" + version + "-" + branch + ".zip"));
        var result = NexoPackInstaller.install(directory, bytes);
        assertTrue(result.changed());
        assertEquals(directory.resolve("pack/external_packs/" + NexoPackInstaller.PACK_NAME), result.file());
        assertArrayEquals(bytes, Files.readAllBytes(result.file()));
        assertFalse(Files.exists(directory.resolve("pack/template_packs")));
        assertFalse(Files.exists(directory.resolve("multipack.yml")));
        var modified = Files.getLastModifiedTime(result.file());

        assertFalse(NexoPackInstaller.install(directory, bytes).changed());
        assertEquals(modified, Files.getLastModifiedTime(result.file()));
    }

    @Test void migratesOnlyFlashlightsTemplateAndRemovesOldImportBackups() throws Exception {
        byte[] bytes = pack();
        Path oldPack = directory.resolve("pack/template_packs/" + NexoPackInstaller.PACK_NAME);
        Path strobePack = oldPack.resolveSibling("StrobeLights-ResourcePack.zip");
        Path unrelatedExternal = directory.resolve("pack/external_packs/XmasLights-Models.zip");
        Path external = unrelatedExternal.resolveSibling(NexoPackInstaller.PACK_NAME);
        Path oldBackup = oldPack.resolveSibling(NexoPackInstaller.PACK_NAME + ".before-flashlight.bak");
        Path externalBackup = external.resolveSibling(NexoPackInstaller.PACK_NAME + ".before-flashlight.bak");
        Path unrelatedBackup = unrelatedExternal.resolveSibling("XmasLights-Models.zip.before-flashlight.bak");
        Files.createDirectories(oldPack.getParent());
        Files.createDirectories(unrelatedExternal.getParent());
        Files.write(oldPack, bytes);
        Files.write(oldBackup, bytes);
        Files.write(externalBackup, bytes);
        var previous = ShaderComposer.read(bytes);
        previous.put("previous.txt", new byte[]{1});
        Files.write(external, ShaderComposer.write(previous));
        Files.writeString(strobePack, "strobe pack");
        Files.writeString(unrelatedExternal, "xmas pack");
        Files.writeString(unrelatedBackup, "xmas backup");
        Path configuration = directory.resolve("multipack.yml");
        String original = """
                # My Nexo packs
                templates:
                  strobelights:
                    path: StrobeLights-ResourcePack.zip
                    required: false # Keep optional
                  flashlight:
                    path: FlashLight-ResourcePack.zip
                    required: true
                    default: true
                custom: keep
                """;
        Files.writeString(configuration, original);

        var result = NexoPackInstaller.install(directory, bytes);

        assertTrue(result.changed());
        assertArrayEquals(bytes, Files.readAllBytes(result.file()));
        assertFalse(Files.exists(oldPack));
        assertFalse(Files.exists(oldBackup));
        assertFalse(Files.exists(externalBackup));
        assertEquals("strobe pack", Files.readString(strobePack));
        assertEquals("xmas pack", Files.readString(unrelatedExternal));
        assertEquals("xmas backup", Files.readString(unrelatedBackup));
        var yaml = YamlConfiguration.loadConfiguration(configuration.toFile());
        assertFalse(yaml.contains("templates.flashlight"));
        assertEquals("StrobeLights-ResourcePack.zip", yaml.getString("templates.strobelights.path"));
        assertFalse(yaml.getBoolean("templates.strobelights.required"));
        assertEquals("keep", yaml.getString("custom"));
        String migrated = Files.readString(configuration);
        assertTrue(migrated.contains("My Nexo packs"));
        assertTrue(migrated.contains("Keep optional"));
        assertFalse(Files.exists(directory.resolve("multipack.yml.before-flashlight.bak")));

        assertFalse(NexoPackInstaller.install(directory, bytes).changed());
        assertEquals(migrated, Files.readString(configuration));
    }

    @Test void removingAStaleRegistrationCountsAsAChangeEvenIfTheExternalZipAlreadyExists() throws Exception {
        byte[] bytes = pack();
        var existing = NexoPackInstaller.install(directory, bytes);
        var modified = Files.getLastModifiedTime(existing.file());
        Path configuration = directory.resolve("multipack.yml");
        Files.writeString(configuration, "templates:\n  flashlight:\n    path: FlashLight-ResourcePack.zip\n");

        assertTrue(NexoPackInstaller.install(directory, bytes).changed());
        assertEquals(modified, Files.getLastModifiedTime(existing.file()));
        assertFalse(YamlConfiguration.loadConfiguration(configuration.toFile()).contains("templates.flashlight"));
        assertFalse(NexoPackInstaller.install(directory, bytes).changed());
    }

    @Test void invalidInputOrYamlNeverReplacesAWorkingPack() throws Exception {
        byte[] bytes = pack();
        var existing = NexoPackInstaller.install(directory, bytes);
        assertThrows(IOException.class, () -> NexoPackInstaller.install(directory, new byte[]{1, 2, 3}));
        assertArrayEquals(bytes, Files.readAllBytes(existing.file()));

        Path configuration = directory.resolve("multipack.yml");
        String malformed = "templates: [broken\n";
        Files.writeString(configuration, malformed);
        assertThrows(IOException.class, () -> NexoPackInstaller.install(directory, bytes));
        assertEquals(malformed, Files.readString(configuration));
        assertArrayEquals(bytes, Files.readAllBytes(existing.file()));
    }

    @Test void preservesAnAdministratorTemplateWithTheSameIdAndAnUnrelatedZipWithTheSameName() throws Exception {
        Path configuration = directory.resolve("multipack.yml");
        String administratorTemplate = "templates:\n  flashlight:\n    path: MyOwnPack.zip\n";
        Files.writeString(configuration, administratorTemplate);
        Path unrelated = directory.resolve("pack/template_packs/" + NexoPackInstaller.PACK_NAME);
        Files.createDirectories(unrelated.getParent());
        Files.writeString(unrelated, "unrelated");

        assertTrue(NexoPackInstaller.install(directory, pack()).changed());
        assertEquals(administratorTemplate, Files.readString(configuration));
        assertEquals("unrelated", Files.readString(unrelated));
        assertFalse(Files.exists(directory.resolve("multipack.yml.before-flashlight.bak")));
    }
}
