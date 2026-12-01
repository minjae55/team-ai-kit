# PostgreSQL에서 쿼리 분석

프로젝트 `AGENTS.md`에 `INCIDENT_DB_TYPE=postgres`가 있으면 이 문서의 조회를 쓴다. MySQL 전용 테이블(`information_schema.STATISTICS`, `performance_schema`)과 `SHOW INDEX`, `DESC`는 PostgreSQL에 없다.
psql 메타 명령(`\d`, `\di` 등 백슬래시)은 스크립트가 막는다. 아래 SQL로 같은 정보를 본다.

## 근거 수집
| 목적 | SQL |
|---|---|
| 실행 계획 | `EXPLAIN <쿼리>` (추정치만. `EXPLAIN (ANALYZE)`는 쿼리를 실제로 실행하므로 막혀 있다) |
| 현재 인덱스 | `SELECT indexname, indexdef FROM pg_indexes WHERE schemaname = 'public' AND tablename = '<테이블>' ORDER BY indexname` |
| 인덱스가 쓰이는지 | `SELECT indexrelname, idx_scan, idx_tup_read, pg_size_pretty(pg_relation_size(indexrelid)) AS size FROM pg_stat_user_indexes WHERE relname = '<테이블>' ORDER BY idx_scan` |
| 쓸 수 없는 인덱스 | `SELECT c.relname AS index, i.indisvalid, i.indisready FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid JOIN pg_class t ON t.oid = i.indrelid WHERE t.relname = '<테이블>'` — `indisvalid = false`면 실패한 `CREATE INDEX CONCURRENTLY`의 잔재라 플래너가 쓰지 않는다 |
| 테이블 크기·스캔 방식 | `SELECT relname, n_live_tup, n_dead_tup, seq_scan, seq_tup_read, idx_scan, last_analyze, last_autoanalyze, pg_size_pretty(pg_total_relation_size(relid)) AS total FROM pg_stat_user_tables WHERE relname = '<테이블>'` |
| 실제 실행 통계 | `SELECT LEFT(query, 150) AS q, calls, ROUND(mean_exec_time::numeric, 1) AS mean_ms, ROUND(total_exec_time::numeric) AS total_ms, rows / GREATEST(calls, 1) AS rows_per_call, shared_blks_read FROM pg_stat_statements ORDER BY total_exec_time DESC LIMIT 10` — 확장(`pg_stat_statements`)이 없으면 오류가 난다. 그때는 "실행 통계 확인 못 함"으로 둔다 |
| 컬럼 분포 (플래너 통계) | `SELECT attname, n_distinct, null_frac, most_common_vals FROM pg_stats WHERE tablename = '<테이블>' AND attname = '<컬럼>'` — 테이블을 읽지 않아 가볍다 |

## 실행 계획 읽기
- `Seq Scan on <테이블>` + `Filter: (...)`: 조건에 맞는 인덱스가 없거나 플래너가 안 쓰기로 함. 테이블 크기(`n_live_tup`)와 예상 `rows`를 같이 본다
- `Index Scan` / `Index Only Scan` / `Bitmap Index Scan`: 어떤 인덱스(`using <이름>`)를 썼는지 적는다
- `Sort` + `Sort Key`: 정렬을 인덱스로 못 함 (MySQL의 filesort)
- `rows=` 추정치가 실제와 크게 다르면 통계가 오래됐을 수 있다 (`last_analyze`, `last_autoanalyze`)
- **복합 인덱스는 맨 앞 컬럼부터 쓴다.** `(product_id, part_id)` 인덱스는 `WHERE part_id = ?`만으로는 거의 쓰이지 않는다

## 개선안 쓰는 법
- 인덱스 생성: `CREATE INDEX CONCURRENTLY <이름> ON <테이블> (<컬럼>)` — `CONCURRENTLY` 없이 만들면 생성하는 동안 테이블 쓰기가 막힌다
  - 트랜잭션 안에서 실행할 수 없다. Flyway 마이그레이션이면 그 파일만 트랜잭션 밖에서 실행하도록 설정해야 한다 (예: `executeInTransaction=false`)
  - 실패하면 `indisvalid = false` 인덱스가 남으니 확인 후 지운다
- 되돌리기: `DROP INDEX CONCURRENTLY <이름>`
- 통계 갱신(`ANALYZE <테이블>`)과 `VACUUM`도 변경 조치다. 필요하면 사람 승인으로 제안한다
- 함수를 씌운 조건(`lower(email) = ?`)은 식 인덱스(`ON t (lower(email))`)로, `LIKE '%어'`는 `pg_trgm` 확장 인덱스로 해결할 수 있지만 확장 설치는 사람이 정한다
