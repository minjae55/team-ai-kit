package kit.core;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 키트가 무엇을 설치했는지 기록한다. 키트는 여기 적힌 것만 고치거나 지운다. */
@JsonIgnoreProperties(ignoreUnknown = true)
public final class LockFile {

    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    public String version;
    public String commit;
    public String installedAt;
    public String mode = "link";
    /** 고정한 버전 (kit pin / rollback). 있으면 자동 업데이트가 이 버전에 머문다 */
    public String pinned;
    /** 직전에 설치돼 있던 버전 (kit rollback 대상) */
    public String previous;
    /** 마지막으로 업데이트를 확인한 시각 (자동 업데이트가 너무 자주 돌지 않게) */
    public String lastCheck;
    /** 내 PC에서 꺼 둔 팀 스킬. 설치·sync 때 건너뛴다 (팀 레포와 다른 팀원에게는 영향 없음) */
    public List<String> disabled = new ArrayList<String>();
    /** 설치 때 --tools 로 일부러 뺀 도구. 나중에 sync 가 새로 찾은 도구에 자동 설치할 때 이 도구들은 건너뛴다 */
    public List<String> skipTools = new ArrayList<String>();
    /** 팀 저장소 주소 (두 번째 출처: 팀 스킬·팀 원칙). 없으면 키트 저장소 하나만 쓴다 */
    public String teamRepo;
    /** 받아 둔 팀 저장소 커밋 */
    public String teamCommit;
    /** 함께 연결한 다른 팀 저장소 주소 (한 사람이 여러 팀에 속할 때). 스킬·원칙은 모두 함께 설치된다 */
    public List<String> extraTeams = new ArrayList<String>();
    /** 다른 팀 저장소마다 받아 둔 커밋 (주소 → 짧은 커밋) */
    public Map<String, String> extraTeamCommits = new LinkedHashMap<String, String>();
    public Map<String, ToolState> tools = new LinkedHashMap<String, ToolState>();

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class ToolState {
        /** 키트가 만든 스킬 이름 (설치 위치는 도구의 스킬 폴더/이름) */
        public List<String> skills = new ArrayList<String>();
        /** 공통 지식을 연결한 지침 파일 */
        public String contextFile;
        /** 지침 파일을 키트가 새로 만들었으면 true (제거할 때 비어 있으면 파일도 지움) */
        public boolean contextFileCreated;
    }

    public static LockFile readOrNull(Path file) throws IOException {
        if (!Files.exists(file)) {
            return null;
        }
        return JSON.readValue(file.toFile(), LockFile.class);
    }

    public void write(Path file) throws IOException {
        Files.createDirectories(file.getParent());
        JSON.writeValue(file.toFile(), this);
    }

    public ToolState tool(String id) {
        ToolState s = tools.get(id);
        if (s == null) {
            s = new ToolState();
            tools.put(id, s);
        }
        return s;
    }
}
