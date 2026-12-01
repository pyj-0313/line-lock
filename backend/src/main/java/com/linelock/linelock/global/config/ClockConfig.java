package com.linelock.linelock.global.config;

import java.time.Clock;
import java.time.ZoneId;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration 
public class ClockConfig {
    
    // "지금 시각"을 알려주는 시계를 빈으로 등록 -> 코드가 LocalDateTime.now()를 직접 부르지 않아서 테스트에서 시간을 고정할 수 있음
    // 서버의 기본 시간대(CI나 운영 서버는 보통 UTC)에 기대지 않고 공장의 시간대를 명시함: 사용자가 입력하는 시간이 한국 시간이라서
    @Bean
    public Clock clock() {
        return Clock.system(ZoneId.of("Asia/Seoul"));
    }
}
