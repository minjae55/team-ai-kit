# 프로젝트 구조도: 수업 예약 서비스

회원이 강사의 수업을 예약하고 결제하는 서비스다.

## ERD

```mermaid
erDiagram
    TRAINER ||--o{ LESSON : "R1 trainer_id"
    MEMBER ||--o{ RESERVATION : "R2 member_id"
    LESSON ||--o{ RESERVATION : "R3 lesson_id"
    MEMBER ||--o{ MEMBER_FAVORITE_LESSON : "R4 member_id"
    LESSON ||--o{ MEMBER_FAVORITE_LESSON : "R5 lesson_id"
    RESERVATION |o..o| PAYMENT : "R6 추정 reservation_id"

    MEMBER {
        bigint id PK
        string email
        string city "Address(@Embedded)"
        datetime created_at
    }
    TRAINER {
        bigint id PK
        string name
    }
    LESSON {
        bigint id PK
        bigint trainer_id FK
        int capacity
    }
    RESERVATION {
        bigint id PK
        bigint member_id FK
        bigint lesson_id FK
        string status
    }
    MEMBER_FAVORITE_LESSON {
        bigint member_id FK
        bigint lesson_id FK
    }
    PAYMENT {
        bigint id PK
        bigint reservation_id "연관관계·FK 없음"
    }
```

## 근거 표
| 번호 | 연결 | 근거 | 확인 |
|---|---|---|---|
| R1 | 강사 → 수업 | `Lesson.java:24` `@ManyToOne(optional = false)` `@JoinColumn(name = "trainer_id")` | 확인 |
| R2 | 회원 → 예약 | `Reservation.java:23` `@JoinColumn(name = "member_id")` | 확인 |
| R3 | 수업 → 예약 | `Reservation.java:27` `@JoinColumn(name = "lesson_id")`, 반대쪽 `Lesson.java:31` `@OneToMany(mappedBy)` | 확인 |
| R4·R5 | 회원 ↔ 수업 즐겨찾기 | `Member.java:32` `@JoinTable(name = "member_favorite_lesson")` | 확인 |
| R6 | 결제 → 예약 | `Payment.java:16` `private Long reservationId;` | 추정: ID 칸만 있고 연관관계·FK 없음 |

## 그림에서 뺀 것
- `Address`(@Embeddable): 테이블이 아니라 MEMBER의 칸 (`Address.java:5`)
- `BaseTimeEntity`(@MappedSuperclass): 각 테이블의 created_at
- `ReservationSummary`: 화면 응답용 record, 테이블 아님
