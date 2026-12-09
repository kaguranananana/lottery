package com.anontokyo.perkflow.application.process.draw.impl;

import com.anontokyo.perkflow.application.mq.producer.RocketMqProducer;
import com.anontokyo.perkflow.domain.award.model.vo.DrawBatchEvent;
import com.anontokyo.perkflow.domain.draw.repository.IFastDrawGateway;
import com.anontokyo.perkflow.domain.draw.repository.IFastDrawGateway.FastDrawCommand;
import com.anontokyo.perkflow.domain.draw.repository.IFastDrawGateway.FastDrawOutcome;
import com.anontokyo.perkflow.domain.draw.repository.IFastDrawGateway.OutcomeStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * 两阶段异步微批协调器：
 * 阶段 1（并发热路径流水线）：多个聚合线程并发 drainTo 并通过 Lettuce 全双工重叠 Redis TCP RTT，
 *        1 次分片 Lua 原子完成幂等、扣额度、扣库存、写快照与写 WAL 后立即唤醒全部 HTTP 线程；
 * 阶段 2（单通道大微批投递）：后台将新事件攒成最多 1024 条/包（最多 25ms）发往 RocketMQ；
 *        WAL 保留至 MySQL 批落库提交后再由消费者清理，覆盖 Broker 失败、MySQL 宕机与死信窗口。
 */
@Component
public class DrawBatchCoordinator {

    private static final Logger log = LoggerFactory.getLogger(DrawBatchCoordinator.class);

    private final IFastDrawGateway fastDrawGateway;
    private final RocketMqProducer producer;
    private final int redisWorkers;
    private final int redisMaxBatchSize;
    private final int mqBatchSize;
    private final long mqLingerNanos;
    private final int mqSenderThreads;
    private final ArrayBlockingQueue<PendingItem> requestQueue;
    private final ArrayBlockingQueue<DrawBatchEvent> mqQueue;
    private final List<Thread> aggregatorList = new ArrayList<>();
    private final List<Thread> mqSenderList = new ArrayList<>();
    private volatile boolean running = true;

    public DrawBatchCoordinator(IFastDrawGateway fastDrawGateway,
                                RocketMqProducer producer,
                                @Value("${perkflow.batch.redis-workers:4}") int redisWorkers,
                                @Value("${perkflow.batch.max-size:128}") int redisMaxBatchSize,
                                @Value("${perkflow.batch.mq-workers:1}") int mqSenderThreads,
                                @Value("${perkflow.batch.mq-batch-size:1024}") int mqBatchSize,
                                @Value("${perkflow.batch.mq-linger-ms:25}") long mqLingerMs,
                                @Value("${perkflow.batch.queue-capacity:32768}") int queueCapacity) {
        this.fastDrawGateway = fastDrawGateway;
        this.producer = producer;
        this.redisWorkers = Math.max(1, redisWorkers);
        this.redisMaxBatchSize = Math.max(1, redisMaxBatchSize);
        this.mqSenderThreads = Math.max(1, mqSenderThreads);
        this.mqBatchSize = Math.max(1, mqBatchSize);
        this.mqLingerNanos = Math.max(0L, mqLingerMs) * 1_000_000L;
        this.requestQueue = new ArrayBlockingQueue<>(Math.max(256, queueCapacity));
        this.mqQueue = new ArrayBlockingQueue<>(Math.max(8192, queueCapacity * 4));
    }

    @PostConstruct
    public void start() {
        for (int i = 0; i < redisWorkers; i++) {
            Thread worker = new Thread(this::aggregateLoop, "perkflow-draw-aggregator-" + i);
            worker.setDaemon(true);
            worker.start();
            aggregatorList.add(worker);
        }
        for (int i = 0; i < mqSenderThreads; i++) {
            Thread sender = new Thread(this::mqSendLoop, "perkflow-mq-batch-send-" + i);
            sender.setDaemon(true);
            sender.start();
            mqSenderList.add(sender);
        }
        log.info("DrawBatchCoordinator started redisWorkers={} redisMaxBatch={} mqBatch={} mqLingerMs={}",
                redisWorkers, redisMaxBatchSize, mqBatchSize, mqLingerNanos / 1_000_000L);
    }

    @PreDestroy
    public void stop() {
        running = false;
        for (Thread worker : aggregatorList) {
            worker.interrupt();
        }
        for (Thread sender : mqSenderList) {
            sender.interrupt();
        }
        List<DrawBatchEvent> remaining = new ArrayList<>(mqBatchSize);
        while (!mqQueue.isEmpty()) {
            remaining.clear();
            mqQueue.drainTo(remaining, mqBatchSize);
            if (!remaining.isEmpty()) {
                dispatchBatchToMq(remaining);
            }
        }
    }

    public CompletableFuture<FastDrawOutcome> submit(FastDrawCommand command) {
        CompletableFuture<FastDrawOutcome> future = new CompletableFuture<>();
        if (!requestQueue.offer(new PendingItem(command, future))) {
            future.completeExceptionally(new IllegalStateException("抽奖批处理队列已满"));
        }
        return future;
    }

    private void aggregateLoop() {
        List<PendingItem> batch = new ArrayList<>(redisMaxBatchSize);
        while (running) {
            batch.clear();
            try {
                PendingItem first = requestQueue.take();
                batch.add(first);
                requestQueue.drainTo(batch, redisMaxBatchSize - 1);
                executeRedisAndEnqueue(batch);
            } catch (InterruptedException e) {
                if (!running) {
                    break;
                }
                Thread.currentThread().interrupt();
            } catch (Throwable t) {
                log.error("批聚合线程异常 size={}", batch.size(), t);
                for (PendingItem item : batch) {
                    item.future.completeExceptionally(t);
                }
            }
        }
    }

    private void executeRedisAndEnqueue(List<PendingItem> batch) throws InterruptedException {
        int n = batch.size();
        List<FastDrawCommand> commands = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            commands.add(batch.get(i).command);
        }

        List<FastDrawOutcome> outcomes;
        try {
            outcomes = fastDrawGateway.executeBatch(commands);
        } catch (RuntimeException e) {
            for (int i = 0; i < n; i++) {
                batch.get(i).future.completeExceptionally(e);
            }
            return;
        }

        for (int i = 0; i < n; i++) {
            batch.get(i).future.complete(outcomes.get(i));
        }

        for (int i = 0; i < n; i++) {
            FastDrawOutcome outcome = outcomes.get(i);
            if (outcome.getStatus() == OutcomeStatus.NEW_WIN || outcome.getStatus() == OutcomeStatus.NEW_LOSE) {
                FastDrawCommand cmd = commands.get(i);
                boolean win = outcome.getStatus() == OutcomeStatus.NEW_WIN;
                DrawBatchEvent event = new DrawBatchEvent();
                event.setuId(cmd.getuId());
                event.setActivityId(cmd.getActivityId());
                event.setRequestId(cmd.getRequestId());
                event.setTakeId(outcome.getTakeId());
                event.setOrderId(win ? outcome.getOrderId() : 0L);
                event.setTakeCount(cmd.getTakeCount());
                event.setParticipatedAtMs(cmd.getParticipatedAtMs());
                event.setWin(win);
                if (win) {
                    event.setAwardId(cmd.getCandidateAwardId());
                    event.setAwardType(cmd.getCandidateAwardType());
                    event.setAwardName(cmd.getCandidateAwardName());
                    event.setAwardContent(cmd.getCandidateAwardContent());
                }
                mqQueue.put(event);
            }
        }
    }

    private void mqSendLoop() {
        List<DrawBatchEvent> batch = new ArrayList<>(mqBatchSize);
        while (running) {
            batch.clear();
            try {
                DrawBatchEvent first = mqQueue.take();
                batch.add(first);
                mqQueue.drainTo(batch, mqBatchSize - 1);
                if (batch.size() < mqBatchSize && mqLingerNanos > 0) {
                    long deadline = System.nanoTime() + mqLingerNanos;
                    while (batch.size() < mqBatchSize) {
                        long rem = deadline - System.nanoTime();
                        if (rem <= 0) {
                            break;
                        }
                        DrawBatchEvent next = mqQueue.poll(rem, TimeUnit.NANOSECONDS);
                        if (next == null) {
                            break;
                        }
                        batch.add(next);
                        mqQueue.drainTo(batch, mqBatchSize - batch.size());
                    }
                }
                dispatchBatchToMq(batch);
            } catch (InterruptedException e) {
                if (!running) {
                    break;
                }
                Thread.currentThread().interrupt();
            } catch (Throwable t) {
                log.error("RocketMQ 批发送线程异常 size={}", batch.size(), t);
            }
        }
    }

    private void dispatchBatchToMq(List<DrawBatchEvent> events) {
        try {
            producer.sendDrawBatch(events);
        } catch (RuntimeException e) {
            log.error("RocketMQ 批消息投递失败，WAL 将保留待定时恢复 size={}", events.size(), e);
        }
    }

    private static final class PendingItem {
        final FastDrawCommand command;
        final CompletableFuture<FastDrawOutcome> future;

        PendingItem(FastDrawCommand command, CompletableFuture<FastDrawOutcome> future) {
            this.command = command;
            this.future = future;
        }
    }
}
