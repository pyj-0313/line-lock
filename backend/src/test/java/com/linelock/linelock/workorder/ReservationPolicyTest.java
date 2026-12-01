package com.linelock.linelock.workorder;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;

import org.junit.jupiter.api.Test;

import com.linelock.linelock.equipment.Equipment;
import com.linelock.linelock.equipment.EquipmentStatus;
import com.linelock.linelock.global.exception.ErrorCode;

// 시간을 2026-12-01 12:00(한국 시간)에 고정해서 규칙의 경계를 확인하는 단위 테스트
public class ReservationPolicyTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 1, 12, 0);

    private final ReservationPolicy policy = new ReservationPolicy(Clock.fixed(NOW.atZone(SEOUL).toInstant(), SEOUL),
            Duration.ofHours(24));

    @Test
    void 시작이_5분_전까지는_허용하고_그보다_과거면_거절() {
        assertAllowed(EquipmentStatus.IDLE, NOW.minusMinutes(5),
                NOW.plusHours(1));
        assertRejected(EquipmentStatus.IDLE, NOW.minusMinutes(6),
                NOW.plusHours(1), ErrorCode.RESERVATION_IN_PAST);
    }

    @Test
    void 길이가_24시간까지는_허용하고_넘으면_거절() {
        LocalDateTime start = NOW.plusHours(1);
        assertAllowed(EquipmentStatus.IDLE, start, start.plusHours(24));
        assertRejected(EquipmentStatus.IDLE, start, start.plusHours(24).plusMinutes(1),
                ErrorCode.RESERVATION_TOO_LONG);
    }

    @Test
    void 점검_중인_설비는_미래_예약도_거절() {
        assertRejected(EquipmentStatus.MAINTENANCE, NOW.plusDays(3),
                NOW.plusDays(3).plusHours(1),
                ErrorCode.EQUIPMENT_UNDER_MAINTENANCE);
    }

    @Test
    void 가동_중인_설비는_곧바로_시작하는_예약만_거절() {
        assertRejected(EquipmentStatus.RUNNING, NOW, NOW.plusHours(1), ErrorCode.EQUIPMENT_IN_USE);
        assertRejected(EquipmentStatus.RUNNING, NOW.plusMinutes(5), NOW.plusHours(1), ErrorCode.EQUIPMENT_IN_USE);
        assertAllowed(EquipmentStatus.RUNNING, NOW.plusMinutes(6), NOW.plusHours(1));
    }

    private void assertAllowed(EquipmentStatus status, LocalDateTime start, LocalDateTime end) {
        assertThatCode(() -> policy.validate(equipment(status), start, end)).doesNotThrowAnyException();
    }

    private void assertRejected(EquipmentStatus status, LocalDateTime start, LocalDateTime end, ErrorCode expected) {
        assertThatThrownBy(() -> policy.validate(equipment(status), start, end))
                .extracting("errorCode")
                .isEqualTo(expected);
    }

    private Equipment equipment(EquipmentStatus status) {
        Equipment equipment = new Equipment();
        equipment.setStatus(status);
        return equipment;
    }
}
