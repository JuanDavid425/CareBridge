package org.carebridge.api.testsupport;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * Picked up by component scanning in tests; the "test" profile sets carebridge.identity.store and
 * carebridge.cases.store to memory. "Today" is fixed so due filters and overdue flags are stable.
 */
@Configuration(proxyBeanMethods = false)
@Profile("test")
public class TestIdentityConfig {

    @Bean
    InMemoryIdentityStore identityStore(PasswordEncoder passwordEncoder) {
        return new InMemoryIdentityStore(passwordEncoder);
    }

    /** 2026-03-02, a Monday. */
    public static final Instant NOW = Instant.parse("2026-03-02T09:00:00Z");

    @Bean
    @Primary
    Clock testClock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    @Bean
    InMemoryCaseStore caseStore(InMemoryIdentityStore identities, Clock clock) {
        return new InMemoryCaseStore(identities, clock);
    }

    @Bean
    InMemoryDocumentStore documentStore(InMemoryIdentityStore identities, Clock clock) {
        return new InMemoryDocumentStore(identities, clock);
    }

    @Bean
    InMemoryCarePlanStore carePlanStore(InMemoryIdentityStore identities, Clock clock) {
        return new InMemoryCarePlanStore(identities, clock);
    }

    @Bean
    InMemoryExtractionStore extractionStore(InMemoryIdentityStore identities, Clock clock) {
        return new InMemoryExtractionStore(identities, clock);
    }

    @Bean
    InMemoryProposalReviewStore proposalReviewStore(InMemoryExtractionStore proposals, InMemoryCarePlanStore plans,
            InMemoryDocumentStore documents, InMemoryCaseStore cases, InMemoryIdentityStore identities, Clock clock) {
        return new InMemoryProposalReviewStore(proposals, plans, documents, cases, identities, clock);
    }

    @Bean
    InMemoryPlanSummaryStore planSummaryStore(InMemoryCarePlanStore plans, InMemoryIdentityStore identities,
            Clock clock) {
        return new InMemoryPlanSummaryStore(plans, identities, clock);
    }

    @Bean
    InMemoryTaskReportStore taskReportStore(InMemoryCaseStore cases, InMemoryCarePlanStore plans) {
        return new InMemoryTaskReportStore(cases, plans);
    }
}
