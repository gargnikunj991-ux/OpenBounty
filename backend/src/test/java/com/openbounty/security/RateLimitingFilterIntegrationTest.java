package com.openbounty.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.openbounty.dto.request.auth.LoginRequest;
import com.openbounty.dto.request.milestone.MilestoneCreateRequest;
import com.openbounty.dto.request.proposal.ProposalCreateRequest;
import com.openbounty.enums.Role;
import com.openbounty.model.User;
import com.openbounty.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "openbounty.rate-limit.enabled=true",
        "openbounty.rate-limit.redis-enabled=false",
        "openbounty.rate-limit.auth-requests-per-minute=3",
        "openbounty.rate-limit.proposal-requests-per-minute=2",
        "openbounty.rate-limit.general-requests-per-minute=10"
})
@DisplayName("Bucket4j Rate Limiting Filter Integration Tests")
class RateLimitingFilterIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private RateLimitingService rateLimitingService;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private UserRepository userRepository;

    @BeforeEach
    void setUp() {
        rateLimitingService.clearLocalBuckets();
    }

    @Test
    @DisplayName("Auth endpoints enforce token bucket limit and return RFC 7807 429 when exhausted")
    void testAuthRateLimiting() throws Exception {
        String body = objectMapper.writeValueAsString(new LoginRequest("nonexistent@acme.io", "WrongPass123!"));

        // First 3 requests consume the 3-token auth bucket (401 from invalid creds, not 429)
        for (int i = 0; i < 3; i++) {
            mockMvc.perform(post("/api/auth/login")
                            .header("X-Forwarded-For", "198.51.100.10")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isUnauthorized())
                    .andExpect(header().exists("X-RateLimit-Remaining"));
        }

        // 4th request from same IP must be rejected with 429 Too Many Requests
        mockMvc.perform(post("/api/auth/login")
                        .header("X-Forwarded-For", "198.51.100.10")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("X-RateLimit-Remaining", "0"))
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.status").value(429))
                .andExpect(jsonPath("$.type").value("https://api.openbounty.dev/errors/rate-limit-exceeded"))
                .andExpect(jsonPath("$.title").value("Too Many Requests"));

        // Different IP maintains its own independent bucket
        mockMvc.perform(post("/api/auth/login")
                        .header("X-Forwarded-For", "198.51.100.11")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("X-RateLimit-Remaining", "2"));
    }

    @Test
    @DisplayName("Proposal submission endpoint enforces strict anti-spam token bucket")
    void testProposalSubmissionRateLimiting() throws Exception {
        User dev = User.builder()
                .id(999L)
                .name("Rate Test Dev")
                .email("ratelimit.dev@openbounty.dev")
                .role(Role.ROLE_DEVELOPER)
                .build();
        String devToken = jwtService.generateToken(dev);

        ProposalCreateRequest req = ProposalCreateRequest.builder()
                .approachDescription("Detailed architecture plan for solving the technical bounty challenge.")
                .proposedAmount(new BigDecimal("500.00"))
                .estimatedDays(5)
                .milestones(List.of(MilestoneCreateRequest.builder()
                        .title("Milestone 1")
                        .description("Deliver initial module")
                        .build()))
                .build();
        String body = objectMapper.writeValueAsString(req);

        for (int i = 0; i < 2; i++) {
            mockMvc.perform(post("/api/bounties/999999/proposals")
                            .header("Authorization", "Bearer " + devToken)
                            .header("X-Forwarded-For", "203.0.113.50")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(header().exists("X-RateLimit-Remaining"));
        }

        mockMvc.perform(post("/api/bounties/999999/proposals")
                        .header("Authorization", "Bearer " + devToken)
                        .header("X-Forwarded-For", "203.0.113.50")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("X-RateLimit-Remaining", "0"))
                .andExpect(jsonPath("$.status").value(429));
    }

    @Test
    @DisplayName("Actuator health endpoint bypasses API rate limiting")
    void testActuatorBypassesRateLimit() throws Exception {
        mockMvc.perform(get("/actuator/health")
                        .header("X-Forwarded-For", "203.0.113.99"))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("X-RateLimit-Remaining"));
    }
}
