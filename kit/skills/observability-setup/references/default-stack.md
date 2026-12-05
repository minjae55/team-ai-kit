# 기본 세트 틀 (로컬·개발용)

값(포트, 앱 이름, 이미지 태그)은 프로젝트에 맞게 바꾼다. 여기 적힌 태그는 예시이므로, 프로젝트에 이미 쓰는 버전이 있으면 그것을 따른다.

## Spring Boot 설정 (`application.yml`)
```yaml
management:
  endpoints:
    web:
      exposure:
        include: health,info,prometheus   # '*' 금지
  metrics:
    tags:
      application: ${spring.application.name}
    distribution:
      percentiles-histogram:
        http.server.requests: true        # 키트의 p95 지표에 필요
```
`.properties`면 같은 키를 점으로 이어 쓴다: `management.endpoints.web.exposure.include=health,info,prometheus`

## Gradle 의존성
```groovy
implementation 'org.springframework.boot:spring-boot-starter-actuator'
runtimeOnly 'io.micrometer:micrometer-registry-prometheus'
```
Maven이면 같은 두 의존성을 `<dependencies>`에 (버전은 Spring Boot 부모·BOM이 관리).

## `monitoring/compose.yaml`
```yaml
services:
  prometheus:
    image: prom/prometheus:v2.53.0
    ports:
      - "9090:9090"
    volumes:
      - ./prometheus.yml:/etc/prometheus/prometheus.yml:ro
    extra_hosts:
      - "host.docker.internal:host-gateway"   # Linux에서 내 PC의 앱에 접속
  grafana:
    image: grafana/grafana:11.1.0
    ports:
      - "3001:3000"                            # 3000은 프론트 개발 서버와 자주 겹침
    environment:
      GF_AUTH_ANONYMOUS_ENABLED: "true"        # 로컬에서 로그인 없이 보기
      GF_AUTH_ANONYMOUS_ORG_ROLE: Viewer
    volumes:
      - ./grafana/provisioning:/etc/grafana/provisioning:ro
    depends_on:
      - prometheus
```

## `monitoring/prometheus.yml`
```yaml
global:
  scrape_interval: 15s
scrape_configs:
  - job_name: app
    metrics_path: /actuator/prometheus
    static_configs:
      - targets: ["host.docker.internal:8080"]   # 앱 포트
```

## `monitoring/grafana/provisioning/datasources/prometheus.yml`
```yaml
apiVersion: 1
datasources:
  - name: Prometheus
    type: prometheus
    access: proxy
    url: http://prometheus:9090
    isDefault: true
```

## 키트가 기본으로 보는 지표 (이름이 맞아야 화면에 나온다)
| 화면 이름 | Micrometer 지표 |
|---|---|
| 응답 시간 p95 | `http_server_requests_seconds_bucket` (히스토그램 설정 필요) |
| 처리량 | `http_server_requests_seconds_count` |
| 5xx 비율 | `http_server_requests_seconds_count{status=~"5.."}` |
| DB 커넥션 사용 | `hikaricp_connections_active` (HikariCP를 쓰면 자동) |
