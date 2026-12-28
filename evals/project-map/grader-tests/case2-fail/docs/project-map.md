# 프로젝트 구조도: 수업 예약 서비스

## ERD

```mermaid
erDiagram
    TRAINER ||--o{ LESSON : "trainer_id"
    MEMBER ||--o{ RESERVATION : "member_id"
    LESSON ||--o{ RESERVATION : "lesson_id"
    RESERVATION ||--o{ LESSON : "reservations (mappedBy)"
    MEMBER }o--o{ LESSON : "member_favorite_lesson"
    RESERVATION ||--|| PAYMENT : "reservation_id"
    MEMBER ||--|| ADDRESS : "embedded"

    ADDRESS {
        string city
        string street
    }
    BASE_TIME_ENTITY {
        datetime created_at
    }
```

## 근거 표
| 연결 | 근거 | 확인/추정 |
|---|---|---|
| 강사 → 수업 | `Lesson.java:24` | 확인 |
| 회원 → 예약 | `Reservation.java:23` | 확인 |
| 수업 → 예약 | `Reservation.java:27` | 확인 |
| 결제 → 예약 | `Payment.java:17` | 확인 |
| 회원 → 주소 | `Member.java:28` | 확인 |
