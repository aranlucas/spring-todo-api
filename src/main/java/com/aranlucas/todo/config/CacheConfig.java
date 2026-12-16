package com.aranlucas.todo.config;

import org.springframework.boot.cache.autoconfigure.RedisCacheManagerBuilderCustomizer;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheWriter;
import org.springframework.data.redis.connection.RedisConnectionFactory;

@Configuration(proxyBeanMethods = false)
@EnableCaching
public class CacheConfig {

    @Bean
    RedisCacheManagerBuilderCustomizer transactionAwareRedisCache(RedisConnectionFactory factory) {
        var writer = RedisCacheWriter.create(factory, config -> config.immediateWrites());
        return builder -> builder.cacheWriter(writer).transactionAware();
    }
}
