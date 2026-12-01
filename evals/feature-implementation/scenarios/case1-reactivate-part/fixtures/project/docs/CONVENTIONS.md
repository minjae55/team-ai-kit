# 개발 규칙 (요약)

> ✅ 확정 · 📝 정해야 함

## 코드
- ✅ 기능별 패키지 안에서 계층별로: `controller/ service/ repository/ domain/ dto/`
- ✅ 의존 방향: Controller → Service → Repository / Domain. 도메인(엔티티)은 DTO를 모른다. DTO를 풀어서 엔티티에 넘기는 건 Service
- ✅ 엔티티: setter 금지. 값 변경은 의미 있는 이름의 메서드 (`deactivate()`, `update(...)`)
- ✅ 엔티티 생성: 필드가 적고 대부분 필수면 정적 팩토리 (`Part.create(...)`)
- ✅ 입력값 정리(앞뒤 공백 제거, 빈 문자열 → null)는 엔티티에서 처리
- ✅ DTO는 `record`, 이름은 `{대상}{동작}Request`, `{대상}Response`. 엔티티 → 응답은 `static from(Entity)`
- ✅ 요청 DTO에는 클라이언트가 정하면 안 되는 값(id, 상태, 생성일)을 넣지 않는다
- ✅ 없는 리소스는 `BusinessException(ErrorCode.XXX_NOT_FOUND)`
- 📝 조회 메서드 이름 규칙 (`getParts` vs `getPartList`)

## DB
- ✅ 스키마 변경은 Flyway로만 (`src/main/resources/db/migration/V{n}__설명.sql`)
  - 배포 후: 실행된 파일은 절대 수정하지 않고 새 버전 추가
- ✅ 컬럼명은 snake_case, boolean은 `is_` 접두사
- ✅ 삭제 대신 비활성화 (`is_active`)

## 테스트
- ✅ 기능 하나를 만들면 테스트도 함께. 메서드 이름은 한글 허용, `@DisplayName`
