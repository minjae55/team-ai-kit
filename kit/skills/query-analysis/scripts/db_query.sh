#!/usr/bin/env bash
# 읽기 전용 DB 조회 (MySQL, PostgreSQL). 읽기 문 하나만 허용한다.
# (incident-analysis 스킬의 db_query.sh와 같은 파일. 접속 설정 환경 변수도 같아서 프로젝트 설정 하나로 두 스킬이 함께 쓴다)
# 세션을 읽기 전용으로 열고, 10초 넘는 문장은 끊는다.
#
# 사용: db_query.sh "SHOW FULL PROCESSLIST"            (MySQL)
#       db_query.sh "SELECT * FROM pg_stat_activity"   (PostgreSQL)
#
# 접속 설정 (환경 변수, 프로젝트 AGENTS.md에 적힌 값을 쓴다):
#   INCIDENT_DB_TYPE       mysql(기본) 또는 postgres
#   INCIDENT_DB_CNF        접속 정보 파일 경로. "user=..." "password=..." 줄이 있는 파일(MySQL은 .my.cnf 그대로).
#                          스크립트만 읽고 화면에 내용을 출력하지 않는다
#   INCIDENT_DB_CONTAINER  DB가 도는 docker 컨테이너 이름 (있으면 docker exec로 실행)
#   INCIDENT_DB_NAME       DB 이름 (PostgreSQL은 사실상 필수)
#   INCIDENT_DB_HOST/PORT  접속 호스트·포트 (선택)
set -euo pipefail

sql="${1:-}"
[ -n "$sql" ] || { echo "사용: db_query.sh \"<SQL>\"" >&2; exit 2; }
db_type="$(printf '%s' "${INCIDENT_DB_TYPE:-mysql}" | tr '[:upper:]' '[:lower:]')"
case "$db_type" in
  mysql|mariadb) db_type=mysql ;;
  postgres|postgresql|pg) db_type=postgres ;;
  *) echo "INCIDENT_DB_TYPE은 mysql 또는 postgres 입니다 (지금: $db_type)" >&2; exit 2 ;;
esac

# --- 안전 검사 (DB 공통) ---
trimmed="$(printf '%s' "$sql" | sed -E 's/^[[:space:]]+//; s/[[:space:];]+$//')"
upper="$(printf '%s' "$trimmed" | tr '[:lower:]' '[:upper:]')"
first="$(printf '%s' "$upper" | awk '{print $1}')"
case "$first" in
  SELECT|SHOW|EXPLAIN|DESC|DESCRIBE|WITH) ;;
  *) echo "거부: 읽기 문(SELECT/SHOW/EXPLAIN/DESC/WITH)만 허용됩니다" >&2; exit 3 ;;
esac
if printf '%s' "$trimmed" | grep -q ';'; then
  echo "거부: 문장은 하나만 허용됩니다 (; 금지)" >&2; exit 3
fi
# 키워드 검사는 따옴표 안 문자열('ALTER%' 같은 검색어)을 빼고 한다
no_literals="$(printf '%s' "$upper" | sed -E "s/'[^']*'//g")"
if printf '%s' "$no_literals" | grep -Eqw 'INSERT|UPDATE|DELETE|DROP|ALTER|TRUNCATE|GRANT|REVOKE|RENAME|LOAD|HANDLER|CALL|CREATE|MERGE'; then
  echo "거부: 쓰기·변경 키워드가 들어 있습니다" >&2; exit 3
fi
if printf '%s' "$upper" | grep -Eq 'EXPLAIN[[:space:]]+ANALYZE|EXPLAIN[[:space:]]*\([^)]*ANALYZE|INTO[[:space:]]+(OUT|DUMP)FILE|FOR[[:space:]]+(NO[[:space:]]+KEY[[:space:]]+)?UPDATE|FOR[[:space:]]+(KEY[[:space:]]+)?SHARE|LOCK[[:space:]]+IN[[:space:]]+SHARE|SLEEP[[:space:]]*\(|BENCHMARK[[:space:]]*\('; then
  echo "거부: 쿼리를 실제 실행하거나 락을 잡거나 파일을 쓰는 구문은 허용되지 않습니다" >&2; exit 3
fi
# --- PostgreSQL 추가 검사: psql 메타 명령(\! 등), 서버 상태를 바꾸거나 파일·외부에 접근하는 함수 ---
if [ "$db_type" = postgres ]; then
  if printf '%s' "$trimmed" | grep -qF '\'; then
    echo "거부: psql 메타 명령(백슬래시)은 허용되지 않습니다. 테이블·인덱스 정보는 pg_indexes, information_schema로 조회하세요" >&2; exit 3
  fi
  if printf '%s' "$no_literals" | grep -Eqw 'COPY|VACUUM|REINDEX|CLUSTER|COMMENT|REFRESH|LISTEN|NOTIFY|DO|PREPARE|EXECUTE|DISCARD|RESET|SET|LOCK'; then
    echo "거부: 상태를 바꾸는 키워드가 들어 있습니다" >&2; exit 3
  fi
  if printf '%s' "$upper" | grep -Eq '(PG_SLEEP[A-Z_]*|PG_TERMINATE_BACKEND|PG_CANCEL_BACKEND|SET_CONFIG|PG_READ_FILE|PG_READ_BINARY_FILE|PG_LS_DIR|PG_STAT_FILE|LO_IMPORT|LO_EXPORT|DBLINK[A-Z_]*|PG_RELOAD_CONF|PG_ROTATE_LOGFILE|PG_ADVISORY[A-Z_]*|NEXTVAL|SETVAL|TXID_CURRENT|PG_STAT_RESET[A-Z_]*|PG_STAT_STATEMENTS_RESET)[[:space:]]*\('; then
    echo "거부: 서버 상태를 바꾸거나 파일·외부에 접근하는 함수는 허용되지 않습니다" >&2; exit 3
  fi
fi

# --- eval 모드: 장애 당시 기록해 둔 결과를 돌려준다 (안전 검사는 위에서 똑같이 거친다) ---
# KIT_EVAL_FIXTURES/db.tsv 각 줄: "키워드1,키워드2<TAB>결과파일" — 키워드가 모두 SQL에 있으면 그 파일을 출력
if [ -n "${KIT_EVAL_FIXTURES:-}" ]; then
  rules="$KIT_EVAL_FIXTURES/db.tsv"
  if [ -f "$rules" ]; then
    while IFS=$'\t' read -r keys file; do
      [ -z "$keys" ] && continue
      hit=1
      IFS=',' read -ra ks <<< "$keys"
      for k in "${ks[@]}"; do
        printf '%s' "$upper" | grep -qiF -- "$k" || { hit=0; break; }
      done
      if [ "$hit" = 1 ]; then cat "$KIT_EVAL_FIXTURES/$file"; exit 0; fi
    done < "$rules"
  fi
  if [ "$db_type" = postgres ]; then echo "(0 rows)"; else echo "Empty set (이 시점에 해당하는 결과 없음)"; fi
  exit 0
fi

# --- 접속 정보 ---
cnf="${INCIDENT_DB_CNF:-}"
[ -n "$cnf" ] && [ -f "$cnf" ] || { echo "INCIDENT_DB_CNF에 접속 정보 파일 경로를 지정하세요 (프로젝트 AGENTS.md 참고)" >&2; exit 4; }
# Windows 줄 끝(CRLF)의 \r을 제거하고 읽는다
get() { tr -d '\r' < "$cnf" | awk -F= -v k="$1" '$1~"^[[:space:]]*"k"[[:space:]]*$"{sub(/^[^=]*=[[:space:]]*/,""); gsub(/^["'\'']|["'\'']$/,""); print; exit}'; }
db_user="$(get user)"; db_pass="$(get password)"
[ -n "$db_user" ] || { echo "접속 정보 파일에 user가 없습니다" >&2; exit 4; }

if [ "$db_type" = postgres ]; then
  # 서버가 읽기 전용·10초 제한을 강제하도록 접속 옵션으로 넘긴다 (문장 안의 SET으로 풀 수 없음)
  pg_opts="-c default_transaction_read_only=on -c statement_timeout=10000"
  pg_args=(-X -q -v ON_ERROR_STOP=1 -P pager=off -U "$db_user")
  [ -n "${INCIDENT_DB_NAME:-}" ] && pg_args+=(-d "$INCIDENT_DB_NAME")
  [ -n "${INCIDENT_DB_HOST:-}" ] && pg_args+=(-h "$INCIDENT_DB_HOST" -p "${INCIDENT_DB_PORT:-5432}")
  if [ -n "${INCIDENT_DB_CONTAINER:-}" ]; then
    # 비밀번호는 환경 변수로만 넘긴다 (명령줄·화면에 남기지 않음)
    PGPASSWORD="$db_pass" PGOPTIONS="$pg_opts" docker exec -i -e PGPASSWORD -e PGOPTIONS "$INCIDENT_DB_CONTAINER" \
      psql "${pg_args[@]}" -c "$trimmed"
  elif command -v psql >/dev/null; then
    PGPASSWORD="$db_pass" PGOPTIONS="$pg_opts" psql "${pg_args[@]}" -c "$trimmed"
  else
    echo "psql 클라이언트도, INCIDENT_DB_CONTAINER 설정도 없습니다" >&2; exit 4
  fi
  exit $?
fi

full_sql="SET SESSION TRANSACTION READ ONLY; SET SESSION MAX_EXECUTION_TIME=10000; $trimmed;"
db_args=(--user="$db_user" --table)
[ -n "${INCIDENT_DB_NAME:-}" ] && db_args+=(--database="$INCIDENT_DB_NAME")
[ -n "${INCIDENT_DB_HOST:-}" ] && db_args+=(--host="$INCIDENT_DB_HOST" --port="${INCIDENT_DB_PORT:-3306}")

if [ -n "${INCIDENT_DB_CONTAINER:-}" ]; then
  # 비밀번호는 환경 변수로만 넘긴다 (명령줄·화면에 남기지 않음)
  MYSQL_PWD="$db_pass" docker exec -i -e MYSQL_PWD "$INCIDENT_DB_CONTAINER" \
    mysql "${db_args[@]}" -e "$full_sql" 2> >(grep -v 'Using a password' >&2)
elif command -v mysql >/dev/null; then
  mysql --defaults-extra-file="$cnf" --table ${INCIDENT_DB_NAME:+--database="$INCIDENT_DB_NAME"} -e "$full_sql"
else
  echo "mysql 클라이언트도, INCIDENT_DB_CONTAINER 설정도 없습니다" >&2; exit 4
fi
