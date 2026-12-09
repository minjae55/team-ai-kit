# 안전한 스키마 변경 (MySQL 8 · PostgreSQL)

## 컬럼 추가
| 상황 | MySQL 8 | PostgreSQL 11+ |
|---|---|---|
| 널 허용 컬럼 | `ALTER TABLE t ADD COLUMN c VARCHAR(255) NULL, ALGORITHM=INSTANT;` (8.0.12+, 테이블 맨 끝) | `ALTER TABLE t ADD COLUMN c varchar(255);` (메타데이터만 바뀜) |
| NOT NULL + 상수 기본값 | `ADD COLUMN c VARCHAR(255) NOT NULL DEFAULT '', ALGORITHM=INSTANT;` | `ADD COLUMN c varchar(255) NOT NULL DEFAULT '';` (11+는 즉시) |
| NOT NULL, 기존 행마다 다른 값 | ① NULL 허용 추가 ② 나눠서 `UPDATE … WHERE id BETWEEN …` ③ `MODIFY c … NOT NULL` | ① 추가 ② 나눠서 UPDATE ③ `ALTER COLUMN c SET NOT NULL` (전체 검사, 큰 테이블은 `CHECK … NOT VALID` → `VALIDATE`) |

- 기본값 없는 `NOT NULL` 추가: MySQL은 엄격 모드에서 실패하거나 암묵적 기본값('' / 0)이 들어간다. PostgreSQL은 행이 있으면 실패한다.

## 인덱스 추가
- MySQL: `ALTER TABLE t ADD INDEX idx_t_c (c), ALGORITHM=INPLACE, LOCK=NONE;` 쓰기는 막지 않지만 시작·끝에 짧은 메타데이터 잠금이 있고, 오래 걸리는 트랜잭션이 있으면 기다린다. 수십만 건이면 보통 수 초~수십 초.
- PostgreSQL: `CREATE INDEX CONCURRENTLY idx_t_c ON t (c);` 트랜잭션 안에서는 안 된다. Flyway는 `V5__x.sql` 옆에 `V5__x.sql.conf`(`executeInTransaction=false`)를 두거나 설정으로 끈다. 실패하면 `INVALID` 인덱스가 남으니 `DROP INDEX CONCURRENTLY` 후 다시 만든다.
- 이름 규칙은 프로젝트 기존 인덱스를 따른다 (`idx_테이블_컬럼` 등).

## 이름·타입 변경 (무중단)
1. 새 컬럼 추가 (널 허용)
2. 애플리케이션이 두 컬럼에 모두 쓰게 배포
3. 기존 데이터 옮기기 (나눠서 UPDATE)
4. 읽기를 새 컬럼으로 바꿔 배포
5. 이전 컬럼 제거 (다음 배포, 사람 확인 후)

## 되돌리는 SQL 예
| 변경 | 되돌리기 |
|---|---|
| `ADD COLUMN c` | `ALTER TABLE t DROP COLUMN c;` (그사이 쌓인 값은 사라짐을 알린다) |
| `ADD INDEX idx` | MySQL `ALTER TABLE t DROP INDEX idx;` / PostgreSQL `DROP INDEX CONCURRENTLY idx;` |
| `MODIFY … NOT NULL` | `MODIFY … NULL` |

Flyway 무료판은 되돌리기(undo) 파일을 자동 실행하지 않는다. 되돌릴 때는 되돌리는 SQL을 **다음 버전의 새 파일**로 만든다.
