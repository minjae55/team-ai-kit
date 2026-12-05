package kit.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import kit.core.KitEnv;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 화면에 보일 내 이름과 사진 (~/.kit/profile.json). 이 PC에만 저장하고 어디에도 보내지 않는다.
 * 사진은 화면이 작게 줄인 data URL 로 받는다. 완전 삭제하면 ~/.kit 과 함께 지워진다.
 */
public final class Profile {

    static final int MAX_NAME = 40;
    static final int MAX_PHOTO = 400_000;   // 줄인 사진 data URL 글자 수 상한
    private static final ObjectMapper JSON = new ObjectMapper();

    public final String name;
    public final String photo;

    private Profile(String name, String photo) {
        this.name = name;
        this.photo = photo;
    }

    static Path file(KitEnv env) {
        return env.kitDir().resolve("profile.json");
    }

    /** 저장한 적이 없으면 null */
    public static Profile read(KitEnv env) {
        Path f = file(env);
        if (!Files.isRegularFile(f)) {
            return null;
        }
        try {
            JsonNode n = JSON.readTree(new String(Files.readAllBytes(f), StandardCharsets.UTF_8));
            return new Profile(n.path("name").asText(""), n.path("photo").asText(""));
        } catch (IOException e) {
            return null;
        }
    }

    /** 이름은 앞뒤 공백을 빼고 1~40자, 사진은 비우거나 PNG·JPEG·WebP data URL */
    public static Profile save(KitEnv env, String name, String photo) throws IOException {
        String n = name == null ? "" : name.trim().replaceAll("[\\p{Cntrl}]", "");
        if (n.isEmpty() || n.length() > MAX_NAME) {
            throw new IllegalArgumentException("이름은 1~" + MAX_NAME + "자로 적어 주세요");
        }
        String p = photo == null ? "" : photo.trim();
        if (!p.isEmpty() && (!p.matches("data:image/(png|jpeg|webp);base64,[A-Za-z0-9+/=]+") || p.length() > MAX_PHOTO)) {
            throw new IllegalArgumentException("사진은 PNG·JPEG·WebP 이미지만 쓸 수 있어요");
        }
        ObjectNode o = JSON.createObjectNode();
        o.put("name", n);
        o.put("photo", p);
        Files.createDirectories(env.kitDir());
        Files.write(file(env), JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(o));
        return new Profile(n, p);
    }
}
