package es.mrdino.flashlight.pack;

import com.google.gson.JsonParser;
import es.mrdino.flashlight.FlashlightPlugin;
import es.mrdino.flashlight.FlashlightSettings;
import io.papermc.paper.plugin.configuration.PluginMeta;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;
import org.bukkit.Server;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PackServiceNexoTest {
    public interface NexoApi extends Plugin { Generator getPackGenerator(); }
    public static class Generator {
        final CompletableFuture<Void> future=new CompletableFuture<>();
        public CompletableFuture<Void> getPackGenFuture() { return future; }
    }
    @TempDir Path directory;
    private FlashlightPlugin plugin;
    private NexoApi nexo;
    private Server server;
    private PluginManager plugins;
    private ConsoleCommandSender console;
    private YamlConfiguration config;
    private final ArrayDeque<Runnable> tasks=new ArrayDeque<>();

    @BeforeEach void setup() throws Exception {
        plugin=mock(FlashlightPlugin.class); nexo=mock(NexoApi.class);
        server=mock(Server.class); plugins=mock(PluginManager.class);
        console=mock(ConsoleCommandSender.class); BukkitScheduler scheduler=mock(BukkitScheduler.class);
        config=new YamlConfiguration(); config.set("resource-pack.url","https://example.com/flashlight.zip");
        when(plugin.getConfig()).thenReturn(config); when(plugin.getServer()).thenReturn(server);
        when(plugin.getDataFolder()).thenReturn(directory.resolve("Flashlight").toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger()); when(plugin.isEnabled()).thenReturn(true);
        when(plugin.settings()).thenAnswer(ignored->FlashlightSettings.load(config));
        byte[] bytes;
        try(var stream=getClass().getResourceAsStream("/pack/FlashLight-ResourcePack.zip")) { assertNotNull(stream); bytes=stream.readAllBytes(); }
        when(plugin.getResource("pack/FlashLight-ResourcePack.zip")).thenAnswer(ignored->new ByteArrayInputStream(bytes));
        when(server.getPluginManager()).thenReturn(plugins); when(server.getScheduler()).thenReturn(scheduler);
        when(server.getConsoleSender()).thenReturn(console); when(server.dispatchCommand(any(),anyString())).thenReturn(true);
        when(plugins.getPlugin("Nexo")).thenReturn(nexo); when(nexo.isEnabled()).thenReturn(true); when(nexo.getName()).thenReturn("Nexo");
        when(nexo.getDataFolder()).thenReturn(directory.resolve("Nexo").toFile());
        PluginMeta meta=mock(PluginMeta.class); when(meta.getVersion()).thenReturn("1.28.0"); when(nexo.getPluginMeta()).thenReturn(meta);
        when(scheduler.runTaskLater(eq(plugin),any(Runnable.class),anyLong())).thenAnswer(call->enqueue(call.getArgument(1)));
        when(scheduler.runTask(eq(plugin),any(Runnable.class))).thenAnswer(call->enqueue(call.getArgument(1)));
        when(scheduler.runTaskAsynchronously(eq(plugin),any(Runnable.class))).thenAnswer(call->enqueue(call.getArgument(1)));
    }
    private BukkitTask enqueue(Runnable action) { tasks.add(action); return mock(BukkitTask.class); }
    private void drain() {
        int count=0;
        while(!tasks.isEmpty()) { assertTrue(++count<50,"No rebuild loop"); tasks.remove().run(); }
    }
    private Path externalPack() { return directory.resolve("Nexo/pack/external_packs/"+NexoPackInstaller.PACK_NAME); }

    @Test void mergerImportsTheSelectedPackBeforeStartupAndOwnsDeliveryAheadOfNexo() throws Exception {
        Plugin merger = mock(Plugin.class);
        when(merger.isEnabled()).thenReturn(true);
        when(merger.getDataFolder()).thenReturn(directory.resolve("R-PACKMerger").toFile());
        when(plugins.getPlugin("R-PACKMerger")).thenReturn(merger);
        config.set("resource-pack.renderer", "COMPATIBLE");
        Path input = directory.resolve("R-PACKMerger/resourcepacks/FlashLight-Managed.zip");
        try (var packs = new PackService(plugin)) {
            assertEquals(-1, Files.mismatch(input, directory.resolve("Flashlight/FlashLight-ResourcePack-Compatible.zip")));
            assertFalse(packs.ownsNexoDelivery());
            assertTrue(tasks.isEmpty());
            Player player = mock(Player.class);
            packs.request(player, true);
            verifyNoInteractions(player);
            packs.request(player, false);
            verify(player).sendMessage(any(net.kyori.adventure.text.Component.class));
            verifyNoMoreInteractions(player);
            verify(server, never()).dispatchCommand(any(), anyString());
        }

        var originalTimestamp = java.nio.file.attribute.FileTime.fromMillis(1700000000000L);
        Files.setLastModifiedTime(input, originalTimestamp);
        try (var packs = new PackService(plugin)) {
            assertEquals(originalTimestamp, Files.getLastModifiedTime(input));
            assertFalse(packs.ownsNexoDelivery());
        }
        config.set("resource-pack.rpack.enabled", false);
        Path unrelated = Files.writeString(input.resolveSibling("unrelated.zip"), "other input");
        try (var packs = new PackService(plugin)) {
            assertTrue(packs.ownsNexoDelivery());
            assertFalse(Files.exists(input));
            assertTrue(Files.isRegularFile(unrelated));
        }
    }

    @Test void nexoOwnsDeliveryAndOnlyAChangedInputTriggersARebuild() throws Exception {
        try(var packs=new PackService(plugin)) {
            assertTrue(packs.ownsNexoDelivery());
            Player player=mock(Player.class);
            packs.request(player,true); verifyNoInteractions(player);
            drain(); assertTrue(Files.isRegularFile(externalPack()));
            verify(server,times(1)).dispatchCommand(console,"nexo reload pack");
            when(player.getName()).thenReturn("Explorer"); packs.request(player,false);
            verify(server).dispatchCommand(console,"nexo pack Explorer");
        }
        try(var packs=new PackService(plugin)) {
            drain(); verify(server,times(1)).dispatchCommand(console,"nexo reload pack");
            assertTrue(packs.ownsNexoDelivery());
        }
    }

    @Test void migratesTheLegacyTemplateEvenWithAnExplicitMultipackSetting() throws Exception {
        config.set("resource-pack.nexo.integration", "MULTIPACK");
        Path nexoDirectory = directory.resolve("Nexo");
        Path legacyPack = nexoDirectory.resolve("pack/template_packs/" + NexoPackInstaller.PACK_NAME);
        Files.createDirectories(legacyPack.getParent());
        try (var stream = getClass().getResourceAsStream("/pack/FlashLight-ResourcePack.zip")) {
            assertNotNull(stream);
            Files.copy(stream, legacyPack);
        }
        Path configuration = nexoDirectory.resolve("multipack.yml");
        Files.writeString(configuration, "templates:\n  flashlight:\n    path: FlashLight-ResourcePack.zip\n");

        try (var packs = new PackService(plugin)) {
            drain();
            assertTrue(Files.isRegularFile(externalPack()));
            assertFalse(Files.exists(legacyPack));
            assertFalse(YamlConfiguration.loadConfiguration(configuration.toFile()).contains("templates.flashlight"));
            verify(server).dispatchCommand(console, "nexo reload pack");
        }
    }

    @Test void replacesAnExistingExternalPackWithTheExactMinecraft26_3Metadata() throws Exception {
        String version = YamlConfiguration.loadConfiguration(
                Path.of("build/generated/compatibility/26.3.X/plugin.yml").toFile()).getString("version");
        assertNotNull(version);
        byte[] bundled = Files.readAllBytes(Path.of("build/distributions/FlashLight-ResourcePack-" + version + "-26.3.X.zip"));
        when(plugin.getResource("pack/FlashLight-ResourcePack.zip")).thenAnswer(ignored -> new ByteArrayInputStream(bundled));
        when(server.getMinecraftVersion()).thenReturn("26.3");

        var staleAssets = ShaderComposer.read(bundled);
        var staleMetadata = JsonParser.parseString(new String(staleAssets.get("pack.mcmeta"), StandardCharsets.UTF_8)).getAsJsonObject();
        staleMetadata.getAsJsonObject("pack").addProperty("max_format", 97);
        staleAssets.put("pack.mcmeta", staleMetadata.toString().getBytes(StandardCharsets.UTF_8));
        Files.createDirectories(externalPack().getParent());
        Files.write(externalPack(), ShaderComposer.write(staleAssets));

        try (var packs = new PackService(plugin)) {
            assertTrue(packs.ownsNexoDelivery());
            drain();
            var assets = ShaderComposer.read(Files.readAllBytes(externalPack()));
            var metadata = JsonParser.parseString(new String(assets.get("pack.mcmeta"), StandardCharsets.UTF_8)).getAsJsonObject();
            var format = JsonParser.parseString("[97,1]");
            assertEquals(format, metadata.getAsJsonObject("pack").get("min_format"));
            assertEquals(format, metadata.getAsJsonObject("pack").get("max_format"));
            verify(server).dispatchCommand(console, "nexo reload pack");
        }
    }

    @Test void waitsForTheStartupBuildBeforeInstallingOrRebuilding() throws Exception {
        Generator generator=new Generator(); when(nexo.getPackGenerator()).thenReturn(generator);
        try(var packs=new PackService(plugin)) {
            drain(); assertFalse(Files.exists(externalPack()));
            verify(server,never()).dispatchCommand(console,"nexo reload pack");
            generator.future.complete(null); drain();
            assertTrue(Files.exists(externalPack()));
            verify(server,times(1)).dispatchCommand(console,"nexo reload pack");
        }
    }

    @Test void closingWhileNexoIsGeneratingCancelsTheHandoff() throws Exception {
        Generator generator=new Generator(); when(nexo.getPackGenerator()).thenReturn(generator);
        var packs=new PackService(plugin); drain(); packs.close();
        generator.future.complete(null); drain();
        assertFalse(Files.exists(externalPack())); verify(server,never()).dispatchCommand(any(),anyString());
    }

    @Test void lateNexoActivationTakesOverDelivery() throws Exception {
        when(plugins.getPlugin("Nexo")).thenReturn(null);
        try(var packs=new PackService(plugin)) {
            assertFalse(packs.ownsNexoDelivery());
            PluginEnableEvent event=mock(PluginEnableEvent.class); when(event.getPlugin()).thenReturn(nexo);
            packs.providerEnabled(event); drain();
            assertTrue(packs.ownsNexoDelivery()); assertTrue(Files.exists(externalPack()));
            Player player=mock(Player.class); packs.request(player,true); verifyNoInteractions(player);
        }
    }

    @Test void withoutNexoOrWhenDisabledTheExistingStandaloneDeliveryStillWorks() throws Exception {
        for(boolean installed:new boolean[]{false,true}) {
            when(plugins.getPlugin("Nexo")).thenReturn(installed ? nexo : null);
            config.set("resource-pack.nexo.enabled",!installed);
            try(var packs=new PackService(plugin)) {
                assertFalse(packs.ownsNexoDelivery()); drain();
                Player player=mock(Player.class); when(player.getUniqueId()).thenReturn(UUID.randomUUID());
                packs.request(player,true);
                verify(player).addResourcePack(any(UUID.class),eq("https://example.com/flashlight.zip"),isNull(),anyString(),anyBoolean());
            }
        }
        assertFalse(Files.exists(directory.resolve("Nexo")));
    }

    @Test void autoRebuildCanBeDisabledWithoutDisablingInstallation() throws Exception {
        config.set("resource-pack.nexo.auto-rebuild",false);
        try(var packs=new PackService(plugin)) {
            drain(); assertTrue(packs.ownsNexoDelivery()); assertTrue(Files.exists(externalPack()));
            verify(server,never()).dispatchCommand(any(),anyString());
        }
    }

    @Test void clientRendererSelectionDoesNotReplaceTheSharedProviderPack() throws Exception {
        try(var packs=new PackService(plugin)) {
            drain();
            Player player=mock(Player.class);
            packs.renderer(player,true); packs.renderer(player,false);
            var failure=mock(org.bukkit.event.player.PlayerResourcePackStatusEvent.class);
            when(failure.getPlayer()).thenReturn(player);
            when(failure.getID()).thenReturn(UUID.fromString("b946fb5e-f484-37d6-8fd5-cfe7139c566d"));
            when(failure.getStatus()).thenReturn(org.bukkit.event.player.PlayerResourcePackStatusEvent.Status.FAILED_RELOAD);
            packs.failedReload(failure);
            assertTrue(tasks.isEmpty());
            verify(player,never()).addResourcePack(any(UUID.class),anyString(),any(),anyString(),anyBoolean());
            verify(player,never()).removeResourcePack(any(UUID.class));
        }
    }
}
