#!/usr/bin/env node
// 배포 전 화면 점검: 고정 시안 데이터로 키트 화면을 띄우고, 창 없는 Chrome으로 눌러 보며 주요 칸이 있는지 본다.
// 조건(DB 없음, Docker 꺼짐, 포트 바뀜, 다른 PC 태스크 등)에 따라 칸이 통째로 숨는 일을 배포 전에 잡는다.
//   node tools/ci/ui_check.mjs [kit.jar]     (기본: dist/kit.jar)
// Chrome·Node 18+ 가 없으면 종료 코드 2로 "건너뜀"을 알린다. 점검에 실패하면 종료 코드 1.
import { spawn, execFileSync } from "node:child_process";
import fs from "node:fs";
import http from "node:http";
import net from "node:net";
import os from "node:os";
import path from "node:path";

const root = path.resolve(path.dirname(new URL(import.meta.url).pathname.replace(/^\/([A-Za-z]:)/, "$1")), "../..");
const jar = path.resolve(process.argv[2] || path.join(root, "dist/kit.jar"));
const tmp = fs.mkdtempSync(path.join(os.tmpdir(), "kit-uicheck-"));
const home = path.join(tmp, "home"), kit = path.join(home, ".kit"), work = path.join(home, "work");
const procs = [];
let servers = [];

function chromePath() {
  const c = [process.env.CHROME_PATH,
    "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
    "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
    "C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe",
    "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe",
    "/usr/bin/google-chrome", "/usr/bin/chromium", "/usr/bin/chromium-browser"].filter(Boolean);
  return c.find(p => fs.existsSync(p));
}
const freePort = () => new Promise(res => { const s = net.createServer(); s.listen(0, "127.0.0.1", () => { const p = s.address().port; s.close(() => res(p)); }); });
const sleep = ms => new Promise(r => setTimeout(r, ms));
const write = (f, s) => { fs.mkdirSync(path.dirname(f), { recursive: true }); fs.writeFileSync(f, typeof s === "string" ? s : JSON.stringify(s, null, 2)); };
const git = (dir, ...a) => execFileSync("git", a, { cwd: dir, stdio: "ignore" });

function cleanup() {
  for (const p of procs) { try { p.kill("SIGKILL"); } catch (e) { /* 이미 끝남 */ } }
  for (const s of servers) { try { s.close(); } catch (e) { /* 이미 닫힘 */ } }
  try { fs.rmSync(tmp, { recursive: true, force: true }); } catch (e) { /* 임시 폴더는 OS가 치운다 */ }
}

/* ---- 고정 시안 데이터 ---- */
function fixture(promPort) {
  const shop = path.join(work, "uicheck-shop"), pcshop = path.join(work, "uicheck-pcshop");
  fs.mkdirSync(shop, { recursive: true }); fs.mkdirSync(pcshop, { recursive: true });
  git(shop, "init", "-q"); git(shop, "remote", "add", "origin", "https://github.com/acme-dev/uicheck-shop.git");
  git(pcshop, "init", "-q"); git(pcshop, "remote", "add", "origin", "https://github.com/someone/uicheck-pcshop.git");
  write(path.join(shop, "docker-compose.yml"), "services:\n  db:\n    image: mysql:8\n    container_name: uicheck-shop-db\n  prometheus:\n    image: prom/prometheus\n    ports: [\"19999:9090\"]\n  grafana:\n    image: grafana/grafana\n    ports: [\"13999:3000\"]\n");
  write(path.join(shop, "AGENTS.md"), `# uicheck-shop\n\n## 느린 쿼리 감시\n- \`INCIDENT_DB_TYPE=mysql\`\n- \`WATCH_SLOW_MS=150\`\n- \`WATCH_INTERVAL=30\`\n- \`WATCH_P95_MS=200\`\n- \`WATCH_RANGE_MIN=60\`\nPROM_URL=http://127.0.0.1:${promPort}\n`);
  write(path.join(pcshop, "AGENTS.md"), "# uicheck-pcshop\n");
  write(path.join(pcshop, "mock.html"), "<!DOCTYPE html><h1>시안 A</h1>");
  write(path.join(pcshop, ".env"), "X=1");   // 비밀 파일은 화면에서 열리지 않아야 한다   // DB 흔적 없음: 그래도 모니터링 탭이 보여야 한다
  write(path.join(kit, "profile.json"), { name: "점검", photo: "", icon: "" });
  write(path.join(kit, "project-icons.json"), { [shop]: "cart", [pcshop]: "card" });
  const team = path.join(kit, "teams", "acme"); fs.mkdirSync(team, { recursive: true });
  git(team, "init", "-q"); git(team, "remote", "add", "origin", "https://github.com/acme-dev/team-kit.git");
  write(path.join(team, "kit/team.json"), { name: "acme 개발팀", projects: [{ name: "uicheck-shop", url: "https://github.com/acme-dev/uicheck-shop" }], members: [] });
  write(path.join(kit, "watch/uicheck-shop/alerts.md"), "# 감시 기록 2027-01-02 13:00:00 시작\n\n```\n[13:52:10] ⚠ 느린 쿼리\n  1. 평균 230ms (감시 전 평균 30ms) × 5회, 합계 1.15초\n     SELECT * FROM cart WHERE user_id = ?\n     실행 계획: type=ALL rows=5000\n```\n\n```\n[14:20:05] ⚠ 느린 쿼리\n  1. 평균 1.20초 (감시 전 평균 40ms) × 8회, 합계 9.60초\n     SELECT * FROM product WHERE name LIKE ?\n     실행 계획: type=ALL rows=120000\n```\n");
  write(path.join(kit, "alerts/20270102-142130-uicheck-shop.md"), `# 자동 분석: 상품 검색 쿼리 1,200ms로 느려짐\n> 2027-01-02 14:21 · 느린 쿼리 · 프로젝트 ${shop}\n\n## 요약\nLIKE 검색이 인덱스를 못 타요.\n\n### 1. 앞에 %가 붙은 LIKE — 가능성 높음\n`);
  const ws = path.join(kit, "workspace");
  const task = (id, title, dir, state) => {
    write(path.join(ws, id + ".config.json"), { id, task: title, goal: title, agent: "claude", workingDirectory: dir, permission: "test", approvalMode: "none", steps: [] });
    write(path.join(ws, id + ".state.json"), Object.assign({ status: "idle", reviewed: true, updated: "2027-01-02T10:00:00", events: [] }, state));
  };
  // 다른 PC에서 받은 질문 (동기화가 만든 상태)
  task("ws-uc-ask", "결제 실패 시 재고 복구", shop, { status: "waiting", askText: "재고 복구를 언제 할까요?", askChat: true, fromDevice: "노트북A", remoteDevice: "노트북A",
    summary: { text: "다른 PC에서 한 작업", remote: true, answer: "두 가지 방법이 있어요.", replies: ["결제 실패 즉시", "5분마다 배치로"] },
    events: [{ kind: "me", text: "결제가 실패하면 재고를 되돌려 주세요" }, { kind: "summary", answer: "두 가지 방법이 있어요.", remote: true }] });
  // 키트 버튼이 만든 스킬 지시 + 항상 허용한 명령 (경로 끝 / 가 달라도 아이콘이 보여야 한다)
  const mockLine = `\n\n시안: ${path.join(pcshop, "mock.html")}`;
  const goal = "observability-setup 스킬로 이 프로젝트에 지표 수집·모니터링 환경을 붙여줘. 이미 쓰는 도구가 있으면 연결만 해줘.";
  task("ws-uc-obs", "모니터링 환경 만들기", pcshop + "/", { reviewed: false,
    summary: { text: "요약", answer: "**설정 파일을 만들었어요.** 컨테이너는 아직 켜지 않았어요.\n\n- `build.gradle`: Actuator 추가\n- `application.yml`: 지표 노출\n- `monitoring/compose.yml`: Prometheus·Grafana\n\n모니터링 탭에서 켜면 돼요." + mockLine, replies: ["지표 연결해줘", "커밋 메시지 써줘"] },
    events: [{ kind: "me", text: goal }, { kind: "perm", req: "r1", text: "명령 실행: cd /x; cat build.gradle | head; grep -rn \"a|b\" ." }, { kind: "permdone", req: "r1", ok: true, text: "항상 허용했어요" }, { kind: "perm", req: "r2", text: "명령 실행: head -5 a.txt" }, { kind: "permdone", req: "r2", ok: true, text: "항상 허용했어요" },
      { kind: "summary", answer: "**설정 파일을 만들었어요.** 컨테이너는 아직 켜지 않았어요.\n\n- `build.gradle`: Actuator 추가\n- `application.yml`: 지표 노출\n- `monitoring/compose.yml`: Prometheus·Grafana\n\n모니터링 탭에서 켜면 돼요." + mockLine, replies: ["지표 연결해줘", "커밋 메시지 써줘"] }] });
  // 다른 PC에서 실행 중
  task("ws-uc-run", "대시보드 지표 정리", shop, { summary: { text: "다른 PC에서 한 작업", remote: true }, remoteDevice: "노트북B", remoteDeviceId: "pc-b", remoteStatus: "running", remoteAt: Date.now() + 86400000 });
  return { shop, pcshop };
}

/* ---- 가짜 Prometheus: /-/ready 와 query_range ---- */
function fakeProm(port) {
  const s = http.createServer((req, res) => {
    const u = new URL(req.url, "http://x");
    if (u.pathname === "/-/ready") { res.end("ready"); return; }
    const end = Number(u.searchParams.get("end")) || Date.now() / 1000, start = Number(u.searchParams.get("start")) || end - 1800, step = Number(u.searchParams.get("step")) || 60;
    const q = u.searchParams.get("query") || "", vals = [];
    for (let t = start, i = 0; t <= end; t += step, i++) vals.push([t, String((/quantile/.test(q) ? 0.22 : 5) + Math.sin(i / 5) * 0.01)]);
    res.setHeader("Content-Type", "application/json");
    res.end(JSON.stringify({ status: "success", data: { resultType: "matrix", result: [{ metric: {}, values: vals }] } }));
  });
  s.listen(port, "127.0.0.1"); servers.push(s);
}

/* ---- Chrome DevTools Protocol ---- */
async function cdp(wsUrl) {
  const ws = new WebSocket(wsUrl); let id = 0; const wait = new Map();
  await new Promise((res, rej) => { ws.onopen = res; ws.onerror = rej; });
  ws.onmessage = m => { const d = JSON.parse(m.data); if (d.id && wait.has(d.id)) { wait.get(d.id)(d); wait.delete(d.id); } };
  const send = (method, params) => new Promise(res => { const i = ++id; wait.set(i, res); ws.send(JSON.stringify({ id: i, method, params })); });
  return {
    send,
    async eval(expr) {
      const r = await send("Runtime.evaluate", { expression: `(async () => { ${expr} })()`, awaitPromise: true, returnByValue: true, timeout: 20000 });
      if (r.result && r.result.exceptionDetails) throw new Error(r.result.exceptionDetails.exception ? r.result.exceptionDetails.exception.description : r.result.exceptionDetails.text);
      return r.result && r.result.result ? r.result.result.value : undefined;
    },
    close() { ws.close(); }
  };
}

async function main() {
  const chrome = chromePath();
  if (!chrome || typeof WebSocket !== "function") { console.log(`화면 점검 건너뜀: ${!chrome ? "Chrome을 찾지 못했어요 (CHROME_PATH)" : "Node 22 이상이 필요해요"}`); return 2; }
  if (!fs.existsSync(jar)) { console.log(`화면 점검 실패: ${jar} 없음`); return 1; }
  const promPort = await freePort(), uiPort = await freePort(), dbgPort = await freePort();
  fakeProm(promPort);
  fixture(promPort);
  const env = Object.assign({}, process.env, { KIT_HOME_DIR: home });
  delete env.KIT_UI_TOKEN;
  const ui = spawn("java", ["-jar", jar, "ui", "--port", String(uiPort), "--no-open"], { env, stdio: ["ignore", "pipe", "pipe"] }); procs.push(ui);
  let url = "", out = "";
  ui.stdout.on("data", d => { out += d; const m = out.match(/https?:\/\/127\.0\.0\.1:\d+\/\?t=\S+/); if (m) url = m[0]; });
  for (let i = 0; i < 60 && !url; i++) await sleep(500);
  if (!url) throw new Error("키트 화면이 뜨지 않았어요");
  const br = spawn(chrome, ["--headless=new", "--disable-gpu", "--no-first-run", "--no-default-browser-check", `--remote-debugging-port=${dbgPort}`, `--user-data-dir=${path.join(tmp, "chrome")}`, "--window-size=1360,1000", "about:blank"], { stdio: "ignore" }); procs.push(br);
  let target;
  for (let i = 0; i < 40 && !target; i++) { await sleep(250); try { target = (await (await fetch(`http://127.0.0.1:${dbgPort}/json/list`)).json()).find(t => t.type === "page"); } catch (e) { /* 아직 안 뜸 */ } }
  if (!target) throw new Error("Chrome에 연결하지 못했어요");
  const page = await cdp(target.webSocketDebuggerUrl);
  await page.send("Page.enable");
  await page.send("Page.navigate", { url });
  // 첫 화면이 다 그려질 때까지 (상태·태스크·지표)
  await page.eval(`for (let i = 0; i < 80; i++) { if (typeof S !== "undefined" && S && typeof WS !== "undefined" && WS.loaded && typeof $ === "function") break; await new Promise(r => setTimeout(r, 250)); } return true;`);
  await page.eval(`window.confirm = () => { window.__nativeConfirm = true; return false; }; if ($("modal").style.display === "flex") $("modal").style.display = "none"; go("home"); await new Promise(r => setTimeout(r, 1500)); return true;`);
  await page.eval(`for (let i = 0; i < 60; i++) { if (document.querySelectorAll("#alertsWrap .wg-chart").length >= 4) break; await new Promise(r => setTimeout(r, 250)); } return true;`);

  const checks = [
    ["처음 쓰는 사람이 아니면 개인/팀 선택 화면이 안 뜬다", `return $("onboard").hidden === true;`],
    ["선택 기록이 키트(~/.kit/ui-prefs.json)에도 저장된다", `await new Promise(r => setTimeout(r, 800)); await load(); return !!(S.uiPrefs && S.uiPrefs.kitOnboard);`],
    ["팀에 연결돼 있으면 프로젝트가 '팀 · 이름'과 '개인'으로 묶인다", `const h = [...document.querySelectorAll("#homeTasks .ov-pgh")].map(e => e.textContent); return h.some(t => t.includes("팀 · acme")) && h.includes("개인");`],
    ["넣은·태스크 있는 프로젝트만 보인다 (2개)", `return document.querySelectorAll("#homeTasks .ov-proj").length === 2;`],
    ["프로젝트 아이콘이 경로가 조금 달라도 그림으로 보인다", `return document.querySelectorAll("#homeTasks .ov-proj .pj-ic svg").length === 2;`],
    ["내 차례에 질문·검토 태스크가 있고 ⋯ 메뉴가 있다", `const r = document.querySelectorAll("#homeWait .ov-w"); return r.length >= 2 && [...r].every(x => x.querySelector(".ov-more-b"));`],
    ["다른 PC에서 받은 질문에 예상 답 버튼과 답 칸이 있다", `OV.exp = "ws-uc-ask"; $("homeWait").dataset.k = ""; hmTasks(); const w = document.querySelector("#homeWait .ov-w.on"); return !!w && w.querySelectorAll(".ov-chips button").length === 2 && !!w.querySelector("textarea");`],
    ["진행 중에 다른 PC 실행 태스크와 ⋯ 메뉴가 있다", `return !!document.querySelector("#ovRun .ov-row .ov-more-b");`],
    ["⋯ 메뉴에 보관·삭제가 있다", `OV.menu = "ws-uc-ask"; ovRedraw(); const t = document.querySelector("#homeWait .ov-menu"); const ok = !!t && /보관/.test(t.textContent) && /삭제/.test(t.textContent); OV.menu = null; ovRedraw(); return ok;`],
    ["DB 없는 프로젝트도 모니터링 탭이 있다 (탭 2개)", `return document.querySelectorAll("#alertsWrap .mon-tabs button").length === 2;`],
    ["느린 쿼리 줄 오른쪽은 '설정' 버튼이고 줄에 스위치가 없다", `const l = document.querySelector("#alertsWrap .mon-line"); return !!l && [...l.querySelectorAll("button")].some(b => b.textContent.trim() === "설정") && !l.querySelector(".sw");`],
    ["설정 창에 켜기 스위치·기준·간격·p95 목표·그래프 범위가 있다", `wgTargets(MON.dir); const ok = ["tgSw", "tgSlow", "tgInt", "tgP95", "tgRange", "tgStep"].every(id => $(id)); $("modal").style.display = "none"; return ok;`],
    ["지표 대시보드 그래프 4개와 p95 목표 초과 표시", `return document.querySelectorAll("#alertsWrap .wg-chart").length === 4 && !!document.querySelector("#alertsWrap .wg-chart.over");`],
    ["Docker가 꺼져 있어도 컨테이너 칩이 보인다", `for (let i = 0; i < 40 && !document.querySelector("#alertsWrap .mon-ct"); i++) await new Promise(r => setTimeout(r, 250)); return document.querySelectorAll("#alertsWrap .mon-ct button.ct").length === 3;`],
    ["감지한 느린 쿼리가 사람이 읽는 제목과 분석 한 줄로 보인다", `return [...document.querySelectorAll("#alertsWrap .wg-found .tt")].some(e => e.textContent.includes("상품 검색 쿼리"));`],
    ["All Tasks 카드에서 예상 답 버튼으로 바로 답한다", `go("tasks"); await new Promise(r => setTimeout(r, 800)); return document.querySelectorAll(".tk-inline .ov-chips button").length >= 2;`],
    ["보드 카드에 프로젝트 아이콘이 보인다", `return !!document.querySelector(".tk-card .who .pj-ic");`],
    ["대화: 스킬 지시는 접히고 허용 명령은 아이콘 없이 '명령 N개를 허용했어요' 한 줄", `tkOpen("ws-uc-obs"); await new Promise(r => setTimeout(r, 1500)); const s = document.querySelectorAll(".tk-perm summary"); return !!document.querySelector(".tk-msg.mine .tk-skill") && !!document.querySelector(".tk-msg.mine .tk-fold") && s.length === 1 && /^명령 2개를 허용했어요$/.test(s[0].textContent);`],
    ["AI 답의 목록은 한 줄 요약 + 더보기로 접히고, 결론 문장은 그대로", `const d = document.querySelector(".tk-msg:not(.mine) .tk-ans-more"); return !!d && !d.open && /build\.gradle · application\.yml/.test(d.querySelector("summary").textContent) && /설정 파일을 만들었어요/.test(document.querySelector(".tk-msg:not(.mine) .tk-md").textContent);`],
    ["태스크 화면에 장식 아이콘(🔐🔓🙋⏸▣)이 없다", `return !/[🔐🔓🚫🙋⏸▣]/u.test($("tkThread").textContent);`],
    ["답에 나온 파일 경로를 누르면 오른쪽 칸에서 열리고, 비밀 파일은 열지 않는다", `const a = [...document.querySelectorAll(".tk-msg:not(.mine) a.tk-file")].find(x => /mock\.html$/.test(x.textContent)); if (!a) return false; a.click();
      for (let i = 0; i < 20 && !(TK.pv && TK.pv.file); i++) await new Promise(r => setTimeout(r, 150));
      const ok = !!(TK.pv && TK.pv.file && TK.pv.file.kind === "html") && !!document.querySelector("#tkPv iframe[sandbox]") && getComputedStyle($("tkThread")).display !== "none";
      const env = await fetch("/api/ws-file?" + new URLSearchParams({id: "ws-uc-obs", path: a.textContent.replace(/mock\.html$/, ".env")}), {headers: {"X-Kit-Token": TOKEN}});
      tkPvClose(); return ok && env.status === 404;`],
    ["태스크 머리 오른쪽에는 보관·삭제만 있다", `const b = [...document.querySelectorAll("#tkHead .tk-top button:not(.back)")].map(x => x.textContent.trim()); return JSON.stringify(b) === JSON.stringify(["보관", "삭제"]);`],
    ["대화: 내 말은 오른쪽에 내 아이콘·시간, AI 답은 이름·시간", `const me = document.querySelector(".tk-msg.mine"), ai = document.querySelector(".tk-msg:not(.mine) .who b"); return !!me && !!me.querySelector(".av") && !!me.querySelector(".who") && !!ai;`],
    ["입력칸에 보내기 버튼이 없고, 모델·권한은 글자 한 줄 버튼 하나 → 한 메뉴에서 고른다", `if ([...document.querySelectorAll(".tk-cmp button")].some(b => b.textContent.trim() === "보내기")) return false; if (document.querySelectorAll(".tk-cmp .tk-bar button").length !== 1 || !/ · 편집·테스트 허용/.test($("tkPermBtn").textContent)) return false; pmToggle(true); const m = $("tkPermMenu"), hd = [...m.querySelectorAll(".hd")].map(x => x.textContent); const ok = !m.hidden && hd.join() === "모델,권한" && m.querySelectorAll(".it small").length === 4 && m.querySelectorAll(".it.on").length === 2; pmToggle(false); return ok;`],
    ["미리보기는 나란히 보다가 크게 보기(대화 숨김)로 바꿀 수 있다", `TK.pv = {id: "ws-uc-obs", r: {code: 0, configs: []}, ver: 0}; tkPvRender(); const side = !$("tkPv").hidden && getComputedStyle($("tkThread")).display !== "none"; tkPvMax(true); const max = getComputedStyle($("tkThread")).display === "none"; tkPvMax(false); const back = getComputedStyle($("tkThread")).display !== "none"; tkPvClose(); return side && max && back;`],
    ["답이 온 태스크에 '확인 완료' 배너가 없고, 열어 읽으면 검토 필요에서 빠진다", `if (/확인 완료|결과를 확인해 주세요/.test($("tkBody").textContent)) return false; await new Promise(r => setTimeout(r, 2500)); const s = wsFind("ws-uc-obs"); return !!s && s.reviewed === true && !/결과를 확인했어요/.test($("tkBody").textContent);`],
    ["태스크 머리에는 제목과 보관·삭제만 (상태·도구·폴더 칩 없음)", `tkOpen("ws-uc-obs"); await new Promise(r => setTimeout(r, 800)); return !document.querySelector("#tkHead .tk-chip") && !document.querySelector("#tkHead .tk-pill") && document.querySelectorAll("#tkHead .tk-hb").length === 2;`],
    ["예상 답은 입력창에 흐리게 보이고 Tab으로 채운다 (다시 누르면 다음 답)", `tkOpen("ws-uc-obs"); await new Promise(r => setTimeout(r, 800)); const i = $("tkInput"); i.value = ""; TK.bodySig = ""; tkThread && 0; const ph = i.placeholder; const tab = () => i.dispatchEvent(new KeyboardEvent("keydown", {key: "Tab", bubbles: true, cancelable: true})); tab(); const a = i.value; tab(); const b = i.value; i.value = ""; return /^지표 연결해줘/.test(ph) && a === "지표 연결해줘" && b === "커밋 메시지 써줘";`],
    ["프로필: 원을 누르면 사진, 아이콘은 오른쪽, AI 설정은 같은 창 아래에서 펼친다 (상단 '팀 키트' 글자 없음)", `openProfile(); await new Promise(r => setTimeout(r, 200)); const m = $("modalBody"); const ok1 = !/사진 고르기/.test(m.textContent) && !!m.querySelector("label.pf-av input[type=file]") && !!m.querySelector(".pf-top #profIc"); aiEdit("codex"); await new Promise(r => setTimeout(r, 200)); const b = document.querySelector('.pf-ai[data-k="codex"] .pf-ai-b'); const ok2 = b && !b.hidden && !!b.querySelector("select") && !!$("profName"); $("modal").style.display = "none"; return ok1 && ok2 && !$("topSub");`],
    ["기본 선택 상자 대신 키트 메뉴: 눌러 고르면 값과 글자가 바뀌고, 아이콘은 24개", `openProfile(false, "claude"); await new Promise(r => setTimeout(r, 300)); const sel = document.querySelector('.pf-ai[data-k="claude"] select'); const b = sel.nextElementSibling; if (!b || !b.classList.contains("km-btn") || getComputedStyle(sel).display !== "none") return false; b.click(); const m = document.querySelector(".km-menu"); const its = m ? m.querySelectorAll(".it") : []; if (its.length < 2) return false; its[1].click(); const ok = sel.selectedIndex === 1 && b.textContent.includes(sel.selectedOptions[0].textContent) && !document.querySelector(".km-menu"); const n = document.querySelectorAll("#profIc button").length; $("modal").style.display = "none"; const native = [...document.querySelectorAll("select")].filter(s => s.offsetParent !== null).length; return ok && n === 24 && native === 0;`],
    ["보드·Overview 카드에 '확인 완료' 버튼이 없다", `go("home"); await new Promise(r => setTimeout(r, 600)); OV.exp = "ws-uc-obs"; hmTasks(); await new Promise(r => setTimeout(r, 300)); return ![...document.querySelectorAll("button")].some(b => b.textContent.trim() === "확인 완료");`],
    ["설정에서 AI 도구마다 새 태스크 기본 권한을 정하고 저장된다", `go("settings"); await new Promise(r => setTimeout(r, 500)); const rows = document.querySelectorAll("#agentPerms .ap-row"); if (rows.length !== 3) return false;
      const b = [...rows[1].querySelectorAll(".seg button")].find(x => x.textContent === "편집 허용"); b.click(); await new Promise(r => setTimeout(r, 800)); await load(); go("home"); return S.agentPerms.codex === "edit" && S.agentPerms.claude === "test";`],
    ["확인 창이 브라우저 기본 창이 아니라 화면 안에 뜬다", `const p = kitConfirm("점검할까요?"); const box = document.querySelector(".kc-back"); if (box) box.querySelector('button[data-v="0"]').click(); return !!box && (await p) === false && !window.__nativeConfirm;`],
    ["왼쪽 메뉴에 'Shared Skills' 대신 Skills", `return !document.body.innerHTML.includes("Shared Skills");`],
    ["Overview 프로젝트 카드 ⋯ → 목록에서 빼기: 카드·모니터링 탭에서 빠지고 태스크는 보관, 다시 열어도 유지", `go("home"); await new Promise(r => setTimeout(r, 800));
      const d = S.slowWatch.map(w => w.dir).find(x => /uicheck-pcshop/.test(x)) || pjDirs().find(x => /uicheck-pcshop/.test(x));
      const p = pjRemove(d); await new Promise(r => setTimeout(r, 300)); const box = document.querySelector(".kc-back"); if (!box) return false;
      box.querySelector('button[data-v="1"]').click(); await p; await new Promise(r => setTimeout(r, 1200)); $("homeTasks").dataset.k = ""; hmTasks();
      const cards = [...document.querySelectorAll("#homeTasks .ov-proj")].map(e => e.textContent), tabs = [...document.querySelectorAll("#alertsWrap .mon-tabs button")].map(e => e.textContent);
      await load(); return !cards.some(t => t.includes("pcshop")) && cards.length === 1 && !tabs.some(t => t.includes("pcshop")) && !WS.list.some(s => /pcshop/.test(s.config.workingDirectory)) && /pcshop/.test(S.uiPrefs.tkHidden || "");`],
    ["팀 만들기 창: 프로젝트를 고르고 GitHub 아이디로 팀원을 넣는 칸이 있다", `tcOpen(); await new Promise(r => setTimeout(r, 300)); const ok = $("tmTitle").textContent === "팀 만들기" && document.querySelectorAll("#tcProjs .tc-row").length >= 1 && !!$("tmQ") && !!$("tcGo"); tmClose(); return ok;`],
    ["프로젝트 팀원·규칙의 ＋ 새 팀원이 팀 만들기 창을 그 프로젝트를 고른 채로 연다", `TK.proj = pjDirs()[0]; go("pteam"); await new Promise(r => setTimeout(r, 1200)); const b = [...document.querySelectorAll(".nt-new")].find(x => /새 팀원/.test(x.textContent)); if (!b) return false; b.click(); await new Promise(r => setTimeout(r, 300)); const ok = $("tmTitle").textContent === "팀 만들기" && TC.pick.has(tkKey(pjDirs()[0])); tmClose(); go("home"); return ok;`],
    ["프로젝트 카드에 ⋯ 메뉴(아이콘 바꾸기·목록에서 빼기)가 있다", `const d = pjDirs()[0]; OV.pmenu = tkKey(d); ovProjRedraw(); const m = document.querySelector("#homeTasks .ov-menu"); const ok = !!m && /목록에서 빼기/.test(m.textContent); OV.pmenu = null; ovProjRedraw(); return ok;`],
    ["화면 오류가 없다", `return !window.__uiErr;`],
  ];
  await page.eval(`window.__uiErr = null; window.addEventListener("error", e => { window.__uiErr = e.message; }); return true;`);
  let fail = 0;
  for (const [name, js] of checks) {
    let ok = false, why = "";
    try { ok = !!(await page.eval(js)); } catch (e) { why = " · " + String(e.message || e).split("\n")[0]; }
    if (!ok) fail++;
    console.log(`${ok ? "  ✓" : "  ✗"} ${name}${why}`);
  }
  page.close();
  console.log(fail ? `화면 점검 실패: ${checks.length}개 중 ${fail}개` : `화면 점검 통과: ${checks.length}개`);
  return fail ? 1 : 0;
}

main().then(code => { cleanup(); process.exit(code); }, e => { console.log("화면 점검 실패: " + (e.message || e)); cleanup(); process.exit(1); });
