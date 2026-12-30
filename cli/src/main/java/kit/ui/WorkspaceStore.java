package kit.ui;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 워크스페이스 세션 저장: 공유할 수 있는 설정(<id>.config.json)과 이 PC의 실행 상태(<id>.state.json)를 따로 둔다.
 * 설정에는 토큰·로그를 넣지 않는다. 실행 상태에는 대화 세션 ID와 로그가 들어가므로 내보내지 않는다.
 */
final class WorkspaceStore {

    static final ObjectMapper JSON = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .enable(SerializationFeature.INDENT_OUTPUT);

    private final Path dir;

    WorkspaceStore(Path dir) {
        this.dir = dir;
    }

    Path dir() {
        return dir;
    }

    static boolean validId(String id) {
        return id != null && id.matches("ws-[0-9a-z-]{4,40}");
    }

    List<String> ids() {
        List<String> out = new ArrayList<String>();
        if (!Files.isDirectory(dir)) {
            return out;
        }
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "ws-*.config.json")) {
            for (Path p : ds) {
                String id = p.getFileName().toString().replace(".config.json", "");
                if (validId(id)) {
                    out.add(id);
                }
            }
        } catch (IOException ignored) {
            // 읽을 수 없으면 빈 목록
        }
        Collections.sort(out);
        return out;
    }

    WorkspaceRunner.Config loadConfig(String id) throws IOException {
        return JSON.readValue(dir.resolve(id + ".config.json").toFile(), WorkspaceRunner.Config.class);
    }

    WorkspaceRunner.State loadState(String id) {
        Path p = dir.resolve(id + ".state.json");
        try {
            return Files.isRegularFile(p) ? JSON.readValue(p.toFile(), WorkspaceRunner.State.class) : new WorkspaceRunner.State();
        } catch (IOException e) {
            return new WorkspaceRunner.State();   // 상태 파일이 깨져도 설정은 살린다
        }
    }

    void save(WorkspaceRunner.Config c, WorkspaceRunner.State s) throws IOException {
        Files.createDirectories(dir);
        write(dir.resolve(c.id + ".config.json"), JSON.writeValueAsBytes(c));
        write(dir.resolve(c.id + ".state.json"), JSON.writeValueAsBytes(s));
    }

    void delete(String id) throws IOException {
        Files.deleteIfExists(dir.resolve(id + ".config.json"));
        Files.deleteIfExists(dir.resolve(id + ".state.json"));
    }

    private static void write(Path target, byte[] bytes) throws IOException {
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.write(tmp, bytes);
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
