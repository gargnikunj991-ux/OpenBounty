package com.openbounty.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Configuration properties controlling Bucket4j token-bucket rate limits.
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "openbounty.rate-limit")
public class RateLimitProperties {

    private boolean enabled = true;
    private boolean redisEnabled = true;
    private long authRequestsPerMinute = 20;
    private long proposalRequestsPerMinute = 15;
    private long generalRequestsPerMinute = 120;
}
