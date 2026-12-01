package com.linelock.linelock.workorder;

import java.time.LocalDateTime;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

// WorkOrder 엔티티의 DB 접근 창구, JpaRepository 상속만으로 save/findById/findAll 등 기본 CRUD 확보
public interface WorkOrderRepository extends JpaRepository<WorkOrder, Long> {

    // 같은 설비의 예약 중에서 새 시간대와 겹치는 것이 있는지 확인
    // 겹침 = 기존 시작 < 새 종료 그리고 기존 종료 > 새 시작 (끝과 시작이 맞닿는 것은 겹침이 아님)
    @Query("""
            SELECT COUNT(w) > 0 FROM WorkOrder w
            WHERE w.equipment.id = :equipmentId
            AND w.status = :status
            AND w.startTime < :newEnd
            AND w.endTime > :newStart
            """)
    boolean existsOverlap(@Param("equipmentId") Long equipmentId,
            @Param("status") WorkOrderStatus status,
            @Param("newStart") LocalDateTime newStart,
            @Param("newEnd") LocalDateTime newEnd);
}
