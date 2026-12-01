package com.linelock.linelock.workorder;

import java.security.Principal;
import java.time.LocalDate;
import java.util.List;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
public class ReservationController {

    private final WorkOrderService workOrderService;

    // GET /api/equipments/{equipmentId}/reservations?date=2026-12-02
    // 주소는 설비 아래에 두지만("이 설비의 예약들"), 다루는 데이터가 작업지시라서 이 패키지에 둠
    // date 형식이 틀리면(예: abc) 서비스에 닿기 전에 400 INVALID_REQUEST
    @GetMapping("/api/equipments/{equipmentId}/reservations")
    public List<ReservationSlotResponse> getDailyReservations(@PathVariable Long equipmentId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            Principal principal) {
        return workOrderService.findDailyReservations(equipmentId, date).stream()
                .map(workOrder -> ReservationSlotResponse.from(workOrder, principal.getName()))
                .toList();
    }
}
