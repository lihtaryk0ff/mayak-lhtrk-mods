package lhtrk_sndct.placeholders;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ResourcePackIntegrityTest {

    private static Path findResourcePackRoot() {
        Path p = Path.of("").toAbsolutePath();
        for (int i = 0; i < 4 && p != null; i++) {
            Path candidate = p.resolve("resourcepack");
            if (Files.isDirectory(candidate) && Files.exists(candidate.resolve("pack.mcmeta"))) {
                return candidate;
            }
            p = p.getParent();
        }
        fail("Не знайдено директорію resourcepack/ з pack.mcmeta");
        return null;
    }

    @Test
    void allFontJsonTexturesExistAndSpritesheetsDivideEvenly() throws Exception {
        Path rp = findResourcePackRoot();
        Path[] fonts = {
                rp.resolve("assets/minecraft/font/default.json"),
                rp.resolve("assets/mayak/font/profile_ui.json")
        };

        for (Path fontFile : fonts) {
            assertTrue(Files.exists(fontFile), "Відсутній шрифт: " + fontFile);
            JsonObject root = JsonParser.parseString(Files.readString(fontFile, StandardCharsets.UTF_8)).getAsJsonObject();
            JsonArray providers = root.getAsJsonArray("providers");
            assertNotNull(providers, "Порожні providers у " + fontFile);

            for (JsonElement el : providers) {
                JsonObject prov = el.getAsJsonObject();
                if (!"bitmap".equals(prov.get("type").getAsString())) continue;

                String fileRef = prov.get("file").getAsString(); // e.g. "mayak:font/icons_hud.png"
                String[] parts = fileRef.split(":", 2);
                assertEquals(2, parts.length, "Некоректний file у font JSON: " + fileRef);

                Path pngPath = rp.resolve("assets").resolve(parts[0]).resolve("textures").resolve(parts[1]);
                assertTrue(Files.exists(pngPath), "Відсутня текстура " + fileRef + " -> " + pngPath);

                JsonArray chars = prov.getAsJsonArray("chars");
                assertNotNull(chars);
                assertFalse(chars.isEmpty());

                BufferedImage img = ImageIO.read(pngPath.toFile());
                assertNotNull(img, "Не вдалося прочитати PNG: " + pngPath);

                int rows = chars.size();
                int cols = chars.get(0).getAsString().codePointCount(0, chars.get(0).getAsString().length());
                assertEquals(0, img.getWidth() % cols,
                        "Ширина " + fileRef + " (" + img.getWidth() + "px) не ділиться на кількість колонок (" + cols + ")");
                assertEquals(0, img.getHeight() % rows,
                        "Висота " + fileRef + " (" + img.getHeight() + "px) не ділиться на кількість рядків (" + rows + ")");
            }
        }
    }
}
