package com.linelock.linelock.workorder;

import java.time.LocalDateTime;

// "내 작업지시 목록"의 한 줄. 어느 설비였는지 알아볼 수 있게 설비 번호(equipmentNumber)를 함께 담음
// 기존 WorkOrderResponse는 예약 직후 응답에도 쓰이므로 건드리지 않고 목록용을 따로 만듦
// 설비는 엔터티 통째가 아니라 id와 번호만 내보내 내부 필드 (version)가 새지 않게 함
public record MyWorkOrderResponse(
        Long id,
        Long equipmentId, String equipmentNumber,
        String description,
        LocalDateTime startTime, LocalDateTime endTime,
        WorkOrderStatus status) {

    // new 안의 값 순서는 위 record 선언의 필드 순서와 같아야 함 (같은 타입끼리는 바뀌어도 컴파일이 됨)
    public static MyWorkOrderResponse from(WorkOrder workOrder) {
        return new MyWorkOrderResponse(
                workOrder.getId(),
                workOrder.getEquipment().getId(),
                workOrder.getEquipment().getEquipmentNumber(),
                workOrder.getDescription(),
                workOrder.getStartTime(),
                workOrder.getEndTime(),
                workOrder.getStatus());
    }
}
