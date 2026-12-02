package com.openbounty.config;

import com.openbounty.dto.request.bounty.BountyCreateRequest;
import com.openbounty.dto.response.analytics.AnalyticsOverviewResponse;
import com.openbounty.dto.response.analytics.CategoryDistributionResponse;
import com.openbounty.dto.response.bounty.BountyResponse;
import com.openbounty.dto.response.bounty.BountySummaryResponse;
import com.openbounty.dto.response.common.PagedResponse;
import com.openbounty.enums.BountyCategory;
import com.openbounty.enums.BountyStatus;
import com.openbounty.enums.Role;
import com.openbounty.model.Bounty;
import com.openbounty.model.User;
import com.openbounty.repository.BountyRepository;
import com.openbounty.repository.MilestoneRepository;
import com.openbounty.repository.ProposalRepository;
import com.openbounty.repository.RefreshTokenRepository;
import com.openbounty.repository.ReviewRepository;
import com.openbounty.repository.UserRepository;
import com.openbounty.security.UserPrincipal;
import com.openbounty.service.AnalyticsService;
import com.openbounty.service.BountyService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.cache.CacheManager;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.serializer.GenericJackson2JsonRedisSerializer;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@SpringBootTest
@TestPropertySource(properties = "spring.cache.type=simple")
@DisplayName("Distributed Caching & Eviction Integration Tests")
class DistributedCachingIntegrationTest {

    @Autowired
    private BountyService bountyService;

    @Autowired
    private AnalyticsService analyticsService;

    @Autowired
    private CacheManager cacheManager;

    @SpyBean
    private BountyRepository bountyRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ProposalRepository proposalRepository;

    @Autowired
    private MilestoneRepository milestoneRepository;

    @Autowired
    private ReviewRepository reviewRepository;

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    private User client;
    private Bounty bounty;

    @BeforeEach
    void setUp() {
        cacheManager.getCacheNames().forEach(name -> {
            var cache = cacheManager.getCache(name);
            if (cache != null) cache.clear();
        });
        reviewRepository.deleteAll();
        milestoneRepository.deleteAll();
        proposalRepository.deleteAll();
        bountyRepository.deleteAll();
        refreshTokenRepository.deleteAll();
        userRepository.deleteAll();

        client = userRepository.save(User.builder()
                .name("Cache Client")
                .email("cache.client@acme.io")
                .password("hashed-password")
                .role(Role.ROLE_CLIENT)
                .reputationScore(100)
                .build());

        bounty = bountyRepository.save(Bounty.builder()
                .title("Cached Distributed System Challenge")
                .description("Optimize read throughput using Redis cache-aside pattern.")
                .category(BountyCategory.BACKEND_API)
                .rewardAmount(new BigDecimal("2500.00"))
                .status(BountyStatus.OPEN)
                .deadline(LocalDate.now().plusDays(14))
                .client(client)
                .build());
    }

    @Test
    @DisplayName("Bounty catalog and details queries hit cache on repeat calls and evict on creation")
    void testBountyCachingAndEviction() {
        PageRequest pageable = PageRequest.of(0, 10);

        PagedResponse<BountySummaryResponse> firstList = bountyService.getBounties(BountyStatus.OPEN, null, null, pageable);
        PagedResponse<BountySummaryResponse> secondList = bountyService.getBounties(BountyStatus.OPEN, null, null, pageable);

        assertThat(firstList.getTotalElements()).isEqualTo(1);
        assertThat(secondList.getTotalElements()).isEqualTo(1);
        verify(bountyRepository, times(1)).searchBounties(any(), any(), any(), any());

        BountyResponse firstDetails = bountyService.getBountyById(bounty.getId());
        BountyResponse secondDetails = bountyService.getBountyById(bounty.getId());
        assertThat(firstDetails.getTitle()).isEqualTo(secondDetails.getTitle());
        verify(bountyRepository, times(1)).findWithDetailsById(bounty.getId());

        // Creating a new bounty must evict bounties-list cache
        UserPrincipal principal = UserPrincipal.create(client);
        BountyCreateRequest createReq = BountyCreateRequest.builder()
                .title("Freshly Created Cached Eviction Bounty")
                .description("Ensures cache eviction triggers immediately after write operations.")
                .category(BountyCategory.DEVOPS_CLOUD)
                .rewardAmount(new BigDecimal("1800.00"))
                .deadline(LocalDate.now().plusDays(20))
                .build();
        bountyService.createBounty(createReq, principal);

        PagedResponse<BountySummaryResponse> afterCreate = bountyService.getBounties(BountyStatus.OPEN, null, null, pageable);
        assertThat(afterCreate.getTotalElements()).isEqualTo(2);
        verify(bountyRepository, times(2)).searchBounties(any(), any(), any(), any());
    }

    @Test
    @DisplayName("Analytics overview and categories are cached and evicted when bounties change")
    void testAnalyticsCachingAndEviction() {
        AnalyticsOverviewResponse firstOverview = analyticsService.getOverview();
        AnalyticsOverviewResponse secondOverview = analyticsService.getOverview();
        assertThat(firstOverview.getTotalBounties()).isEqualTo(1);
        assertThat(secondOverview.getTotalBounties()).isEqualTo(1);
        verify(bountyRepository, times(1)).sumTotalCompletedRewardAmount();

        List<CategoryDistributionResponse> firstCategories = analyticsService.getCategoryDistribution();
        List<CategoryDistributionResponse> secondCategories = analyticsService.getCategoryDistribution();
        assertThat(firstCategories).hasSize(1);
        assertThat(secondCategories).hasSize(1);
        verify(bountyRepository, times(1)).getCategoryStatistics();

        // Cancel bounty -> evicts analytics caches
        bountyService.cancelBounty(bounty.getId(), UserPrincipal.create(client));

        AnalyticsOverviewResponse afterCancel = analyticsService.getOverview();
        assertThat(afterCancel.getActiveBounties()).isZero();
        verify(bountyRepository, times(2)).sumTotalCompletedRewardAmount();
    }

    @Test
    @DisplayName("Redis Jackson serializer cleanly round-trips PagedResponse and CategoryDistribution lists")
    void testRedisJacksonRoundTripSerialization() {
        GenericJackson2JsonRedisSerializer serializer = CacheConfig.buildJsonRedisSerializer();

        PagedResponse<BountySummaryResponse> paged = bountyService.getBounties(null, null, null, PageRequest.of(0, 10));
        byte[] serializedPaged = serializer.serialize(paged);
        Object deserializedPaged = serializer.deserialize(serializedPaged);
        assertThat(deserializedPaged).isInstanceOf(PagedResponse.class);
        @SuppressWarnings("unchecked")
        PagedResponse<BountySummaryResponse> restoredPaged = (PagedResponse<BountySummaryResponse>) deserializedPaged;
        assertThat(restoredPaged.getContent()).hasSize(1);
        assertThat(restoredPaged.getContent().get(0).getTitle()).isEqualTo(bounty.getTitle());

        List<CategoryDistributionResponse> categories = new ArrayList<>(analyticsService.getCategoryDistribution());
        byte[] serializedCats = serializer.serialize(categories);
        Object deserializedCats = serializer.deserialize(serializedCats);
        assertThat(deserializedCats).isInstanceOf(List.class);
        @SuppressWarnings("unchecked")
        List<CategoryDistributionResponse> restoredCats = (List<CategoryDistributionResponse>) deserializedCats;
        assertThat(restoredCats).hasSize(1);
        assertThat(restoredCats.get(0).getCategory()).isEqualTo(BountyCategory.BACKEND_API);
    }
}
