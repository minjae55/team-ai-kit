package kit.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/**
 * '팀 AI 키트' 앱 아이콘(남색 타일 위 큐브). macOS 앱의 .icns, Windows 바로가기의 .ico, 화면 favicon(SVG)이 같은 그림이다.
 * 그림 파일을 저장소에 두지 않고 설치 때 그린다. AWT를 쓰면 macOS에서 뒤에서 도는 sync 중에도 Dock에 Java 아이콘이
 * 잠깐 뜨므로 도형을 직접 칠하고 PNG로 묶는다.
 */
public final class AppIcon {
    private AppIcon() {}

    static final int TILE = 0xFF4338CA;
    static final int TOP = 0xFFC7D2FE;
    static final int LEFT = 0xFFFFFFFF;
    static final int RIGHT = 0xFFA5B4FC;

    /** 0~1 좌표 (타일 기준). 큐브 세 면 */
    static final double[][] TOP_FACE = {{0.5, 0.2154}, {0.7615, 0.3615}, {0.5, 0.5077}, {0.2385, 0.3615}};
    static final double[][] LEFT_FACE = {{0.2385, 0.3615}, {0.5, 0.5077}, {0.5, 0.8}, {0.2385, 0.6538}};
    static final double[][] RIGHT_FACE = {{0.5, 0.5077}, {0.7615, 0.3615}, {0.7615, 0.6538}, {0.5, 0.8}};

    /** 화면 favicon. 같은 도형을 SVG로 */
    public static String svg() {
        return "<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 130 130'>"
                + "<rect width='130' height='130' rx='30' fill='#4338ca'/>"
                + "<polygon points='65,28 99,47 65,66 31,47' fill='#c7d2fe'/>"
                + "<polygon points='31,47 65,66 65,104 31,85' fill='#ffffff'/>"
                + "<polygon points='65,66 99,47 99,85 65,104' fill='#a5b4fc'/></svg>";
    }

    /**
     * size×size PNG. margin은 캔버스 가장자리에서 타일까지의 비율(macOS는 아이콘 격자에 맞춰 여백을 둔다),
     * radius는 타일 한 변에 대한 모서리 비율.
     */
    public static byte[] png(int size, double margin, double radius) {
        int[] px = new int[size * size];
        int ss = 4;   // 가장자리를 부드럽게: 한 칸을 4×4로 나눠 칠한 비율
        double tile = 1 - 2 * margin;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                double a = 0, r = 0, g = 0, b = 0;
                for (int sy = 0; sy < ss; sy++) {
                    for (int sx = 0; sx < ss; sx++) {
                        double u = ((x + (sx + 0.5) / ss) / size - margin) / tile;
                        double v = ((y + (sy + 0.5) / ss) / size - margin) / tile;
                        int c = colorAt(u, v, radius);
                        int ca = c >>> 24;
                        if (ca == 0) {
                            continue;
                        }
                        a += 1;
                        r += (c >> 16) & 0xFF;
                        g += (c >> 8) & 0xFF;
                        b += c & 0xFF;
                    }
                }
                if (a > 0) {
                    int alpha = (int) Math.round(255 * a / (ss * ss));
                    px[y * size + x] = (alpha << 24) | ((int) Math.round(r / a) << 16) | ((int) Math.round(g / a) << 8) | (int) Math.round(b / a);
                }
            }
        }
        return encodePng(size, px);
    }

    static int colorAt(double u, double v, double radius) {
        if (!inRoundRect(u, v, radius)) {
            return 0;
        }
        if (inConvex(u, v, TOP_FACE)) {
            return TOP;
        }
        if (inConvex(u, v, LEFT_FACE)) {
            return LEFT;
        }
        if (inConvex(u, v, RIGHT_FACE)) {
            return RIGHT;
        }
        return TILE;
    }

    static boolean inRoundRect(double u, double v, double rad) {
        if (u < 0 || v < 0 || u > 1 || v > 1) {
            return false;
        }
        double cx = Math.min(Math.max(u, rad), 1 - rad);
        double cy = Math.min(Math.max(v, rad), 1 - rad);
        double dx = u - cx, dy = v - cy;
        return dx * dx + dy * dy <= rad * rad;
    }

    static boolean inConvex(double u, double v, double[][] poly) {
        boolean pos = false, neg = false;
        for (int i = 0; i < poly.length; i++) {
            double[] p = poly[i], q = poly[(i + 1) % poly.length];
            double cross = (q[0] - p[0]) * (v - p[1]) - (q[1] - p[1]) * (u - p[0]);
            pos |= cross > 1e-12;
            neg |= cross < -1e-12;
        }
        return !(pos && neg);
    }

    /** macOS .icns: 크기별 PNG를 넣는 형식 (10.8 이상) */
    public static byte[] icns() throws IOException {
        String[] types = {"icp4", "icp5", "icp6", "ic07", "ic08", "ic09", "ic10", "ic11", "ic12", "ic13", "ic14"};
        int[] sizes = {16, 32, 64, 128, 256, 512, 1024, 32, 64, 256, 512};
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        for (int i = 0; i < types.length; i++) {
            // 작은 크기는 여백을 줄여 그림을 크게 (16·32px에서 큐브가 뭉개지지 않게)
            byte[] png = png(sizes[i], sizes[i] <= 32 ? 0.04 : 0.098, 0.225);
            body.write(types[i].getBytes("US-ASCII"));
            writeIntBE(body, png.length + 8);
            body.write(png);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write("icns".getBytes("US-ASCII"));
        writeIntBE(out, body.size() + 8);
        body.writeTo(out);
        return out.toByteArray();
    }

    /** Windows .ico: 크기별 PNG를 넣는 형식 (Vista 이상). Windows 아이콘은 여백 없이 모서리만 살짝 둥글게 */
    public static byte[] ico() throws IOException {
        int[] sizes = {16, 24, 32, 48, 64, 256};
        byte[][] pngs = new byte[sizes.length][];
        for (int i = 0; i < sizes.length; i++) {
            pngs[i] = png(sizes[i], 0.0, 0.18);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeShortLE(out, 0);
        writeShortLE(out, 1);
        writeShortLE(out, sizes.length);
        int offset = 6 + 16 * sizes.length;
        for (int i = 0; i < sizes.length; i++) {
            out.write(sizes[i] >= 256 ? 0 : sizes[i]);
            out.write(sizes[i] >= 256 ? 0 : sizes[i]);
            out.write(0);
            out.write(0);
            writeShortLE(out, 1);
            writeShortLE(out, 32);
            writeIntLE(out, pngs[i].length);
            writeIntLE(out, offset);
            offset += pngs[i].length;
        }
        for (byte[] p : pngs) {
            out.write(p);
        }
        return out.toByteArray();
    }

    /** 내용이 다를 때만 쓴다. 바뀌었으면 true */
    public static boolean writeIfChanged(Path file, byte[] data) throws IOException {
        if (Files.exists(file) && Arrays.equals(Files.readAllBytes(file), data)) {
            return false;
        }
        Files.createDirectories(file.getParent());
        Files.write(file, data);
        return true;
    }

    static byte[] encodePng(int size, int[] argb) {
        try {
            byte[] raw = new byte[size * (size * 4 + 1)];
            int k = 0;
            for (int y = 0; y < size; y++) {
                raw[k++] = 0;
                for (int x = 0; x < size; x++) {
                    int c = argb[y * size + x];
                    raw[k++] = (byte) (c >> 16);
                    raw[k++] = (byte) (c >> 8);
                    raw[k++] = (byte) c;
                    raw[k++] = (byte) (c >>> 24);
                }
            }
            Deflater d = new Deflater(Deflater.BEST_COMPRESSION);
            d.setInput(raw);
            d.finish();
            ByteArrayOutputStream z = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            while (!d.finished()) {
                z.write(buf, 0, d.deflate(buf));
            }
            d.end();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'});
            ByteArrayOutputStream ihdr = new ByteArrayOutputStream();
            writeIntBE(ihdr, size);
            writeIntBE(ihdr, size);
            ihdr.write(new byte[]{8, 6, 0, 0, 0});
            chunk(out, "IHDR", ihdr.toByteArray());
            chunk(out, "IDAT", z.toByteArray());
            chunk(out, "IEND", new byte[0]);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);   // 메모리에만 쓰므로 나지 않는다
        }
    }

    private static void chunk(ByteArrayOutputStream out, String type, byte[] data) throws IOException {
        byte[] t = type.getBytes("US-ASCII");
        writeIntBE(out, data.length);
        out.write(t);
        out.write(data);
        CRC32 crc = new CRC32();
        crc.update(t);
        crc.update(data);
        writeIntBE(out, (int) crc.getValue());
    }

    private static void writeIntBE(ByteArrayOutputStream o, int v) {
        o.write(v >>> 24);
        o.write(v >>> 16);
        o.write(v >>> 8);
        o.write(v);
    }

    private static void writeIntLE(ByteArrayOutputStream o, int v) {
        o.write(v);
        o.write(v >>> 8);
        o.write(v >>> 16);
        o.write(v >>> 24);
    }

    private static void writeShortLE(ByteArrayOutputStream o, int v) {
        o.write(v);
        o.write(v >>> 8);
    }
}
