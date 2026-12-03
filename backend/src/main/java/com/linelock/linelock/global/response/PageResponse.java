package com.linelock.linelock.global.response;

import java.util.List;

import org.springframework.data.domain.Page;

// 페이지 단위 목록 응답의 공통 모양. Spring의 Page를 그대로 JSON으로 내보내지 않고 필요한 값만 골라 담음
// (Page 구현체를 직접 직렬화하면 JSON 구조가 Spring 내부 구현에 묶여 버전이 바뀔 때 응답이 달라질 수 있어서, 경고도 나옴)
// size는 요청한 값이 아니라 실제로 적용된 값: size=1000을 보내면 상한(50)으로 줄어든 값이 내려가 클라이언트가 알 수 있음
public record PageResponse<T>(
        List<T> content,
        int page, int size,
        long totalElements, int totalPages) {

    // 이미 DTO로 바뀐 Page<T>를 받아 응답 모양으로 변환. 객체가 없는 상태에서 호출하므로 static
    public static <T> PageResponse<T> from(Page<T> page) {
        return new PageResponse<>(
                page.getContent(),
                page.getNumber(), page.getSize(),
                page.getTotalElements(), page.getTotalPages());
    }

}
