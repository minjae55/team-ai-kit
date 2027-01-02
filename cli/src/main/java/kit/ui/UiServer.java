package kit.ui;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import kit.Main;
import kit.core.AlertWatch;
import kit.core.Git;
import kit.core.KitEnv;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * 내 PC에서만 열리는 kit 화면 서버.
 * - 127.0.0.1 에만 열고, 실행할 때마다 새로 만드는 일회용 열쇠(token)가 있어야 응답한다
 * - Host 헤더가 127.0.0.1/localhost 가 아니면 거부한다 (다른 웹사이트가 이 화면을 조작하지 못하게)
 * - 버튼은 kit 명령(sync, install, skill)을 그대로 실행한다
 */
public final class UiServer {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final KitEnv env;
    private final String token;
    private HttpServer server;
    private volatile WorkspaceRunner workspace;
    public UiServer(KitEnv env) {
        this(env, null);
    }

    /** token: 다시 켤 때 같은 열쇠를 써서 열려 있던 탭이 그대로 이어지게 한다 (없으면 새로 만든다) */
    public UiServer(KitEnv env, String token) {
        this.env = env;
        if (token != null && token.matches("[0-9a-f]{36}")) {
            this.token = token;
            return;
        }
        this.token = newToken();
    }

    /** 일회용 열쇠 (16진수 36자) */
    public static String newToken() {
        byte[] b = new byte[18];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) {
            sb.append(String.format("%02x", x));
        }
        return sb.toString();
    }

    public String token() { return token; }

    public int start(int port) throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
        server.createContext("/", this::handle);
        server.setExecutor(Executors.newFixedThreadPool(4));   // 폴더 고르기 창처럼 기다리는 요청이 있어도 화면이 멈추지 않게
        server.start();
        warmSessions();
        startSlowWatch();
        return server.getAddress().getPort();
    }

    /** 접속 정보 파일(~/.kit/db) → AGENTS.md 의 INCIDENT_DB_* 줄 → 접속 시험 → 되면 감시 켜기 */
    private Map<String, Object> watchSetup(Path dir, Map<String, String> form, Map<String, Object> res) {
        String user = form.get("user");
        if (user == null || user.trim().isEmpty()) {
            res.put("code", 1);
            res.put("reason", "input");
            res.put("output", "계정을 적어 주세요");
            return res;
        }
        try {
            Path cnf = WatchSetup.cnfPath(env, dir);
            WatchSetup.writeCnf(cnf, user, form.get("password"));
            Map<String, String> kv = new LinkedHashMap<String, String>();
            kv.put("INCIDENT_DB_TYPE", form.get("db"));
            kv.put("INCIDENT_DB_CNF", WatchSetup.shownPath(cnf));   // AGENTS.md 는 팀이 같이 쓰니 내 홈 경로 대신 ~/ 로 적는다
            kv.put("INCIDENT_DB_CONTAINER", form.get("container"));
            kv.put("INCIDENT_DB_NAME", form.get("name"));
            kv.put("INCIDENT_DB_HOST", form.get("host"));
            kv.put("INCIDENT_DB_PORT", form.get("port"));
            Path f = ProjectRoles.file(dir);
            String before = Files.isRegularFile(f) ? new String(Files.readAllBytes(f), StandardCharsets.UTF_8) : "";
            Files.write(f, WatchSetup.withSettings(before, kv).getBytes(StandardCharsets.UTF_8));
            Map<String, Object> t = WatchSetup.test(env, dir);
            res.putAll(t);
            res.put("file", f.getFileName().toString());
            if (Boolean.TRUE.equals(t.get("ok"))) {
                Files.deleteIfExists(env.kitDir().resolve("watch-off"));
                Map<String, Object> w = run(new ArrayList<String>(java.util.Arrays.asList("watch", "--auto", "--project", dir.toString())));
                res.put("code", w.get("code"));
            } else {
                res.put("code", 1);
            }
        } catch (IOException | InterruptedException | RuntimeException e) {
            res.put("code", 1);
            res.put("reason", "other");
            res.put("output", "설정하지 못했어요: " + e.getMessage());
        }
        return res;
    }

    /** 설정이 다 된 프로젝트의 느린 쿼리 감시를 뒤에서 켠다 (AI 세션 시작 훅과 같은 kit watch --auto, 이미 켜져 있거나 꺼 둔 사람은 그대로) */
    private void startSlowWatch() {
        Thread t = new Thread(() -> {
            try {
                if (Files.exists(env.kitDir().resolve("watch-off"))) {
                    return;
                }
                for (Map<String, Object> s : SlowWatch.list(env, new Projects(env).list(new UiData(env).sessions(), 30))) {
                    if (((List<?>) s.get("missing")).isEmpty() && !Boolean.TRUE.equals(s.get("running"))) {
                        run(new ArrayList<String>(java.util.Arrays.asList("watch", "--auto", "--project", s.get("dir").toString())));
                    }
                }
            } catch (Exception ignored) {
                // 감시를 못 켜도 화면은 그대로 쓴다
            }
        }, "slow-watch");
        t.setDaemon(true);
        t.start();
    }

    /** 브라우저가 화면을 받는 동안 대화 기록을 미리 읽는다. 첫 상태 요청은 이 읽기가 끝나기를 기다렸다가 결과를 같이 쓴다 */
    private void warmSessions() {
        Thread t = new Thread(() -> {
            try {
                new UiData(env).sessions();
            } catch (IOException | RuntimeException ignored) {
                // 첫 화면 요청이 다시 읽는다
            }
        }, "kit-ui-warm");
        t.setDaemon(true);
        t.start();
    }

    public void stop() {
        if (server != null) {
            server.stop(0);
        }
        DevPreview.stopAll();
    }


    private void handle(HttpExchange ex) throws IOException {
        try {
            String host = ex.getRequestHeaders().getFirst("Host");
            if (host == null || !(host.startsWith("127.0.0.1:") || host.startsWith("localhost:"))) {
                send(ex, 403, "text/plain", "forbidden");
                return;
            }
            String path = ex.getRequestURI().getPath();
            Map<String, String> query = parse(ex.getRequestURI().getRawQuery());
            if ("/".equals(path)) {
                if (!token.equals(query.get("t"))) {
                    send(ex, 403, "text/plain; charset=utf-8", "kit ui 를 다시 실행해서 새 주소로 여세요");
                    return;
                }
                send(ex, 200, "text/html; charset=utf-8", page().replace("__KIT_TOKEN__", token));
                return;
            }
            if (("/favicon.svg".equals(path) || "/icon.png".equals(path)) && "GET".equals(ex.getRequestMethod())) {
                // 앱 아이콘(큐브). 앱 창·작업 표시줄에 보이는 그림이라 토큰 없이 준다
                boolean svg = path.endsWith(".svg");
                byte[] b = svg ? kit.core.AppIcon.svg().getBytes(StandardCharsets.UTF_8) : iconPng();
                ex.getResponseHeaders().set("Content-Type", svg ? "image/svg+xml" : "image/png");
                ex.getResponseHeaders().set("Cache-Control", "max-age=86400");
                ex.sendResponseHeaders(200, b.length);
                ex.getResponseBody().write(b);
                ex.close();
                return;
            }
            if (path.matches("/assets/[a-z-]+\\.png") && "GET".equals(ex.getRequestMethod())) {
                // 화면 그림(고양이·강아지). 비밀이 아니라서 토큰 없이 주되, jar 안 ui/assets 폴더의 그림만
                try (InputStream in = UiServer.class.getResourceAsStream("/ui" + path)) {
                    if (in == null) {
                        send(ex, 404, "text/plain", "not found");
                        return;
                    }
                    byte[] b = readAll(in);
                    ex.getResponseHeaders().set("Content-Type", "image/png");
                    ex.getResponseHeaders().set("Cache-Control", "max-age=86400");
                    ex.sendResponseHeaders(200, b.length);
                    ex.getResponseBody().write(b);
                    ex.close();
                }
                return;
            }
            if (!token.equals(ex.getRequestHeaders().getFirst("X-Kit-Token"))) {
                send(ex, 403, "application/json", "{\"error\":\"token\"}");
                return;
            }
            if ("/api/ws-file".equals(path) && "GET".equals(ex.getRequestMethod())) {   // 대화에 나온 파일을 오른쪽 칸에서 (토큰이 필요해 화면이 받아서 보여 준다)
                Path f;
                try {
                    f = workspace().viewFile(query.get("id"), query.get("path"));
                } catch (IllegalArgumentException e) {
                    send(ex, 404, "text/plain; charset=utf-8", e.getMessage());
                    return;
                }
                ex.getResponseHeaders().set("Content-Type", WorkspaceRunner.viewMime(f));
                ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
                ex.getResponseHeaders().set("Cache-Control", "no-store");
                ex.getResponseHeaders().set("Content-Security-Policy", "sandbox");
                ex.sendResponseHeaders(200, Files.size(f));
                try (OutputStream out = ex.getResponseBody()) {
                    Files.copy(f, out);
                }
                return;
            }
            if ("/api/docs/file".equals(path) && "GET".equals(ex.getRequestMethod())) {   // 문서 본문의 이미지·영상 (토큰이 필요해 화면이 받아서 보여 준다)
                docsFile(ex);
                return;
            }
            if ("/api/docs/upload".equals(path) && "POST".equals(ex.getRequestMethod())) {   // 본문에 넣을 이미지·영상: 요청 본문이 파일 그대로
                json(ex, 200, docsUpload(ex));
                return;
            }
            if ("/api/state".equals(path) && "GET".equals(ex.getRequestMethod())) {
                json(ex, 200, new UiData(env).state());
                return;
            }
            if (!"POST".equals(ex.getRequestMethod())) {
                send(ex, 405, "text/plain", "method");
                return;
            }
            Map<String, String> form = parse(new String(readAll(ex.getRequestBody()), StandardCharsets.UTF_8));
            if ("/api/rate".equals(path)) {
                String session = form.get("session");
                String rating = form.get("rating");
                if (session == null || !session.matches("[A-Za-z0-9-]+") || rating == null || !rating.matches("up|down|wrong")) {
                    send(ex, 400, "application/json", "{\"error\":\"rate\"}");
                    return;
                }
                String note = form.get("note");
                String request = form.get("request");
                request = request == null ? "" : request.substring(0, Math.min(request.length(), 300));
                new Ratings(env).rate(session, form.get("skill"), rating, note == null ? "" : note.substring(0, Math.min(note.length(), 300)), request);
                Map<String, Object> res = new LinkedHashMap<String, Object>();
                res.put("code", 0);
                res.put("output", "wrong".equals(rating) ? "오류 아카이브에 남겼어요. 팀에 알려 스킬을 고치면 모두가 같은 실수를 안 해요." : "평가를 남겼어요.");
                if ("wrong".equals(rating)) {
                    String issue = shareIssueUrl(env, form.get("skill"), note, request);
                    if (issue != null) {
                        res.put("issueUrl", issue);   // 팀 저장소에 이슈로 공유 (사람이 내용을 보고 직접 제출)
                    }
                }
                json(ex, 200, res);
                return;
            }
            if ("/api/shutdown".equals(path)) {
                // 완전 삭제가 뒤에서 켜진 화면 서버를 끌 때 (Windows는 실행 중인 kit.jar 를 못 지운다)
                json(ex, 200, java.util.Collections.singletonMap("code", 0));
                Thread t = new Thread(() -> {
                    try {
                        Thread.sleep(300);
                    } catch (InterruptedException ignored) {
                        // 바로 종료
                    }
                    System.exit(0);
                });
                t.setDaemon(true);
                t.start();
                return;
            }
            if ("/api/agent-perm".equals(path)) {   // 도구마다 새 태스크 기본 권한
                Map<String, Object> res = new LinkedHashMap<String, Object>();
                try {
                    AgentPerms.save(env.kitDir(), form.get("agent"), form.get("mode"));
                    res.put("code", 0);
                } catch (IllegalArgumentException e) {
                    res.put("code", 1);
                    res.put("output", e.getMessage());
                }
                json(ex, 200, res);
                return;
            }
            if ("/api/ui-prefs".equals(path)) {   // 포트가 바뀌어도 이어지게 화면 설정 몇 가지를 ~/.kit 에도 둔다
                Map<String, Object> res = new LinkedHashMap<String, Object>();
                try {
                    UiPrefs.save(env, form.get("key"), form.get("value"));
                    res.put("code", 0);
                } catch (IllegalArgumentException e) {
                    res.put("code", 1);
                    res.put("output", e.getMessage());
                }
                json(ex, 200, res);
                return;
            }
            if ("/api/profile".equals(path)) {
                Map<String, Object> res = new LinkedHashMap<String, Object>();
                try {
                    Profile.save(env, form.get("name"), form.get("photo"), form.get("icon"));
                    res.put("code", 0);
                    res.put("output", "프로필을 저장했어요");
                } catch (IllegalArgumentException e) {
                    res.put("code", 1);
                    res.put("output", e.getMessage());
                }
                json(ex, 200, res);
                return;
            }
            if ("/api/agent-name".equals(path)) {   // 화면에서 AI 도구를 부를 이름·아이콘
                Map<String, Object> res = new LinkedHashMap<String, Object>();
                try {
                    AgentNames.save(env, form.get("tool"), form.get("name"), form.get("icon"), form.get("model"));
                    res.put("code", 0);
                    res.put("output", "AI 설정을 저장했어요");
                } catch (IllegalArgumentException e) {
                    res.put("code", 1);
                    res.put("output", e.getMessage());
                }
                json(ex, 200, res);
                return;
            }
            if (path.startsWith("/api/team/")) {   // 온보딩: GitHub 상태·받은 초대·팀 설정 저장소 만들기·연결·팀원 초대 (GitHub에 남는 일은 화면에서 확인한 뒤에만)
                json(ex, 200, teamApi(path.substring("/api/team/".length()), form));
                return;
            }
            if ("/api/team-join".equals(path)) {   // 팀 관리자에게 가입 요청 (사람이 버튼을 눌렀을 때만)
                String name = form.get("name");
                json(ex, 200, run(name == null || name.trim().isEmpty()
                        ? java.util.Arrays.asList("team", "join")
                        : java.util.Arrays.asList("team", "join", "--name", name.trim())));
                return;
            }
            if ("/api/archive".equals(path)) {
                Map<String, Object> res = new LinkedHashMap<String, Object>();
                try {
                    String session = form.get("session");
                    new kit.core.ErrorArchive(env).add(form.get("skill"), form.get("project"), form.get("request"), form.get("wrong"),
                            form.get("truth"), form.get("evidence"), "ui", session);
                    if (session != null && session.matches("[A-Za-z0-9-]+")) {
                        new Ratings(env).rate(session, form.get("skill"), "wrong", form.get("truth"), form.get("request"));
                    }
                    res.put("code", 0);
                    res.put("output", "오류 아카이브에 남겼어요. 팀에 알려 스킬을 고치면 모두가 같은 실수를 안 해요.");
                    String issue = shareIssueUrl(env, form.get("skill"), form.get("truth"), form.get("request"), form.get("wrong"), form.get("evidence"));
                    if (issue != null) {
                        res.put("issueUrl", issue);
                    }
                } catch (IllegalArgumentException e) {
                    res.put("code", 1);
                    res.put("output", e.getMessage());
                }
                json(ex, 200, res);
                return;
            }
            if ("/api/chat/send".equals(path)) {
                Map<String, Object> res = new LinkedHashMap<String, Object>();
                try {
                    res.put("id", new ChatRunner(env).send(form.get("dir"), form.get("message"), form.get("session"), form.get("mode"), null, form.get("model")));
                    res.put("code", 0);
                } catch (IllegalArgumentException e) {
                    res.put("code", 1);
                    res.put("output", e.getMessage());
                }
                json(ex, 200, res);
                return;
            }
            if ("/api/chat/poll".equals(path)) {
                int from = 0;
                try {
                    from = Integer.parseInt(form.getOrDefault("from", "0"));
                } catch (NumberFormatException ignored) {
                    // 처음부터
                }
                json(ex, 200, ChatRunner.poll(String.valueOf(form.get("id")), from));
                return;
            }
            if ("/api/chat/stop".equals(path)) {
                Map<String, Object> res = new LinkedHashMap<String, Object>();
                res.put("code", ChatRunner.stop(String.valueOf(form.get("id"))) ? 0 : 1);
                json(ex, 200, res);
                return;
            }
            if ("/api/rules".equals(path)) {   // Rules 화면: 팀원 AI가 읽는 공통 원칙·모드 지침·팀 원칙 (읽기만)
                Map<String, Object> res = new LinkedHashMap<String, Object>();
                res.put("code", 0);
                res.put("mode", env.contextMode());
                res.put("principles", readText(env.contextSource()));
                res.put("modeRules", env.contextModeSource() == null ? "" : readText(env.contextModeSource()));
                res.put("team", env.hasTeamContext() ? readText(env.teamContextSource()) : "");
                json(ex, 200, res);
                return;
            }
            if (path.startsWith("/api/project-")) {   // Rules 화면의 프로젝트 규칙: 보기, 초안 생성(kit init), 규칙 한 줄 추가(kit rule)
                json(ex, 200, projectApi(path.substring("/api/project-".length()), form));
                return;
            }
            if (path.startsWith("/api/docs/")) {   // 문서 화면: 프로젝트 docs/ 의 회의록·요구사항·DB 설계 목록, 읽기, 저장 (커밋은 안 함)
                json(ex, 200, docsApi(path.substring("/api/docs/".length()), form));
                return;
            }
            if (path.startsWith("/api/ws/")) {
                json(ex, 200, workspaceApi(path.substring("/api/ws/".length()), form));
                return;
            }
            if ("/api/restart".equals(path)) {
                Map<String, Object> res = new LinkedHashMap<String, Object>();
                res.put("code", canRestart() ? 0 : 1);
                res.put("output", canRestart() ? "새 버전으로 화면을 다시 켜는 중이에요" : "설치된 kit이 아니라 다시 켤 수 없어요. kit ui를 직접 다시 실행하세요");
                json(ex, 200, res);
                if (canRestart()) {
                    restartLater();
                }
                return;
            }
            if ("/api/pick-folder".equals(path)) {
                Map<String, Object> res = new LinkedHashMap<String, Object>();
                try {
                    String picked = FolderPicker.pick();
                    res.put("code", 0);
                    res.put("path", picked == null ? "" : picked);
                } catch (IOException | InterruptedException e) {
                    res.put("code", 1);
                    res.put("output", e.getMessage());
                }
                json(ex, 200, res);
                return;
            }
            if ("/api/repo-open".equals(path)) {
                json(ex, 200, repoOpen(form));
                return;
            }
            if ("/api/install-agent".equals(path)) {
                json(ex, 200, new AgentLauncher(env).install(form.get("tool")));
                return;
            }
            if ("/api/run".equals(path)) {
                json(ex, 200, new AgentLauncher(env).launch(form.get("tool"), form.get("dir"), form.get("prompt")));
                return;
            }
            if ("/api/metrics-project".equals(path)) {
                String p = form.get("path");
                new UiData(env).selectMetricsProject(p);
                Map<String, Object> res = new LinkedHashMap<String, Object>();
                res.put("code", 0);
                res.put("output", "시스템 현황 프로젝트를 바꿨어요");
                json(ex, 200, res);
                return;
            }
            if ("/api/dismiss".equals(path) || "/api/draft".equals(path)) {
                String id = form.get("id");
                if (id == null || !id.matches("[a-z0-9-]+")) {
                    send(ex, 400, "application/json", "{\"error\":\"id\"}");
                    return;
                }
                Map<String, Object> res = new LinkedHashMap<String, Object>();
                UiData data = new UiData(env);
                if ("/api/dismiss".equals(path)) {
                    data.dismiss(id);
                    res.put("code", 0);
                    res.put("output", "숨겼어요. 다시 보려면 ~/.kit/ui-state.json 에서 지우면 돼요");
                } else {
                    try {
                        Path skill = new Recommender(env).createDraft(id, data.sessions());
                        res.put("code", 0);
                        res.put("output", "개인 스킬 초안을 만들었어요: " + skill
                                + "\n\nAI 세션에서 \"이 스킬 초안을 다듬어줘\"라고 하면 절차를 채워 줘요."
                                + "\n충분히 써 보고 괜찮으면 팀 스킬로 PR을 올려 주세요.");
                    } catch (IOException e) {
                        res.put("code", 1);
                        res.put("output", e.getMessage());
                    }
                }
                json(ex, 200, res);
                return;
            }
            List<String> args = new ArrayList<String>();
            if ("/api/sync".equals(path)) {
                args.add("sync");
            } else if ("/api/install".equals(path)) {
                args.add("install");
                String tool = form.get("tool");
                if (tool != null && tool.matches("[a-z]+")) {
                    args.add("--tools");
                    args.add(tool);
                }
            } else if ("/api/auto".equals(path)) {
                args.add("auto");
                args.add("true".equals(form.get("on")) ? "on" : "off");
            } else if ("/api/export".equals(path)) {
                args.add("export");
            } else if ("/api/uninstall".equals(path)) {
                // 초기화: preview(미리보기, 아무것도 안 바꿈) → remove(키트 설치 제거) 또는 purge(~/.kit 까지 삭제)
                String mode = form.get("mode");
                args.add("uninstall");
                if ("preview".equals(mode)) {
                    args.add("--dry-run");
                } else if ("purge-preview".equals(mode)) {
                    args.add("--dry-run");
                    args.add("--purge");
                } else if ("purge".equals(mode)) {
                    args.add("--purge");
                } else if (!"remove".equals(mode)) {
                    send(ex, 400, "application/json", "{\"error\":\"mode\"}");
                    return;
                }
            } else if ("/api/rollback".equals(path)) {
                args.add("rollback");
            } else if ("/api/unpin".equals(path)) {
                args.add("unpin");
            } else if ("/api/skill".equals(path)) {
                String name = form.get("name");
                if (name == null || !name.matches("[a-z0-9-]+")) {
                    send(ex, 400, "application/json", "{\"error\":\"name\"}");
                    return;
                }
                args.add("skill");
                args.add("true".equals(form.get("on")) ? "enable" : "disable");
                args.add(name);
            } else {
                send(ex, 404, "text/plain", "not found");
                return;
            }
            boolean sync = "/api/sync".equals(path);
            String jarBefore = sync ? jarStamp() : null;
            Map<String, Object> result = run(args);
            boolean restart = sync && Integer.valueOf(0).equals(result.get("code")) && !jarBefore.equals(jarStamp()) && canRestart();
            if (restart) {
                result.put("restarting", true);   // kit 명령이 새 버전으로 바뀌었으니 화면 서버도 새 버전으로 다시 켠다
            }
            json(ex, 200, result);
            if (restart) {
                restartLater();
            }
            if ("/api/uninstall".equals(path) && "purge".equals(form.get("mode")) && Integer.valueOf(0).equals(result.get("code"))) {
                // 완전 삭제 뒤에는 화면 서버도 끈다 (켜 둔 채 화면이 다시 읽으면 ~/.kit이 다시 생길 수 있다)
                Thread t = new Thread(() -> {
                    try {
                        Thread.sleep(1500);
                    } catch (InterruptedException ignored) {
                        // 바로 종료
                    }
                    System.exit(0);
                });
                t.setDaemon(true);
                t.start();
            }
        } catch (Exception e) {
            Map<String, Object> err = new LinkedHashMap<String, Object>();
            err.put("error", e.toString());
            json(ex, 500, err);
        }
    }

    /** 설치된 kit 실행 파일(~/.kit/bin/kit.jar, Windows는 교체 대기 중인 kit.jar.new 포함)이 바뀌었는지 보는 표시 */
    private String jarStamp() {
        StringBuilder sb = new StringBuilder();
        for (String n : new String[]{"kit.jar", "kit.jar.new"}) {
            Path f = env.kitDir().resolve("bin").resolve(n);
            try {
                sb.append(n).append(Files.exists(f) ? Files.getLastModifiedTime(f).toMillis() + ":" + Files.size(f) : "-").append(';');
            } catch (IOException e) {
                sb.append(n).append("?;");
            }
        }
        return sb.toString();
    }

    private boolean canRestart() {
        return Files.exists(env.kitDir().resolve("bin").resolve("kit.jar")) && server != null;
    }

    /**
     * 화면 서버를 새 kit.jar로 다시 켠다: 새 프로세스를 띄우고(같은 포트·같은 열쇠) 이 프로세스는 끝낸다.
     * 새 프로세스는 포트가 빌 때까지 잠깐 기다렸다가 연다. Windows는 그 사이 kit.jar.new를 kit.jar로 바꾼다.
     */
    private void restartLater() {
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(800);
                Path bin = env.kitDir().resolve("bin");
                String javaExe = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
                String port = String.valueOf(server.getAddress().getPort());
                List<String> cmd;
                if (System.getProperty("os.name", "").toLowerCase().contains("win")) {
                    String jar = bin.resolve("kit.jar").toString(), next = bin.resolve("kit.jar.new").toString();
                    cmd = java.util.Arrays.asList("cmd", "/c", "ping -n 3 127.0.0.1 >nul & (if exist \"" + next + "\" move /y \"" + next + "\" \"" + jar + "\" >nul)"
                            + " & start \"팀 AI 키트\" /min \"" + javaExe + "\" -jar \"" + jar + "\" --home \"" + env.home() + "\" --repo \"" + env.repoUrl() + "\" ui --port " + port + " --no-open");
                } else {
                    cmd = java.util.Arrays.asList("nohup", javaExe, "-jar", bin.resolve("kit.jar").toString(),
                            "--home", env.home().toString(), "--repo", env.repoUrl(), "ui", "--port", port, "--no-open");
                }
                ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true)
                        .redirectOutput(env.kitDir().resolve("ui-restart.log").toFile());
                pb.environment().put("KIT_UI_TOKEN", token);
                pb.start();
                server.stop(0);
            } catch (Exception e) {
                return;   // 못 띄우면 지금 서버를 그대로 둔다
            }
            System.exit(0);
        });
        t.setDaemon(true);
        t.start();
    }

    /** kit 명령을 같은 프로세스에서 실행하고 출력을 돌려준다 */
    /** 프로젝트 규칙: rules(읽기) · init(초안 보기·만들기, 기존 파일은 덮어쓰지 않음) · rule(한 줄 추가, dry=1이면 미리보기) */
    TeamSetup teamSetup() {
        return new TeamSetup(env);
    }

    Map<String, Object> teamApi(String op, Map<String, String> form) {
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        TeamSetup ts = teamSetup();
        try {
            res.put("code", 0);
            switch (op) {
                case "github":
                    res.putAll(ts.github());
                    return res;
                case "gh-login":   // 터미널을 열어 gh auth login (화면은 돌아오면 자동으로 다시 확인)
                    return new AgentLauncher(env).githubLogin();
                case "invites":
                    res.put("invites", ts.invites());
                    return res;
                case "decline":
                    ts.decline(Long.parseLong(form.getOrDefault("id", "0")));
                    res.put("output", "초대를 거절했어요");
                    return res;
                case "search":
                    res.put("users", ts.searchUsers(form.get("q")));
                    return res;
                case "pending":
                    res.put("pending", ts.pendingInvites(ts.requireConnected(form.get("repo"))));
                    return res;
                case "cancel":
                    ts.requireAdmin(ts.requireConnected(form.get("repo")), (String) ts.github().get("login"));
                    ts.cancelInvite(ts.requireConnected(form.get("repo")), Long.parseLong(form.getOrDefault("id", "0")));
                    res.put("output", "초대를 취소했어요");
                    return res;
                case "invite": {
                    String full = ts.requireConnected(form.get("repo"));
                    ts.requireAdmin(full, (String) ts.github().get("login"));   // 화면에서 버튼만 숨기지 않고 서버에서도 막는다
                    ts.invite(full, form.get("user"));
                    res.put("output", "초대를 보냈습니다. 팀원이 GitHub에서 초대를 수락하면 팀에 참여할 수 있습니다.");
                    return res;
                }
                case "check":   // 붙여 넣은 저장소 주소 확인 (화면이 확인된 뒤에 팀 생성을 연다)
                    res.putAll(ts.checkRepo(form.get("url"), form.get("kind"), (String) ts.github().get("login")));
                    return res;
                case "project-info":
                    res.putAll(TeamSetup.projectInfo(form.get("path")));
                    return res;
                // 프로젝트 팀원: 저장소는 화면이 준 주소가 아니라 그 폴더의 git origin 으로 정한다 (다른 저장소에 초대하지 않게)
                case "proj-check": {   // 팀 만들기 창: 이 프로젝트에 초대할 수 있는지 (GitHub 저장소이고 내가 관리자인지)
                    String full = TeamSetup.projectRepo(form.get("path"));
                    res.put("repo", full);
                    res.put("admin", ts.projectAdmin(full));
                    return res;
                }
                case "proj-invite": {
                    String full = TeamSetup.projectRepo(form.get("path"));
                    ts.inviteToProject(full, form.get("user"));
                    res.put("repo", full);
                    res.put("output", "@" + form.get("user").trim().replaceFirst("^@", "") + " → " + full + " 초대를 보냈어요");
                    return res;
                }
                case "project":
                    ts.requireAdmin(ts.requireConnected(form.get("repo")), (String) ts.github().get("login"));
                    res.put("output", linkProject(ts, ts.requireConnected(form.get("repo")), form.get("url"), form.get("path")));
                    return res;
                case "leave": {   // 이 PC에서 팀 연결만 끊는다 (GitHub의 팀·권한은 그대로)
                    String full = ts.requireConnected(form.get("repo"));
                    Map<String, Object> r = run(java.util.Arrays.asList("team", "source", leaveArg(full), "--off"));
                    res.put("code", r.get("code"));
                    res.put("output", r.get("output"));
                    return res;
                }
                default:
                    break;
            }
            String login = (String) ts.github().get("login");
            String url;
            boolean admin = false;
            if ("accept".equals(op)) {
                url = ts.accept(Long.parseLong(form.getOrDefault("id", "0")));
            } else if ("create".equals(op)) {
                url = ts.createRepo(form.get("repo"), form.get("team"), myName(login), login);
                admin = true;
            } else if ("link".equals(op)) {
                String full = TeamSetup.fullName(form.get("url"));
                if (full == null) {
                    throw new IllegalArgumentException("GitHub 저장소 주소를 확인해 주세요 (예: https://github.com/조직/team-ai-config)");
                }
                url = TeamSetup.cloneUrl(full);
            } else {
                res.put("code", 1);
                res.put("output", "모르는 요청: " + op);
                return res;
            }
            String full = TeamSetup.fullName(url);
            if (!admin && login != null) {   // 쓰기 권한이 있으면 팀원 목록에 나를 넣는다. 없으면 관리자가 kit team add 로
                res.put("memberAdded", ts.addMember(full, myName(login), login, false));
            }
            Map<String, Object> src = run(java.util.Arrays.asList("team", "source", url, "--add"));   // 지금 팀은 두고 함께 연결
            StringBuilder out = new StringBuilder(String.valueOf(src.get("output")));
            if ("create".equals(op) && (notBlank(form.get("projectUrl")) || notBlank(form.get("projectPath")))) {
                out.append('\n').append(linkProject(ts, full, form.get("projectUrl"), form.get("projectPath")));
            }
            res.put("code", src.get("code"));
            res.put("repo", full);
            res.put("output", out.toString().trim());
            res.put("sync", syncReport(String.valueOf(src.get("output"))));
            return res;
        } catch (IllegalArgumentException | IOException e) {
            res.put("code", 1);
            res.put("output", e.getMessage());
            return res;
        }
    }

    /**
     * 팀 연결 뒤 동기화 결과를 AI 도구별로 나눈다. 실제 설치 기록(lock)의 스킬 수와 출력의 경고 줄만 쓴다 (완료라고 지어내지 않게).
     * ok: 팀 저장소를 받았고 설치 기록이 있을 때만 true
     */
    Map<String, Object> syncReport(String output) {
        Map<String, Object> r = new LinkedHashMap<String, Object>();
        List<Map<String, Object>> tools = new ArrayList<Map<String, Object>>();
        String[] lines = output == null ? new String[0] : output.split("\\R");
        boolean teamFailed = false;
        List<String> warn = new ArrayList<String>();
        for (String l : lines) {
            if (l.contains("[경고]") || l.contains("[오류]")) {
                teamFailed |= l.contains("팀 저장소");
                warn.add(l.trim());
            }
        }
        try {
            kit.core.LockFile lock = kit.core.LockFile.readOrNull(env.lockFile());
            if (lock != null) {
                for (Map.Entry<String, kit.core.LockFile.ToolState> e : lock.tools.entrySet()) {
                    kit.adapter.ToolAdapter a = kit.adapter.ToolAdapter.byId(e.getKey());
                    String name = a == null ? e.getKey() : a.displayName();
                    Map<String, Object> t = new LinkedHashMap<String, Object>();
                    t.put("name", name);
                    t.put("skills", e.getValue().skills.size());
                    List<String> notes = new ArrayList<String>();
                    for (String l : lines) {
                        if (l.trim().startsWith(name + ":") && l.contains("건드리지 않습니다")) {
                            notes.add(l.trim().substring(name.length() + 1).trim());
                        }
                    }
                    t.put("notes", notes);
                    tools.add(t);
                }
            }
        } catch (IOException e) {
            warn.add("설치 기록을 읽지 못했어요: " + e.getMessage());
        }
        r.put("ok", !teamFailed && !tools.isEmpty());
        r.put("tools", tools);
        r.put("warnings", warn);
        return r;
    }

    private static boolean notBlank(String s) {
        return s != null && !s.trim().isEmpty();
    }

    /** 끊을 팀의 설치 기록상 주소 (화면은 owner/name 으로 알려 준다) */
    private String leaveArg(String full) throws IOException {
        kit.core.LockFile lock = kit.core.LockFile.readOrNull(env.lockFile());
        if (lock != null) {
            for (String u : lock.extraTeams) {
                if (full.equals(TeamSetup.fullName(u))) {
                    return u;
                }
            }
            if (full.equals(TeamSetup.fullName(lock.teamRepo))) {
                return lock.teamRepo;
            }
        }
        throw new IllegalArgumentException("연결한 팀이 아니에요: " + full);
    }

    private String myName(String login) {
        Profile p = Profile.read(env);
        return p != null && !p.name.trim().isEmpty() ? p.name.trim() : login;
    }

    /** 개발 프로젝트 연결: 저장소 주소는 팀 정보(team.json)에, 로컬 폴더는 이 PC의 프로젝트 목록에. 프로젝트 저장소는 건드리지 않는다 */
    private String linkProject(TeamSetup ts, String full, String url, String dir) throws IOException {
        List<String> msg = new ArrayList<String>();
        if (dir != null && !dir.trim().isEmpty()) {
            Path p = Paths.get(dir.trim());
            if (!Files.isDirectory(p)) {
                throw new IllegalArgumentException("로컬 프로젝트 폴더가 없어요: " + dir.trim());
            }
            new UiData(env).linkProject(p.toAbsolutePath().normalize().toString());
            msg.add("프로젝트 폴더를 연결했어요: " + p.toAbsolutePath().normalize());
        }
        if (url != null && !url.trim().isEmpty()) {
            if (full == null) {
                throw new IllegalArgumentException("연결된 GitHub 팀 설정 저장소가 없어요");
            }
            boolean ok = ts.addProject(full, url);
            msg.add(ok ? "팀 프로젝트 목록에 넣었어요: " + url.trim()
                    : "팀 프로젝트 목록에 넣지 못했어요 (팀 설정 저장소 쓰기 권한 필요)");
            if (ok) {
                refreshTeamDir(full);
            }
        }
        return String.join("\n", msg);
    }

    /** GitHub에 바로 쓴 team.json을 받아 둔 팀 폴더에도 반영한다 (화면이 옛 목록을 보이지 않게) */
    private void refreshTeamDir(String full) throws IOException {
        for (Path dir : env.teamDirs()) {
            if (full.equals(TeamSetup.fullName(kit.core.Git.originUrl(dir)))
                    && kit.core.Git.run(dir, "fetch", "--quiet", "origin").ok()) {
                kit.core.Git.run(dir, "checkout", "--quiet", "--detach", "origin/HEAD");
            }
        }
    }

    /** GitHub 주소로 프로젝트 열기: 받아 둔 폴더가 있으면 연결(code 0), 없으면 받을 곳을 묻고(code 2) confirm=1이면 받아서 연결 */
    private Map<String, Object> repoOpen(Map<String, String> form) {
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        try {
            String full = ProjectRepo.requireFullName(form.get("url"));
            ProjectRepo repo = new ProjectRepo(env);
            UiData data = new UiData(env);
            List<String> known = new ArrayList<String>(data.linkedProjects());
            known.addAll(java.util.Arrays.asList(String.valueOf(form.getOrDefault("known", "")).split("\n")));
            Path found = repo.findLocal(full, known);
            res.put("name", full.replaceFirst(".*/", ""));
            if (found == null && !"1".equals(form.get("confirm"))) {
                res.put("code", 2);
                res.put("path", repo.managedDir(full).toString());
                res.put("output", "이 PC에 아직 받아 둔 폴더가 없어요");
                return res;
            }
            Path dir = found != null ? found : repo.cloneManaged(full);
            data.linkProject(dir.toString());
            res.put("code", 0);
            res.put("path", dir.toString());
            res.put("found", found != null);
            res.put("output", (found != null ? "이미 받아 둔 폴더를 연결했어요: " : "받아서 연결했어요: ") + dir);
        } catch (IllegalArgumentException | IOException e) {
            res.put("code", 1);
            res.put("output", e.getMessage());
        }
        return res;
    }

    private Map<String, Object> projectApi(String op, Map<String, String> form) {
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        String dirArg = form.get("dir");
        Path dir = dirArg == null || dirArg.trim().isEmpty() ? null : Paths.get(dirArg.trim()).toAbsolutePath().normalize();
        if (dir == null || !Files.isDirectory(dir)) {
            res.put("code", 1);
            res.put("output", "프로젝트 폴더를 찾지 못했어요: " + (dirArg == null ? "" : dirArg));
            return res;
        }
        if ("rules".equals(op)) {
            Path file = Files.isRegularFile(dir.resolve("AGENTS.md")) ? dir.resolve("AGENTS.md")
                    : Files.isRegularFile(dir.resolve("CLAUDE.md")) ? dir.resolve("CLAUDE.md") : null;
            res.put("code", 0);
            res.put("file", file == null ? "" : file.getFileName().toString());
            res.put("text", file == null ? "" : readText(file));
            res.put("roles", ProjectRoles.read(file == null ? "" : readText(file)));
            return res;
        }
        if ("rule-edit".equals(op) || "rules-save".equals(op)) {   // 규칙 한 줄 고치기·지우기, 파일 전체 편집 (커밋은 사람이)
            try {
                if ("rules-save".equals(op)) {
                    res.put("file", ProjectRules.save(dir, form.get("text"), "1".equals(form.get("keepRoles"))).getFileName().toString());
                    res.put("code", 0);
                } else if (ProjectRules.edit(dir, form.get("old"), form.get("line"))) {
                    res.put("code", 0);
                } else {
                    res.put("code", 1);
                    res.put("output", "그 규칙 줄을 찾지 못했어요. 파일이 바뀌었으면 다시 불러오세요");
                }
            } catch (IOException | RuntimeException e) {
                res.put("code", 1);
                res.put("output", "저장하지 못했어요: " + e.getMessage());
            }
            return res;
        }
        if ("icon".equals(op)) {   // 프로젝트 아이콘 (내 PC에만)
            try {
                res.put("icons", ProjectIcons.save(env, dirArg.trim(), form.get("icon")));
                res.put("code", 0);
            } catch (IOException | RuntimeException e) {
                res.put("code", 1);
                res.put("output", e.getMessage());
            }
            return res;
        }
        if ("roles".equals(op)) {   // 팀원 역할 표 저장 (AGENTS.md 의 "## 팀원 역할"). 커밋은 사람이 한다
            try {
                List<Map<String, String>> roles = new ArrayList<Map<String, String>>();
                for (com.fasterxml.jackson.databind.JsonNode n : WorkspaceStore.JSON.readTree(String.valueOf(form.get("roles")))) {
                    Map<String, String> r = new LinkedHashMap<String, String>();
                    r.put("name", n.path("name").asText(""));
                    r.put("role", n.path("role").asText(""));
                    r.put("area", n.path("area").asText(""));
                    roles.add(r);
                }
                Path f = ProjectRoles.save(dir, roles);
                res.put("code", 0);
                res.put("file", f.getFileName().toString());
                res.put("roles", ProjectRoles.read(readText(f)));
            } catch (IOException | RuntimeException e) {
                res.put("code", 1);
                res.put("output", "역할을 저장하지 못했어요: " + e.getMessage());
            }
            return res;
        }
        if ("watch-setup".equals(op)) {   // 한 창 설정: 접속 정보 파일 → AGENTS.md 줄 → 접속 시험 → 감시 켜기
            return watchSetup(dir, form, res);
        }
        if ("metrics-connect".equals(op)) {   // 이미 있는 Prometheus 를 찾아 AGENTS.md 에 PROM_URL 만 적는다. 없으면 reason=none (화면이 AI로 만들지 묻는다)
            Map<String, Object> p = PromDetect.find(dir);
            if (p == null) {
                res.put("code", 1);
                res.put("reason", "none");
                return res;
            }
            res.putAll(p);
            if (!Boolean.TRUE.equals(p.get("up"))) {
                res.put("code", 1);
                res.put("reason", "down");
                return res;
            }
            try {
                Path f = ProjectRoles.file(dir);
                String before = Files.isRegularFile(f) ? new String(Files.readAllBytes(f), StandardCharsets.UTF_8) : "";
                Map<String, String> kv = new LinkedHashMap<String, String>();
                kv.put("PROM_URL", (String) p.get("url"));
                Files.write(f, WatchSetup.withSettings(before, kv).getBytes(StandardCharsets.UTF_8));
                res.put("code", 0);
            } catch (IOException e) {
                res.put("code", 1);
                res.put("output", e.getMessage());
            }
            return res;
        }
        if ("monitor-settings".equals(op)) {   // 팀 목표값과 확인 간격을 AGENTS.md 에 (WATCH_*). 감시가 돌고 있으면 새 값으로 다시 켠다
            String[][] keys = {{"slowMs", "WATCH_SLOW_MS", "1", "600000"}, {"p95Ms", "WATCH_P95_MS", "1", "600000"},
                {"intervalSec", "WATCH_INTERVAL", "5", "3600"}, {"rangeMin", "WATCH_RANGE_MIN", "5", "1440"}, {"stepSec", "WATCH_STEP_SEC", "15", "3600"}};
            Map<String, String> kv = new LinkedHashMap<String, String>();
            for (String[] k : keys) {
                String v = form.get(k[0]);
                if (v == null || v.trim().isEmpty()) {
                    continue;
                }
                int n;
                try {
                    n = Integer.parseInt(v.trim());
                } catch (NumberFormatException e) {
                    n = -1;
                }
                if (n < Integer.parseInt(k[2]) || n > Integer.parseInt(k[3])) {
                    res.put("code", 1);
                    res.put("output", k[0] + " 값은 " + k[2] + "~" + k[3] + " 사이 숫자여야 해요");
                    return res;
                }
                kv.put(k[1], String.valueOf(n));
            }
            try {
                boolean wasRunning = kit.command.WatchCommand.running(env, dir);
                Path f = ProjectRoles.file(dir);
                String before = Files.isRegularFile(f) ? new String(Files.readAllBytes(f), StandardCharsets.UTF_8) : "";
                Files.write(f, WatchSetup.withSettings(before, kv).getBytes(StandardCharsets.UTF_8));
                if (wasRunning) {   // 감시는 시작할 때 값을 읽는다
                    run(new ArrayList<String>(java.util.Arrays.asList("watch", "--stop")));
                    startSlowWatch();
                }
                res.put("code", 0);
                res.put("restarted", wasRunning);
            } catch (IOException e) {
                res.put("code", 1);
                res.put("output", e.getMessage());
            }
            return res;
        }
        if ("containers".equals(op)) {   // compose 서비스와 상태 (docker compose ps)
            res.putAll(Containers.list(env, dir));
            res.put("code", 0);
            return res;
        }
        if ("docker-start".equals(op)) {   // 사람이 누른 컨테이너 켜기인데 Docker 가 꺼져 있을 때: Docker Desktop 을 띄운다
            try {
                Map<String, Object> r = Containers.startDocker(env);
                res.putAll(r);
                res.put("code", Boolean.TRUE.equals(r.get("ok")) ? 0 : 1);
            } catch (InterruptedException e) {
                res.put("code", 1);
            }
            return res;
        }
        if ("container-act".equals(op)) {   // 사람이 누른 켜기·끄기 (up -d / stop). 지우기는 하지 않는다
            try {
                Map<String, Object> r = Containers.act(env, dir, form.get("file"), form.get("action"), form.get("service"));
                res.putAll(r);
                res.put("code", Boolean.TRUE.equals(r.get("ok")) ? 0 : 1);
            } catch (IOException | InterruptedException e) {
                res.put("code", 1);
                res.put("output", e.getMessage());
            }
            return res;
        }
        if ("metrics-up".equals(op)) {   // 사람이 누른 '켜기': 그 compose 의 Prometheus·Grafana 만 켜고, 응답하면 PROM_URL 을 적는다
            Map<String, Object> p = PromDetect.find(dir);
            if (p == null) {
                res.put("code", 1);
                res.put("output", "Prometheus 설정을 찾지 못했어요");
                return res;
            }
            try {
                Map<String, Object> st = PromDetect.start(env, dir, (String) p.get("source"));
                res.putAll(st);
                if (!Boolean.TRUE.equals(st.get("ok"))) {
                    res.put("code", 1);
                    return res;
                }
                String url = (String) p.get("url");
                for (int i = 0; i < 30 && !PromDetect.up(url); i++) {
                    Thread.sleep(1000);
                }
                if (!PromDetect.up(url)) {
                    res.put("code", 1);
                    res.put("output", "컨테이너는 켰는데 " + url + "이 아직 응답하지 않아요. 잠시 뒤 지표 연결을 다시 눌러 주세요");
                    return res;
                }
                Path f = ProjectRoles.file(dir);
                String before = Files.isRegularFile(f) ? new String(Files.readAllBytes(f), StandardCharsets.UTF_8) : "";
                Map<String, String> kv = new LinkedHashMap<String, String>();
                kv.put("PROM_URL", url);
                Files.write(f, WatchSetup.withSettings(before, kv).getBytes(StandardCharsets.UTF_8));
                res.put("url", url);
                res.put("code", 0);
            } catch (IOException | InterruptedException e) {
                res.put("code", 1);
                res.put("output", e.getMessage());
            }
            return res;
        }
        if ("watch-auto".equals(op)) {   // 버튼 하나: compose·Spring 설정에서 개발용 DB 접속 정보를 찾아 같은 순서로 켠다 (값은 화면에 안 보냄)
            Map<String, String> c = DbCreds.find(dir);
            if (c == null) {
                res.put("code", 1);
                res.put("reason", "nocreds");
                return res;
            }
            res.put("source", c.get("source"));
            return watchSetup(dir, c, res);
        }
        if ("watch-start".equals(op)) {   // 느린 쿼리 감시 켜기: 접속 시험이 되면 "다시는 켜지 않기" 표시를 지우고 뒤에서 켠다
            try {
                if (AlertWatch.projectEnv(dir).containsKey("INCIDENT_DB_CNF")) {   // 접속 안 되는 감시를 '감시 중'으로 보이지 않게
                    Map<String, Object> t = WatchSetup.test(env, dir);
                    if (!Boolean.TRUE.equals(t.get("ok"))) {
                        res.putAll(t);
                        res.put("code", 1);
                        return res;
                    }
                }
                Files.deleteIfExists(env.kitDir().resolve("watch-off"));
            } catch (IOException | InterruptedException e) {
                res.put("code", 1);
                res.put("output", "감시를 켜지 못했어요: " + e.getMessage());
                return res;
            }
            return run(new ArrayList<String>(java.util.Arrays.asList("watch", "--auto", "--project", dir.toString())));
        }
        if ("watch-stop".equals(op)) {   // 켜진 감시를 모두 끄고, 세션을 열 때 다시 켜지지 않게 한다 (켜기를 누르면 풀린다)
            Map<String, Object> r = run(new ArrayList<String>(java.util.Arrays.asList("watch", "--stop")));
            try {
                Files.write(env.kitDir().resolve("watch-off"), new byte[0]);
            } catch (IOException ignored) {
                // 끄기는 됐고, 다음 세션에 다시 켜질 수 있다
            }
            return r;
        }
        if ("init".equals(op)) {
            List<String> args = new ArrayList<String>(java.util.Arrays.asList("init", "--dir", dir.toString()));
            if (!"1".equals(form.get("write"))) {
                args.add("--print");
            }
            return run(args);
        }
        if ("rule".equals(op)) {
            String rule = form.get("rule");
            if (rule == null || rule.trim().isEmpty()) {
                res.put("code", 1);
                res.put("output", "규칙 한 줄을 적어 주세요");
                return res;
            }
            List<String> args = new ArrayList<String>(java.util.Arrays.asList("rule", "--add", rule.trim(), "--project", dir.toString()));
            String why = form.get("why");
            if (why != null && !why.trim().isEmpty()) {
                args.add("--why");
                args.add(why.trim());
            }
            if ("1".equals(form.get("dry"))) {
                args.add("--dry-run");
            }
            return run(args);
        }
        res.put("code", 1);
        res.put("output", "없는 기능이에요: " + op);
        return res;
    }

    private static Path docsDir(String dirArg) {
        Path dir = dirArg == null || dirArg.trim().isEmpty() ? null : Paths.get(dirArg.trim()).toAbsolutePath().normalize();
        return dir != null && Files.isDirectory(dir) ? dir : null;
    }

    private static Map<String, String> query(HttpExchange ex) throws IOException {
        String q = ex.getRequestURI().getRawQuery();
        return parse(q == null ? "" : q);
    }

    private Map<String, Object> docsUpload(HttpExchange ex) throws IOException {
        Map<String, String> q = query(ex);
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        Path dir = docsDir(q.get("dir"));
        if (dir == null) {
            res.put("code", 1);
            res.put("output", "프로젝트 폴더를 찾지 못했어요");
            return res;
        }
        try (InputStream in = ex.getRequestBody()) {
            res.putAll(new DocsStore(dir).saveAsset(q.get("name"), in));
            res.put("code", 0);
        } catch (IllegalArgumentException e) {
            res.put("code", 1);
            res.put("output", e.getMessage());
        }
        return res;
    }

    private void docsFile(HttpExchange ex) throws IOException {
        Map<String, String> q = query(ex);
        Path dir = docsDir(q.get("dir"));
        Path f;
        try {
            f = dir == null ? null : new DocsStore(dir).asset(q.get("path"));
        } catch (IllegalArgumentException e) {
            f = null;
        }
        if (f == null) {
            send(ex, 404, "text/plain", "not found");
            return;
        }
        ex.getResponseHeaders().set("Content-Type", DocsStore.mime(f));
        ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(200, Files.size(f));
        try (OutputStream out = ex.getResponseBody()) {
            Files.copy(f, out);
        }
    }

    private Map<String, Object> docsApi(String op, Map<String, String> form) {
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        String dirArg = form.get("dir");
        Path dir = dirArg == null || dirArg.trim().isEmpty() ? null : Paths.get(dirArg.trim()).toAbsolutePath().normalize();
        if (dir == null || !Files.isDirectory(dir)) {
            res.put("code", 1);
            res.put("output", "프로젝트 폴더를 찾지 못했어요: " + (dirArg == null ? "" : dirArg));
            return res;
        }
        DocsStore store = new DocsStore(dir);
        try {
            if ("list".equals(op)) {
                res.put("docs", store.list());
            } else if ("read".equals(op)) {
                res.putAll(store.read(form.get("path")));
            } else if ("migration-info".equals(op)) {
                res.putAll(store.migrationInfo(form.get("desc")));
            } else if ("migration".equals(op)) {
                res.putAll(store.saveMigration(form.get("desc"), form.get("text")));
            } else if ("sql".equals(op)) {
                res.putAll(store.saveSql(form.get("path"), form.get("dialect"), form.get("text")));
            } else if ("save".equals(op)) {
                long base = 0;
                try {
                    base = Long.parseLong(form.getOrDefault("base", "0"));
                } catch (NumberFormatException ignored) {
                    // 새 문서는 base 가 없다
                }
                res.putAll(store.save(form.get("path"), form.get("kind"), form.get("title"), form.get("text"), base));
            } else {
                res.put("code", 1);
                res.put("output", "없는 기능이에요: " + op);
                return res;
            }
            res.put("code", 0);
        } catch (IllegalArgumentException | IllegalStateException | IOException e) {
            res.put("code", 1);
            res.put("output", e.getMessage());
        }
        return res;
    }

    private synchronized Map<String, Object> run(List<String> args) {
        List<String> all = new ArrayList<String>();
        all.add("--home");
        all.add(env.home().toString());
        all.add("--repo");
        all.add(env.repoUrl());
        all.addAll(args);
        PrintStream real = System.out;
        PrintStream realErr = System.err;
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int code;
        try {
            PrintStream both = new PrintStream(buf, true, "UTF-8");
            System.setOut(both);
            System.setErr(both);   // 오류 메시지(picocli가 stderr로 찍음)도 화면에 보이게
            code = Main.run(all.toArray(new String[0]));
        } catch (IOException e) {
            code = 1;
        } finally {
            System.setOut(real);
            System.setErr(realErr);
        }
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("code", code);
        m.put("output", new String(buf.toByteArray(), StandardCharsets.UTF_8));
        return m;
    }

    private static String page() throws IOException {
        try (InputStream in = UiServer.class.getResourceAsStream("/ui/index.html")) {
            if (in == null) {
                throw new IOException("화면 파일(ui/index.html)이 jar에 없습니다");
            }
            return new String(readAll(in), StandardCharsets.UTF_8);
        }
    }

    /**
     * 오류 아카이브 한 건을 팀 키트 저장소의 이슈 양식(.github/ISSUE_TEMPLATE/ai-wrong.yml)으로 여는 주소.
     * 보내지는 않는다: 브라우저에서 사람이 내용을 확인·수정한 뒤 직접 제출한다. GitHub 저장소가 아니면 null.
     */
    public static String shareIssueUrl(KitEnv env, String skill, String note) {
        return shareIssueUrl(env, skill, note, "");
    }

    /** request: 틀린 답이 나온 요청을 양식의 "무엇을 요청했나요"에 미리 채운다 */
    public static String shareIssueUrl(KitEnv env, String skill, String note, String request) {
        return shareIssueUrl(env, skill, note, request, "", "");
    }

    /** 오류 아카이브 한 건을 이슈 양식 칸(요청·AI가 한 말·실제 정답)에 모두 채운다. 근거는 정답 칸 아래에 붙인다 */
    public static String shareIssueUrl(KitEnv env, String skill, String note, String request, String wrong, String evidence) {
        String web = Git.githubWebUrl(Git.originUrl(env.repoDir()));
        if (web == null) {
            return null;
        }
        String s = skill == null ? "" : skill.replaceAll("[^a-z0-9-]", "");
        String version = "";
        try {
            kit.core.LockFile lock = kit.core.LockFile.readOrNull(env.lockFile());
            version = lock == null || lock.version == null ? "" : lock.version;
        } catch (IOException ignored) {
            // 버전은 없어도 된다
        }
        String truth = note == null ? "" : note;
        if (evidence != null && !evidence.trim().isEmpty()) {
            truth = truth + "\n\n근거: " + evidence.trim();
        }
        String n = truth.substring(0, Math.min(truth.length(), 600));
        try {
            return web + "/issues/new?template=ai-wrong.yml"
                    + "&title=" + java.net.URLEncoder.encode("[오류 아카이브] " + s, "UTF-8")
                    + "&skill=" + java.net.URLEncoder.encode(s, "UTF-8")
                    + "&version=" + java.net.URLEncoder.encode(version, "UTF-8")
                    + "&truth=" + java.net.URLEncoder.encode(n, "UTF-8")
                    + (request == null || request.isEmpty() ? "" : "&request=" + java.net.URLEncoder.encode(cut(request, 600), "UTF-8"))
                    + (wrong == null || wrong.isEmpty() ? "" : "&wrong=" + java.net.URLEncoder.encode(cut(wrong, 600), "UTF-8"));
        } catch (java.io.UnsupportedEncodingException e) {
            return null;
        }
    }

    private static String cut(String s, int max) {
        return s.length() > max ? s.substring(0, max) + "…" : s;
    }

    private static String readText(Path p) {
        try {
            if (p == null || !Files.isRegularFile(p) || Files.size(p) > 512 * 1024) {
                return "";
            }
            return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    /** 워크스페이스 세션 API. 결과는 {code, output?, session?|sessions?} (code 2: 사람 확인이 필요한 시작) */
    /** 태스크 동기화 켜기·끄기 (share.json 의 tasks). 공개 저장소는 켜지 않고, 공개 여부를 모르면 한 번 묻는다 */
    private Map<String, Object> taskSync(WorkspaceRunner w, String dir, boolean on, boolean confirm) throws java.io.IOException {
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        Path root = dir == null || dir.trim().isEmpty() ? null : TaskSync.gitRoot(dir.trim());
        if (root == null) {
            throw new IllegalArgumentException("git 저장소 폴더에서만 동기화할 수 있어요");
        }
        java.util.List<String> kinds = new java.util.ArrayList<String>(kit.command.ShareCommand.kinds(env, root));
        if (on) {
            String vis = TaskSync.visibility(root);
            if ("none".equals(vis)) {
                throw new IllegalArgumentException("원격 저장소(origin)가 없어서 동기화할 곳이 없어요");
            }
            if ("public".equals(vis)) {
                throw new IllegalArgumentException("공개 저장소라 켤 수 없어요. 태스크 본문과 대화가 누구에게나 보여요");
            }
            if ("unknown".equals(vis) && !confirm) {
                res.put("confirm", "저장소가 공개인지 확인하지 못했어요. 비공개 저장소가 맞으면 켜 주세요. 태스크 제목·본문·최근 대화가 이 저장소의 kit-team 브랜치에 올라가고, 저장소를 볼 수 있는 팀원도 볼 수 있어요");
                return res;
            }
            if (!kinds.contains(TaskSync.KIND)) {
                kinds.add(TaskSync.KIND);
            }
        } else {
            kinds.remove(TaskSync.KIND);
        }
        kit.command.ShareCommand.set(env, root, kinds);
        if (on) {
            w.syncTurnedOn();
        } else if (w.sync != null) {
            w.sync.forgetRepos();
        }
        res.putAll(w.syncStatus(dir));
        res.put("output", on ? "켰어요. 다른 PC에서도 이 저장소의 동기화를 켜면 같은 태스크가 보여요" : "껐어요. 이미 올라간 태스크는 kit-team 브랜치에 남아 있어요");
        return res;
    }

    private WorkspaceRunner workspace() {
        if (workspace == null) {
            synchronized (this) {
                if (workspace == null) {
                    workspace = new WorkspaceRunner(env);
                }
            }
        }
        return workspace;
    }

    private Map<String, Object> workspaceApi(String action, Map<String, String> form) {
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        WorkspaceRunner w = workspace();
        String id = form.get("id");
        try {
            switch (action) {
                case "list":
                    res.put("sessions", w.list());
                    break;
                case "create":
                    res.put("session", w.create(form.get("dir")));
                    break;
                case "task":   // 태스크 보드의 새 태스크: 만들고 바로 시작
                    res.put("session", w.task(form.get("dir"), form.get("title"), form.get("goal"), form.get("agent"), form.get("model")));
                    break;
                case "task-start":
                    res.put("session", w.startTask(id));
                    break;
                case "rename":
                    res.put("session", w.rename(id, form.get("title")));
                    break;
                case "sync-status":
                    res.putAll(w.syncStatus(form.get("dir")));
                    break;
                case "sync":
                    res.putAll(taskSync(w, form.get("dir"), "1".equals(form.get("on")), "1".equals(form.get("confirm"))));
                    break;
                case "reviewed":
                    res.put("session", w.reviewed(id, "1".equals(form.get("quiet"))));
                    break;
                case "save":
                    res.put("session", w.save(id, WorkspaceStore.JSON.readValue(String.valueOf(form.get("config")), WorkspaceRunner.Config.class)));
                    break;
                case "delete":
                    w.delete(id);
                    break;
                case "archive":
                    res.put("session", w.archive(id, "1".equals(form.get("cleanup"))));
                    break;
                case "unarchive":
                    res.put("session", w.unarchive(id));
                    break;
                case "start":
                    res.put("session", w.start(id, "1".equals(form.get("confirm"))));
                    break;
                case "approve":
                    res.put("session", w.approve(id));
                    break;
                case "revise":
                    res.put("session", w.revise(id, form.get("message")));
                    break;
                case "allow":
                    res.put("session", w.allow(id, form.get("rule")));
                    break;
                case "allow-all":
                    res.put("session", w.allowAll(id));
                    break;
                case "deny":
                    res.put("session", w.denyPerm(id));
                    break;
                case "send":
                    res.put("session", w.send(id, form.get("message"), form.get("images")));
                    break;
                case "model":
                    res.put("session", w.setModel(id, form.get("model")));
                    break;
                case "perm-mode":
                    res.put("session", w.setPermission(id, form.get("mode")));
                    break;
                case "permit":
                    res.put("session", w.permit(id, form.get("req"), form.get("answer")));
                    break;
                case "resume-limit":
                    res.put("session", w.resumeLimit(id));
                    break;
                case "resume-with":
                    res.put("session", w.resumeWith(id, form.get("tool"), form.get("model")));
                    break;
                case "stop":
                    res.put("session", w.stop(id));
                    break;
                case "cleanup":
                    res.put("session", w.cleanup(id));
                    break;
                case "import":
                    res.put("sessions", w.importConfigs(form.get("json"), form.get("dir")));
                    break;
                case "changes":
                    res.putAll(w.changes(id));
                    break;
                case "merge":
                    res.put("session", w.merge(id, form.get("message"), "1".equals(form.get("confirm"))));
                    break;
                case "issues":
                    res.put("issues", w.myIssues(form.get("dir")));
                    break;
                case "from-issue":
                    res.put("session", w.fromIssue(form.get("dir"), Integer.parseInt(form.getOrDefault("number", "0").trim())));
                    break;
                case "pr-draft":
                    res.putAll(w.prDraft(id));
                    break;
                case "pr": {
                    Map<String, Object> v = w.openPr(id, form.get("title"), form.get("body"), form.get("message"), "1".equals(form.get("confirm")));
                    res.put("session", v);
                    res.put("link", v.get("link"));
                    break;
                }
                case "conflicts":
                    res.putAll(w.conflicts());
                    break;
                case "restore":
                    res.put("session", w.restore(id, Integer.parseInt(form.getOrDefault("step", "-1")), "1".equals(form.get("confirm"))));
                    break;
                case "preview":   // 미리보기 상태: .claude/launch.json 설정과 띄운 개발 서버
                    res.putAll(DevPreview.status(id, w.previewRoot(id)));
                    break;
                case "preview-start":
                    res.putAll(DevPreview.start(id, w.previewRoot(id), form.get("name")));
                    break;
                case "preview-stop":
                    DevPreview.stop(id);
                    res.putAll(DevPreview.status(id, w.previewRoot(id)));
                    break;
                case "templates":
                    res.put("templates", w.templates());
                    break;
                case "template-save":
                    res.putAll(w.saveTemplate(id, form.get("name")));
                    break;
                case "template-use":
                    res.put("session", w.useTemplate(form.get("name"), form.get("source"), form.get("dir")));
                    break;
                case "template-delete":
                    w.deleteTemplate(form.get("name"));
                    break;
                case "poll":
                    int from = 0;
                    try {
                        from = Integer.parseInt(form.getOrDefault("from", "0"));
                    } catch (NumberFormatException ignored) {
                        // 처음부터
                    }
                    res.put("session", w.poll(id, from));
                    break;
                default:
                    res.put("code", 1);
                    res.put("output", "모르는 요청이에요");
                    return res;
            }
            res.put("code", 0);
        } catch (WorkspaceRunner.NeedsConfirm e) {
            res.put("code", 2);
            res.put("output", e.getMessage());
        } catch (IllegalArgumentException | IOException e) {
            res.put("code", 1);
            res.put("output", e instanceof com.fasterxml.jackson.core.JsonProcessingException ? "설정 형식이 잘못됐어요" : e.getMessage());
        }
        return res;
    }

    private static void json(HttpExchange ex, int code, Object body) throws IOException {
        send(ex, code, "application/json; charset=utf-8", JSON.writeValueAsString(body));
    }

    private static void send(HttpExchange ex, int code, String type, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(code, b.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(b);
        }
    }

    private static Map<String, String> parse(String raw) throws IOException {
        Map<String, String> m = new LinkedHashMap<String, String>();
        if (raw == null || raw.isEmpty()) {
            return m;
        }
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            String k = URLDecoder.decode(eq < 0 ? pair : pair.substring(0, eq), "UTF-8");
            String v = eq < 0 ? "" : URLDecoder.decode(pair.substring(eq + 1), "UTF-8");
            m.put(k, v);
        }
        return m;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) != -1) {
            buf.write(b, 0, n);
        }
        return buf.toByteArray();
    }

    private static byte[] iconPngCache;

    private static synchronized byte[] iconPng() {
        if (iconPngCache == null) {
            iconPngCache = kit.core.AppIcon.png(256, 0.0, 0.18);
        }
        return iconPngCache;
    }
}
