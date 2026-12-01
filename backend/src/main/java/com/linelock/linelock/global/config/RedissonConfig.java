package com.linelock.linelock.global.config;

import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RedissonConfig {
    // 주소를 필드가 아니라 파라미터로 받음: 설정값이 없으면 서버가 시작할 때 바로 알려줌
    @Bean
    public RedissonClient redissonClient(@Value("${redis.address}") String redisAddress) {
        Config config = new Config();
        config.useSingleServer().setAddress(redisAddress);
        return Redisson.create(config);
    }
}
