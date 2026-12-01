package com.linelock.linelock.workorder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import com.linelock.linelock.equipment.Equipment;
import com.linelock.linelock.equipment.EquipmentRepository;
import com.linelock.linelock.equipment.EquipmentStatus;
import com.linelock.linelock.global.exception.CustomException;
import com.linelock.linelock.global.exception.ErrorCode;
import com.linelock.linelock.user.User;
import com.linelock.linelock.user.UserRepository;
import com.linelock.linelock.user.UserRole;

// 예약의 저장과 동시성을 실제 MySQL/Redis로 확인하는 통합 테스트
// 개발 DB를 건드리지 않도록 일회용 컨테이너를 띄워서 씀 (Docker가 실행 중이어야 함)
@SpringBootTest
@Testcontainers
public class WorkOrderIntegrationTest {

    @Container
    @ServiceConnection // 컨테이너의 접속 정보를 datasource 설정 대신 자동으로 사용
    static MySQLContainer mysql = new MySQLContainer("mysql:9");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7").withExposedPorts(6379);

    // 컨테이너는 매번 다른 포트로 뜨므로, 실행 시점에 알아낸 주소를 설정값으로 넣어줌
    @DynamicPropertySource
    static void redisProperties(DynamicPropertyRegistry registry) {
        registry.add("redis.address", () -> "redis://" + redis.getHost() + ":" + redis.getMappedPort(6379));
    }

    @Autowired
    private WorkOrderService workOrderService;

    @Autowired
    private EquipmentRepository equipmentRepository;

    @Autowired
    private UserRepository userRepository;

    // 진짜 Repository를 감싼 스파이: 평소에는 진짜로 동작하고, 원하는 메서드만 실패하게 만들 수 있음

    @MockitoSpyBean
    private WorkOrderRepository workOrderRepository;

    // 테스트끼리 영향을 주지 않도록 매번 비움 (참조하는 쪽인 작업지시를 먼저 삭제)
    @BeforeEach
    void cleanUp() {
        workOrderRepository.deleteAll();
        equipmentRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    void 동시에_예약해도_한_건만_성공한다() throws Exception {
        // given: 대기 중인 설비 하나에 10개의 요청이 몰리는 상황
        Equipment equipment = saveIdleEquipment();
        saveUser("it-user");
        int requestCount = 10;
        ExecutorService executor = Executors.newFixedThreadPool(requestCount);
        CountDownLatch ready = new CountDownLatch(requestCount); // 모든 스레드가 준비됐는지 세는 문
        CountDownLatch start = new CountDownLatch(1); // 한 번 열면 모두 동시에 출발하는 문
        List<Future<String>> futures = new ArrayList<>();

        for (int i = 0; i < requestCount; i++) {
            futures.add(executor.submit(() -> {
                ready.countDown();
                start.await();
                try {
                    workOrderService.reserve(equipment.getId(), request(), "it-user");
                    return "SUCCESS";
                } catch (CustomException e) {
                    return e.getErrorCode().name();
                }
            }));
        }

        // when
        ready.await();
        start.countDown();

        List<String> outcomes = new ArrayList<>();
        for (Future<String> future : futures) {
            outcomes.add(future.get(30, TimeUnit.SECONDS));
        }
        executor.shutdown();

        // then: 정확히 1건만 성공하고, 나머지는 충돌로 거절되며, 작업지시도 1건만 남음
        assertThat(outcomes).filteredOn(outcome -> outcome.equals("SUCCESS")).hasSize(1);
        assertThat(outcomes).filteredOn(outcome -> !outcome.equals("SUCCESS")).hasSize(requestCount - 1)
                .isSubsetOf(ErrorCode.EQUIPMENT_IN_USE.name(),
                        ErrorCode.LOCK_ACQUISITION_FAILED.name());
        assertThat(workOrderRepository.count()).isEqualTo(1);

        assertThat(equipmentRepository.findById(equipment.getId()).orElseThrow().getStatus())
                .isEqualTo(EquipmentStatus.RUNNING);
    }

    @Test
    void 작업지시_저장에_실패하면_설비는_대기로_남는다() {
        // given: 대기 중인 설비와 요청자, 그리고 작업지시 저장이 실패하는 상황
        Equipment equipment = saveIdleEquipment();
        saveUser("it-user");
        doThrow(new IllegalStateException("저장 실패 흉내")).when(workOrderRepository).save(any(WorkOrder.class));

        // whenß
        assertThatThrownBy(() -> workOrderService.reserve(equipment.getId(), request(), "it-user"))
                .hasMessage("저장 실패 흉내");

        // then: 설비 상태 변경도 함께 취소되어야 함
        Equipment found = equipmentRepository.findById(equipment.getId()).orElseThrow();
        assertThat(found.getStatus()).isEqualTo(EquipmentStatus.IDLE);
        assertThat(workOrderRepository.count()).isZero();
    }

    private Equipment saveIdleEquipment() {
        Equipment equipment = new Equipment();
        equipment.setEquipmentNumber("EQ-IT-001");
        equipment.setStatus(EquipmentStatus.IDLE);
        return equipmentRepository.save(equipment);
    }

    private User saveUser(String loginId) {
        User user = new User();
        user.setLoginId(loginId);
        user.setPassword("encodedPassword");
        user.setName("통합테스트");
        user.setRole(UserRole.USER);
        return userRepository.save(user);
    }

    private ReserveRequest request() {
        LocalDateTime start = LocalDateTime.of(2026, 12, 1, 10, 0);
        return new ReserveRequest("통합 테스트 작업", start, start.plusHours(1));
    }
}
