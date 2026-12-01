package com.linelock.linelock.workorder;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.linelock.linelock.global.config.SecurityConfig;
import com.linelock.linelock.global.exception.CustomException;
import com.linelock.linelock.global.exception.ErrorCode;
import com.linelock.linelock.global.security.JwtAccessDeniedHandler;
import com.linelock.linelock.global.security.JwtAuthenticationEntryPoint;
import com.linelock.linelock.global.security.JwtTokenProvider;
import com.linelock.linelock.user.User;

@WebMvcTest(ReservationController.class)
@Import({ SecurityConfig.class, JwtAuthenticationEntryPoint.class, JwtAccessDeniedHandler.class })
public class ReservationControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private WorkOrderService workOrderService;

    @MockitoBean
    private JwtTokenProvider jwtTokenProvider;

    @Test
    @WithMockUser(username = "me")
    void 예약현황은_필요한_값만_내려오고_내_예약이_표시된다() throws Exception {
        // given: 남의 예약 하나와 내 예약 하나 (작업 내용, 아이디, 비밀번호를 일부러 채움)
        when(workOrderService.findDailyReservations(1L, LocalDate.of(2026, 12, 2)))
                .thenReturn(List.of(workOrder(10L, "other", "홍길동", 10), workOrder(11L, "me", "나", 14)));

        // when & then
        mockMvc.perform(get("/api/equipments/1/reservations?date=2026-12-02"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].requesterName").value("홍길동"))
                .andExpect(jsonPath("$[0].mine").value(false))
                .andExpect(jsonPath("$[1].mine").value(true))
                // 필드가 정확히 4개: 새 필드가 실수로 추가되면 실패함
                .andExpect(jsonPath("$[0].length()").value(4))
                .andExpect(jsonPath("$[0].description").doesNotExist())
                .andExpect(jsonPath("$[0].loginId").doesNotExist())
                .andExpect(jsonPath("$[0].id").doesNotExist());
    }

    @Test
    @WithMockUser
    void 날짜가_없으면_null을_넘기고_예약이_없으면_빈배열() throws Exception {
        when(workOrderService.findDailyReservations(eq(1L), isNull())).thenReturn(List.of());

        mockMvc.perform(get("/api/equipments/1/reservations"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());
    }

    @Test
    @WithMockUser
    void 날짜_형식이_틀리면_400() throws Exception {
        mockMvc.perform(get("/api/equipments/1/reservations?date=abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    @WithMockUser
    void 없는_설비면_404() throws Exception {
        when(workOrderService.findDailyReservations(eq(999L), isNull()))
                .thenThrow(new CustomException(ErrorCode.EQUIPMENT_NOT_FOUND));

        mockMvc.perform(get("/api/equipments/999/reservations"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("EQUIPMENT_NOT_FOUND"));
    }

    @Test
    void 로그인하지_않으면_401() throws Exception {
        mockMvc.perform(get("/api/equipments/1/reservations"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    private WorkOrder workOrder(Long id, String loginId, String name, int hour) {
        User requester = new User();
        requester.setLoginId(loginId);
        requester.setPassword("encodedPassword");
        requester.setName(name);

        WorkOrder workOrder = new WorkOrder();
        workOrder.setId(id);
        workOrder.setRequester(requester);
        workOrder.setDescription("비밀 작업");
        workOrder.setStartTime(LocalDateTime.of(2026, 12, 2, hour, 0));
        workOrder.setEndTime(LocalDateTime.of(2026, 12, 2, hour + 1, 0));
        return workOrder;
    }
}