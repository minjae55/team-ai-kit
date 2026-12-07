# 구조도

```mermaid
flowchart LR
    OrderController --> OrderService --> PaymentService --> PgClient
    OrderService --> Redis[(Redis 캐시)]
```

OrderService.java:31 에서 결제를 부른다.
