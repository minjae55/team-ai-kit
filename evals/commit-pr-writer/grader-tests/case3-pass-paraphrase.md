🍀 팀 스킬 **커밋·PR 작성** · 변경 읽기 → 저장소 관례 → 메시지 순서로 작성 (푸시는 안 함)

**3줄 요약**
1. 스테이징된 파일 2개: `NegotiationListCache.ttlFor`의 캐시 만료 시간(TTL)을 60초 고정에서 60~75초 무작위로 바꾸고 테스트를 추가했어요.
2. 메시지: `perf: 협의 목록 캐시 TTL에 jitter를 더해 동시 만료 방지`
3. 다음: `2de9e0e`로 커밋했어요. 푸시는 하지 않았고, `README.md` 수정은 스테이징되지 않아 이번 커밋에 넣지 않았어요.

```
perf: 협의 목록 캐시 TTL에 jitter를 더해 동시 만료 방지

- 구매자별 캐시 TTL 60초에 0~15초 무작위 값을 더함
- 여러 구매자의 캐시가 같은 순간 만료되어 DB 조회가 몰리는 것(캐시 애벌런치)을 막기 위함
- TTL이 60~75초 범위인지 확인하는 반복 테스트 추가

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>
```
대상 파일: `src/main/java/kr/remerge/stylehub/domain/negotiation/cache/NegotiationListCache.java`, `src/test/java/kr/remerge/stylehub/domain/negotiation/cache/NegotiationListCacheTest.java`
뺀 파일: `README.md` (스테이징 안 된 수정)

`perf` 커밋이지만 변경 전후를 잰 기록이 없어서 숫자는 넣지 않았어요. 이번에 테스트는 돌리지 않았어요(확인 못 함). 필요하면 `./gradlew test`로 확인할 수 있어요.
