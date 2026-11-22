package com.openbounty.security;

import com.openbounty.config.RateLimitProperties;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.distributed.ExpirationAfterWriteStrategy;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import io.github.bucket4j.redis.lettuce.cas.LettuceBasedProxyManager;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.codec.ByteArrayCodec;
import io.lettuce.core.codec.RedisCodec;
import io.lettuce.core.codec.StringCodec;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Token-bucket rate limiting service backed by distributed Bucket4j + Redis (Lettuce),
 * with automatic fallback to local in-memory Bucket4j buckets when Redis is disabled or unavailable.
 */
@Slf4j
@Service
public class RateLimitingService {

    public enum RateLimitTier {
        AUTH,
        PROPOSAL,
        GENERAL
    }

    private final RateLimitProperties properties;
    private final Map<String, Bucket> localBuckets = new ConcurrentHashMap<>();
    private ProxyManager<String> redisProxyManager;
    private StatefulRedisConnection<String, byte[]> redisConnection;

    public RateLimitingService(RateLimitProperties properties,
                               ObjectProvider<RedisConnectionFactory> connectionFactoryProvider) {
        this.properties = properties;
        if (properties.isEnabled() && properties.isRedisEnabled()) {
            RedisConnectionFactory factory = connectionFactoryProvider.getIfAvailable();
            if (factory instanceof LettuceConnectionFactory lettuceFactory) {
                initRedisProxyManager(lettuceFactory);
            }
        }
    }

    private void initRedisProxyManager(LettuceConnectionFactory lettuceFactory) {
        try {
            Object nativeClient = lettuceFactory.getNativeClient();
            if (nativeClient instanceof RedisClient redisClient) {
                RedisCodec<String, byte[]> codec = RedisCodec.of(StringCodec.UTF8, ByteArrayCodec.INSTANCE);
                this.redisConnection = redisClient.connect(codec);
                this.redisProxyManager = LettuceBasedProxyManager.builderFor(this.redisConnection)
                        .withExpirationStrategy(
                                ExpirationAfterWriteStrategy.basedOnTimeForRefillingBucketUpToMax(Duration.ofMinutes(5))
                        )
                        .build();
                log.info("Initialized distributed Bucket4j Redis rate limiter");
            }
        } catch (Exception ex) {
            log.warn("Redis unavailable for Bucket4j rate limiting ({}). Falling back to local in-memory buckets.",
                    ex.getMessage());
            this.redisProxyManager = null;
        }
    }

    @PreDestroy
    public void shutdown() {
        if (redisConnection != null) {
            try {
                redisConnection.close();
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * Attempts to consume 1 token from the bucket identified by client key and tier.
     */
    public ConsumptionProbe tryConsume(String clientKey, RateLimitTier tier) {
        String bucketKey = "rate-limit:" + tier.name().toLowerCase() + ":" + clientKey;
        Bucket bucket = resolveBucket(bucketKey, tier);
        try {
            return bucket.tryConsumeAndReturnRemaining(1);
        } catch (Exception ex) {
            log.warn("Distributed rate limit check failed for key '{}': {}. Falling back to local bucket.",
                    bucketKey, ex.getMessage());
            return localBuckets.computeIfAbsent(bucketKey, k -> createLocalBucket(tier))
                    .tryConsumeAndReturnRemaining(1);
        }
    }

    private Bucket resolveBucket(String bucketKey, RateLimitTier tier) {
        if (redisProxyManager != null) {
            Supplier<BucketConfiguration> configSupplier = () -> buildConfiguration(tier);
            return redisProxyManager.builder().build(bucketKey, configSupplier);
        }
        return localBuckets.computeIfAbsent(bucketKey, k -> createLocalBucket(tier));
    }

    private Bucket createLocalBucket(RateLimitTier tier) {
        long capacity = capacityForTier(tier);
        Bandwidth limit = Bandwidth.builder()
                .capacity(capacity)
                .refillGreedy(capacity, Duration.ofMinutes(1))
                .build();
        return Bucket.builder().addLimit(limit).build();
    }

    private BucketConfiguration buildConfiguration(RateLimitTier tier) {
        long capacity = capacityForTier(tier);
        Bandwidth limit = Bandwidth.builder()
                .capacity(capacity)
                .refillGreedy(capacity, Duration.ofMinutes(1))
                .build();
        return BucketConfiguration.builder().addLimit(limit).build();
    }

    private long capacityForTier(RateLimitTier tier) {
        return switch (tier) {
            case AUTH -> Math.max(1, properties.getAuthRequestsPerMinute());
            case PROPOSAL -> Math.max(1, properties.getProposalRequestsPerMinute());
            case GENERAL -> Math.max(1, properties.getGeneralRequestsPerMinute());
        };
    }

    /**
     * Clears in-memory buckets (useful for test isolation).
     */
    public void clearLocalBuckets() {
        localBuckets.clear();
    }
}
