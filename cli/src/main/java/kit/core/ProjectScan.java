package kit.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 프로젝트 폴더를 훑어 AGENTS.md 초안에 넣을 값을 찾는다 (kit init).
 * 비밀값이 있을 수 있는 파일(.env, *local*, *secret*, .my.cnf)은 열지 않고, docker-compose에서도 비밀번호 줄은 읽지 않는다.
 */
public final class ProjectScan {

    public static final class Service {
        public String name;
        public String image = "";
        public String container = "";
        public final List<String> ports = new ArrayList<String>();   // "호스트:컨테이너"
        public String database = "";

        public String hostPort(String containerPort) {
            for (String p : ports) {
                String[] a = p.split(":");
                if (a.length >= 2 && a[a.length - 1].equals(containerPort)) {
                    return a[a.length - 2];
                }
            }
            return ports.isEmpty() ? "" : ports.get(0).split(":")[0];
        }

        public boolean is(String... words) {
            String s = (image + " " + name).toLowerCase(Locale.ROOT);
            for (String w : words) {
                if (s.contains(w)) {
                    return true;
                }
            }
            return false;
        }
    }

    public String name;
    public String framework = "";
    public String appPort = "";
    public final List<Service> services = new ArrayList<Service>();
    public final List<String> composeFiles = new ArrayList<String>();
    public boolean hasK6;
    public boolean hasLogs;
    public boolean hasEvidence;

    public static ProjectScan scan(Path dir) throws IOException {
        ProjectScan s = new ProjectScan();
        s.name = dir.toAbsolutePath().normalize().getFileName().toString();
        Path backend = Files.isDirectory(dir.resolve("backend")) ? dir.resolve("backend") : dir;
        String build = read(backend.resolve("build.gradle")) + read(backend.resolve("build.gradle.kts")) + read(backend.resolve("pom.xml"));
        if (build.contains("spring-boot")) {
            s.framework = "Spring Boot (" + (build.contains("<project") ? "Maven" : "Gradle") + ")";
        } else if (!build.isEmpty()) {
            s.framework = build.contains("<project") ? "Java (Maven)" : "Java (Gradle)";
        } else if (Files.exists(dir.resolve("package.json"))) {
            s.framework = "Node.js";
        }
        s.appPort = serverPort(backend.resolve("src/main/resources"));
        if (s.appPort.isEmpty() && s.framework.startsWith("Spring")) {
            s.appPort = "8080";
        }
        for (Path f : composeCandidates(dir)) {
            s.composeFiles.add(dir.relativize(f).toString());
            s.services.addAll(parseCompose(f));
        }
        s.hasK6 = Files.isDirectory(dir.resolve("k6"));
        s.hasLogs = Files.isDirectory(dir.resolve("logs"));
        s.hasEvidence = Files.isDirectory(dir.resolve("docs/evidence"));
        return s;
    }

    public Service find(String... words) {
        for (Service sv : services) {
            if (sv.is(words)) {
                return sv;
            }
        }
        return null;
    }

    private static List<Path> composeCandidates(Path dir) throws IOException {
        List<Path> out = new ArrayList<Path>();
        for (Path d : new Path[]{dir, dir.resolve("monitoring"), dir.resolve("docker")}) {
            if (!Files.isDirectory(d)) {
                continue;
            }
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(d, "*compose*.{yml,yaml}")) {
                for (Path p : ds) {
                    if (!secretLike(p)) {
                        out.add(p);
                    }
                }
            }
        }
        out.sort(null);
        return out;
    }

    static boolean secretLike(Path p) {
        String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
        return n.startsWith(".env") || n.contains("secret") || n.contains(".my.cnf") || n.contains("credential");
    }

    /** server.port 만 찾는다. application-local 같은 개인 설정 파일은 열지 않는다 */
    static String serverPort(Path resources) throws IOException {
        for (String n : new String[]{"application.yml", "application.yaml", "application.properties"}) {
            String text = read(resources.resolve(n));
            Matcher m = Pattern.compile("(?m)^\\s*(?:server\\.)?port\\s*[:=]\\s*\\$?\\{?[A-Z_]*:?(\\d{2,5})").matcher(text);
            if (text.contains("server") && m.find()) {
                return m.group(1);
            }
        }
        return "";
    }

    /** docker-compose를 줄 단위로 읽어 서비스 이름, 이미지, 컨테이너 이름, 포트, MYSQL_DATABASE/POSTGRES_DB만 뽑는다 */
    static List<Service> parseCompose(Path f) throws IOException {
        List<Service> out = new ArrayList<Service>();
        boolean inServices = false, inPorts = false;
        Service cur = null;
        Pattern port = Pattern.compile("\"?'?(\\d+(?::\\d+)+)");
        for (String raw : read(f).split("\n")) {
            String line = raw.replace("\t", "    ");
            if (line.trim().isEmpty() || line.trim().startsWith("#")) {
                continue;
            }
            int indent = line.length() - line.replaceAll("^\\s+", "").length();
            String t = line.trim();
            if (indent == 0) {
                inServices = t.startsWith("services:");
                cur = null;
                continue;
            }
            if (!inServices) {
                continue;
            }
            if (indent <= 2 && t.endsWith(":") && !t.startsWith("-")) {
                cur = new Service();
                cur.name = t.substring(0, t.length() - 1);
                out.add(cur);
                inPorts = false;
                continue;
            }
            if (cur == null) {
                continue;
            }
            if (t.toLowerCase(Locale.ROOT).contains("password")) {
                continue;   // 비밀번호 줄은 읽지 않는다
            }
            if (t.startsWith("image:")) {
                cur.image = t.substring(6).trim();
            } else if (t.startsWith("container_name:")) {
                cur.container = t.substring(15).trim().replace("\"", "");
            } else if (t.startsWith("ports:")) {
                Matcher m = port.matcher(t.substring(6));
                while (m.find()) {
                    cur.ports.add(m.group(1));
                }
                inPorts = t.substring(6).trim().isEmpty();
                continue;
            } else if (inPorts && t.startsWith("-")) {
                Matcher m = port.matcher(t);
                if (m.find()) {
                    cur.ports.add(m.group(1));
                }
                continue;
            } else if (t.matches("-?\\s*(MYSQL_DATABASE|POSTGRES_DB)\\s*[:=].*")) {
                cur.database = t.replaceAll("^-?\\s*(MYSQL_DATABASE|POSTGRES_DB)\\s*[:=]\\s*", "").replace("\"", "").trim();
            }
            inPorts = false;
        }
        return out;
    }

    private static String read(Path p) throws IOException {
        if (!Files.isRegularFile(p) || secretLike(p)) {
            return "";
        }
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }

    /** 팀 프로젝트 시작용 초안: 기본 초안 + 자동 리뷰, 담당 표, 실행, 팀 규칙, 커밋 (kit init --team) */
    public String teamDraft(Path dir) throws IOException {
        String base = draft();
        StringBuilder head = new StringBuilder();
        head.append("KIT_REVIEW=push   <!-- 팀원 모두 푸시할 때 자동 코드 리뷰 (끄려면 이 줄을 지움) -->\n\n");
        head.append("## 담당\n| 경로 | 내용 | 담당 |\n|---|---|---|\n");
        List<String> mods = modules(dir);
        String common = "";
        List<String> backendMods = new ArrayList<String>();
        for (String m : mods) {
            if (m.contains("src/main/java/")) {
                backendMods.add(m);
            }
        }
        if (backendMods.size() >= 2) {
            String first = backendMods.get(0);
            common = first.substring(0, first.substring(0, first.length() - 1).lastIndexOf('/') + 1);
            head.insert(head.indexOf("| 경로 |"), "기능 폴더: `" + common + "`\n\n");
        }
        if (mods.isEmpty()) {
            head.append("| (확인 필요: 기능 폴더) | | (이름) |\n");
        }
        for (String m : mods) {
            head.append("| `").append(!common.isEmpty() && m.startsWith(common) ? m.substring(common.length()) : m).append("` | (확인 필요) | (이름) |\n");
        }
        head.append("\nAI는 이 표로 \"누가 맡은 코드인지\" 안다. 남의 담당 코드를 크게 바꿀 때는 먼저 알린다\n\n");
        head.append("## 실행\n");
        Path backend = Files.isDirectory(dir.resolve("backend")) ? dir.resolve("backend") : dir;
        String pre = backend.equals(dir) ? "" : "cd backend && ";
        if (Files.exists(backend.resolve("gradlew"))) {
            head.append("- 백엔드: `").append(pre).append("./gradlew bootRun` · 테스트: `").append(pre).append("./gradlew test`\n");
        } else if (Files.exists(backend.resolve("mvnw"))) {
            head.append("- 백엔드: `").append(pre).append("./mvnw spring-boot:run` · 테스트: `").append(pre).append("./mvnw test`\n");
        } else {
            head.append("- 백엔드: (확인 필요) · 테스트: (확인 필요)\n");
        }
        for (String f : new String[]{"frontend", "web", "client"}) {
            String pkg = read(dir.resolve(f).resolve("package.json"));
            if (!pkg.isEmpty()) {
                head.append("- 프론트: `cd ").append(f).append(" && npm run ").append(pkg.contains("\"dev\"") ? "dev" : "start").append("`\n");
            }
        }
        head.append("- 바꾼 뒤에는 관련 테스트를 돌리고 결과(통과·실패 수)를 남긴다\n\n");

        String rules = "## 팀 규칙\n"
                + "- 분석할 때는 읽기만 한다. 재시작, 배포, 설정 변경, DB 쓰기·DDL은 사람이 승인한 뒤에만 한다\n"
                + "- 비밀값 파일(.env, 접속 정보 파일, *-local 설정)은 열지 않는다\n"
                + "- 컨트롤러는 DTO만 받고 돌려준다. 엔티티를 응답으로 내보내지 않는다\n"
                + "- 예외는 공통 예외(에러 코드)로 던지고 전역 예외 처리기에서 응답한다 (확인 필요: 클래스 이름)\n"
                + "- 외부 API 호출(결제·메일 등)을 @Transactional 안에서 하지 않는다\n"
                + "- 로그는 @Slf4j 로거만 쓴다. System.out 금지\n"
                + "<!-- 팀이 합의한 것만 남기고 3~5개로 줄인다. AI 교정에서 나온 규칙은 kit rule 이 여기에 한 줄씩 더한다(PR로 팀 검토) -->\n\n"
                + "## 커밋과 PR\n"
                + "- 한글 Conventional Commits (`feat:`, `fix:`, `refactor:`, `test:`, `docs:`), 본문은 불릿\n"
                + "- PR은 팀원 1명 이상 리뷰 후 병합. 자동 리뷰 지적은 PR 설명에 고쳤는지 적는다\n\n";
        String oldRules = "## 규칙\n- 분석할 때는 읽기만 한다. 재시작, 배포, 설정 변경, DB 쓰기·DDL은 사람이 승인한 뒤에만 한다\n- 비밀값 파일(.env, 접속 정보 파일, *-local 설정)은 열지 않는다\n\n";
        String out = base.contains(oldRules) ? base.replace(oldRules, rules) : base + "\n" + rules;
        int at = out.indexOf("## 구성");
        return at < 0 ? head + out : out.substring(0, at) + head + out.substring(at);
    }

    /** 기능 폴더: src/main/java 아래에서 처음으로 갈라지는(하위 폴더가 2개 이상인) 패키지의 하위 폴더 */
    static List<String> modules(Path dir) throws IOException {
        List<String> out = new ArrayList<String>();
        Path backend = Files.isDirectory(dir.resolve("backend")) ? dir.resolve("backend") : dir;
        Path p = backend.resolve("src/main/java");
        for (int depth = 0; depth < 8 && Files.isDirectory(p); depth++) {
            List<Path> subs = new ArrayList<Path>();
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(p)) {
                for (Path c : ds) {
                    if (Files.isDirectory(c)) {
                        subs.add(c);
                    }
                }
            }
            java.util.Collections.sort(subs);
            Path domain = null;
            for (Path c : subs) {
                if (c.getFileName().toString().equals("domain")) {
                    domain = c;
                }
            }
            if (domain != null && depth > 0) {
                p = domain;   // com.x.domain.order 처럼 domain 아래에 기능이 있는 구조
                continue;
            }
            if (subs.size() >= 2) {
                for (Path c : subs) {
                    out.add(dir.relativize(c).toString().replace('\\', '/') + "/");
                    if (out.size() >= 30) {
                        break;
                    }
                }
                break;
            }
            if (subs.isEmpty()) {
                break;
            }
            p = subs.get(0);
        }
        for (String f : new String[]{"frontend", "web", "client"}) {
            if (Files.isRegularFile(dir.resolve(f).resolve("package.json"))) {
                out.add(f + "/");
            }
        }
        return out;
    }

    /** AGENTS.md 초안 */
    public String draft() {
        Map<String, String> todo = new LinkedHashMap<String, String>();
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(name).append(" — AI 작업 지침\n\n");
        sb.append("> kit init 이 만든 초안이다. \"(확인 필요)\"를 채우고 틀린 값을 고친 뒤 이 줄을 지운다.\n\n");
        sb.append("## 구성\n");
        sb.append("| 대상 | 주소·이름 |\n|---|---|\n");
        if (!framework.isEmpty()) {
            sb.append("| 앱 | ").append(framework).append(", http://localhost:").append(appPort.isEmpty() ? "(확인 필요)" : appPort).append(" |\n");
        }
        Service db = find("mysql", "mariadb", "postgres");
        Service prom = find("prometheus");
        Service graf = find("grafana");
        Service redis = find("redis");
        if (db != null) {
            String kind = db.is("postgres") ? "PostgreSQL" : "MySQL";
            sb.append("| DB | ").append(kind).append(", 컨테이너 `").append(db.container.isEmpty() ? db.name : db.container)
                    .append("`, 포트 ").append(db.hostPort(db.is("postgres") ? "5432" : "3306"))
                    .append(db.database.isEmpty() ? "" : ", DB `" + db.database + "`").append(" |\n");
        }
        if (redis != null) {
            sb.append("| Redis | 컨테이너 `").append(redis.container.isEmpty() ? redis.name : redis.container).append("`, 포트 ").append(redis.hostPort("6379")).append(" |\n");
        }
        if (prom != null) {
            sb.append("| Prometheus | http://localhost:").append(prom.hostPort("9090")).append(" |\n");
        }
        if (graf != null) {
            sb.append("| Grafana | http://localhost:").append(graf.hostPort("3000")).append(" |\n");
        }
        if (hasLogs) {
            sb.append("| 로그 | `logs/` |\n");
        }
        if (!composeFiles.isEmpty()) {
            sb.append("\n실행 구성: ").append(String.join(", ", composeFiles)).append("\n");
        }
        sb.append("\n## 팀 스킬 설정\n");
        if (db != null && !db.is("postgres")) {
            sb.append("DB 조회(incident-analysis, query-analysis의 `db_query.sh`)는 이 값으로 실행한다:\n```bash\n");
            sb.append("export INCIDENT_DB_CONTAINER=").append(db.container.isEmpty() ? db.name : db.container).append("\n");
            if (!db.database.isEmpty()) {
                sb.append("export INCIDENT_DB_NAME=").append(db.database).append("\n");
            }
            sb.append("export INCIDENT_DB_CNF=(확인 필요: 읽기 전용 계정의 접속 정보 파일 경로)   # AI는 이 파일을 열지 않는다\n```\n");
        } else if (db != null) {
            todo.put("DB", "PostgreSQL은 db_query.sh가 아직 지원하지 않는다. DB 조회는 사람이 실행해 결과를 붙인다");
        }
        if (prom != null) {
            sb.append("지표 조회(`prom_query.py`): `PROM_URL=http://localhost:").append(prom.hostPort("9090")).append("`\n");
        }
        if (hasK6) {
            sb.append("부하 테스트 스크립트: `k6/`. 새 스크립트는 기존 관례를 따른다. 실행은 사람이 한다\n");
        }
        sb.append("성능 증거: `docs/evidence/<날짜>-<주제>/`").append(hasEvidence ? "" : " (폴더 없음, 처음 쓸 때 만든다)").append(", 보고서: `docs/perf/reports/`\n");
        sb.append("\n## 규칙\n");
        sb.append("- 분석할 때는 읽기만 한다. 재시작, 배포, 설정 변경, DB 쓰기·DDL은 사람이 승인한 뒤에만 한다\n");
        sb.append("- 비밀값 파일(.env, 접속 정보 파일, *-local 설정)은 열지 않는다\n");
        sb.append("\n## 알려진 사항 (확인 필요)\n");
        sb.append("- 주요 API와 자주 보는 지표 쿼리\n- 과거 장애·성능 문제와 원인\n- 테스트 계정·데이터 준비 방법\n");
        for (Map.Entry<String, String> e : todo.entrySet()) {
            sb.append("- ").append(e.getKey()).append(": ").append(e.getValue()).append("\n");
        }
        return sb.toString();
    }
}
