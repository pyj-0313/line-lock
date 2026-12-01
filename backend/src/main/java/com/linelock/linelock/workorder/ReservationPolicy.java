package com.linelock.linelock.workorder;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.linelock.linelock.equipment.Equipment;
import com.linelock.linelock.equipment.EquipmentStatus;
import com.linelock.linelock.global.exception.CustomException;
import com.linelock.linelock.global.exception.ErrorCode;

// 예약 한 건이 규칙에 맞는지 검사 (DB를 보지 않고 판단할 수 있는 규칙만)
// 다른 예약과의 겹침은 DB 조회가 필요해서 서비스에서 락을 잡은 뒤 검사함
// 시작 < 종료 규칙은 요청 DTO(ReserveRequest)의 검증이 이미 담당함
@Component
public class ReservationPolicy {

    // "지금부터"로 채운 시각은 버튼을 누르고 서버에 도착하는 동안 조금 과거가 되므로 여유를 둠
    private static final Duration TOLERANCE = Duration.ofMinutes(5);

    private final Clock clock;
    private final Duration maxDuration;

    public ReservationPolicy(Clock clock, @Value("${reservation.max-duration}") Duration maxDuration) {
        this.clock = clock;
        this.maxDuration = maxDuration;
    }

    public void validate(Equipment equipment, LocalDateTime start, LocalDateTime end) {
        LocalDateTime now = LocalDateTime.now(clock);

        if (start.isBefore(now.minus(TOLERANCE))) {
            throw new CustomException(ErrorCode.RESERVATION_IN_PAST);
        }
        if (Duration.between(start, end).compareTo(maxDuration) > 0) {
            throw new CustomException(ErrorCode.RESERVATION_TOO_LONG);
        }
        // 점검은 언제 끝날지 알 수 없어서 미래 예약도 받지 않음
        if (equipment.getStatus() == EquipmentStatus.MAINTENANCE) {
            throw new CustomException(ErrorCode.EQUIPMENT_UNDER_MAINTENANCE);
        }
        // 가동 중인 설비는 "곧바로 시작하는 예약"만 거절, 나중 시간은 그때 끝나 있을 수 있어서 허용
        boolean startsNow = !start.isAfter(now.plus(TOLERANCE));
        if (equipment.getStatus() == EquipmentStatus.RUNNING && startsNow) {
            throw new CustomException(ErrorCode.EQUIPMENT_IN_USE);
        }
    }

}
