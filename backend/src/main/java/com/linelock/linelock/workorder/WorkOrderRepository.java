package com.linelock.linelock.workorder;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;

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

    // 로그인 아이디로 본인의 작업지시를 페이지 단위로 조회 (시작 시간 최신순, 같으면 번호가 큰 것부터)
    // JOIN FETCH: 설비를 한 번의 쿼리로 함께 가져옴. 없으면 항목마다 설비를 따로 조회함(N+1)
    // countQuery를 따로 쓴 이유: 전체 개수를 세는 쿼리에는 JOIN FETCH를 쓸 수 없고, 개수에는 설비 정보가 필요 없음
    // 정렬을 쿼리에 고정한 이유: 정렬 기준이 요청 값에 따라 바뀌지 않게 하려는 것 (Pageable에는 page/size만 담음)
    // status가 null이면 상태로 거르지 않음. 조회 쿼리와 개수 쿼리에 같은 조건을 넣어야 거른 결과의 전체 개수가 맞음
    @Query(value = """
            SELECT w FROM WorkOrder w
            JOIN FETCH w.equipment
            WHERE w.requester.loginId = :loginId
            AND (:status IS NULL OR w.status = :status)
            ORDER BY w.startTime DESC, w.id DESC
            """, countQuery = """
            SELECT COUNT(w) FROM WorkOrder w
            WHERE w.requester.loginId = :loginId
            AND (:status IS NULL OR w.status = :status)
            """)
    Page<WorkOrder> findByRequesterLoginId(@Param("loginId") String loginId,
            @Param("status") WorkOrderStatus status, Pageable pageable);

    // 취소/종료처럼 같은 작업지시의 상태를 바꾸는 요청이 동시에 오면 하나만 적용되어야 해서, 행을 잠그고(SELECT ... FOR UPDATE) 읽음
    // 잠금은 트랜잭션이 끝날 때(커밋/롤백)까지 유지되어, 뒤에 온 요청은 앞 요청이 끝나길 기다렸다가 "바뀐 상태"를 읽음
    // 트랜잭션 안에서만 호출해야 함 (밖에서 부르면 예외가 남)
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<WorkOrder> findWithLockById(Long id);
}
