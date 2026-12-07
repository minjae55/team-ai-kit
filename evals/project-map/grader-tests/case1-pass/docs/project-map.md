# 주문·결제 구조도 (결제 담당 강조)

```mermaid
flowchart LR
    oc[OrderController] --> os[OrderService]
    os ==> ps[PaymentService]:::mine
    ps ==> pg[PgClient]:::mine
    pg ==> ext[[PG API]]
    os --> db[(DB)]
    os -.커밋 뒤.-> l[OrderPlacedListener]
    classDef mine fill:#fff3bf
```

```mermaid
sequenceDiagram
    OrderController->>OrderService: placeOrder
    OrderService->>PaymentService: pay
    PaymentService->>PgClient: approve
```

## 근거 표
| 연결 | 근거 |
|---|---|
| 주문 API | OrderController.java:18 |
| 서비스 호출 | OrderController.java:24 |
| 결제 호출 | OrderService.java:31 |
| PG 호출 | PaymentService.java:20 |
| 외부 API | PgClient.java:15 |
| 커밋 뒤 알림 | OrderPlacedListener.java:12 |

## 그림에서 뺀 것
- Redis: build.gradle에 data-redis 의존성만 있고 사용하는 코드가 없어 그림에서 뺐다
