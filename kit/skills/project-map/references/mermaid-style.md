# Mermaid 그림 규칙

GitHub·대부분의 마크다운 뷰어가 ```` ```mermaid ```` 블록을 그림으로 보여 준다.

## 전체 구조도 (flowchart)
```mermaid
flowchart LR
    user([사용자])
    pg[[PG사 결제 API]]

    subgraph app[주문 서비스]
        oc[OrderController<br/>주문 API]
        os[OrderService<br/>주문 생성·검증]
        ps[PaymentService<br/>결제 요청]:::mine
    end

    db[(MySQL<br/>orders, products)]

    user -->|POST /orders| oc
    oc -->|E1| os
    os ==>|E2| ps
    ps ==>|E3| pg
    os -->|E4| db
    ps -.->|E5 추정| db

    classDef mine fill:#fff3bf,stroke:#f08c00,stroke-width:3px
```

| 모양 | 뜻 |
|---|---|
| `([이름])` | 사람·바깥 사용자 |
| `[이름]` | 코드 안의 모듈·클래스 |
| `[[이름]]` | 외부 시스템 (다른 회사 API, 다른 팀 서비스) |
| `[(이름)]` | DB·저장소 |
| `{{이름}}` | 메시지 큐·이벤트 버스 |
| `-->` | 코드에서 확인한 호출 |
| `-.->` | 추정 (근거 표에 이유) |
| `==>` | 내 담당 영역의 입력·출력 |
| `:::mine` | 내 담당 상자 |

- 화살표 이름에는 근거 표 번호(`E1`)를 붙여 표와 맞춰 볼 수 있게 한다
- `subgraph`로 배포 단위(서비스·모듈)를 묶는다

## 흐름도 (sequenceDiagram)
```mermaid
sequenceDiagram
    autonumber
    actor U as 사용자
    participant OC as OrderController
    participant OS as OrderService
    participant PS as PaymentService
    participant PG as PG사
    U->>OC: POST /orders
    OC->>OS: place(request) [E1]
    rect rgb(255, 243, 191)
    Note over OS,PS: @Transactional
    OS->>PS: pay(order) [E2]
    PS->>PG: 승인 요청 [E3]
    end
    alt 결제 실패
        PS-->>OS: PaymentFailedException
    end
    OS--)OS: OrderCompletedEvent 발행 (비동기) [E6]
```

- 비동기는 `--)`, 응답은 `-->>`
- 내 담당 구간은 `rect rgb(255, 243, 191)`로 칠한다
- 메시지 옆 `[E번호]`로 근거 표와 연결한다

## ERD (erDiagram)
```mermaid
erDiagram
    MEMBER ||--o{ ORDERS : "R1 member_id"
    ORDERS ||--|{ ORDER_ITEM : "R2 order_id"
    PRODUCT ||--o{ ORDER_ITEM : "R3 product_id"
    ORDERS |o..o| PAYMENT : "R4 추정 order_id"

    MEMBER {
        bigint id PK
        string email
        string city "Address(@Embedded)"
    }
    ORDERS {
        bigint id PK
        bigint member_id FK
        string status
    }
    ORDER_ITEM {
        bigint id PK
        bigint order_id FK
        bigint product_id FK
        int quantity
    }
    PRODUCT {
        bigint id PK
        string name
    }
    PAYMENT {
        bigint id PK
        bigint order_id "연관관계·FK 없음"
    }
```

| 표기 | 뜻 |
|---|---|
| `\|\|` | 꼭 하나 (`optional = false`, `nullable = false`, NOT NULL FK) |
| `o\|` | 없거나 하나 |
| `o{` | 없거나 여러 개 |
| `\|{` | 하나 이상 |
| `--` | 코드에서 확인한 관계 (연관관계 어노테이션, 마이그레이션의 FK) |
| `..` | 추정 (ID 칸만 있고 연관관계·FK 없음, 근거 표에 이유) |

- 관계 이름에는 근거 표 번호와 FK 칸(`"R1 member_id"`)을 쓴다
- `@ManyToOne`과 반대쪽 `@OneToMany(mappedBy)`는 같은 관계다. 선은 하나만 긋는다
- `@ManyToMany`는 `@JoinTable(name)`의 연결 테이블을 그리고 양쪽과 잇는다
- `@Embedded` 값 객체(주소 등)는 테이블이 아니다. 가진 엔티티의 칸으로 넣는다. `@MappedSuperclass`(공통 생성 시각 등)의 칸도 마찬가지다
- 칸은 PK, FK, 이해에 필요한 핵심 칸만 쓴다. 테이블마다 8칸 이하
- 테이블 이름은 `@Table(name)`, 없으면 엔티티 클래스 이름. 대문자와 `_`만 쓴다 (`order`처럼 예약어인 이름도 그대로 쓰면 그림이 깨질 수 있다)

## 주의
- 상자 이름에 `(`, `)`, `"`가 들어가면 따옴표로 감싼다: `a["save(order)"]`
- 한글 이름은 그대로 써도 된다
- 그림이 크면 나눈다: "전체 구조도", "주문 흐름", "결제 흐름". ERD는 테이블 15개가 넘으면 도메인(패키지)별로 나눈다
