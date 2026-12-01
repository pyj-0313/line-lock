package com.linelock.linelock.equipment;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import jakarta.persistence.LockModeType;

// Equipment 엔티티의 DB 접근 창구. JpaRepository 상속만으로 save/findById/findAll 등 기본 CRUD 확보
public interface EquipmentRepository extends JpaRepository<Equipment, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Equipment> findWithLockById(Long id);

    // 시간대 예약의 두 번째 방어선: 설비 행을 잠그고(SELECT ... FOR UPDATE) 버전을 바로 올림
    // 예약은 작업지시 "새 행 추가"라서 @Version만으로는 충돌이 감지되지 않기 때문에, Redis 락이 뚫려도 DB에서 차례로 처리되게 함
    // OPTIMISTIC_FORCE_INCREMENT는 버전을 커밋 시점에 올려서, 작업지시 INSERT 뒤에 설비 행을 갱신하다 데드락이 남 (실험으로 확인)
    @Lock(LockModeType.PESSIMISTIC_FORCE_INCREMENT)
    Optional<Equipment> findForReservationById(Long id);

    @Modifying
    @Transactional
    @Query("UPDATE Equipment e SET e.status = :status WHERE e.id = :id")
    void updateStatusIgnoringVersion(@Param("id") Long id, @Param("status") EquipmentStatus status);
}
