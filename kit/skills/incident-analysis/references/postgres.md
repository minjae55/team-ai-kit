# PostgreSQL에서 장애 분석

프로젝트 `AGENTS.md`에 `INCIDENT_DB_TYPE=postgres`가 있으면 `checklist.md`의 MySQL 조회 대신 이 문서를 쓴다. psql 메타 명령(백슬래시)은 스크립트가 막는다.

## DB 조회 (db_query.sh)
| 목적 | SQL |
|---|---|
| 지금 실행 중인 쿼리 | `SELECT pid, usename, state, wait_event_type, wait_event, now() - query_start AS running, LEFT(query, 150) AS q FROM pg_stat_activity WHERE state <> 'idle' AND pid <> pg_backend_pid() ORDER BY query_start` |
| 오래 열린 트랜잭션 | `SELECT pid, usename, state, now() - xact_start AS xact_age, LEFT(query, 150) AS q FROM pg_stat_activity WHERE xact_start IS NOT NULL ORDER BY xact_start LIMIT 10` — `idle in transaction`이 오래 있으면 락을 쥔 채 멈춘 트랜잭션이다 |
| 락 대기 관계 | `SELECT a.pid AS waiting_pid, pg_blocking_pids(a.pid) AS blocked_by, now() - a.query_start AS waiting, LEFT(a.query, 120) AS q FROM pg_stat_activity a WHERE cardinality(pg_blocking_pids(a.pid)) > 0` |
| 막고 있는 쪽 | 위 결과의 `blocked_by` pid로 `SELECT pid, state, now() - xact_start AS xact_age, LEFT(query, 150) AS q FROM pg_stat_activity WHERE pid IN (...)` |
| 커넥션 수 | `SELECT state, count(*) FROM pg_stat_activity GROUP BY state` 와 `SHOW max_connections` |
| 누적 상위 쿼리 | `SELECT LEFT(query, 150) AS q, calls, ROUND(mean_exec_time::numeric, 1) AS mean_ms, ROUND(total_exec_time::numeric) AS total_ms, rows / GREATEST(calls, 1) AS rows_per_call FROM pg_stat_statements ORDER BY total_exec_time DESC LIMIT 10` (확장이 없으면 "확인 못 함") |
| 실행 계획 | `EXPLAIN <의심 SELECT>` — `Seq Scan`, 큰 `rows`, `Sort`를 본다 |
| 테이블 상태 | `SELECT relname, n_live_tup, n_dead_tup, seq_scan, idx_scan, last_autovacuum, last_autoanalyze FROM pg_stat_user_tables ORDER BY n_live_tup DESC LIMIT 15` — `n_dead_tup`이 크면 VACUUM 지연(테이블 비대) |
| 데드락·롤백 | `SELECT datname, deadlocks, xact_rollback, temp_files, temp_bytes FROM pg_stat_database WHERE datname = current_database()` (누적값) |

## 최근 변경
| 목적 | SQL |
|---|---|
| 인덱스 목록 | `SELECT indexname, indexdef FROM pg_indexes WHERE tablename = '<테이블>'` |
| 쓸 수 없는 인덱스 | `SELECT c.relname, i.indisvalid FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid JOIN pg_class t ON t.oid = i.indrelid WHERE t.relname = '<테이블>' AND NOT i.indisvalid` |
| 마이그레이션 이력 (Flyway) | `SELECT installed_rank, version, description, installed_on, success FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 10` — 이상 시작 직전에 적용된 버전이 있는지 |

## 지표 이름 (postgres_exporter 기준, 프로젝트 AGENTS.md가 우선)
- 커넥션: `pg_stat_activity_count` (라벨 `state`), 최대치 `pg_settings_max_connections`
- 락: `pg_locks_count` (라벨 `mode`)
- 데드락·롤백: `rate(pg_stat_database_deadlocks[5m])`, `rate(pg_stat_database_xact_rollback[1m])`
- 처리량: `rate(pg_stat_database_xact_commit[1m])`

## 주의
- `pg_stat_*`는 마지막 통계 초기화 이후 **누적값**이다. 구간 비교는 지표로 한다
- 막고 있는 세션을 끊는 것(`pg_terminate_backend`)은 변경 조치다. 스크립트가 막고, 사람 승인으로만 제안한다
