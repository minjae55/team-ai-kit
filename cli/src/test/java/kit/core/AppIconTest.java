package kit.core;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AppIconTest {

    @Test
    void pngHasSignatureAndSize() {
        byte[] png = AppIcon.png(32, 0.0, 0.18);
        assertEquals((byte) 0x89, png[0]);
        assertEquals("PNG", new String(png, 1, 3, java.nio.charset.StandardCharsets.US_ASCII));
        ByteBuffer b = ByteBuffer.wrap(png).order(ByteOrder.BIG_ENDIAN);
        assertEquals(32, b.getInt(16));
        assertEquals(32, b.getInt(20));
    }

    @Test
    void cubeFacesAndTileColorsSitWhereDrawn() {
        assertEquals(AppIcon.TOP, AppIcon.colorAt(0.5, 0.35, 0.2));
        assertEquals(AppIcon.LEFT, AppIcon.colorAt(0.35, 0.6, 0.2));
        assertEquals(AppIcon.RIGHT, AppIcon.colorAt(0.65, 0.6, 0.2));
        assertEquals(AppIcon.TILE, AppIcon.colorAt(0.1, 0.5, 0.2));
        assertEquals(0, AppIcon.colorAt(0.01, 0.01, 0.2), "둥근 모서리 밖은 투명");
    }

    @Test
    void icnsLengthMatchesHeader() throws Exception {
        byte[] icns = AppIcon.icns();
        assertEquals("icns", new String(icns, 0, 4, java.nio.charset.StandardCharsets.US_ASCII));
        assertEquals(icns.length, ByteBuffer.wrap(icns).getInt(4));
    }

    @Test
    void icoListsEveryImageInsideTheFile() throws Exception {
        byte[] ico = AppIcon.ico();
        ByteBuffer b = ByteBuffer.wrap(ico).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(1, b.getShort(2));
        int n = b.getShort(4);
        assertEquals(6, n);
        for (int i = 0; i < n; i++) {
            int size = b.getInt(6 + 16 * i + 8);
            int offset = b.getInt(6 + 16 * i + 12);
            assertTrue(offset + size <= ico.length);
            assertEquals((byte) 0x89, ico[offset], "PNG로 넣음");
        }
    }
}
