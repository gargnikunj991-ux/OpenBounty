package com.openbounty.config;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.concurrent.TimeUnit;

/**
 * Custom Micrometer domain telemetry registry exposing Prometheus business counters and timers.
 */
@Component
public class OpenBountyMetrics {

    private final Counter bountiesFundedCounter;
    private final DistributionSummary bountiesFundedAmountSummary;
    private final Counter milestonesApprovedCounter;
    private final Timer milestoneApprovalTimer;
    private final Counter ledgerTransactionsCounter;
    private final Counter disputesFiledCounter;
    private final Counter disputesResolvedCounter;

    public OpenBountyMetrics(MeterRegistry registry) {
        this.bountiesFundedCounter = Counter.builder("bounties.funded.total")
                .description("Total number of bounties created and funded")
                .register(registry);

        this.bountiesFundedAmountSummary = DistributionSummary.builder("bounties.funded.amount")
                .description("Distribution of funded bounty reward amounts in USD")
                .baseUnit("USD")
                .register(registry);

        this.milestonesApprovedCounter = Counter.builder("milestones.approved.total")
                .description("Total number of milestone deliverables approved")
                .register(registry);

        this.milestoneApprovalTimer = Timer.builder("milestones.approved.duration")
                .description("Execution latency of milestone approval and completion checks")
                .register(registry);

        this.ledgerTransactionsCounter = Counter.builder("ledger.transactions.count")
                .description("Total number of balanced double-entry ledger transactions recorded")
                .register(registry);

        this.disputesFiledCounter = Counter.builder("disputes.filed.total")
                .description("Total number of milestone arbitration disputes filed")
                .register(registry);

        this.disputesResolvedCounter = Counter.builder("disputes.resolved.total")
                .description("Total number of milestone arbitration disputes resolved")
                .register(registry);
    }

    public void recordBountyFunded(BigDecimal rewardAmount) {
        bountiesFundedCounter.increment();
        if (rewardAmount != null) {
            bountiesFundedAmountSummary.record(rewardAmount.doubleValue());
        }
    }

    public void recordMilestoneApproved(long durationNanos) {
        milestonesApprovedCounter.increment();
        milestoneApprovalTimer.record(Math.max(0L, durationNanos), TimeUnit.NANOSECONDS);
    }

    public void recordLedgerTransaction() {
        ledgerTransactionsCounter.increment();
    }

    public void recordDisputeFiled() {
        disputesFiledCounter.increment();
    }

    public void recordDisputeResolved() {
        disputesResolvedCounter.increment();
    }
}
