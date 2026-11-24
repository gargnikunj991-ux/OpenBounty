package com.openbounty.containers;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.openbounty.dto.request.auth.LoginRequest;
import com.openbounty.dto.request.bounty.BountyCreateRequest;
import com.openbounty.enums.BountyCategory;
import com.openbounty.enums.BountyStatus;
import com.openbounty.enums.MilestoneStatus;
import com.openbounty.enums.ProposalStatus;
import com.openbounty.enums.Role;
import com.openbounty.model.Bounty;
import com.openbounty.model.Milestone;
import com.openbounty.model.Proposal;
import com.openbounty.model.User;
import com.openbounty.repository.BountyRepository;
import com.openbounty.repository.LedgerEntryRepository;
import com.openbounty.repository.LedgerTransactionRepository;
import com.openbounty.repository.MilestoneRepository;
import com.openbounty.repository.ProposalRepository;
import com.openbounty.repository.RefreshTokenRepository;
import com.openbounty.repository.ReviewRepository;
import com.openbounty.repository.UserRepository;
import com.openbounty.security.JwtService;
import com.openbounty.security.UserPrincipal;
import com.openbounty.service.BountyService;
import com.openbounty.service.EscrowLedgerService;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.cache.CacheManager;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
@DisplayName("Testcontainers Integration Suite (Real PostgreSQL 16 + Redis 7.2)")
class PostgresRedisContainerIntegrationTest extends AbstractPostgresRedisContainerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private Flyway flyway;

    @Autowired
    private CacheManager cacheManager;

    @Autowired
    private BountyService bountyService;

    @Autowired
    private EscrowLedgerService escrowLedgerService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private BountyRepository bountyRepository;

    @Autowired
    private ProposalRepository proposalRepository;

    @Autowired
    private MilestoneRepository milestoneRepository;

    @Autowired
    private ReviewRepository reviewRepository;

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private LedgerEntryRepository ledgerEntryRepository;

    @Autowired
    private LedgerTransactionRepository ledgerTransactionRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JwtService jwtService;

    private User client;
    private User dev1;
    private User dev2;
    private User admin;
    private String clientToken;
    private String adminToken;

    @BeforeEach
    void setUp() {
        cacheManager.getCacheNames().forEach(name -> {
            var cache = cacheManager.getCache(name);
            if (cache != null) cache.clear();
        });
        ledgerEntryRepository.deleteAll();
        ledgerTransactionRepository.deleteAll();
        reviewRepository.deleteAll();
        milestoneRepository.deleteAll();
        proposalRepository.deleteAll();
        bountyRepository.deleteAll();
        refreshTokenRepository.deleteAll();
        userRepository.deleteAll();

        client = userRepository.save(User.builder()
                .name("TC Client")
                .email("tc.client@openbounty.dev")
                .password(passwordEncoder.encode("Pass1234!"))
                .role(Role.ROLE_CLIENT)
                .reputationScore(100)
                .build());

        dev1 = userRepository.save(User.builder()
                .name("TC Dev One")
                .email("tc.dev1@openbounty.dev")
                .password(passwordEncoder.encode("Pass1234!"))
                .role(Role.ROLE_DEVELOPER)
                .reputationScore(120)
                .build());

        dev2 = userRepository.save(User.builder()
                .name("TC Dev Two")
                .email("tc.dev2@openbounty.dev")
                .password(passwordEncoder.encode("Pass1234!"))
                .role(Role.ROLE_DEVELOPER)
                .reputationScore(110)
                .build());

        admin = userRepository.save(User.builder()
                .name("TC Admin")
                .email("tc.admin@openbounty.dev")
                .password(passwordEncoder.encode("Pass1234!"))
                .role(Role.ROLE_ADMIN)
                .reputationScore(500)
                .build());

        clientToken = jwtService.generateToken(client);
        adminToken = jwtService.generateToken(admin);
    }

    @Test
    @DisplayName("Flyway V1..V5 migrations apply cleanly on real PostgreSQL 16 and Actuator health is UP")
    void testFlywayAndHealthOnContainers() throws Exception {
        assertThat(POSTGRES.isRunning()).isTrue();
        assertThat(REDIS.isRunning()).isTrue();
        assertThat(cacheManager).isInstanceOf(RedisCacheManager.class);

        try (Connection conn = dataSource.getConnection()) {
            assertThat(conn.getMetaData().getDatabaseProductName()).isEqualToIgnoringCase("PostgreSQL");
        }
        assertThat(flyway.info().pending()).isEmpty();

        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    @DisplayName("Native PostgreSQL SELECT FOR UPDATE serializes concurrent proposal acceptance")
    void testConcurrentProposalAcceptanceOnPostgres() throws Exception {
        Bounty bounty = bountyRepository.save(Bounty.builder()
                .title("Postgres Pessimistic Lock Concurrency Bounty")
                .description("Verify PostgreSQL row locks prevent double assignment.")
                .category(BountyCategory.BACKEND_API)
                .rewardAmount(new BigDecimal("2000.00"))
                .status(BountyStatus.IN_REVIEW)
                .deadline(LocalDate.now().plusDays(15))
                .client(client)
                .build());

        Proposal p1 = proposalRepository.save(Proposal.builder()
                .bounty(bounty)
                .developer(dev1)
                .approachDescription("Proposal 1 approach")
                .proposedAmount(new BigDecimal("1900.00"))
                .estimatedDays(7)
                .status(ProposalStatus.PENDING)
                .build());

        Proposal p2 = proposalRepository.save(Proposal.builder()
                .bounty(bounty)
                .developer(dev2)
                .approachDescription("Proposal 2 approach")
                .proposedAmount(new BigDecimal("1800.00"))
                .estimatedDays(6)
                .status(ProposalStatus.PENDING)
                .build());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger successes = new AtomicInteger(0);
        AtomicInteger conflicts = new AtomicInteger(0);

        List<Long> ids = List.of(p1.getId(), p2.getId());
        for (Long proposalId : ids) {
            pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    int code = mockMvc.perform(patch("/api/proposals/" + proposalId + "/accept")
                                    .header("Authorization", "Bearer " + clientToken))
                            .andReturn().getResponse().getStatus();
                    if (code == 200) successes.incrementAndGet();
                    else if (code == 409) conflicts.incrementAndGet();
                } catch (Exception ignored) {
                }
            });
        }

        ready.await(5, TimeUnit.SECONDS);
        start.countDown();
        pool.shutdown();
        pool.awaitTermination(15, TimeUnit.SECONDS);

        assertThat(successes.get()).isEqualTo(1);
        assertThat(conflicts.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("Real Redis caches catalog responses and enforces Bucket4j distributed rate limits")
    void testRedisCachingAndDistributedRateLimit() throws Exception {
        bountyService.createBounty(BountyCreateRequest.builder()
                .title("Redis Testcontainer Bounty")
                .description("Verify real Redis cache-aside and Jackson serialization.")
                .category(BountyCategory.DEVOPS_CLOUD)
                .rewardAmount(new BigDecimal("1200.00"))
                .deadline(LocalDate.now().plusDays(10))
                .build(), UserPrincipal.create(client));

        var page1 = bountyService.getBounties(BountyStatus.OPEN, null, null, PageRequest.of(0, 10));
        var page2 = bountyService.getBounties(BountyStatus.OPEN, null, null, PageRequest.of(0, 10));
        assertThat(page1.getTotalElements()).isEqualTo(1);
        assertThat(page2.getTotalElements()).isEqualTo(1);

        String loginJson = objectMapper.writeValueAsString(new LoginRequest("missing@openbounty.dev", "WrongPass123!"));
        for (int i = 0; i < 5; i++) {
            mockMvc.perform(post("/api/auth/login")
                            .header("X-Forwarded-For", "192.0.2.77")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(loginJson))
                    .andExpect(status().isUnauthorized());
        }

        mockMvc.perform(post("/api/auth/login")
                        .header("X-Forwarded-For", "192.0.2.77")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("X-RateLimit-Remaining", "0"));
    }

    @Test
    @DisplayName("Double-entry ledger maintains GAAP balance sheet invariant on PostgreSQL 16")
    void testLedgerInvariantOnPostgres() throws Exception {
        Bounty bounty = bountyRepository.save(Bounty.builder()
                .title("Ledger Audit Container Bounty")
                .description("Verify numeric precision and balanced journal entries on PostgreSQL 16.")
                .category(BountyCategory.SECURITY_AUDIT)
                .rewardAmount(new BigDecimal("1000.00"))
                .status(BountyStatus.IN_PROGRESS)
                .deadline(LocalDate.now().plusDays(10))
                .client(client)
                .assignedDeveloper(dev1)
                .build());

        Proposal proposal = proposalRepository.save(Proposal.builder()
                .bounty(bounty)
                .developer(dev1)
                .approachDescription("Audit plan")
                .proposedAmount(new BigDecimal("1000.00"))
                .estimatedDays(5)
                .status(ProposalStatus.ACCEPTED)
                .build());

        Milestone m1 = milestoneRepository.save(Milestone.builder()
                .proposal(proposal)
                .title("Security Report")
                .status(MilestoneStatus.SUBMITTED)
                .build());

        escrowLedgerService.lockBountyEscrow(bounty);
        escrowLedgerService.disburseMilestonePayout(m1, null);

        mockMvc.perform(get("/api/ledger/balance-sheet")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balanced").value(true));
    }
}
