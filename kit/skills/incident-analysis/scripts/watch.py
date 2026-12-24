#!/usr/bin/env python3
"""부하 테스트·측정 중에 DB와 지표를 감시하다가, 느린 쿼리가 생기면 그 자리에서 분석해 알린다.

읽기 전용이다. 지표는 Prometheus 조회 API만, DB는 같은 폴더의 db_query.sh(읽기 전용 세션,
SELECT·SHOW·EXPLAIN만 허용)로만 조회한다. 표준 라이브러리만 쓴다.

하는 일 (간격마다):
  1. 감지: DB 쿼리 통계(MySQL performance_schema, PostgreSQL pg_stat_statements)의 직전 간격 대비
     차이로, 평균 --slow-ms 이상인 쿼리를 찾는다. Prometheus가 있으면 슬로우 쿼리 수·커넥션 대기·5xx도 본다.
  2. 분석: 그 간격에 시간을 가장 많이 쓴 쿼리, 평균 시간(감시 시작 전 평균과 비교), 실행 횟수,
     검사한 행 수, 인덱스 미사용 횟수를 뽑고, 실제 값이 든 예시 쿼리가 있으면 EXPLAIN으로 실행 계획을 본다.
  3. 알림: 한 덩어리로 표준 출력에 쓴다 (AI 도구가 이 출력을 읽고 대화에 알린다).
     그 간격에 앱 계정 실행이 0이면(직접 접속해 돌린 조회) "ℹ 직접 조회"로 기록만 하고, 앱 p95·커넥션 대기·5xx,
     행 락 대기, --long-sec 넘게 실행 중인 쿼리가 함께 있으면 "⚠"로 알린다.
     --targets(WATCH_TARGETS)를 주면 API별 p95와 에러율(--error-rate, WATCH_ERROR_RATE)도 본다.
  4. 기록: --out 폴더에 alerts.md(알림 전체)와 summary.md(감시 전체 구간 상위 쿼리)를 남긴다.

예:
  watch.py --out out/watch-0412 --minutes 10
  watch.py --out out/watch --slow-ms 100 --uri /api/buyer/orders --p95-ms 500

DB 접속은 db_query.sh와 같은 환경 변수(INCIDENT_DB_TYPE, INCIDENT_DB_CNF, INCIDENT_DB_CONTAINER, INCIDENT_DB_NAME)를 쓴다.
MySQL은 INCIDENT_DB_NAME이 감시 대상 DB다. 같은 서버의 다른 DB(테스트 DB 등) 일은 "ℹ [테스트 DB 이름]"으로 기록만 하고
WATCH_TEST_DB=off면 그것도 하지 않는다.
Prometheus 주소: --prom, 없으면 PROM_URL, 없으면 http://localhost:9090. --prom off면 지표 없이 DB만 본다.
"""
import argparse
import json
import os
import re
import signal
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime

HERE = os.path.dirname(os.path.abspath(__file__))
DB_QUERY = os.path.join(HERE, "db_query.sh")
SEP = "#|#"

# 쿼리 통계: 한 줄에 한 쿼리, 열은 SEP로 잇는다 (db_query.sh의 표 출력에서 열을 안전하게 나누려고)
# 열: 키, 쿼리 문장, 실행 횟수, 총 시간(ms), 검사 행, 인덱스 미사용 횟수, 실제 값이 든 예시(없으면 빈 문자열), DB(스키마)
# digest 통계는 (스키마, digest)마다 한 줄이라 키에 스키마를 붙인다
MYSQL_STATS = (
    "SELECT CONCAT_WS('" + SEP + "', CONCAT(IFNULL(SCHEMA_NAME, ''), '/', IFNULL(DIGEST, LEFT(DIGEST_TEXT, 64))), "
    "REPLACE(REPLACE(LEFT(DIGEST_TEXT, 300), CHAR(10), ' '), CHAR(13), ' '), COUNT_STAR, "
    "ROUND(SUM_TIMER_WAIT/1e9, 3), SUM_ROWS_EXAMINED, SUM_NO_INDEX_USED, "
    "IFNULL(REPLACE(REPLACE(LEFT(QUERY_SAMPLE_TEXT, 2000), CHAR(10), ' '), CHAR(13), ' '), ''), IFNULL(SCHEMA_NAME, '')) AS r "
    "FROM performance_schema.events_statements_summary_by_digest "
    "WHERE DIGEST_TEXT IS NOT NULL AND DIGEST_TEXT NOT LIKE '%performance_schema%' "
    # 테스트 DB의 테이블 생성·삭제가 상한(LIMIT)을 차지해 앱 쿼리가 밀려나지 않게 DDL은 조회에서 뺀다 (is_ddl과 같은 목록)
    "AND UPPER(SUBSTRING_INDEX(TRIM(DIGEST_TEXT), ' ', 1)) NOT IN ('CREATE', 'ALTER', 'DROP', 'TRUNCATE', 'RENAME', 'OPTIMIZE') "
    "ORDER BY SUM_TIMER_WAIT DESC LIMIT 400"
)
# 서버 측 prepared statement(useServerPrepStmts=true)면 앱 쿼리는 digest가 아니라 여기에만 쌓인다
MYSQL_PREPARED = (
    "SELECT CONCAT_WS('" + SEP + "', CONCAT('ps:', MD5(SQL_TEXT)), "
    "REPLACE(REPLACE(LEFT(SQL_TEXT, 300), CHAR(10), ' '), CHAR(13), ' '), SUM(COUNT_EXECUTE), "
    "ROUND(SUM(SUM_TIMER_EXECUTE)/1e9, 3), SUM(SUM_ROWS_EXAMINED), SUM(SUM_NO_INDEX_USED), '') AS r "
    "FROM performance_schema.prepared_statements_instances GROUP BY SQL_TEXT "
    "ORDER BY SUM(SUM_TIMER_EXECUTE) DESC LIMIT 200"
)
# 계정별 누적 실행 수: 그 간격에 앱 계정이 쿼리를 했는지 보려고 (Ping·Quit은 연결 유지라 뺀다)
MYSQL_ACCOUNTS = (
    "SELECT CONCAT_WS('" + SEP + "', IFNULL(USER, ''), IFNULL(HOST, ''), SUM(COUNT_STAR)) AS r "
    "FROM performance_schema.events_statements_summary_by_account_by_event_name "
    "WHERE EVENT_NAME NOT IN ('statement/com/Ping', 'statement/com/Quit') GROUP BY USER, HOST"
)
MYSQL_WATCHER = "SELECT SUBSTRING_INDEX(CURRENT_USER(), '@', 1) AS r"
MYSQL_LOCK_WAITS = ("SELECT VARIABLE_VALUE AS r FROM performance_schema.global_status "
                    "WHERE VARIABLE_NAME = 'Innodb_row_lock_waits'")
MYSQL_LONG_RUNNING = (
    "SELECT CONCAT_WS('" + SEP + "', ID, IFNULL(USER, ''), TIME, "
    "REPLACE(REPLACE(LEFT(IFNULL(INFO, ''), 200), CHAR(10), ' '), CHAR(13), ' ')) AS r "
    "FROM information_schema.PROCESSLIST WHERE COMMAND = 'Query' AND TIME >= {sec} AND ID <> CONNECTION_ID()"
)
PG_STATS = (
    "SELECT CONCAT_WS('" + SEP + "', queryid::text, "
    "REPLACE(REPLACE(LEFT(query, 300), CHR(10), ' '), CHR(13), ' '), calls, "
    "ROUND(total_exec_time::numeric, 3), shared_blks_hit + shared_blks_read, 0, '') AS r "
    "FROM pg_stat_statements WHERE query NOT ILIKE '%pg_stat_statements%' "
    "ORDER BY total_exec_time DESC LIMIT 200"
)


def now_str(ts=None):
    return datetime.fromtimestamp(ts or time.time()).strftime("%H:%M:%S")


def fmt_ms(ms):
    return f"{ms / 1000:.2f}초" if ms >= 1000 else f"{ms:.0f}ms" if ms >= 10 else f"{ms:.1f}ms"


def fmt_count(n):
    return f"{n / 1e6:.1f}M" if n >= 1e6 else f"{n / 1e3:.1f}k" if n >= 1e4 else f"{n:.0f}"


# ---------- DB ----------

def run_db(sql):
    """db_query.sh로 읽기 문 하나를 실행하고 (성공 여부, 출력 줄들)을 돌려준다."""
    try:
        p = subprocess.run(["bash", DB_QUERY, sql], capture_output=True, text=True, timeout=30)
    except subprocess.TimeoutExpired:
        return False, ["DB 조회 30초 초과"]
    if p.returncode != 0:
        return False, (p.stderr or p.stdout).strip().splitlines()[-3:]
    return True, p.stdout.splitlines()


def table_rows(lines):
    """mysql --table / psql 출력에서 데이터 줄만 뽑는다 (첫 줄은 열 이름이라 뺀다)."""
    rows, header_seen = [], False
    for line in lines:
        s = line.strip()
        if not s or set(s) <= set("+-|") or re.fullmatch(r"\(\d+ rows?\)", s):
            continue
        if s.startswith("Empty set"):
            break
        if s.startswith("|") and s.endswith("|"):
            s = s[1:-1]
        s = s.strip()
        if not header_seen:
            header_seen = True
            continue
        rows.append(s)
    return rows


# 스키마를 바꾸는 문장(테스트의 create-drop, 앱 시작 때 스키마 자동 수정, 마이그레이션)은 느린 쿼리 대상이 아니다
DDL = re.compile(r"^\s*(CREATE|ALTER|DROP|TRUNCATE|RENAME|OPTIMIZE)\b", re.IGNORECASE)


def is_ddl(text):
    return bool(DDL.match(text or ""))


def scoped_sqls(db_type):
    """쿼리 통계 조회문. PostgreSQL은 접속한 DB만, MySQL은 모든 스키마를 읽고 split_by_db로 나눈다"""
    if db_type == "postgres":
        return [PG_STATS.replace("WHERE query NOT ILIKE", "WHERE dbid = (SELECT oid FROM pg_database WHERE datname = current_database()) AND query NOT ILIKE")]
    return [MYSQL_STATS, MYSQL_PREPARED]


SYSTEM_SCHEMAS = {"mysql", "sys", "performance_schema", "information_schema"}
# 감시 스크립트와 mysql 클라이언트가 스스로 보내는 조회. 앱이 일했는지 볼 때 뺀다
OWN_QUERY = re.compile(r"information_schema|performance_schema|CURRENT_USER|^\s*(SELECT\s+@@|SET\s+SESSION\b|SHOW\b|EXPLAIN\b)",
                       re.IGNORECASE)


def split_by_db(window, app_db):
    """(감시 대상 DB 쿼리, {다른 DB 이름: 쿼리 목록}). 대상 DB(INCIDENT_DB_NAME)를 모르면 모두 대상으로 본다.
    테스트(stylehub_test)처럼 같은 서버의 다른 DB에서 돈 쿼리는 서비스 영향이 아니라서 따로 다룬다"""
    if not app_db:
        return window, {}
    mine, others = [], {}
    for d in window:
        db = d.get("db", "")
        if not db or db == app_db:
            mine.append(d)
        elif db not in SYSTEM_SCHEMAS:
            others.setdefault(db, []).append(d)
    return mine, others


def app_busy(window):
    """이 간격에 감시 대상 DB에서 앱 쿼리가 돌았는지 (감시 스크립트 자신의 조회는 뺌)"""
    return any(d["count"] > 0 and not OWN_QUERY.search(d["text"]) for d in window)


def db_label(name):
    return ("테스트 DB " if "test" in name.lower() else "다른 DB ") + name


def test_db_on():
    """WATCH_TEST_DB=off면 감시 대상이 아닌 DB(테스트 DB 등)의 일은 알리지 않는다. 기본은 표시만"""
    return os.environ.get("WATCH_TEST_DB", "on").strip().lower() not in ("off", "false", "0", "no")


def snapshot(db_type):
    """쿼리별 누적 통계. {키: dict}. 조회 실패면 (None, 이유)."""
    sqls = scoped_sqls(db_type)
    stats, errors = {}, []
    for sql in sqls:
        ok, lines = run_db(sql)
        if not ok:
            errors.append(" ".join(lines))
            continue
        for row in table_rows(lines):
            parts = row.split(SEP)
            # 열은 7개(MySQL 쿼리 통계는 DB 열까지 8개). 더 많으면 문장에 구분자가 든 감시 스크립트 자신의 조회라 건너뛴다
            if len(parts) < 6 or len(parts) > 8 or is_ddl(parts[1]):
                continue
            try:
                stats[parts[0]] = {
                    "text": parts[1].strip(), "count": float(parts[2] or 0), "ms": float(parts[3] or 0),
                    "rows": float(parts[4] or 0), "noidx": float(parts[5] or 0),
                    "sample": (parts[6] if len(parts) > 6 else "").strip(),
                    "db": (parts[7] if len(parts) > 7 else "").strip(),
                }
            except ValueError:
                continue
    if not stats and errors:
        return None, errors[0]
    return stats, None


def delta(before, after):
    """두 스냅숏 사이에 실행된 쿼리별 차이. 총 시간 큰 순."""
    out = []
    for key, a in after.items():
        b = before.get(key, {"count": 0, "ms": 0, "rows": 0, "noidx": 0})
        cnt = a["count"] - b["count"]
        if cnt < 0:  # 통계가 초기화됨 (서버 재시작 등): 지금 값을 그대로 차이로 본다
            b, cnt = {"count": 0, "ms": 0, "rows": 0, "noidx": 0}, a["count"]
        if cnt <= 0:
            continue
        ms = a["ms"] - b["ms"]
        out.append({"key": key, "text": a["text"], "sample": a["sample"], "db": a.get("db", ""), "count": cnt, "ms": ms,
                    "avg": ms / cnt, "rows": a["rows"] - b["rows"], "noidx": a["noidx"] - b["noidx"]})
    return sorted(out, key=lambda d: d["ms"], reverse=True)


# ---------- 직접 조회 판별 ----------
# 앱을 거치지 않고 DB에 바로 접속해 돌린 조회(분석·확인용)는 실행한 사람이 이미 알고 고칠 코드도 없다.
# 그 간격에 앱 계정 실행이 0이면 직접 조회로 보고 분석을 건너뛴다. 모르면 앱 쿼리로 본다 (알림을 놓치지 않게).

def account_counts(db_type):
    """{(user, host): 누적 실행 수}. MySQL이 아니거나 조회 실패면 None."""
    if db_type != "mysql":
        return None
    ok, lines = run_db(MYSQL_ACCOUNTS)
    if not ok:
        return None
    out = {}
    for row in table_rows(lines):
        parts = row.split(SEP)
        if len(parts) == 3:
            try:
                out[(parts[0].strip(), parts[1].strip())] = float(parts[2] or 0)
            except ValueError:
                continue
    return out


def single_value(sql):
    ok, lines = run_db(sql)
    rows = table_rows(lines) if ok else []
    return rows[0].strip() if rows else None


def is_app_account(user, app_users, watcher):
    if not user:
        return False  # 이벤트 스케줄러 같은 내부 스레드
    if app_users:
        return user in app_users
    return user != watcher


def app_statements(before, after, app_users, watcher):
    """두 시점 사이 앱 계정의 실행 수. 계산할 수 없으면 None (앱 쿼리로 본다)."""
    if before is None or after is None:
        return None
    total = 0.0
    for key, n in after.items():
        if is_app_account(key[0], app_users, watcher):
            d = n - before.get(key, 0)
            total += d if d >= 0 else n
    return total


def is_direct_only(app_n, impact):
    """앱 계정 실행이 확실히 0이고, 앱 영향 신호가 없으면 직접 조회로 본다."""
    return app_n == 0 and not impact


def long_running(sec):
    ok, lines = run_db(MYSQL_LONG_RUNNING.format(sec=int(sec)))
    out = []
    for row in table_rows(lines) if ok else []:
        parts = row.split(SEP)
        if len(parts) == 4:
            out.append({"id": parts[0].strip(), "user": parts[1].strip(), "time": parts[2].strip(),
                        "info": parts[3].strip()})
    return out


_PLANS = {}


def explain(sample, db_type):
    """실제 값이 든 예시 쿼리의 실행 계획 한 줄 요약 (같은 쿼리는 한 번만 조회). 못 보면 이유를 돌려준다."""
    if sample not in _PLANS:
        _PLANS[sample] = _explain(sample, db_type)
    return _PLANS[sample]


def _explain(sample, db_type):
    if not sample:
        return "예시 쿼리 없음 (값이 ?로만 남아 EXPLAIN 못 함)"
    if not re.match(r"\s*(SELECT|WITH)\b", sample, re.I):
        return "SELECT가 아니라 EXPLAIN 안 함"
    if sample.rstrip().endswith("...") or ";" in sample:
        return "예시 쿼리가 잘렸거나 여러 문장이라 EXPLAIN 안 함"
    ok, lines = run_db("EXPLAIN " + sample.strip())
    if not ok:
        return "EXPLAIN 실패: " + " ".join(lines)[:150]
    if db_type == "postgres":
        plan = [l.strip() for l in lines if "cost=" in l]
        if not plan:
            return "실행 계획 없음"
        hint = " → 전체 스캔" if any("Seq Scan" in p for p in plan) else ""
        return " / ".join(plan[:2])[:200] + hint
    # MySQL --table: 열 이름 줄과 데이터 줄
    cells = [[c.strip() for c in l.strip().strip("|").split("|")] for l in lines
             if l.strip().startswith("|")]
    if len(cells) < 2:
        return "실행 계획 없음"
    head, notes = cells[0], []
    for row in cells[1:]:
        r = dict(zip(head, row))
        t = r.get("type", "?")
        notes.append(f"{r.get('table', '?')}: type={t} key={r.get('key', '?')} rows={r.get('rows', '?')}"
                     + (f" {r['Extra']}" if r.get("Extra") and r["Extra"] != "NULL" else ""))
    text = "; ".join(notes)
    if any("type=ALL" in n for n in notes):
        text += " → 전체 스캔"
    if "filesort" in text or "temporary" in text:
        text += " → 정렬·임시 테이블"
    return text[:300]


# ---------- Prometheus ----------

PROM_CHECKS = [
    # (이름, PromQL, 기준): 값이 기준보다 크면 알린다
    ("슬로우 쿼리 증가", "sum(increase(mysql_global_status_slow_queries[1m]))", 0),
    ("커넥션 대기", "max(hikaricp_connections_pending)", 0),
    ("커넥션 획득 타임아웃", "sum(increase(hikaricp_connections_timeout_total[1m]))", 0),
    ("5xx 응답", 'sum(rate(http_server_requests_seconds_count{status=~"5.."}[1m]))', 0),
]


def prom_value(url, query):
    full = f"{url.rstrip('/')}/api/v1/query?{urllib.parse.urlencode({'query': query})}"
    with urllib.request.urlopen(full, timeout=10) as res:
        body = json.load(res)
    result = body.get("data", {}).get("result", [])
    if not result:
        return None
    v = float(result[0]["value"][1])
    return None if v != v else v


SLOW_QUERY_CHECK = PROM_CHECKS[0][0]   # 직접 조회 자체로도 오르므로 앱 영향 신호로 치지 않는다


def parse_targets(text):
    """'GET:/api/a=300,POST:/api/b=800' → [(메서드, URI, ms)]. 형식이 틀린 항목은 건너뛴다."""
    out = []
    for item in (text or "").split(","):
        item = item.strip()
        if "=" not in item or ":" not in item:
            continue
        left, ms = item.rsplit("=", 1)
        method, uri = left.split(":", 1)
        try:
            out.append((method.strip().upper(), uri.strip(), float(ms)))
        except ValueError:
            continue
    return out


def target_checks(targets, error_rate):
    """API별 p95·에러율(%) 확인 항목"""
    checks = []
    for method, uri, ms in targets:
        sel = 'uri="%s",method="%s"' % (uri, method)
        checks.append((f"{method} {uri} p95 (목표 {ms:.0f}ms)",
                       "histogram_quantile(0.95, sum by (le) (rate(http_server_requests_seconds_bucket{%s}[30s])))" % sel,
                       ms / 1000))
        if error_rate is not None:
            checks.append((f"{method} {uri} 에러율 (목표 {error_rate:g}% 미만)",
                           'sum(rate(http_server_requests_seconds_count{%s,status=~"5.."}[1m])) '
                           '/ sum(rate(http_server_requests_seconds_count{%s}[1m])) * 100' % (sel, sel),
                           error_rate))
    return checks


def prom_alerts(url, args, state):
    checks = list(PROM_CHECKS)
    if args.uri and args.p95_ms:
        q = ('histogram_quantile(0.95, sum by (le) (rate(http_server_requests_seconds_bucket{uri="%s"}[30s])))'
             % args.uri)
        checks.append((f"{args.uri} p95 (기준 {args.p95_ms:.0f}ms)", q, args.p95_ms / 1000))
    checks += target_checks(parse_targets(args.targets), args.error_rate)
    found = []
    for name, q, limit in checks:
        try:
            v = prom_value(url, q)
        except (urllib.error.URLError, OSError, ValueError) as e:
            if not state.get("prom_warned"):
                print(f"[{now_str()}] Prometheus 조회 실패 ({url}): {e}. 지표 없이 DB만 감시합니다", flush=True)
                state["prom_warned"] = True
            return []
        if v is not None and v > limit:
            if time.time() - state.get("metric_" + name, 0) < args.cooldown:
                continue  # 같은 지표를 간격마다 반복해서 알리지 않는다
            state["metric_" + name] = time.time()
            shown = (fmt_ms(v * 1000) if "p95" in name else f"{v:.1f}%" if "에러율" in name
                     else f"{v:.2f}/초" if "5xx" in name else f"{v:.0f}")
            found.append(f"{name} {shown}")
    return found


# ---------- 감시 ----------

def describe(d, base):
    b = base.get(d["key"])
    before = ""
    if b and b["count"] > 0:
        before = f" (감시 전 평균 {fmt_ms(b['ms'] / b['count'])})"
    extra = f", 검사 행 {fmt_count(d['rows'])}" if d["rows"] else ""
    if d["noidx"]:
        extra += f", 인덱스 미사용 {d['noidx']:.0f}회"
    return f"평균 {fmt_ms(d['avg'])}{before} × {d['count']:.0f}회, 합계 {fmt_ms(d['ms'])}{extra}\n     {d['text']}"


def report_block(title, rows, base, db_type, top, with_explain):
    lines = [title]
    for i, d in enumerate(rows[:top], 1):
        lines.append(f"  {i}. {describe(d, base)}")
        if with_explain:
            lines.append(f"     실행 계획: {explain(d['sample'], db_type)}")
    return lines


def report_others(others, signals, args, base, db_type, app_db, last_alert, alerts_path, tick_start):
    """감시 대상이 아닌 DB(테스트 DB 등)의 느린 쿼리·락 대기를 "ℹ [테스트 DB 이름]"으로 기록만 한다 (AI 분석 안 함)"""
    for name, rows in sorted(others.items()):
        slow = [d for d in rows if d["avg"] >= args.slow_ms
                and time.time() - last_alert.get(d["key"], 0) >= args.cooldown]
        if not slow and not signals:
            continue
        what = ([f"느린 쿼리 {len(slow)}종 (평균 {args.slow_ms:.0f}ms 이상)"] if slow else []) + signals
        head = (f"[{now_str()}] ℹ [{db_label(name)}] " + ", ".join(what)
                + f" (감시 대상 {app_db} 밖 → 분석 안 함, 끄려면 WATCH_TEST_DB=off)")
        body = report_block(f"  {now_str(tick_start)}~{now_str()} 사이 {name}에서 "
                            + ("느린 쿼리:" if slow else "시간을 가장 많이 쓴 쿼리:"),
                            slow or rows, base, db_type, args.top, with_explain=False)
        text = "\n".join([head] + body)
        print(text, flush=True)
        with open(alerts_path, "a", encoding="utf-8") as f:
            f.write("```\n" + text + "\n```\n\n")
        for d in slow:
            last_alert[d["key"]] = time.time()
        signals = []   # 락 대기는 서버 전체 값이라 한 번만 적는다


def main():
    p = argparse.ArgumentParser(description="측정 중 느린 쿼리 감시 (읽기 전용)")
    p.add_argument("--out", required=True, help="기록 폴더 (alerts.md, summary.md)")
    p.add_argument("--interval", type=float, default=15, help="확인 간격(초), 기본 15")
    p.add_argument("--minutes", type=float, default=30, help="최대 감시 시간(분), 기본 30. Ctrl+C로 언제든 끝낼 수 있음")
    p.add_argument("--slow-ms", type=float, default=200, help="이 평균 시간 이상인 쿼리를 느린 쿼리로 봄 (기본 200ms)")
    p.add_argument("--top", type=int, default=3, help="알림마다 보여 줄 쿼리 수 (기본 3)")
    p.add_argument("--cooldown", type=float, default=60, help="같은 쿼리를 다시 알리기까지 기다릴 초 (기본 60)")
    p.add_argument("--uri", help="p95를 볼 API 경로 (예: /api/buyer/orders)")
    p.add_argument("--p95-ms", type=float, help="--uri의 p95가 이 값을 넘으면 알림")
    p.add_argument("--prom", default=os.environ.get("PROM_URL", "http://localhost:9090"),
                   help="Prometheus 주소, off면 지표를 보지 않음")
    p.add_argument("--targets", default=os.environ.get("WATCH_TARGETS"),
                   help="API별 p95 목표 (예: GET:/api/a=300,POST:/api/b=800). 없으면 WATCH_TARGETS")
    p.add_argument("--error-rate", type=float,
                   default=float(os.environ["WATCH_ERROR_RATE"]) if os.environ.get("WATCH_ERROR_RATE") else None,
                   help="--targets API의 5xx 비율(%%)이 이 값을 넘으면 알림. 없으면 WATCH_ERROR_RATE")
    p.add_argument("--app-users", default=os.environ.get("WATCH_APP_DB_USER", ""),
                   help="앱이 쓰는 DB 계정 (쉼표로 여러 개). 없으면 감시 계정이 아닌 계정을 모두 앱으로 봄")
    p.add_argument("--long-sec", type=float, default=30, help="이 시간(초) 넘게 실행 중인 쿼리가 있으면 알림 (기본 30)")
    p.add_argument("--once", action="store_true", help="한 간격만 보고 끝냄 (설정 확인용)")
    args = p.parse_args()
    app_users = {u.strip() for u in args.app_users.split(",") if u.strip()}

    db_type = "postgres" if os.environ.get("INCIDENT_DB_TYPE", "mysql").lower() in ("postgres", "postgresql", "pg") else "mysql"
    os.makedirs(args.out, exist_ok=True)
    alerts_path = os.path.join(args.out, "alerts.md")
    summary_path = os.path.join(args.out, "summary.md")

    base, err = snapshot(db_type)
    if base is None:
        sys.exit(f"DB 쿼리 통계를 읽지 못함: {err}\n"
                 + ("pg_stat_statements 확장이 켜져 있는지 확인하세요" if db_type == "postgres"
                    else "performance_schema가 켜져 있고 접속 계정에 SELECT 권한이 있는지 확인하세요"))
    started = time.time()
    with open(alerts_path, "w", encoding="utf-8") as f:
        f.write(f"# 감시 기록 {datetime.now():%Y-%m-%d %H:%M:%S} 시작\n\n"
                f"- 기준: 평균 {args.slow_ms:.0f}ms 이상 쿼리, 간격 {args.interval:.0f}초, DB {db_type}\n\n")
    print(f"[{now_str()}] 감시 시작: 쿼리 {len(base)}종 기준값 저장, {args.interval:.0f}초마다 확인, "
          f"평균 {args.slow_ms:.0f}ms 이상이면 알림. 기록: {args.out}", flush=True)

    stop = {"now": False}
    signal.signal(signal.SIGINT, lambda *_: stop.update(now=True))
    signal.signal(signal.SIGTERM, lambda *_: stop.update(now=True))

    prev, state, last_alert, alert_count = base, {}, {}, 0
    app_db = os.environ.get("INCIDENT_DB_NAME", "").strip() if db_type == "mysql" else ""
    watcher = single_value(MYSQL_WATCHER) if db_type == "mysql" else None
    prev_acc = account_counts(db_type)
    prev_locks = single_value(MYSQL_LOCK_WAITS) if db_type == "mysql" else None
    long_seen = set()
    deadline = started + args.minutes * 60
    while not stop["now"] and time.time() < deadline:
        tick_start = time.time()
        if not args.once:
            while not stop["now"] and time.time() < tick_start + args.interval:
                time.sleep(0.5)
        if stop["now"]:
            break
        cur, err = snapshot(db_type)
        if cur is None:
            print(f"[{now_str()}] DB 조회 실패: {err}", flush=True)
            continue
        window, others = split_by_db(delta(prev, cur), app_db)
        slow = [d for d in window if d["avg"] >= args.slow_ms
                and time.time() - last_alert.get(d["key"], 0) >= args.cooldown]
        other_signals = []
        metrics = [] if args.prom == "off" else prom_alerts(args.prom, args, state)

        cur_acc = account_counts(db_type)
        app_n = app_statements(prev_acc, cur_acc, app_users, watcher)
        prev_acc = cur_acc
        impact = [m for m in metrics if not m.startswith(SLOW_QUERY_CHECK)]
        if db_type == "mysql":
            locks = single_value(MYSQL_LOCK_WAITS)
            try:
                lock_d = float(locks) - float(prev_locks)
            except (TypeError, ValueError):
                lock_d = 0
            prev_locks = locks
            if lock_d > 0:
                # 락 대기 수는 서버 전체 값이라 DB로 나눌 수 없다. 대상 DB에서 앱이 쉬고 다른 DB만 일했으면 그쪽 일로 본다
                if others and not app_busy(window):
                    other_signals.append(f"행 락 대기 {lock_d:.0f}건")
                else:
                    impact.append(f"행 락 대기 {lock_d:.0f}건")
            longs = [q for q in long_running(args.long_sec) if q["id"] not in long_seen]
            if longs:
                long_seen.update(q["id"] for q in longs)
                impact.append(f"{args.long_sec:.0f}초 넘게 실행 중인 쿼리 {len(longs)}개 ("
                              + "; ".join(f"{q['user']} {q['time']}초 {q['info'][:80]}" for q in longs[:2]) + ")")

        if others and test_db_on():
            report_others(others, other_signals, args, base, db_type, app_db, last_alert, alerts_path, tick_start)

        if (slow or metrics) and is_direct_only(app_n, impact):
            head = (f"[{now_str()}] ℹ 직접 조회: "
                    + ", ".join(([f"느린 쿼리 {len(slow)}종"] if slow else []) + metrics)
                    + " (이 간격에 앱 계정 실행 0, 앱 영향 없음 → 분석 생략)")
            body = report_block("  " + now_str(tick_start) + "~" + now_str() + " 사이:", slow or window,
                                base, db_type, args.top, with_explain=False)
            text = "\n".join([head] + body)
            print(text, flush=True)
            with open(alerts_path, "a", encoding="utf-8") as f:
                f.write("```\n" + text + "\n```\n\n")
            for d in slow:
                last_alert[d["key"]] = time.time()
        elif slow or metrics or impact:
            alert_count += 1
            signals = metrics + [m for m in impact if m not in metrics]
            head = f"[{now_str()}] ⚠ " + ", ".join(
                ([f"느린 쿼리 {len(slow)}종 (평균 {args.slow_ms:.0f}ms 이상)"] if slow else []) + signals)
            if app_n == 0:
                head += " (직접 조회지만 앱 영향 신호 있음)"
            rows = slow or window
            body = report_block(f"  {now_str(tick_start)}~{now_str()} 사이 "
                                + ("느린 쿼리:" if slow else "시간을 가장 많이 쓴 쿼리:"),
                                rows, base, db_type, args.top, with_explain=True)
            if not rows:
                body = ["  이 간격에 실행된 쿼리 없음 (지표만 이상: 앱·커넥션 풀 쪽을 먼저 보세요)"]
            text = "\n".join([head] + body)
            print(text, flush=True)
            with open(alerts_path, "a", encoding="utf-8") as f:
                f.write("```\n" + text + "\n```\n\n")
            for d in slow:
                last_alert[d["key"]] = time.time()
        prev = cur
        if args.once:
            break

    final, _ = snapshot(db_type)
    total, _ = split_by_db(delta(base, final or prev), app_db)
    secs = time.time() - started
    lines = [f"# 감시 요약 ({now_str(started)}~{now_str()}, {secs / 60:.1f}분)", "",
             f"- 알림 {alert_count}번 (자세한 내용: alerts.md)",
             f"- 감시 동안 실행된 쿼리 {len(total)}종, 실행 {sum(d['count'] for d in total):.0f}회", "", "```"]
    lines += report_block("감시 구간 전체에서 시간을 가장 많이 쓴 쿼리:", total, base, db_type, 5,
                          with_explain=False)
    lines += ["```", "", "주의: DB 쿼리 통계 차이로 계산한 값이다. 감시와 상관없는 다른 요청이 섞였을 수 있다."]
    with open(summary_path, "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")
    print(f"[{now_str()}] 감시 끝: 알림 {alert_count}번, 요약 {summary_path}", flush=True)


if __name__ == "__main__":
    main()
