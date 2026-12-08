package com.anontokyo.lottery.infrastructure.repository;

import com.anontokyo.lottery.common.Constants;
import com.anontokyo.lottery.domain.award.model.vo.DrawBatchEvent;
import com.anontokyo.lottery.domain.award.model.vo.DrawOrderVO;
import com.anontokyo.lottery.infrastructure.dao.IActivityPrizeDao;
import com.anontokyo.lottery.infrastructure.dao.IAwardStockBucketDao;
import com.anontokyo.lottery.infrastructure.dao.IAwardStockSettlementDao;
import com.anontokyo.lottery.infrastructure.dao.IUserActivityQuotaDao;
import com.anontokyo.lottery.infrastructure.po.AwardStockBucket;
import com.anontokyo.lottery.infrastructure.po.AwardStockSettlement;
import com.anontokyo.lottery.infrastructure.po.UserActivityQuota;
import com.anontokyo.lottery.infrastructure.utils.RedisStockReservations;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.beans.BeanUtils;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import javax.annotation.Resource;
import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import com.anontokyo.lottery.infrastructure.dao.IDrawParticipationDao;
import com.anontokyo.lottery.infrastructure.po.DrawParticipation;
import com.anontokyo.lottery.domain.award.model.vo.AwardFulfillmentEvent;
import com.anontokyo.lottery.domain.award.repository.IOrderRepository;
import com.anontokyo.lottery.infrastructure.dao.IDrawOrderDao;
import com.anontokyo.lottery.infrastructure.po.DrawOrder;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

@Component
public class OrderRepository implements IOrderRepository {

    @Resource
    private IDrawOrderDao drawOrderDao;

    @Resource
    private IDrawParticipationDao drawParticipationDao;

    @Resource
    private TransactionTemplate transactionTemplate;

    @Resource
    private RedisStockReservations reservations;

    @Resource
    private IUserActivityQuotaDao userActivityQuotaDao;

    @Resource
    private IAwardStockSettlementDao awardStockSettlementDao;

    @Resource
    private IAwardStockBucketDao awardStockBucketDao;

    @Resource
    private IActivityPrizeDao activityPrizeDao;

    @Resource
    private DataSource dataSource;

    private final ConcurrentHashMap<String, Integer> stockBucketCountCache = new ConcurrentHashMap<>();
    private volatile TransactionTemplate readCommittedTxTemplate;

    private TransactionTemplate readCommittedTx() {
        TransactionTemplate cached = readCommittedTxTemplate;
        if (cached == null) {
            TransactionTemplate created = new TransactionTemplate(transactionTemplate.getTransactionManager());
            created.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
            readCommittedTxTemplate = created;
            cached = created;
        }
        return cached;
    }

    private static final long RESERVATION_RETRY_DELAY_MS = TimeUnit.MINUTES.toMillis(1);
    private static final Logger logger = LoggerFactory.getLogger(OrderRepository.class);

    @Override
    public Constants.ResponseCode saveDrawOrderWithTakeLock(DrawOrderVO order, long deadline) {
        // TX2 必须独立提交，否则本地回调可能在外层事务提交前通知 Broker。
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("库存消息回调禁止加入外层事务，orderId=" + order.getOrderId());
        }
        String marker = order.getOrderId() + ":" + order.getTakeId() + ":" + order.getActivityId() + ":" + order.getAwardId();
        boolean[] reservationAttempted = {false};
        Constants.ResponseCode result;
        try {
            result = transactionTemplate.execute(status -> {
                DrawParticipation take = new DrawParticipation();
                take.setuId(order.getuId());
                take.setActivityId(order.getActivityId());
                take.setTakeId(order.getTakeId());
                // 先 CAS 获取参与行锁。回查及回补使用相同的行锁判定事务是否结束。
                if (drawParticipationDao.consumeParticipation(take) == 0) {
                    return Constants.ResponseCode.NO_UPDATE;
                }
                // 必须在取得行锁后检查截止时间。回查做出回滚决定后，迟到的回调不能下单。
                if (drawParticipationDao.databaseTimeMillis() >= deadline) {
                    throw new IllegalStateException("库存事务已过期，orderId=" + order.getOrderId());
                }
                // CAS 成功表示此前的 TX2 没有消费此参与。重试先回收进程退出留下的预扣，
                // 避免一件库存被上次同请求占住，导致这次误判售罄。
                String previous = reservations.findByTake(order.getTakeId());
                if (previous != null) {
                    resolveUnderTakeLock(previous);
                }
                // Lua 可能已执行但响应丢失，先记录调用意图，依靠待对账记录判断是否实际预扣。
                reservationAttempted[0] = true;
                if (!reservations.reserve(marker, order.getTakeId(), order.getActivityId(), order.getAwardId(), deadline)) {
                    return Constants.ResponseCode.AWARD_SOLD_OUT;
                }
                insertDrawOrder(order);
                return Constants.ResponseCode.SUCCESS;
            });
        } catch (RuntimeException failure) {
            if (reservationAttempted[0]) {
                try {
                    reconcileReservation(marker);
                } catch (RuntimeException recoveryFailure) {
                    // 提交结果未知或 Redis 不可用时保留预扣记录，定时任务在真实状态可查后处理。
                    failure.addSuppressed(recoveryFailure);
                }
            }
            if (failure instanceof DuplicateKeyException) {
                return Constants.ResponseCode.INDEX_DUP;
            }
            throw failure;
        }
        if (result == Constants.ResponseCode.SUCCESS) {
            try {
                reservations.resolve(marker, order.getTakeId(), order.getActivityId(), order.getAwardId(), true);
            } catch (RuntimeException e) {
                // 订单已提交，照常通知 Broker；过期预扣对账会按订单事实清理索引。
                logger.error("已提交订单的预扣记录清理失败 marker:{}", marker, e);
            }
        }
        return result;
    }

    @Override
    public StockTransactionState checkStockTransaction(String uId, long orderId, long takeId, long deadline) {
        if (findOrder(uId, orderId) != null) {
            return StockTransactionState.COMMITTED;
        }
        if (drawParticipationDao.databaseTimeMillis() < deadline) {
            return StockTransactionState.UNKNOWN;
        }
        try {
            return transactionTemplate.execute(status -> {
                // NOWAIT 区分执行中和已结束。锁在手时重新读取，避免以旧快照判定回滚。
                drawParticipationDao.lockTakeNowait(takeId);
                return findOrder(uId, orderId) != null
                        ? StockTransactionState.COMMITTED : StockTransactionState.ROLLED_BACK;
            });
        } catch (PessimisticLockingFailureException busy) {
            return StockTransactionState.UNKNOWN;
        }
    }

    @Override
    public void recoverStockReservations(int limit) {
        long now = System.currentTimeMillis();
        for (String marker : reservations.expired(now, limit)) {
            try {
                reconcileReservation(marker);
            } catch (RuntimeException e) {
                try {
                    // 只后移失败项的扫描时间；原预扣和参与索引仍可供原请求恢复。
                    reservations.deferReconciliation(marker, System.currentTimeMillis() + RESERVATION_RETRY_DELAY_MS);
                } catch (RuntimeException deferFailure) {
                    e.addSuppressed(deferFailure);
                }
                logger.error("库存预扣对账未完成 marker:{}", marker, e);
            }
        }
    }

    private void reconcileReservation(String marker) {
        long takeId = Long.parseLong(marker.split(":", 4)[1]);
        transactionTemplate.executeWithoutResult(status -> {
            drawParticipationDao.lockTakeNowait(takeId);
            resolveUnderTakeLock(marker);
        });
    }

    private void resolveUnderTakeLock(String marker) {
        // 奖品号可包含冒号，所以只分隔前三个字段。
        String[] identity = marker.split(":", 4);
        long orderId = Long.parseLong(identity[0]);
        long takeId = Long.parseLong(identity[1]);
        long activityId = Long.parseLong(identity[2]);
        // 回补前在参与锁内检查订单。提交结果未知也走同一条路径。
        boolean committed = drawOrderDao.hasOrderForTake(orderId, takeId);
        reservations.resolve(marker, takeId, activityId, identity[3], committed);
    }

    @Override
    public boolean markUserAwardGranted(String uId, Long orderId, String awardId) {
        DrawOrder drawOrderRow = new DrawOrder();
        drawOrderRow.setuId(uId);
        drawOrderRow.setOrderId(orderId);
        drawOrderRow.setAwardId(awardId);
        drawOrderRow.setAwardFulfillmentStatus(Constants.AwardFulfillmentStatus.COMPLETE.getCode());
        if (drawOrderDao.markUserAwardGranted(drawOrderRow) > 0) {
            return true;
        }
        // 零行只有在能读取到已完成发奖事实时才是幂等成功。
        if (!isAwardCompleted(uId, orderId)) {
            throw new IllegalStateException("发奖事实未持久化，orderId=" + orderId);
        }
        return false;
    }

    private void insertDrawOrder(DrawOrderVO drawOrder) {
        DrawOrder drawOrderRow = new DrawOrder();
        drawOrderRow.setuId(drawOrder.getuId());
        drawOrderRow.setActivityId(drawOrder.getActivityId());
        drawOrderRow.setOrderId(drawOrder.getOrderId());
        drawOrderRow.setTakeId(drawOrder.getTakeId());
        drawOrderRow.setAwardFulfillmentStatus(drawOrder.getAwardFulfillmentStatus());
        drawOrderRow.setAwardId(drawOrder.getAwardId());
        drawOrderRow.setAwardType(drawOrder.getAwardType());
        drawOrderRow.setAwardName(drawOrder.getAwardName());
        drawOrderRow.setAwardContent(drawOrder.getAwardContent());
        drawOrderRow.setFulfillmentEventStatus(drawOrder.getFulfillmentEventStatus());
        drawOrderRow.setStockSettlementEventStatus(drawOrder.getStockSettlementEventStatus());
        drawOrderDao.insert(drawOrderRow);
    }

    @Override
    public void updateFulfillmentEventStatus(String uId, Long orderId, Integer fulfillmentEventStatus) {
        DrawOrder drawOrderRow = new DrawOrder();
        drawOrderRow.setuId(uId);
        drawOrderRow.setOrderId(orderId);
        drawOrderRow.setFulfillmentEventStatus(fulfillmentEventStatus);
        drawOrderDao.updateFulfillmentEventStatus(drawOrderRow);
    }

    @Override
    public boolean completeStockSettlement(String uId, Long orderId) {
        if (drawOrderDao.completeStockSettlement(uId, orderId) == 1) {
            return true;
        }
        // 未进入终态不能确认消费，否则缺账本的订单会被当成幂等成功。
        if (!isStockSettlementTerminal(queryOrder(uId, orderId))) {
            throw new IllegalStateException("订单无法凭账本完成库存结算，uId=" + uId + " orderId=" + orderId);
        }
        return false;
    }

    @Override
    public void markStockSettlementFailed(String uId, Long orderId) {
        // 按用户与订单定位结算状态。
        DrawOrder drawOrderRow = new DrawOrder();
        drawOrderRow.setuId(uId);
        // 按订单限定本次结算失败的更新范围。
        drawOrderRow.setOrderId(orderId);
        // 只有持久化成功才允许消费者 ACK，数据库异常原样传播。
        if (drawOrderDao.markStockSettlementFailed(drawOrderRow) > 0) {
            return;
        }
        // 零行可能是并发结算成功或重复 BLOCKED；必须回读事实而非默认成功。
        if (!isStockSettlementTerminal(queryOrder(uId, orderId))) {
            throw new IllegalStateException("库存分歧未持久化，uId=" + uId + " orderId=" + orderId);
        }
    }

    private boolean isStockSettlementTerminal(DrawOrder order) {
        return order != null && (Constants.StockSettlementEventStatus.COMPLETE.getCode().equals(order.getStockSettlementEventStatus())
                || Constants.StockSettlementEventStatus.BLOCKED.getCode().equals(order.getStockSettlementEventStatus()));
    }

    @Override
    public List<DrawOrderVO> scanOutbox(OutboxKind kind, int limit) {
        List<DrawOrder> rows = kind == OutboxKind.STOCK
                ? drawOrderDao.scanStockSettlementEventStatus(limit)
                : drawOrderDao.scanFulfillmentEventStatus(limit);
        List<DrawOrderVO> candidates = new ArrayList<>(rows.size());
        for (DrawOrder row : rows) {
            DrawOrderVO candidate = new DrawOrderVO();
            BeanUtils.copyProperties(row, candidate);
            candidates.add(candidate);
        }
        return candidates;
    }

    @Override
    public boolean claimOutbox(OutboxKind kind, long orderId, int leaseSeconds) {
        return drawOrderDao.claimOutbox(kind, orderId, leaseSeconds) == 1;
    }

    @Override
    public DrawOrderVO findOrder(String uId, Long orderId) {
        DrawOrder row = queryOrder(uId, orderId);
        if (row == null) {
            return null;
        }
        DrawOrderVO order = new DrawOrderVO();
        BeanUtils.copyProperties(row, order);
        return order;
    }

    @Override
    public boolean isAwardCompleted(String uId, Long orderId) {
        DrawOrder drawOrderRow = queryOrder(uId, orderId);
        return drawOrderRow != null
                && Constants.AwardFulfillmentStatus.COMPLETE.getCode().equals(drawOrderRow.getAwardFulfillmentStatus());
    }

    @Override
    public AwardFulfillmentEvent queryFulfillmentEventByOrderId(String uId, Long orderId) {
        DrawOrder drawOrderRow = queryOrder(uId, orderId);
        if (drawOrderRow == null) {
            return null;
        }
        return toFulfillmentEvent(drawOrderRow);
    }

    @Override
    public DrawOrderVO queryOrderByTakeId(String uId, Long takeId) {
        DrawOrder req = new DrawOrder();
        req.setuId(uId);
        req.setTakeId(takeId);
        DrawOrder drawOrderRow = drawOrderDao.queryDrawOrderByTakeId(req);
        if (drawOrderRow == null) {
            return null;
        }
        // 结果回放读取订单快照及实际发放时间。
        DrawOrderVO order = new DrawOrderVO();
        BeanUtils.copyProperties(drawOrderRow, order);
        return order;
    }

    @Override
    public boolean isStockSettlementComplete(String uId, Long orderId) {
        DrawOrder drawOrderRow = queryOrder(uId, orderId);
        return drawOrderRow != null
                && Constants.StockSettlementEventStatus.COMPLETE.getCode().equals(drawOrderRow.getStockSettlementEventStatus());
    }

    private DrawOrder queryOrder(String uId, Long orderId) {
        DrawOrder req = new DrawOrder();
        req.setuId(uId);
        req.setOrderId(orderId);
        return drawOrderDao.queryDrawOrderByOrderId(req);
    }

    private AwardFulfillmentEvent toFulfillmentEvent(DrawOrder drawOrderRow) {
        AwardFulfillmentEvent fulfillmentEvent = new AwardFulfillmentEvent();
        fulfillmentEvent.setuId(drawOrderRow.getuId());
        fulfillmentEvent.setOrderId(drawOrderRow.getOrderId());
        fulfillmentEvent.setTakeId(drawOrderRow.getTakeId());
        fulfillmentEvent.setAwardId(drawOrderRow.getAwardId());
        fulfillmentEvent.setAwardType(drawOrderRow.getAwardType());
        fulfillmentEvent.setAwardName(drawOrderRow.getAwardName());
        fulfillmentEvent.setAwardContent(drawOrderRow.getAwardContent());
        return fulfillmentEvent;
    }

    @Override
    public List<AwardFulfillmentEvent> persistDrawBatch(List<DrawBatchEvent> events) {
        if (events == null || events.isEmpty()) {
            return Collections.emptyList();
        }
        // 批内按 takeId 去重，避免同一批消息内自带重复项。
        Map<Long, DrawBatchEvent> uniqueByTake = new LinkedHashMap<>(events.size());
        for (DrawBatchEvent event : events) {
            uniqueByTake.putIfAbsent(event.getTakeId(), event);
        }
        List<DrawBatchEvent> candidate = new ArrayList<>(uniqueByTake.values());

        try {
            List<AwardFulfillmentEvent> result = executeBatchPersistenceTx(candidate);
            if (result != null) {
                return result;
            }
            // 仅在极罕见的消息重放导致部分重复时回滚并按已持久化 takeId 精确过滤后重试一次。
            List<Long> takeIds = new ArrayList<>(candidate.size());
            for (DrawBatchEvent event : candidate) {
                takeIds.add(event.getTakeId());
            }
            Set<Long> existingTakes = new HashSet<>(drawParticipationDao.queryExistingTakeIds(takeIds));
            List<DrawBatchEvent> fresh = new ArrayList<>(candidate.size());
            for (DrawBatchEvent event : candidate) {
                if (!existingTakes.contains(event.getTakeId())) {
                    fresh.add(event);
                }
            }
            if (fresh.isEmpty()) {
                return Collections.emptyList();
            }
            List<AwardFulfillmentEvent> retried = executeBatchPersistenceTx(fresh);
            if (retried != null) {
                return retried;
            }
            // 并发极端碰撞时降级逐条精确落库。
            return persistDrawEventsIndividually(fresh);
        } catch (InsufficientBatchStockException stockGap) {
            logger.warn("batch stock insufficient, falling back to per-event settlement size={}", candidate.size());
            return persistDrawEventsIndividually(candidate);
        }
    }

    private static final String SQL_INSERT_TAKE =
            "INSERT INTO draw_participation (u_id, take_id, activity_id, participated_at, state, request_id, create_time, update_time) "
            + "VALUES (?, ?, ?, ?, 1, ?, NOW(), NOW())";

    private static final String SQL_UPDATE_QUOTA =
            "UPDATE user_activity_quota SET left_count = left_count - ?, update_time = NOW() "
            + "WHERE activity_id = ? AND u_id = ?";

    private static final String SQL_INSERT_LEDGER =
            "INSERT INTO award_stock_settlement (order_id, u_id, activity_id, award_id, create_time) "
            + "VALUES (?, ?, ?, ?, NOW())";

    private static final String SQL_INSERT_SETTLED_ORDER =
            "INSERT INTO draw_order (u_id, activity_id, order_id, take_id, award_fulfillment_status, award_id, "
            + "award_type, award_name, award_content, fulfillment_event_status, stock_settlement_event_status, "
            + "stock_retry_at, stock_settled_at, fulfillment_retry_at, create_time, update_time) "
            + "VALUES (?, ?, ?, ?, 0, ?, ?, ?, ?, 0, 1, NULL, NOW(3), TIMESTAMPADD(SECOND, 5, NOW(3)), NOW(3), NOW())";

    private List<AwardFulfillmentEvent> executeBatchPersistenceTx(List<DrawBatchEvent> batch) {
        try {
            return readCommittedTx().execute(status -> {
                Connection conn = DataSourceUtils.getConnection(dataSource);
                try {
                    // 1. 直连 JDBC rewriteBatchedStatements 批量插入参与记录（零 MyBatis OGNL 反射）；
                    //    若遇重复消息触发唯一键冲突，事务回滚后由外层过滤已落库 takeId 重试。
                    try (PreparedStatement ps = conn.prepareStatement(SQL_INSERT_TAKE)) {
                        for (DrawBatchEvent e : batch) {
                            ps.setString(1, e.getuId());
                            ps.setLong(2, e.getTakeId());
                            ps.setLong(3, e.getActivityId());
                            ps.setTimestamp(4, new Timestamp(e.getParticipatedAtMs()));
                            ps.setString(5, e.getRequestId());
                            ps.addBatch();
                        }
                        ps.executeBatch();
                    }

                    // 2. 按 (activityId, uId) 聚合消耗并升序排序，纯行锁 JDBC 批更新用户额度。
                    TreeMap<Long, TreeMap<String, UserActivityQuota>> quotaByActivity = new TreeMap<>();
                    List<DrawBatchEvent> winners = new ArrayList<>();
                    for (DrawBatchEvent e : batch) {
                        TreeMap<String, UserActivityQuota> userMap =
                                quotaByActivity.computeIfAbsent(e.getActivityId(), k -> new TreeMap<>());
                        UserActivityQuota q = userMap.get(e.getuId());
                        if (q == null) {
                            q = new UserActivityQuota();
                            q.setuId(e.getuId());
                            q.setActivityId(e.getActivityId());
                            q.setTotalCount(e.getTakeCount());
                            q.setLeftCount(1);
                            userMap.put(e.getuId(), q);
                        } else {
                            q.setLeftCount(q.getLeftCount() + 1);
                        }
                        if (e.isWin()) {
                            winners.add(e);
                        }
                    }

                    for (Map.Entry<Long, TreeMap<String, UserActivityQuota>> entry : quotaByActivity.entrySet()) {
                        deductQuotaForActivityJdbc(conn, entry.getKey(), new ArrayList<>(entry.getValue().values()));
                    }

                    if (winners.isEmpty()) {
                        return Collections.emptyList();
                    }

                    // 3. 批量插入唯一结算账本 + 按奖品聚合扣减库存 + 批量插入已完成库存结算的订单。
                    TreeMap<String, StockDelta> stockAgg = new TreeMap<>();
                    List<AwardFulfillmentEvent> fulfillments = new ArrayList<>(winners.size());

                    try (PreparedStatement ledgerPs = conn.prepareStatement(SQL_INSERT_LEDGER)) {
                        for (DrawBatchEvent w : winners) {
                            ledgerPs.setLong(1, w.getOrderId());
                            ledgerPs.setString(2, w.getuId());
                            ledgerPs.setLong(3, w.getActivityId());
                            ledgerPs.setString(4, w.getAwardId());
                            ledgerPs.addBatch();

                            String sKey = String.format("%020d\u001f%s", w.getActivityId(), w.getAwardId());
                            StockDelta delta = stockAgg.get(sKey);
                            if (delta == null) {
                                stockAgg.put(sKey, new StockDelta(w.getActivityId(), w.getAwardId(), 1));
                            } else {
                                delta.count++;
                            }

                            AwardFulfillmentEvent fe = new AwardFulfillmentEvent();
                            fe.setuId(w.getuId());
                            fe.setOrderId(w.getOrderId());
                            fe.setTakeId(w.getTakeId());
                            fe.setAwardId(w.getAwardId());
                            fe.setAwardType(w.getAwardType());
                            fe.setAwardName(w.getAwardName());
                            fe.setAwardContent(w.getAwardContent());
                            fulfillments.add(fe);
                        }
                        ledgerPs.executeBatch();
                    }

                    for (StockDelta delta : stockAgg.values()) {
                        if (!deductPrizeStockAggregated(delta.activityId, delta.awardId, delta.count)) {
                            status.setRollbackOnly();
                            throw new InsufficientBatchStockException();
                        }
                    }

                    try (PreparedStatement orderPs = conn.prepareStatement(SQL_INSERT_SETTLED_ORDER)) {
                        for (DrawBatchEvent w : winners) {
                            orderPs.setString(1, w.getuId());
                            orderPs.setLong(2, w.getActivityId());
                            orderPs.setLong(3, w.getOrderId());
                            orderPs.setLong(4, w.getTakeId());
                            orderPs.setString(5, w.getAwardId());
                            if (w.getAwardType() == null) {
                                orderPs.setNull(6, java.sql.Types.TINYINT);
                            } else {
                                orderPs.setInt(6, w.getAwardType());
                            }
                            orderPs.setString(7, w.getAwardName());
                            orderPs.setString(8, w.getAwardContent());
                            orderPs.addBatch();
                        }
                        orderPs.executeBatch();
                    }

                    return fulfillments;
                } catch (SQLException e) {
                    if (isDuplicateKey(e)) {
                        status.setRollbackOnly();
                        return null;
                    }
                    throw new IllegalStateException("批量落库 SQL 执行失败 size=" + batch.size(), e);
                } finally {
                    DataSourceUtils.releaseConnection(conn, dataSource);
                }
            });
        } catch (DuplicateKeyException dup) {
            return null;
        }
    }

    private void deductQuotaForActivityJdbc(Connection conn, Long activityId, List<UserActivityQuota> sortedRows)
            throws SQLException {
        int[] counts;
        try (PreparedStatement ps = conn.prepareStatement(SQL_UPDATE_QUOTA)) {
            for (UserActivityQuota row : sortedRows) {
                ps.setInt(1, row.getLeftCount());
                ps.setLong(2, activityId);
                ps.setString(3, row.getuId());
                ps.addBatch();
            }
            counts = ps.executeBatch();
        }
        List<UserActivityQuota> missing = null;
        for (int i = 0; i < sortedRows.size(); i++) {
            if (counts[i] == 0) {
                if (missing == null) {
                    missing = new ArrayList<>();
                }
                missing.add(sortedRows.get(i));
            }
        }
        if (missing != null && !missing.isEmpty()) {
            userActivityQuotaDao.insertIgnoreInitialQuota(missing);
            try (PreparedStatement ps = conn.prepareStatement(SQL_UPDATE_QUOTA)) {
                for (UserActivityQuota row : missing) {
                    ps.setInt(1, row.getLeftCount());
                    ps.setLong(2, activityId);
                    ps.setString(3, row.getuId());
                    ps.addBatch();
                }
                ps.executeBatch();
            }
        }
    }

    private static boolean isDuplicateKey(SQLException e) {
        SQLException cur = e;
        while (cur != null) {
            if (cur.getErrorCode() == 1062 || "23000".equals(cur.getSQLState())) {
                return true;
            }
            cur = cur.getNextException();
        }
        return false;
    }

    private List<AwardFulfillmentEvent> persistDrawEventsIndividually(List<DrawBatchEvent> events) {
        List<AwardFulfillmentEvent> fulfillments = new ArrayList<>();
        for (DrawBatchEvent e : events) {
            AwardFulfillmentEvent settled = transactionTemplate.execute(status -> {
                DrawParticipation take = new DrawParticipation();
                take.setuId(e.getuId());
                take.setTakeId(e.getTakeId());
                take.setActivityId(e.getActivityId());
                take.setParticipatedAt(new Date(e.getParticipatedAtMs()));
                take.setState(Constants.TaskState.USED.getCode());
                take.setRequestId(e.getRequestId());
                if (drawParticipationDao.insertBatchIgnore(Collections.singletonList(take)) == 0) {
                    return null;
                }
                UserActivityQuota q = new UserActivityQuota();
                q.setuId(e.getuId());
                q.setActivityId(e.getActivityId());
                q.setTotalCount(e.getTakeCount());
                q.setLeftCount(1);
                deductQuotaForActivity(e.getActivityId(), Collections.singletonList(q));

                if (!e.isWin()) {
                    return null;
                }
                AwardStockSettlement ledger = new AwardStockSettlement();
                ledger.setOrderId(e.getOrderId());
                ledger.setuId(e.getuId());
                ledger.setActivityId(e.getActivityId());
                ledger.setAwardId(e.getAwardId());
                boolean stockDeducted = awardStockSettlementDao.insertBatchIgnore(Collections.singletonList(ledger)) == 1
                        && deductPrizeStockAggregated(e.getActivityId(), e.getAwardId(), 1);
                if (!stockDeducted) {
                    // 回滚账本，将订单落为 BLOCKED 等待人工对账。
                    status.setRollbackOnly();
                    return null;
                }
                DrawOrder order = new DrawOrder();
                order.setuId(e.getuId());
                order.setActivityId(e.getActivityId());
                order.setOrderId(e.getOrderId());
                order.setTakeId(e.getTakeId());
                order.setAwardFulfillmentStatus(Constants.AwardFulfillmentStatus.INIT.getCode());
                order.setAwardId(e.getAwardId());
                order.setAwardType(e.getAwardType());
                order.setAwardName(e.getAwardName());
                order.setAwardContent(e.getAwardContent());
                order.setFulfillmentEventStatus(Constants.FulfillmentEventStatus.INIT.getCode());
                order.setStockSettlementEventStatus(Constants.StockSettlementEventStatus.COMPLETE.getCode());
                drawOrderDao.insertBatchSettledIgnore(Collections.singletonList(order));

                AwardFulfillmentEvent fe = new AwardFulfillmentEvent();
                fe.setuId(e.getuId());
                fe.setOrderId(e.getOrderId());
                fe.setTakeId(e.getTakeId());
                fe.setAwardId(e.getAwardId());
                fe.setAwardType(e.getAwardType());
                fe.setAwardName(e.getAwardName());
                fe.setAwardContent(e.getAwardContent());
                return fe;
            });
            if (settled != null) {
                fulfillments.add(settled);
            } else if (e.isWin()) {
                // 若是因数据库库存分歧回滚，确保参与与 BLOCKED 订单落库以供人工对账。
                persistBlockedOrderIfMissing(e);
            }
        }
        return fulfillments;
    }

    private void persistBlockedOrderIfMissing(DrawBatchEvent e) {
        transactionTemplate.executeWithoutResult(status -> {
            DrawParticipation take = new DrawParticipation();
            take.setuId(e.getuId());
            take.setTakeId(e.getTakeId());
            take.setActivityId(e.getActivityId());
            take.setParticipatedAt(new Date(e.getParticipatedAtMs()));
            take.setState(Constants.TaskState.USED.getCode());
            take.setRequestId(e.getRequestId());
            if (drawParticipationDao.insertBatchIgnore(Collections.singletonList(take)) == 1) {
                UserActivityQuota q = new UserActivityQuota();
                q.setuId(e.getuId());
                q.setActivityId(e.getActivityId());
                q.setTotalCount(e.getTakeCount());
                q.setLeftCount(1);
                deductQuotaForActivity(e.getActivityId(), Collections.singletonList(q));
            }
            DrawOrder blocked = new DrawOrder();
            blocked.setuId(e.getuId());
            blocked.setActivityId(e.getActivityId());
            blocked.setOrderId(e.getOrderId());
            blocked.setTakeId(e.getTakeId());
            blocked.setAwardFulfillmentStatus(Constants.AwardFulfillmentStatus.INIT.getCode());
            blocked.setAwardId(e.getAwardId());
            blocked.setAwardType(e.getAwardType());
            blocked.setAwardName(e.getAwardName());
            blocked.setAwardContent(e.getAwardContent());
            blocked.setFulfillmentEventStatus(Constants.FulfillmentEventStatus.INIT.getCode());
            blocked.setStockSettlementEventStatus(Constants.StockSettlementEventStatus.BLOCKED.getCode());
            drawOrderDao.insertBatchSettledIgnore(Collections.singletonList(blocked));
            logger.error("stock reconciliation required (batch fallback) user:{} order:{} activity:{} award:{}",
                    e.getuId(), e.getOrderId(), e.getActivityId(), e.getAwardId());
        });
    }

    /**
     * 先纯行锁 UPDATE 扣减已存在的用户额度行；仅当存在首次参与的新用户时初始化其初始行并精准补扣。
     */
    private void deductQuotaForActivity(Long activityId, List<UserActivityQuota> sortedRows) {
        int updated = userActivityQuotaDao.batchUpdateQuotaByCase(activityId, sortedRows);
        if (updated == sortedRows.size()) {
            return;
        }
        List<String> allUIds = new ArrayList<>(sortedRows.size());
        for (UserActivityQuota row : sortedRows) {
            allUIds.add(row.getuId());
        }
        Set<String> existing = new HashSet<>(userActivityQuotaDao.queryExistingUserIds(activityId, allUIds));
        List<UserActivityQuota> missing = new ArrayList<>(sortedRows.size() - existing.size());
        for (UserActivityQuota row : sortedRows) {
            if (!existing.contains(row.getuId())) {
                missing.add(row);
            }
        }
        if (!missing.isEmpty()) {
            userActivityQuotaDao.insertIgnoreInitialQuota(missing);
            userActivityQuotaDao.batchUpdateQuotaByCase(activityId, missing);
        }
    }

    private boolean deductPrizeStockAggregated(Long activityId, String awardId, int delta) {
        Integer bucketCount = cachedStockBucketCount(activityId, awardId);
        if (bucketCount == null) {
            throw new IllegalStateException("missing activity prize activityId=" + activityId + " awardId=" + awardId);
        }
        if (bucketCount == 0) {
            return activityPrizeDao.deductStockCount(activityId, awardId, delta) == 1;
        }
        int first = ThreadLocalRandom.current().nextInt(bucketCount);
        if (awardStockBucketDao.deductCount(activityId, awardId, first, delta) == 1) {
            return true;
        }
        // 目标桶余量不足时按 bucket_id 升序加锁分摊扣减，避免死锁。
        List<AwardStockBucket> buckets = awardStockBucketDao.queryBucketsForUpdate(activityId, awardId);
        int totalAvailable = 0;
        for (AwardStockBucket bucket : buckets) {
            totalAvailable += bucket.getRemainingCount();
        }
        if (totalAvailable < delta) {
            return false;
        }
        int remaining = delta;
        for (AwardStockBucket bucket : buckets) {
            if (remaining <= 0) {
                break;
            }
            int take = Math.min(bucket.getRemainingCount(), remaining);
            if (take > 0) {
                int updated = awardStockBucketDao.deductCount(activityId, awardId, bucket.getBucketId(), take);
                if (updated != 1) {
                    return false;
                }
                remaining -= take;
            }
        }
        return remaining == 0;
    }

    private Integer cachedStockBucketCount(Long activityId, String awardId) {
        String key = activityId + "\u001f" + awardId;
        Integer cached = stockBucketCountCache.get(key);
        if (cached != null) {
            return cached;
        }
        Integer queried = activityPrizeDao.queryStockBucketCount(activityId, awardId);
        if (queried != null) {
            stockBucketCountCache.put(key, queried);
        }
        return queried;
    }

    @Override
    public int markUserAwardGrantedBatch(List<Long> orderIds) {
        if (orderIds == null || orderIds.isEmpty()) {
            return 0;
        }
        // 排序去重后直连 JDBC 执行单条 IN 更新（Long 数值无注入风险，消除 MyBatis OGNL 与大量 ? 绑定开销）。
        TreeSet<Long> sorted = new TreeSet<>(orderIds);
        StringBuilder sql = new StringBuilder(192 + sorted.size() * 20);
        sql.append("UPDATE draw_order SET award_fulfillment_status = 1, fulfilled_at = NOW(3), "
                + "fulfillment_event_status = 1, fulfillment_retry_at = NULL, update_time = NOW() "
                + "WHERE order_id IN (");
        boolean first = true;
        for (Long id : sorted) {
            if (!first) {
                sql.append(',');
            }
            first = false;
            sql.append(id.longValue());
        }
        sql.append(") AND stock_settlement_event_status = 1 AND COALESCE(award_fulfillment_status, 0) != 1");
        Connection conn = DataSourceUtils.getConnection(dataSource);
        try (Statement st = conn.createStatement()) {
            return st.executeUpdate(sql.toString());
        } catch (SQLException e) {
            throw new IllegalStateException("批量更新发奖状态失败 size=" + sorted.size(), e);
        } finally {
            DataSourceUtils.releaseConnection(conn, dataSource);
        }
    }

    private static final class StockDelta {
        final Long activityId;
        final String awardId;
        int count;

        StockDelta(Long activityId, String awardId, int count) {
            this.activityId = activityId;
            this.awardId = awardId;
            this.count = count;
        }
    }

    private static final class InsufficientBatchStockException extends RuntimeException {
    }
}
