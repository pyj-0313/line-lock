package com.linelock.linelock.workorder;

import java.time.LocalDateTime;

import com.linelock.linelock.user.User;

// 설비의 예약 현황 한 칸. 빈 시간을 확인하고 조율하는 데 필요한 값만 담음
// 작업 내용, 로그인 아이디, 사용자/작업지시 번호는 일부러 뺌 (상세 조회는 본인/ADMIN만 가능한데 여기서 새면 우회로가 됨)
public record ReservationSlotResponse(
        LocalDateTime startTime, LocalDateTime endTime,
        String requesterName,
        boolean mine) {

    // viewerLoginId: 지금 조회하는 사람. 내 예약인지 표시하는 데만 쓰고 응답에는 담지 않음
    public static ReservationSlotResponse from(WorkOrder workOrder, String viewerLoginId) {
        User requester = workOrder.getRequester(); // 옛 데이터는 예약자가 비어 있을 수 있음
        String requesterName = requester == null ? null : requester.getName();
        boolean mine = requester != null && requester.getLoginId().equals(viewerLoginId);
        return new ReservationSlotResponse(workOrder.getStartTime(), workOrder.getEndTime(), requesterName, mine);
    }
}
