package com.linelock.linelock.concurrencydemo;

import java.util.concurrent.TimeUnit;

import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.linelock.linelock.equipment.Equipment;
import com.linelock.linelock.equipment.EquipmentRepository;
import com.linelock.linelock.equipment.EquipmentStatus;
import com.linelock.linelock.global.exception.CustomException;
import com.linelock.linelock.global.exception.ErrorCode;
import com.linelock.linelock.user.UserRepository;
import com.linelock.linelock.workorder.WorkOrder;
import com.linelock.linelock.workorder.WorkOrderRepository;
import com.linelock.linelock.workorder.WorkOrderStatus;

import lombok.RequiredArgsConstructor;

// 동시성 로드맵 4단계 비교용 데모 코드: "설비 상태" 기반의 Redis 분산락 예약
// 실제 서비스의 예약(WorkOrderService)은 시간대 겹침 방식으로 바뀌므로, 다른 락 방식들과 같은 조건으로
// 부하테스트를 비교할 수 있도록 이전 구현을 여기에 보존함
@Service
@RequiredArgsConstructor
// demo 프로필에서만 빈으로 등록됨 (이유와 규칙은 package-info.java 참고)
@Profile("demo")
public class RedisReserveService {

    private final WorkOrderRepository workOrderRepository;
    private final EquipmentRepository equipmentRepository;
    private final UserRepository userRepository;
    private final RedissonClient redissonClient;
    private final TransactionTemplate transactionTemplate;

    // 순서: 락 획득 -> 트랜잭션 -> 상태 확인과 변경 -> 커밋 -> 락 해제
    public WorkOrder reserve(Long equipmentId, WorkOrder workOrder) {
        RLock lock = redissonClient.getLock("equipment-lock:" + equipmentId);
        boolean isLocked = false;
        try {
            isLocked = lock.tryLock(5, 3, TimeUnit.SECONDS);
            if (!isLocked) {
                throw new CustomException(ErrorCode.LOCK_ACQUISITION_FAILED);
            }
            return transactionTemplate.execute(status -> {
                Equipment equipment = equipmentRepository.findById(equipmentId)
                        .orElseThrow(() -> new CustomException(ErrorCode.EQUIPMENT_NOT_FOUND));
                if (equipment.getStatus() == EquipmentStatus.IDLE) {
                    equipment.setStatus(EquipmentStatus.RUNNING);
                    equipmentRepository.saveAndFlush(equipment);

                    workOrder.setEquipment(equipment);
                    workOrder.setRequester(userRepository.getReferenceById(workOrder.getRequester().getId()));
                    workOrder.setStatus(WorkOrderStatus.CONFIRMED);
                    return workOrderRepository.save(workOrder);
                }
                throw new CustomException(ErrorCode.EQUIPMENT_IN_USE);
            });
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CustomException(ErrorCode.INTERNAL_SERVER_ERROR);
        } finally {
            if (isLocked) {
                lock.unlock();
            }
        }
    }
}