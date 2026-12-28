package studio.reservation;

import java.time.LocalDateTime;

// 예약 목록 화면용 응답 (테이블 아님)
public record ReservationSummary(Long reservationId, String lessonTitle, String trainerName, LocalDateTime startsAt) {
}
