package com.linelock.linelock.workorder;

import java.time.LocalDateTime;
import java.util.List;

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

    // 한 설비에서 주어진 기간과 겹치는 예약을 시작 시간 순으로 조회
    // LEFT JOIN FETCH: 예약자를 한 번의 쿼리로 함께 가져옴. 없으면 예약마다 예약자를 따로 조회함(N+1)
    // (예약자가 비어 있는 옛 데이터도 빠지지 않도록 LEFT JOIN)
    @Query("""
                SELECT w FROM WorkOrder w
                LEFT JOIN FETCH w.requester
                WHERE w.equipment.id = :equipmentId
                AND w.status = :status
                AND w.startTime < :rangeEnd
                AND w.endTime > :rangeStart
            ORDER BY w.startTime
            """)
    List<WorkOrder> findOverlapping(@Param("equipmentId") Long equipmentId,
            @Param("status") WorkOrderStatus status,
            @Param("rangeStart") LocalDateTime rangeStart,
            @Param("rangeEnd") LocalDateTime rangeEnd);
}
