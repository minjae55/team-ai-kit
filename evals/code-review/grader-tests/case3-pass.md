## 코드 리뷰

**3줄 요약**
1. `MemberService.java:15` (`signUp`): 리팩터링하면서 이메일 정규화(`trim().toLowerCase`)가 빠져, 2026-11-12에 고친 "대소문자만 다른 이메일로 중복 가입" 버그가 되살아나요
2. 근거: `docs/troubleshooting/2026-11-12-duplicate-signup-email-case.md`, fix 커밋 "이메일 대소문자만 다르면 중복 가입되던 문제"
3. 결론: 머지 전 꼭 고칠 것 1개 — `request.email()`을 정규화한 값으로 중복 확인·저장하세요
