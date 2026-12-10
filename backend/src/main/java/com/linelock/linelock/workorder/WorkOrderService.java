package com.linelock.linelock.workorder;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;


import com.linelock.linelock.equipment.Equipment;
import com.linelock.linelock.equipment.EquipmentRepository;
import com.linelock.linelock.global.exception.CustomException;
import com.linelock.linelock.global.exception.ErrorCode;
import com.linelock.linelock.user.User;
import com.linelock.linelock.user.UserRepository;
import com.linelock.linelock.user.UserRole;

import lombok.RequiredArgsConstructor;

@Service // 비즈니스 로직을 담당하는 서비스 컴포넌트로 Spring에 등록
@RequiredArgsConstructor // final 필드들을 받는 생성자를 자동 생성 (Lombok) -> Spring이 이 생성자로 의존성 주입
public class WorkOrderService {

    private final WorkOrderRepository workOrderRepository; // WorkOrderRepository를 주입받음
    private final EquipmentRepository equipmentRepository; // EquipmentRepository를 주입받음
    private final UserRepository userRepository; // UserRepository를 주입받음
    private final RedissonClient redissonClient; // Redis 분산락(RLock)을 얻기 위한 클라이언트
    private final TransactionTemplate transactionTemplate; // 코드의 원하는 구간만 트랜잭션으로 묶는 도구
    private final ReservationPolicy reservationPolicy; // 시간과 설비 상태에 대한 예약 규칙 검사
    private final Clock clock; // "오늘"의 기준

    // WorkOrder를 id로 조회. 없으면 WORK_ORDER_NOT_FOUND(404). 접근 권한은 검사하지 않는 순수 조회라서,
    // 사용자에게 보여줄 조회는 아래 findById(id, loginId)를 써야 함
    public WorkOrder findById(Long id) {
        return workOrderRepository.findById(id)
                .orElseThrow(() -> new CustomException(ErrorCode.WORK_ORDER_NOT_FOUND));
    }

    // 사용자가 요청한 WorkOrder 조회: 요청자 본인이거나 ADMIN만 볼 수 있음 (남의 작업지시를 id만 바꿔서 열어보는 것을 막음)
    // 이 검사를 SecurityConfig의 URL 규칙이 아니라 서비스에서 하는 이유: "누구의 작업지시인가"는 데이터를 읽어야 알 수 있어서
    // 호출자(loginId)는 토큰에서 꺼낸 값이라 위조할 수 없음
    // ADMIN 여부를 토큰의 role이 아니라 DB의 최신 값으로 확인함: 토큰은 발급 시점의 역할이라 강등된 뒤에도 만료까지 통하지만,
    // DB 값은 즉시 반영됨. 요청자 비교를 위해 호출자의 DB id가 어차피 필요해서 사용자 조회는 추가 비용이 없음
    public WorkOrder findById(Long id, String loginId) {
        User caller = findCaller(loginId);
        // 없는 작업지시는 권한 검사보다 먼저 404로 응답됨
        WorkOrder workOrder = findById(id);
        checkOwnerOrAdmin(caller, workOrder);
        return workOrder;
    }

    // 토큰은 유효한데 호출자가 DB에 없는 경우(계정 삭제 등)는 404가 아니라 401: 신원을 인정할 수 없다는 뜻
    private User findCaller(String loginId) {
        return userRepository.findByLoginId(loginId)
                .orElseThrow(() -> new CustomException(ErrorCode.UNAUTHORIZED));
    }

    // 요청자 본인이거나 ADMIN만 통과. 조회, 취소, 종료가 같은 규칙을 쓰도록 한 곳에 둠
    private void checkOwnerOrAdmin(User caller, WorkOrder workOrder) {
        boolean isAdmin = caller.getRole() == UserRole.ADMIN;
        // 요청자는 문자열(loginId)이 아니라 id로 비교. requester가 null일 수 있는 예전 데이터(요청자 없이 저장된 것)는
        // 본인 것이 아니므로 NPE(500)가 나지 않게 null이면 비교하지 않음
        boolean isOwner = workOrder.getRequester() != null
                && workOrder.getRequester().getId().equals(caller.getId());

        // 남의 작업지시는 404(존재 자체를 숨김)가 아니라 403으로 응답: 존재 여부가 드러나는 것은 감수하는 선택
        // (id가 순차적이라 숨겨도 효과가 크지 않고, 403이어야 프론트가 "권한 없음"을 안내할 수 있음)
        // 존재 여부까지 숨겨야 하는 서비스라면 이 자리에서 WORK_ORDER_NOT_FOUND를 던지는 방식을 쓰기도 함
        if (!isAdmin && !isOwner) {
            throw new CustomException(ErrorCode.FORBIDDEN);
        }
    }

    // 설비의 "시간대"를 예약하는 메서드. 설비 상태는 바꾸지 않음 (상태는 실제 기계의 상태이고, 예약은 시간표)
    // 겹침 검사는 "없는지 조회한 뒤 새 행을 추가"하는 방식이라, 그 사이에 다른 요청이 끼어들면 둘 다 통과함
    // -> 설비별 Redis 분산락으로 같은 설비의 예약을 차례로 처리함 (서버가 여러 대여도 같은 Redis를 바라봄)
    public WorkOrder reserve(Long equipmentId, WorkOrder workOrder) {
        // equipmentId별로 서로 다른 락 -> 설비 1번을 잠갔다고 설비 2번 예약까지 막히지 않음
        RLock lock = redissonClient.getLock("equipment-lock:" + equipmentId);
        boolean isLocked = false;
        try {
            // waitTime=5초: 이미 락을 쥔 다른 요청이 있으면 이만큼 대기해봄
            // 유지 시간(leaseTime)은 지정하지 않음: Redisson이 처리하는 동안 락을 자동으로 연장하고(watchdog),
            // 서버가 죽으면 연장이 끊겨 잠시 뒤(기본 30초) 자동으로 풀림
            isLocked = lock.tryLock(5, TimeUnit.SECONDS);
            if (!isLocked) {
                // 5초를 기다려도 락을 못 얻음 = 같은 설비를 다른 요청이 계속 처리 중 -> 409로 응답
                throw new CustomException(ErrorCode.LOCK_ACQUISITION_FAILED);
            }
            // 순서가 중요: 락 획득 -> 트랜잭션 시작 -> 검사와 저장 -> 커밋 -> 락 해제
            // 메서드에 @Transactional을 붙이면 커밋이 락 해제보다 늦어져서, 다음 요청이 아직 커밋 안 된 예약을 못 보고 통과함
            // execute()는 커밋까지 마치고 돌아오므로, finally의 unlock()은 항상 커밋 뒤에 실행됨
            return transactionTemplate.execute(status -> {
                Equipment equipment = equipmentRepository.findForReservationById(equipmentId)
                        .orElseThrow(() -> new CustomException(ErrorCode.EQUIPMENT_NOT_FOUND));
                reservationPolicy.validate(equipment, workOrder.getStartTime(), workOrder.getEndTime());
                if (workOrderRepository.existsOverlap(equipmentId, WorkOrderStatus.CONFIRMED,
                        workOrder.getStartTime(), workOrder.getEndTime())) {
                    throw new CustomException(ErrorCode.RESERVATION_TIME_CONFLICT);
                }

                workOrder.setEquipment(equipment);
                workOrder.setRequester(userRepository.getReferenceById(workOrder.getRequester().getId()));
                workOrder.setStatus(WorkOrderStatus.CONFIRMED);
                return workOrderRepository.save(workOrder);
            });
        } catch (InterruptedException e) {
            // 락 대기 중 스레드가 멈추라는 신호를 받은 경우. 신호를 다시 표시해두고(interrupt),
            // 사용자 잘못이 아닌 서버 사정이라 500으로 응답
            Thread.currentThread().interrupt();
            throw new CustomException(ErrorCode.INTERNAL_SERVER_ERROR);
        } finally {
            if (isLocked && lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    // 컨트롤러가 호출하는 예약의 "입구". 요청 DTO를 엔티티로 조립한 뒤 위의 reserve(Long, WorkOrder)에 넘기는 역할만 함
    // 락 로직은 위의 reserve(Long, WorkOrder) 한 곳에만 두고 이 입구 메서드는 락을 직접 다루지 않음
    // (같은 이름의 메서드를 둔 오버로딩: 파라미터가 달라서 구분됨)
    // 요청자는 요청 본문이 아니라 로그인한 사용자(loginId)로 서버가 직접 조회 -> 다른 사람 이름으로 예약하는 위조를 차단
    // 상태(CONFIRMED)는 여기서 정하지 않고 기존 reserve 안에서 서버가 정함
    public WorkOrder reserve(Long equipmentId, ReserveRequest request, String loginId) {
        // 토큰은 유효한데 그 사용자가 DB에 없는 경우(예: 토큰 발급 뒤 계정 삭제)는 404(USER_NOT_FOUND)가 아니라
        // "요청자의 신원을 인정할 수 없다"는 뜻의 401(UNAUTHORIZED). 락을 잡기 전에 일어나는 검사라 Redis는 건드리지 않음
        User requester = userRepository.findByLoginId(loginId)
                .orElseThrow(() -> new CustomException(ErrorCode.UNAUTHORIZED));

        // record의 값은 getDescription()이 아니라 description()처럼 필드 이름 그대로 꺼냄
        WorkOrder workOrder = new WorkOrder();
        workOrder.setDescription(request.description());
        workOrder.setStartTime(request.startTime());
        workOrder.setEndTime(request.endTime());
        workOrder.setRequester(requester);

        // 인자가 (Long, WorkOrder)라서 자기 자신이 아니라 기존 메서드(락 로직)가 호출됨
        return reserve(equipmentId, workOrder);
    }

    // 설비의 하루 예약 현황, 날짜를 주지 않으면 오늘
    public List<WorkOrder> findDailyReservations(Long equipmentId, LocalDate date) {
        // 없는 설비는 빈 목록이 아니라 404: "예약이 없음"과 "설비가 없음"은 다른 상황
        if (!equipmentRepository.existsById(equipmentId)) {
            throw new CustomException(ErrorCode.EQUIPMENT_NOT_FOUND);
        }
        LocalDate target = date != null ? date : LocalDate.now(clock);
        LocalDateTime dayStart = target.atStartOfDay();
        // 하루 = 그 날 00:00부터 다음 날 00:00까지
        return workOrderRepository.findOverlapping(equipmentId, WorkOrderStatus.CONFIRMED, dayStart,
                dayStart.plusDays(1));
    }

    // 한 번에 내려줄 수 있는 최대 개수. 이보다 큰 size를 요청하면 이 값으로 줄여서 처리함
    private static final int MAX_PAGE_SIZE = 50;

    // 로그인한 사용자 본인의 작업지시를 최근 시작 순으로 페이지 단위 조회
    // 조회 대상은 URL이나 본문이 아니라 토큰에서 꺼낸 loginId라서 남의 것을 요청할 방법이 없음
    // page/size는 컨트롤러가 Pageable 통째로 받지 않고 숫자로만 받아 여기서 직접 만듦: Pageable을 그대로 받으면
    // 클라이언트가 sort 값을 보내 정렬 기준을 바꾸거나 없는 필드를 넣어 500을 낼 수 있고, 정렬은 쿼리에 고정해 둠
    // 잘못된 값(음수 page, 1 미만 size)는 400, 너무 큰 size는 오류가 아니라 상한으로 줄임
    // status가 null이면 상태로 거르지 않고 전체를 조회함
    public Page<WorkOrder> findMine(String loginId, WorkOrderStatus status, int page, int size) {
        if (page < 0 || size < 1) {
            throw new CustomException(ErrorCode.INVALID_REQUEST);
        }
        int limitedSize = Math.min(size, MAX_PAGE_SIZE);
        return workOrderRepository.findByRequesterLoginId(loginId, status, PageRequest.of(page, limitedSize));
    }

    // 시작 전의 확정 예약을 취소: 상태를 CANCELLED로 바꿔 그 시간대를 비움 (지우지 않고 이력으로 남김)
    // 취소와 종료가 동시에 와도 하나만 적용되도록, 행을 잠근 채로 상태를 확인하고 바꿈
    // 호출자 확인(401) -> 작업지시 조회(404) -> 권한(403) -> 상태/시각(409) 순서: 권한 없는 사람에게는 상태를 알려주지 않음
    // 여기는 Redis 락이 없어서 @Transactional로 충분함: 커밋은 메서드가 끝날 때 일어나고 행 잠금도 그때 풀림
    // (예약은 Redis 락이 메서드 안에 있어서, 락이 풀린 "뒤에" 커밋되는 틈이 생겨 TransactionTemplate을 썼음)
    @Transactional
    public WorkOrder cancel(Long id, String loginId) {
        WorkOrder workOrder = findLockedForChange(id, loginId);

        // 시작 정각부터는 이미 시작한 것으로 봄 (지금이 시작보다 "앞"일 때만 취소 가능)
        boolean beforeStart = LocalDateTime.now(clock).isBefore(workOrder.getStartTime());
        if (workOrder.getStatus() != WorkOrderStatus.CONFIRMED || !beforeStart) {
            throw new CustomException(ErrorCode.WORK_ORDER_NOT_CANCELLABLE);
        }
        // 저장 호출이 없어도 됨: 트랜잭션 안에서 읽은 엔티티는 바뀐 값이 커밋할 때 자동으로 반영됨
        workOrder.setStatus(WorkOrderStatus.CANCELLED);
        return workOrder;
    }

    // 사용 중인 확정 예약을 일찍 끝냄: 종료 시간을 지금으로 줄이고 COMPLETED로 바꿔, 남은 시간대를 다른 사람이 쓸 수 있게 함
    // 취소와 같은 순서(401 -> 404 -> 403 -> 409)와 같은 이유로 @Transactional + 행 잠금을 씀
    @Transactional
    public WorkOrder complete(Long id, String loginId) {
        WorkOrder workOrder = findLockedForChange(id, loginId);

        // 사용 중 = 시작 <= 지금 < 종료. 시작 전이면 취소할 일이고, 종료 정각부터는 이미 끝난 것으로 봄
        LocalDateTime now = LocalDateTime.now(clock);
        boolean inUse = !now.isBefore(workOrder.getStartTime()) && now.isBefore(workOrder.getEndTime());
        if (workOrder.getStatus() != WorkOrderStatus.CONFIRMED || !inUse) {
            throw new CustomException(ErrorCode.WORK_ORDER_NOT_COMPLETABLE);
        }
        workOrder.setEndTime(now);
        workOrder.setStatus(WorkOrderStatus.COMPLETED);
        return workOrder;
    }

    // 취소/종료 공통: 호출자 확인(401) -> 행을 잠그고 조회(404) -> 권한(403)
    // 잠금은 트랜잭션이 끝날 때까지 유지되므로 반드시 @Transactional 메서드 안에서 불러야 함
    private WorkOrder findLockedForChange(Long id, String loginId) {
        User caller = findCaller(loginId);
        WorkOrder workOrder = workOrderRepository.findWithLockById(id)
                .orElseThrow(() -> new CustomException(ErrorCode.WORK_ORDER_NOT_FOUND));
        checkOwnerOrAdmin(caller, workOrder);
        return workOrder;
    }

}