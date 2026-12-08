package org.carebridge.api.extraction;

import java.util.concurrent.Executor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * Where extraction jobs run. {@code async} (default) is a small bounded pool, so a slow model never
 * holds a request thread and a burst of starts cannot pile up without limit; {@code inline} runs the
 * job before the start request returns, which keeps API tests deterministic.
 */
@Configuration(proxyBeanMethods = false)
public class ExtractionExecutorConfig {

    static final int THREADS = 2;
    static final int QUEUE = 50;

    @Bean(name = ExtractionService.EXECUTOR)
    Executor extractionExecutor(@Value("${carebridge.extraction.executor:async}") String mode) {
        if (mode.equals("inline")) {
            return new SyncTaskExecutor();
        }
        if (!mode.equals("async")) {
            throw new IllegalStateException("carebridge.extraction.executor must be async or inline");
        }
        ThreadPoolTaskExecutor pool = new ThreadPoolTaskExecutor();
        pool.setCorePoolSize(THREADS);
        pool.setMaxPoolSize(THREADS);
        pool.setQueueCapacity(QUEUE);
        pool.setThreadNamePrefix("extraction-");
        pool.setWaitForTasksToCompleteOnShutdown(true);
        pool.setAwaitTerminationSeconds(30);
        pool.initialize();
        return pool;
    }
}
