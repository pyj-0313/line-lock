package com.linelock.linelock.workorder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.domain.Page;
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

import jakarta.persistence.EntityManagerFactory;

// 예약의 저장과 동시성을 실제 MySQL/Redis로 확인하는 통합 테스트
// 개발 DB를 건드리지 않도록 일회용 컨테이너를 띄워서 씀 (Docker가 실행 중이어야 함)
@SpringBootTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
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

    // 실행하는 날짜와 상관없이 같은 결과가 나오도록 "지금"을 2026-12-01 07:00으로 고정
    @TestConfiguration
    static class FixedClockConfig {
        @Bean
        @Primary
        Clock fixedClock() {
            ZoneId seoul = ZoneId.of("Asia/Seoul");
            return Clock.fixed(LocalDateTime.of(2026, 12, 1, 7, 0).atZone(seoul).toInstant(), seoul);
        }
    }

    @Autowired
    private WorkOrderService workOrderService;

    @Autowired
    private EquipmentRepository equipmentRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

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
    void 같은_시간대를_동시에_예약하면_한_건만_성공한다() throws Exception {
        // given: 같은 설비, 같은 시간대로 10개의 요청
        Equipment equipment = saveIdleEquipment();
        saveUser("it-user");
        List<ReserveRequest> requests = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            requests.add(request());
        }

        // when
        List<String> outcomes = reserveConcurrently(equipment.getId(), requests);

        // then
        assertThat(outcomes).filteredOn(outcome -> outcome.equals("SUCCESS")).hasSize(1);
        assertThat(outcomes).filteredOn(outcome -> !outcome.equals("SUCCESS")).hasSize(9)
                .isSubsetOf(ErrorCode.RESERVATION_TIME_CONFLICT.name(), ErrorCode.LOCK_ACQUISITION_FAILED.name());
        assertThat(workOrderRepository.count()).isEqualTo(1);
    }

    @Test
    void 겹치지_않는_시간대를_동시에_예약하면_모두_성공한다() throws Exception {
        // given: 08시부터 한 시간씩 이어지는 10개의 시간대 (앞뒤가 맞닿음)
        Equipment equipment = saveIdleEquipment();
        saveUser("it-user");
        List<ReserveRequest> requests = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            LocalTime start = LocalTime.of(8, 0).plusHours(i);
            requests.add(new ReserveRequest("통합 테스트 작업", at(start), at(start.plusHours(1))));
        }

        // when
        List<String> outcomes = reserveConcurrently(equipment.getId(), requests);

        // then
        assertThat(outcomes).containsOnly("SUCCESS");
        assertThat(workOrderRepository.count()).isEqualTo(10);
    }

    @Test
    void 예약해도_설비_상태는_바뀌지_않는다() {
        // given
        Equipment equipment = saveIdleEquipment();
        saveUser("it-user");

        // when
        workOrderService.reserve(equipment.getId(), request(), "it-user");

        // then
        Equipment found = equipmentRepository.findById(equipment.getId()).orElseThrow();
        assertThat(found.getStatus()).isEqualTo(EquipmentStatus.IDLE);
    }

    // 모든 요청을 같은 순간에 출발시키고, 각 요청의 결과(SUCCESS 또는 에러 코드)를 모음
    private List<String> reserveConcurrently(Long equipmentId, List<ReserveRequest> requests) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(requests.size());
        CountDownLatch ready = new CountDownLatch(requests.size()); // 모든 스레드가 준비됐는지 세는 문
        CountDownLatch start = new CountDownLatch(1); // 한 번 열면 모두 동시에 출발하는 문
        List<Future<String>> futures = new ArrayList<>();

        for (ReserveRequest request : requests) {
            futures.add(executor.submit(() -> {
                ready.countDown();
                start.await();
                try {
                    workOrderService.reserve(equipmentId, request, "it-user");
                    return "SUCCESS";
                } catch (CustomException e) {
                    return e.getErrorCode().name();
                }
            }));
        }

        ready.await();
        start.countDown();

        List<String> outcomes = new ArrayList<>();
        for (Future<String> future : futures) {
            outcomes.add(future.get(30, TimeUnit.SECONDS));
        }
        executor.shutdown();
        return outcomes;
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

        // 방어선으로 올린 설비 버전도 함께 되돌아가야 함
        assertThat(found.getVersion()).isEqualTo(equipment.getVersion());
    }

    // 기존 예약 10:00~12:00에 대해 새 시간대가 겹치는지 확인 (마지막 줄은 앞쪽이 맞닿는 경우)
    @ParameterizedTest(name = "{0}~{1} 겹침={2}")
    @CsvSource({
            "08:00, 09:00, false",
            "09:00, 11:00, true",
            "10:30, 11:30, true",
            "09:00, 13:00, true",
            "12:00, 14:00, false",
            "08:00, 10:00, false"
    })
    void 겹치는_시간대만_찾아낸다(LocalTime start, LocalTime end, boolean expected) {
        // givne
        Equipment equipment = saveIdleEquipment();
        saveWorkOrderFromTenToNoon(equipment, WorkOrderStatus.CONFIRMED);

        boolean overlap = workOrderRepository.existsOverlap(equipment.getId(),
                WorkOrderStatus.CONFIRMED, at(start), at(end));

        // then
        assertThat(overlap).isEqualTo(expected);
    }

    @Test
    void 다른_설비나_확정이_아닌_예약은_겹침이_아니다() {
        // given: 같은 시간대지만 (1) 다른 설비의 확정 예약, (2) 같은 설비의 완료된 예약
        Equipment target = saveIdleEquipment();
        Equipment other = new Equipment();
        other.setEquipmentNumber("EQ-IT-002");
        other.setStatus(EquipmentStatus.IDLE);
        other = equipmentRepository.save(other);
        saveWorkOrderFromTenToNoon(other, WorkOrderStatus.CONFIRMED);
        saveWorkOrderFromTenToNoon(target, WorkOrderStatus.COMPLETED);

        // when
        boolean overlap = workOrderRepository.existsOverlap(target.getId(),
                WorkOrderStatus.CONFIRMED,
                at(LocalTime.of(10, 0)), at(LocalTime.of(12, 0)));

        // then
        assertThat(overlap).isFalse();
    }

    @Test
    void 하루_예약현황은_그_날에_걸친_확정_예약만_시작순으로() {
        // given: 12/02 기준. 저장 순서를 일부러 섞음
        Equipment equipment = saveIdleEquipment();
        User user = saveUser("it-user");
        saveReservation(equipment, user, dt(2, 23), dt(3, 1),
                WorkOrderStatus.CONFIRMED); // 다음 날로 넘어감: 포함
        saveReservation(equipment, user, dt(1, 22), dt(2, 0),
                WorkOrderStatus.CONFIRMED); // 자정에 끝남: 제외
        saveReservation(equipment, user, dt(2, 10), dt(2, 11),
                WorkOrderStatus.CONFIRMED); // 포함
        saveReservation(equipment, user, dt(3, 0), dt(3, 2),
                WorkOrderStatus.CONFIRMED); // 다음 날 자정 시작: 제외
        saveReservation(equipment, user, dt(1, 22), dt(2, 2),
                WorkOrderStatus.CONFIRMED); // 전날부터 이어짐: 포함
        saveReservation(equipment, user, dt(2, 12), dt(2, 13),
                WorkOrderStatus.COMPLETED); // 확정 아님: 제외

        // when
        List<WorkOrder> found = workOrderService.findDailyReservations(equipment.getId(), LocalDate.of(2026, 12, 2));

        // then
        assertThat(found).extracting(WorkOrder::getStartTime)
                .containsExactly(dt(1, 22), dt(2, 10), dt(2, 23));
    }

    @Test
    void 날짜가_없으면_오늘의_예약현황() {
        //given: 시계는 2026-12-01로 고정
        Equipment equipment = saveIdleEquipment();
        User user = saveUser("it-user");
        saveReservation(equipment, user, dt(1, 9), dt(1, 10),
                WorkOrderStatus.CONFIRMED);
        saveReservation(equipment, user, dt(2, 9), dt(2, 10),
                WorkOrderStatus.CONFIRMED);

        // when
        List<WorkOrder> found = workOrderService.findDailyReservations(equipment.getId(), null);

        // then

        assertThat(found).extracting(WorkOrder::getStartTime).containsExactly(dt(1, 9));
    }

    @Test
    void 예약이_늘어도_예약현황_조회_쿼리_수는_같다() {
        // given: 12/03에는 1건, 12/04에는 5건. 예약자는 모두 다른 사람
        // (같은 사람이면 한 번 읽은 것을 재사용해서 N+1이 숨음)
        Equipment equipment = saveIdleEquipment();
        saveReservation(equipment, saveUser("it-user-0"), dt(3, 9), dt(3, 10), WorkOrderStatus.CONFIRMED);
        for (int i = 1; i <= 5; i++) {
            saveReservation(equipment, saveUser("it-user-" + i), dt(4, 8 + i), dt(4, 9 + i),
                    WorkOrderStatus.CONFIRMED);
        }

        // when & then
        long queriesForOne = countQueries(equipment.getId(),
                LocalDate.of(2026, 12, 3));
        long queriesForFive = countQueries(equipment.getId(),
                LocalDate.of(2026, 12, 4));
        assertThat(queriesForFive).isEqualTo(queriesForOne);
    }

    private long countQueries(Long equipmentId, LocalDate date) {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        workOrderService.findDailyReservations(equipmentId, date);
        return statistics.getPrepareStatementCount();
    }

    @Test
    void 내_작업지시는_내_것만_상태와_관계없이_최근_시작순으로() {
        // given: 저장 순서를 일부러 섞음. 다른 사람의 작업지시도 하나 있음
        Equipment equipment = saveIdleEquipment();
        User me = saveUser("it-me");
        User other = saveUser("it-other");
        saveReservation(equipment, me, dt(2, 9), dt(2, 10), WorkOrderStatus.CONFIRMED);
        saveReservation(equipment, me, dt(4, 9), dt(4, 10), WorkOrderStatus.CONFIRMED);
        saveReservation(equipment, me, dt(1, 9), dt(1, 10), WorkOrderStatus.COMPLETED); // 확정이 아니어도 내 이력: 포함
        saveReservation(equipment, me, dt(3, 9), dt(3, 10), WorkOrderStatus.CONFIRMED);
        saveReservation(equipment, other, dt(5, 9), dt(5, 10), WorkOrderStatus.CONFIRMED); // 남의 것: 제외

        // when
        Page<WorkOrder> found = workOrderService.findMine("it-me", null, 0, 20);

        // then
        assertThat(found.getContent()).extracting(WorkOrder::getStartTime)
                .containsExactly(dt(4, 9), dt(3, 9), dt(2, 9), dt(1, 9));
        assertThat(found.getTotalElements()).isEqualTo(4);
    }

    @Test
    void 내_작업지시를_상태로_거르면_그_상태만_최근_시작순으로_나온다() {
        // givne: 상태를 섞어서 저장
        Equipment equipment = saveIdleEquipment();
        User me = saveUser("it-me");
        saveReservation(equipment, me, dt(1, 9), dt(1, 10),
                WorkOrderStatus.COMPLETED);
        saveReservation(equipment, me, dt(2, 9), dt(2, 10),
                WorkOrderStatus.CANCELLED);
        saveReservation(equipment, me, dt(3, 9), dt(3, 10),
                WorkOrderStatus.CONFIRMED);
        saveReservation(equipment, me, dt(4, 9), dt(4, 10),
                WorkOrderStatus.CONFIRMED);

        // when
        Page<WorkOrder> confirmed = workOrderService.findMine("it-me", WorkOrderStatus.CONFIRMED, 0, 20);
        Page<WorkOrder> cancelled = workOrderService.findMine("it-me", WorkOrderStatus.CANCELLED, 0, 20);

        // then: 그 상태만, 거른 뒤에도 최근 시작순
        assertThat(confirmed.getContent()).extracting(WorkOrder::getStartTime)
                .containsExactly(dt(4, 9), dt(3, 9));
        assertThat(cancelled.getContent()).extracting(WorkOrder::getStartTime)
                .containsExactly(dt(2, 9));
    }

    @Test
    void 상태로_거르면_전체_개수와_페이지_수도_거른_결과_기준이다() {
        // given: 확정 5건, 다른 상태 2건
        Equipment equipment = saveIdleEquipment();
        User me = saveUser("it-me");
        for (int day = 1; day <= 5; day++) {
            saveReservation(equipment, me, dt(day, 9), dt(day, 10),
                    WorkOrderStatus.CONFIRMED);
        }
        saveReservation(equipment, me, dt(6, 9), dt(6, 10),
                WorkOrderStatus.CANCELLED);
        saveReservation(equipment, me, dt(7, 9), dt(7, 10),
                WorkOrderStatus.COMPLETED);

        // when: 확정만 2건씩 첫 페이지와 마지막 페이지를 읽음
        Page<WorkOrder> first = workOrderService.findMine("it-me",
                WorkOrderStatus.CONFIRMED, 0, 2);
        Page<WorkOrder> last = workOrderService.findMine("it-me",
                WorkOrderStatus.CONFIRMED, 2, 2);

        // then: 전체 7건이 아니라 거른 5건 기준 (개수 쿼리에 조건이 빠지면 7, 4가 나옴)
        assertThat(first.getTotalElements()).isEqualTo(5);
        assertThat(first.getTotalPages()).isEqualTo(3);
        assertThat(first.getContent()).hasSize(2);
        assertThat(last.getContent()).extracting(WorkOrder::getStartTime).containsExactly(dt(1, 9));
    }

    @Test
    void 상태로_걸러도_남의_작업지시는_나오지_않는다() {
        Equipment equipment = saveIdleEquipment();
        User me = saveUser("it-me");
        User other = saveUser("it-other");
        saveReservation(equipment, me, dt(1, 9), dt(1, 10),
                WorkOrderStatus.CONFIRMED);
        saveReservation(equipment, other, dt(2, 9), dt(2, 10),
                WorkOrderStatus.CONFIRMED);

        Page<WorkOrder> found = workOrderService.findMine("it-me",
                WorkOrderStatus.CONFIRMED, 0, 20);

        assertThat(found.getContent()).extracting(WorkOrder::getStartTime).containsExactly(dt(1, 9));
        assertThat(found.getTotalElements()).isEqualTo(1);
    }

    @Test
    void 시작_시간이_같은_25건을_나눠_읽어도_중복과_누락이_없고_번호_내림차순() {
        // given: 시작 시간이 모두 같아서 시간만으로는 순서가 정해지지 않음 (번호가 보조 기준)
        Equipment equipment = saveIdleEquipment();
        User me = saveUser("it-me");
        for (int i = 0; i < 25; i++) {
            saveReservation(equipment, me, dt(2, 9), dt(2, 10), WorkOrderStatus.CONFIRMED);
        }

        // when: 10개씩 3페이지를 차례로 읽음
        List<Long> ids = new ArrayList<>();
        for (int page = 0; page < 3; page++) {
            workOrderService.findMine("it-me", null, page, 10).getContent().forEach(w -> ids.add(w.getId()));
        }

        // then
        assertThat(ids).hasSize(25).doesNotHaveDuplicates().isSortedAccordingTo(Comparator.reverseOrder());
    }

    @ParameterizedTest
    @CsvSource({ "0, 10, 10", "1, 10, 10", "2, 10, 5", "3, 10, 0" })
    void 내_작업지시_페이지_경계(int page, int size, int expectedCount) {
        // given: 25건 -> 10개씩 3페이지(10, 10, 5). 범위를 벗어난 페이지(3)는 오류가 아니라 빈 목록
        Equipment equipment = saveIdleEquipment();
        User me = saveUser("it-me");
        for (int i = 0; i < 25; i++) {
            LocalDateTime start = dt(1, 0).plusHours(i);
            saveReservation(equipment, me, start, start.plusHours(1), WorkOrderStatus.CONFIRMED);
        }

        // when
        Page<WorkOrder> found = workOrderService.findMine("it-me", null, page, size);

        // then
        assertThat(found.getContent()).hasSize(expectedCount);
        assertThat(found.getTotalElements()).isEqualTo(25);
        assertThat(found.getTotalPages()).isEqualTo(3);
    }

    @Test
    void size가_상한보다_크면_50개로_줄여서_조회한다() {
        // given: 55건
        Equipment equipment = saveIdleEquipment();
        User me = saveUser("it-me");
        for (int i = 0; i < 55; i++) {
            LocalDateTime start = dt(1, 0).plusHours(i);
            saveReservation(equipment, me, start, start.plusHours(1), WorkOrderStatus.CONFIRMED);
        }

        // when: 1000개를 요청
        Page<WorkOrder> found = workOrderService.findMine("it-me", null, 0, 1000);

        // then
        assertThat(found.getSize()).isEqualTo(50);
        assertThat(found.getContent()).hasSize(50);
        assertThat(found.getTotalPages()).isEqualTo(2);
    }

    @ParameterizedTest
    @CsvSource({ "-1, 20", "0, 0", "0, -5" })
    void 잘못된_page나_size는_INVALID_REQUEST(int page, int size) {
        assertThatThrownBy(() -> workOrderService.findMine("it-me", null, page, size))
                .isInstanceOf(CustomException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_REQUEST);
    }

    @Test
    void 작업지시가_없으면_빈_목록() {
        saveUser("it-me");

        Page<WorkOrder> found = workOrderService.findMine("it-me", null, 0, 20);

        assertThat(found.getContent()).isEmpty();
        assertThat(found.getTotalElements()).isZero();
        assertThat(found.getTotalPages()).isZero();
    }

    @Test
    void 항목이_늘어도_내_작업지시_조회_쿼리_수는_같다() {
        // given: 한 사람은 1건, 다른 사람은 5건. 설비는 모두 다름
        // (같은 설비면 한 번 읽은 것을 재사용해서 N+1이 숨음)
        User one = saveUser("it-one");
        User five = saveUser("it-five");
        saveReservation(saveEquipment("EQ-Q-0"), one, dt(3, 9), dt(3, 10), WorkOrderStatus.CONFIRMED);
        for (int i = 1; i <= 5; i++) {
            saveReservation(saveEquipment("EQ-Q-" + i), five, dt(3, 8 + i), dt(3, 9 + i),
                    WorkOrderStatus.CONFIRMED);
        }

        // when & then
        long queriesForOne = countMineQueries("it-one");
        long queriesForFive = countMineQueries("it-five");
        assertThat(queriesForFive).isEqualTo(queriesForOne);
    }

    @Test
    void 시작_전_예약을_취소하면_그_시간을_다시_예약할_수_있다() {
        Equipment equipment = saveIdleEquipment();
        User me = saveUser("it-me");
        saveUser("it-other");
        WorkOrder saved = saveReservation(equipment, me, dt(1, 10), dt(1, 11), WorkOrderStatus.CONFIRMED);

        workOrderService.cancel(saved.getId(), "it-me");

        assertThat(reload(saved).getStatus()).isEqualTo(WorkOrderStatus.CANCELLED);
        assertThat(workOrderService.findDailyReservations(equipment.getId(), LocalDate.of(2026, 12, 1))).isEmpty();
        workOrderService.reserve(equipment.getId(), new ReserveRequest("재예약", dt(1, 10), dt(1, 11)), "it-other");
        assertThat(workOrderRepository.count()).isEqualTo(2); // 취소한 기록은 남아 있음
    }

    @Test
    void 사용_중인_예약을_종료하면_종료_시간이_지금이_되고_남은_시간을_예약할_수_있다() {
        Equipment equipment = saveIdleEquipment();
        User me = saveUser("it-me");
        saveUser("it-other");
        WorkOrder saved = saveReservation(equipment, me, dt(1, 6), dt(1, 9), WorkOrderStatus.CONFIRMED);

        workOrderService.complete(saved.getId(), "it-me");

        assertThat(reload(saved).getStatus()).isEqualTo(WorkOrderStatus.COMPLETED);
        assertThat(reload(saved).getEndTime()).isEqualTo(dt(1, 7));
        workOrderService.reserve(equipment.getId(), new ReserveRequest("이어서", dt(1, 7), dt(1, 9)), "it-other");
        assertThat(workOrderRepository.count()).isEqualTo(2);
    }

    @ParameterizedTest
    @CsvSource({ "7, 9, CONFIRMED", "6, 9, CONFIRMED", "10, 11, CANCELLED", "10, 11, COMPLETED" })
    void 취소할_수_없는_예약은_거절되고_바뀌지_않는다(int startHour, int endHour, WorkOrderStatus status) {
        // 7시 시작은 "지금 = 시작 정각" 경계: 이미 시작한 것으로 봄
        Equipment equipment = saveIdleEquipment();
        User me = saveUser("it-me");
        WorkOrder saved = saveReservation(equipment, me, dt(1, startHour), dt(1, endHour), status);

        assertThatThrownBy(() -> workOrderService.cancel(saved.getId(), "it-me"))
                .isInstanceOf(CustomException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.WORK_ORDER_NOT_CANCELLABLE);
        assertThat(reload(saved).getStatus()).isEqualTo(status);
    }

    @ParameterizedTest
    @CsvSource({ "8, 9, CONFIRMED", "5, 7, CONFIRMED", "4, 6, CONFIRMED", "6, 9, CANCELLED", "6, 9, COMPLETED" })
    void 종료할_수_없는_예약은_거절되고_바뀌지_않는다(int startHour, int endHour, WorkOrderStatus status) {
        // 5~7시는 "지금 = 종료 정각" 경계: 이미 끝난 것으로 봄
        Equipment equipment = saveIdleEquipment();
        User me = saveUser("it-me");
        WorkOrder saved = saveReservation(equipment, me, dt(1, startHour), dt(1, endHour), status);

        assertThatThrownBy(() -> workOrderService.complete(saved.getId(), "it-me"))
                .isInstanceOf(CustomException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.WORK_ORDER_NOT_COMPLETABLE);
        assertThat(reload(saved).getStatus()).isEqualTo(status);
        assertThat(reload(saved).getEndTime()).isEqualTo(dt(1, endHour));
    }

    @Test
    void 시작_정각의_예약은_종료할_수_있다() {
        Equipment equipment = saveIdleEquipment();
        User me = saveUser("it-me");
        WorkOrder saved = saveReservation(equipment, me, dt(1, 7), dt(1, 9), WorkOrderStatus.CONFIRMED);

        workOrderService.complete(saved.getId(), "it-me");

        assertThat(reload(saved).getStatus()).isEqualTo(WorkOrderStatus.COMPLETED);
    }

    @Test
    void 남의_예약은_취소할_수_없고_ADMIN은_할_수_있다() {
        Equipment equipment = saveIdleEquipment();
        User me = saveUser("it-me");
        saveUser("it-other");
        User admin = saveUser("it-admin");
        admin.setRole(UserRole.ADMIN);
        userRepository.save(admin);
        WorkOrder saved = saveReservation(equipment, me, dt(1, 10), dt(1, 11), WorkOrderStatus.CONFIRMED);

        assertThatThrownBy(() -> workOrderService.cancel(saved.getId(), "it-other"))
                .isInstanceOf(CustomException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.FORBIDDEN);
        assertThat(reload(saved).getStatus()).isEqualTo(WorkOrderStatus.CONFIRMED);

        workOrderService.cancel(saved.getId(), "it-admin");
        assertThat(reload(saved).getStatus()).isEqualTo(WorkOrderStatus.CANCELLED);
    }

    @Test
    void 없는_작업지시를_취소하면_404() {
        saveUser("it-me");

        assertThatThrownBy(() -> workOrderService.cancel(999999L, "it-me"))
                .isInstanceOf(CustomException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.WORK_ORDER_NOT_FOUND);
    }

    @Test
    void 같은_예약을_동시에_취소하면_한_번만_성공한다() throws Exception {
        Equipment equipment = saveIdleEquipment();
        User me = saveUser("it-me");
        WorkOrder saved = saveReservation(equipment, me, dt(1, 10), dt(1, 11), WorkOrderStatus.CONFIRMED);

        List<String> outcomes = runConcurrently(10, () -> workOrderService.cancel(saved.getId(), "it-me"));

        assertThat(outcomes).filteredOn(o -> o.equals("SUCCESS")).hasSize(1);
        assertThat(outcomes).filteredOn(o -> o.equals(ErrorCode.WORK_ORDER_NOT_CANCELLABLE.name())).hasSize(9);
    }

    @Test
    void 같은_예약을_동시에_종료하면_한_번만_성공한다() throws Exception {
        Equipment equipment = saveIdleEquipment();
        User me = saveUser("it-me");
        WorkOrder saved = saveReservation(equipment, me, dt(1, 6), dt(1, 9), WorkOrderStatus.CONFIRMED);

        List<String> outcomes = runConcurrently(10, () -> workOrderService.complete(saved.getId(), "it-me"));

        assertThat(outcomes).filteredOn(o -> o.equals("SUCCESS")).hasSize(1);
        assertThat(outcomes).filteredOn(o -> o.equals(ErrorCode.WORK_ORDER_NOT_COMPLETABLE.name())).hasSize(9);
    }

    private long countMineQueries(String loginId) {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        workOrderService.findMine(loginId, null, 0, 20).map(MyWorkOrderResponse::from);
        return statistics.getPrepareStatementCount();
    }

    private WorkOrder reload(WorkOrder workOrder) {
        return workOrderRepository.findById(workOrder.getId()).orElseThrow();
    }

    // 같은 일을 여러 스레드가 동시에 하게 하고 결과("SUCCESS" 또는 에러 코드 이름)를 모음
    private List<String> runConcurrently(int count, Runnable action) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(count);
        CountDownLatch ready = new CountDownLatch(count);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> futures = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            futures.add(executor.submit(() -> {
                ready.countDown();
                start.await();
                try {
                    action.run();
                    return "SUCCESS";
                } catch (CustomException e) {
                    return e.getErrorCode().name();
                }
            }));
        }
        ready.await();
        start.countDown();
        List<String> outcomes = new ArrayList<>();
        for (Future<String> future : futures) {
            outcomes.add(future.get(30, TimeUnit.SECONDS));
        }
        executor.shutdown();
        return outcomes;
    }

    private LocalDateTime dt(int day, int hour) {
        return LocalDateTime.of(2026, 12, day, hour, 0);
    }

    private WorkOrder saveReservation(Equipment equipment, User requester, LocalDateTime start, LocalDateTime end,
            WorkOrderStatus status) {
        WorkOrder workOrder = new WorkOrder();
        workOrder.setEquipment(equipment);
        workOrder.setRequester(requester);
        workOrder.setStartTime(start);
        workOrder.setEndTime(end);
        workOrder.setStatus(status);
        return workOrderRepository.save(workOrder);
    }

    private LocalDateTime at(LocalTime time) {
        return LocalDate.of(2026, 12, 1).atTime(time);
    }

    private void saveWorkOrderFromTenToNoon(Equipment equipment, WorkOrderStatus status) {
        WorkOrder workOrder = new WorkOrder();
        workOrder.setEquipment(equipment);
        workOrder.setStatus(status);
        workOrder.setStartTime(at(LocalTime.of(10, 0)));
        workOrder.setEndTime(at(LocalTime.of(12, 0)));
        workOrderRepository.save(workOrder);
    }

    private Equipment saveEquipment(String equipmentNumber) {
        Equipment equipment = new Equipment();
        equipment.setEquipmentNumber(equipmentNumber);
        equipment.setStatus(EquipmentStatus.IDLE);
        return equipmentRepository.save(equipment);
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
