package com.linelock.linelock.workorder;

import java.security.Principal;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.linelock.linelock.global.response.PageResponse;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

@RestController // HTTP 요청을 받아 처리하고 반환값을 JSON으로 자동 변환해 응답하는 컨트롤러로 등록
@RequiredArgsConstructor // final 필드(workOrderService)를 받는 생성자를 자동 생성 (Lombok) -> Spring이 의존성 주입
@RequestMapping("/api/workorders") // 이 클래스의 모든 API 주소는 /api/workorders로 시작
public class WorkOrderController {

    private final WorkOrderService workOrderService;

    // GET /api/workorders/mine?status=CONFIRMED&page=0&size=20 : 로그인한 사용자 본인의 작업지시 목록 (최근 시작 순, 페이지 단위)
    // status는 선택(생략하면 전체). 없는 상태 값(status=abc)은 숫자 자리에 문자를 넣었을 때처럼 400으로 응답됨
    // 조회 대상은 URL이 아니라 토큰의 로그인 아이디(Principal)라서 남의 것은 요청할 방법이 없음
    // page는 0부터, size는 기본 20(서비스에서 최대 50으로 제한). 숫자가 아닌 값(page=abc)은 400으로 응답됨
    // 엔티티 -> DTO 변환은 컨트롤러에서 함 (설비는 쿼리에서 미리 읽어 와서 변환 중에 추가 쿼리가 나가지 않음)
    @GetMapping("/mine")
    public PageResponse<MyWorkOrderResponse> getMyWorkOrders(
            @RequestParam(required = false) WorkOrderStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            Principal principal) {
        return PageResponse.from(
                workOrderService.findMine(principal.getName(), status, page, size).map(MyWorkOrderResponse::from));
    }

    // GET /api/workorders/{id} : 특정 WorkOrder 조회
    // 엔티티가 아니라 WorkOrderResponse(DTO)로 응답 -> 연결된 Equipment(version)/User(password)의
    // 내부 필드가 밖으로 나가지 않음
    // 엔티티 -> DTO 변환은 서비스가 아니라 컨트롤러에서 함 ("밖으로 내보낼 모양"은 API 입구의 몫)
    // 요청자 본인이거나 ADMIN만 조회 가능 (남의 작업지시는 403). 조회자는 URL이나 본문이 아니라 토큰에서 꺼낸
    // 로그인 아이디(Principal)이므로 위조할 수 없고, 권한 검사 자체는 서비스에서 함
    @GetMapping("/{id}")
    public WorkOrderResponse getWorkOrderById(@PathVariable Long id, Principal principal) {
        return WorkOrderResponse.from(workOrderService.findById(id, principal.getName()));
    }

    // POST /api/workorders/{equipmentId}/reserve : 특정 설비를 예약
    // 값마다 "누가 정하는가"를 나눔: 설비는 URL 경로, 내용/시간은 요청 본문(ReserveRequest), 요청자는 로그인한
    // 사용자(Principal)
    // 요청자를 본문이 아니라 토큰에서 꺼내므로 다른 사람 이름으로 예약하는 위조가 불가능하고, 상태(CONFIRMED)는 서버가 정함
    // Principal: 이 파라미터를 선언해두면 Spring MVC가 "지금 로그인한 사용자"를 넣어줌. getName()이 로그인 아이디
    // (@AuthenticationPrincipal String 대신 Principal을 쓴 이유: 운영과 테스트(@WithMockUser)의
    // principal 타입이 달라도 getName()은 같게 동작)
    // @Valid: ReserveRequest의 규칙(내용 필수, 시간 필수, 종료>시작)을 컨트롤러 진입 전에 검사. 위반하면 400 +
    // 필드별 사유로 응답됨
    // (이게 없으면 규칙이 있어도 검사가 안 돼서 잘못된 값이 락 로직까지 들어감)
    // 참고: 예전에 있던 POST /api/workorders(엔티티를 그대로 저장)는 status를 클라이언트가 정해 락을 우회할 수 있어서
    // 삭제함 -> 예약은 이 경로 하나뿐
    @PostMapping("/{equipmentId}/reserve")
    public WorkOrderResponse reserve(@PathVariable Long equipmentId,
            @Valid @RequestBody ReserveRequest request,
            Principal principal) {
        return WorkOrderResponse.from(workOrderService.reserve(equipmentId, request, principal.getName()));
    }

    // POST /api/workorders/{id}/cancel : 시작 전의 확정 예약 취소
    // POST /api/workorders/{id}/complete : 사용 중인 확정 예약을 일찍 종료
    // 누가 요청했는지는 토큰의 로그인 아이디(Principal)로 정하고, 권한과 상태 검사는 서비스에서 함
    // 본문은 받지 않음: 바뀔 상태와 종료 시각은 서버가 정함 (클라이언트가 정하면 규칙을 우회할 수 있음)
    // 응답은 바뀐 작업지시. 화면이 설비 번호까지 다시 그릴 수 있게 목록과 같은 모양 (MyWorkOrderResponse)을 씀
    @PostMapping("/{id}/cancel")
    public MyWorkOrderResponse cancel(@PathVariable Long id, Principal principal) {
        return MyWorkOrderResponse.from(workOrderService.cancel(id, principal.getName()));
    }

    @PostMapping("/{id}/complete")
    public MyWorkOrderResponse complete(@PathVariable Long id, Principal principal) {
        return MyWorkOrderResponse.from(workOrderService.complete(id, principal.getName()));
    }
}
