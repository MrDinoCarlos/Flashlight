package es.mrdino.flashlight;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Logger;
import org.bukkit.Server;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ServerCompatibilityTest {
    @ParameterizedTest
    @ValueSource(strings = {"26.4", "26.4.1", "26.3", "26.4.2", "26.5", "26.4-snapshot-1"})
    void newDistributionAcceptsOnlyItsValidatedVersions(String minecraft) throws Exception {
        var plugin = mock(Plugin.class);
        var server = mock(Server.class);
        when(plugin.getServer()).thenReturn(server);
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(server.getMinecraftVersion()).thenReturn(minecraft);
        try (var metadata = Files.newInputStream(Path.of("build/generated/compatibility/26.4.X/compatibility.properties"))) {
            when(plugin.getResource("compatibility.properties")).thenReturn(metadata);
            if (minecraft.equals("26.4") || minecraft.equals("26.4.1"))
                assertDoesNotThrow(() -> ServerCompatibility.check(plugin));
            else assertThrows(IllegalStateException.class, () -> ServerCompatibility.check(plugin));
        }
    }
}
