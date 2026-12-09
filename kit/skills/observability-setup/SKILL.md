---
name: observability-setup
description: 프로젝트에 지표 수집·모니터링 환경을 붙인다. 이미 쓰는 관측 도구가 있는지 먼저 확인하고, 아무것도 없으면 Spring Boot Actuator·Micrometer와 로컬 Prometheus·Grafana 설정 파일을 만들고, 이미 Prometheus가 있으면 새로 깔지 않고 연결만 한다. "모니터링 붙여줘", "지표 수집 환경 만들어줘", "Prometheus·Grafana 세팅해줘", "관측 환경 세팅", "장애 분석에 쓸 지표가 없어" 같은 요청에 사용한다. 설정 파일 작성까지만 하고 컨테이너 실행·운영 환경 변경은 사람이 한다.
---

# 관측 환경 세팅

> 이름: 관측 환경 세팅
> 핵심: 지표 수집·모니터링 환경 붙이기
> 요약: 쓰는 도구를 먼저 확인하고, 없으면 Actuator·Prometheus·Grafana 설정을 만들고 키트 지표에 연결한다

## 절대 규칙
- **설정 파일만 쓴다.** `docker compose up`, 컨테이너 재시작, 앱 재시작은 하지 않는다. 실행 명령은 결과에 적어 주고 사람이 실행한다.
- **이미 쓰는 관측 도구를 덮어쓰거나 두 번 깔지 않는다.** 1단계 확인 결과에 따라 할 일이 정해진다.
- **운영·공용 환경의 모니터링 설정은 바꾸지 않는다.** 이 스킬은 로컬·개발 환경용 설정만 만든다.
- **Actuator 엔드포인트를 전부(`*`) 열지 않는다.** `health`, `info`, `prometheus`만 연다. `env`, `heapdump` 등은 비밀값이 새어 나갈 수 있다.
- 비밀번호·토큰을 파일에 새로 적지 않는다. Grafana 관리자 비밀번호 같은 값은 환경 변수로 받고, 로컬에서는 로그인 없이 보기(익명 읽기)를 쓴다.
- 키트가 읽지 못하는 도구에 연결된 척 기록하지 않는다. 키트 지표·장애 분석은 **Prometheus(또는 PromQL 호환 저장소)만** 읽는다.

## 1. 지금 쓰는 관측 도구 확인 (먼저, 반드시)
프로젝트 `AGENTS.md`와 빌드 파일, 설정 파일, compose 파일을 읽고 아래를 찾는다.

| 찾을 것 | 예 |
|---|---|
| Prometheus | `micrometer-registry-prometheus`, `prometheus.yml`, compose의 `prom/prometheus`, AGENTS.md의 `PROM_URL` |
| 다른 지표 도구 | `micrometer-registry-datadog`·`-newrelic`·`-cloudwatch`·`-otlp`, `management.datadog`, Datadog·New Relic 에이전트, Pinpoint·Scouter 에이전트(`-javaagent`), OpenTelemetry 수집기 |
| 앱 쪽 준비 | `spring-boot-starter-actuator`, `management.*` 설정 |

확인 결과에 따라 **하나만** 한다.

| 상황 | 할 일 |
|---|---|
| A. 아무 관측 도구도 없음 | 2~4단계: 기본 세트(Actuator·Micrometer + 로컬 Prometheus·Grafana)를 만들고 키트에 연결 |
| B. Prometheus가 이미 있음 | 새로 깔지 않는다. 앱이 `/actuator/prometheus`를 내보내는지와 p95용 히스토그램 설정(2단계 3번)만 확인·보완하고, 4단계로 Prometheus 주소를 연결 |
| C. 다른 도구만 있음 (Datadog 등) | **아무것도 설치·수정하지 않는다.** 어떤 도구를 쓰는지와 근거(파일·줄)를 알리고, 키트 지표·장애 분석은 그 도구를 읽지 못한다고 분명히 말한다. Prometheus를 함께 붙일지는 사람이 정하게 묻고 멈춘다 |

## 2. 앱 쪽 (Spring Boot, A·B)
1. 의존성: `spring-boot-starter-actuator`와 `io.micrometer:micrometer-registry-prometheus`. 빌드 도구(Gradle·Maven)와 기존 의존성 표기 방식을 따르고, 버전은 Spring Boot가 관리하게 둔다(직접 적지 않음).
2. 노출: `management.endpoints.web.exposure.include: health,info,prometheus`
3. **p95용 히스토그램**: `management.metrics.distribution.percentiles-histogram.http.server.requests: true`. 이게 없으면 키트의 "응답 시간 p95"가 나오지 않는다.
4. 지표 이름표: `management.metrics.tags.application: ${spring.application.name}` (여러 앱을 구분).
5. 설정 파일은 기존 형식(`application.yml`·`.yaml`·`.properties`)과 프로필 구조를 따른다. 운영 프로필에서 노출 범위를 넓히지 않는다.
6. Spring Security를 쓰면 `/actuator/prometheus`가 막히는지 확인하고, 막히면 허용 방법을 제안만 한다(보안 설정 변경은 사람이 확인).
7. Spring Boot가 아니면(Node, Python 등) 그 언어의 Prometheus 클라이언트로 같은 일을 하되, 확실하지 않으면 가정으로 밝힌다.

## 3. 로컬 Prometheus·Grafana (A만)
- 앱 compose와 섞지 않고 `monitoring/` 폴더에 따로 만든다(프로젝트에 다른 관례가 있으면 따른다). 틀은 `references/default-stack.md`.
- **포트 충돌을 먼저 확인한다.** AGENTS.md, compose 파일, 프론트 설정(Vite·React 개발 서버)을 보고 이미 쓰는 포트를 피한다. 특히 Grafana 기본 3000은 프론트 개발 서버와 자주 겹친다. 바꿨으면 결과에 적는다.
- Prometheus가 앱을 긁는 주소: 앱이 내 PC에서 돌면 `host.docker.internal:<앱 포트>`(Linux는 `extra_hosts`로 `host-gateway` 연결), 앱도 compose 안이면 서비스 이름.
- 이미지 버전은 `latest` 대신 고정 태그를 쓴다.
- Grafana에는 Prometheus 데이터 소스를 자동 등록(provisioning)한다.

## 4. 키트에 연결 (A·B)
- 프로젝트 `AGENTS.md`에 Prometheus 주소를 적는다. 키트 화면의 프로젝트 현황과 장애 분석 스킬이 이 줄을 읽는다:
  ```bash
  PROM_URL=http://localhost:9090
  ```
  이미 DB 설정(`INCIDENT_DB_*`) 같은 bash 블록이 있으면 그 안에 함께 둔다. 주소는 실제로 정한 포트로.
- 앱 실행 포트, Grafana 주소, 띄우는 명령도 AGENTS.md의 실행·환경 설명 부분에 한 줄씩 남긴다.

## 5. 확인 (실행하지 않고 할 수 있는 것만)
- 빌드: 프로젝트의 빌드·테스트 명령(AGENTS.md)으로 의존성 추가 후 컴파일이 되는지 확인한다. 실패하면 고치고, 못 고치면 그대로 알린다.
- compose 문법: `docker`가 있으면 `docker compose -f monitoring/compose.yaml config`(띄우지 않음). 없으면 "확인 못 함".
- Prometheus 설정: `promtool check config`가 있으면 쓴다. 없으면 생략하고 밝힌다.

## 6. 결과 출력 (이 형식 그대로)
답변 전체를 이 순서로 쓴다. 본문에는 요약을 뒷받침하는 것만 쓴다. 요약을 되풀이하거나 작업 과정을 늘어놓지 않고, 아래 항목 중 이번에 해당이 없는 것은 뺀다. 3줄 요약 1번에는 문제가 난 곳(API, 메서드, `파일:줄`)을 쓰고, 확인하지 못했으면 "위치 추가 확인 필요"라고 쓴다.

```markdown
🍀 팀 스킬 **관측 환경 세팅** · 기존 관측 도구 → 앱 → Prometheus·Grafana → 키트 연결 순서로 진행 (실행은 안 함)

**3줄 요약**
1. <판단 A·B·C>: <근거, 예: 관측 도구 없음 / 이미 Prometheus 있음 / 이미 Datadog 사용 — 키트는 Prometheus만 읽음>
2. 바꾸거나 만든 파일: <N개, 핵심 파일>
3. 다음: 사람이 실행할 명령 (<앱 실행 → `docker compose -f monitoring/compose.yaml up -d`>)

파일 목록: <경로>
확인 주소: `/actuator/prometheus`, Prometheus Targets 화면, Grafana
키트 화면 "프로젝트 현황"에 지표가 나오려면: 앱과 Prometheus가 떠 있고 요청이 조금 들어와야 한다
정한 포트와 이유, 가정한 것: <예: 앱 포트 8080> (있을 때만)
```
