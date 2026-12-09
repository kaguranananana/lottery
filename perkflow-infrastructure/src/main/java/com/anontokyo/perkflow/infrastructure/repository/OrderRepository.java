package com.anontokyo.perkflow.infrastructure.repository;

import com.anontokyo.perkflow.common.Constants;
import com.anontokyo.perkflow.domain.award.model.vo.AwardFulfillmentEvent;
import com.anontokyo.perkflow.domain.award.model.vo.DrawBatchEvent;
import com.anontokyo.perkflow.domain.award.model.vo.DrawOrderVO;
import com.anontokyo.perkflow.domain.award.repository.IOrderRepository;
import com.anontokyo.perkflow.infrastructure.dao.IActivityPrizeDao;
import com.anontokyo.perkflow.infrastructure.dao.IDrawOrderDao;
import com.anontokyo.perkflow.infrastructure.dao.IDrawParticipationDao;
import com.anontokyo.perkflow.infrastructure.dao.IUserActivityQuotaDao;
import com.anontokyo.perkflow.infrastructure.po.DrawOrder;
import com.anontokyo.perkflow.infrastructure.po.DrawParticipation;
import com.anontokyo.perkflow.infrastructure.po.UserActivityQuota;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeanUtils;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import javax.annotation.Resource;
import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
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

@Component
public class OrderRepository implements IOrderRepository {

    private static final Logger logger = LoggerFactory.getLogger(OrderRepository.class);

    private static final String SQL_INSERT_TAKE =
            "INSERT INTO draw_participation (u_id, take_id, activity_id, participated_at, request_id, create_time, update_time) "
            + "VALUES (?, ?, ?, ?, ?, NOW(), NOW())";

    private static final String SQL_UPDATE_QUOTA =
            "UPDATE user_activity_quota SET left_count = left_count - ?, update_time = NOW() "
            + "WHERE activity_id = ? AND u_id = ?";

    private static final String SQL_INSERT_SETTLED_ORDER =
            "INSERT INTO draw_order (u_id, activity_id, order_id, take_id, award_fulfillment_status, award_id, "
            + "award_type, award_name, award_content, fulfillment_event_status, stock_settlement_event_status, "
            + "fulfillment_retry_at, create_time, update_time) "
            + "VALUES (?, ?, ?, ?, 0, ?, ?, ?, ?, 0, 1, TIMESTAMPADD(SECOND, 5, NOW(3)), NOW(3), NOW())";

    @Resource
    private IDrawOrderDao drawOrderDao;

    @Resource
    private IDrawParticipationDao drawParticipationDao;

    @Resource
    private TransactionTemplate transactionTemplate;

    @Resource
    private IUserActivityQuotaDao userActivityQuotaDao;

    @Resource
    private IActivityPrizeDao activityPrizeDao;

    @Resource
    private DataSource dataSource;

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
            // 消息重放导致部分重复时回滚并按已持久化 takeId 精确过滤后重试一次。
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
            return persistDrawEventsIndividually(fresh);
        } catch (InsufficientBatchStockException stockGap) {
            logger.warn("batch stock insufficient, falling back to per-event settlement size={}", candidate.size());
            return persistDrawEventsIndividually(candidate);
        }
    }

    private List<AwardFulfillmentEvent> executeBatchPersistenceTx(List<DrawBatchEvent> batch) {
        try {
            return readCommittedTx().execute(status -> {
                Connection conn = DataSourceUtils.getConnection(dataSource);
                try {
                    // 1. 直连 JDBC rewriteBatchedStatements 批量插入参与记录（唯一键 take_id + (u_id, activity_id, request_id)）。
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

                    // 2. 按 (activityId, uId) 聚合消耗并升序排序，纯行锁 JDBC 批更新用户额度防死锁。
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

                    // 3. 按 (activityId, awardId) 聚合升序扣减奖品库存 + 批量插入已完成库存结算的订单。
                    TreeMap<String, StockDelta> stockAgg = new TreeMap<>();
                    List<AwardFulfillmentEvent> fulfillments = new ArrayList<>(winners.size());
                    for (DrawBatchEvent w : winners) {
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

                    for (StockDelta delta : stockAgg.values()) {
                        if (activityPrizeDao.deductStockCount(delta.activityId, delta.awardId, delta.count) != 1) {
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
            boolean[] stockGap = {false};
            AwardFulfillmentEvent settled = transactionTemplate.execute(status -> {
                DrawParticipation take = new DrawParticipation();
                take.setuId(e.getuId());
                take.setTakeId(e.getTakeId());
                take.setActivityId(e.getActivityId());
                take.setParticipatedAt(new Date(e.getParticipatedAtMs()));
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
                if (activityPrizeDao.deductStockCount(e.getActivityId(), e.getAwardId(), 1) != 1) {
                    stockGap[0] = true;
                    status.setRollbackOnly();
                    return null;
                }
                DrawOrder order = buildDrawOrder(e, Constants.StockSettlementEventStatus.COMPLETE.getCode());
                if (drawOrderDao.insertSettled(order) != 1) {
                    throw new IllegalStateException("订单写入失败，回滚参与与库存扣减 orderId=" + e.getOrderId()
                            + " takeId=" + e.getTakeId());
                }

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
            } else if (stockGap[0]) {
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
            take.setRequestId(e.getRequestId());
            if (drawParticipationDao.insertBatchIgnore(Collections.singletonList(take)) == 0) {
                return;
            }
            UserActivityQuota q = new UserActivityQuota();
            q.setuId(e.getuId());
            q.setActivityId(e.getActivityId());
            q.setTotalCount(e.getTakeCount());
            q.setLeftCount(1);
            deductQuotaForActivity(e.getActivityId(), Collections.singletonList(q));
            DrawOrder blocked = buildDrawOrder(e, Constants.StockSettlementEventStatus.BLOCKED.getCode());
            if (drawOrderDao.insertSettled(blocked) != 1) {
                throw new IllegalStateException("BLOCKED 订单写入失败，回滚参与与额度 orderId=" + e.getOrderId()
                        + " takeId=" + e.getTakeId());
            }
            logger.error("stock reconciliation required (batch fallback) user:{} order:{} activity:{} award:{}",
                    e.getuId(), e.getOrderId(), e.getActivityId(), e.getAwardId());
        });
    }

    private static DrawOrder buildDrawOrder(DrawBatchEvent e, Integer stockStatus) {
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
        order.setStockSettlementEventStatus(stockStatus);
        return order;
    }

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
        if (!isAwardCompleted(uId, orderId)) {
            throw new IllegalStateException("发奖事实未持久化，orderId=" + orderId);
        }
        return false;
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
    public List<DrawOrderVO> scanFulfillmentOutbox(int limit) {
        List<DrawOrder> rows = drawOrderDao.scanFulfillmentEventStatus(limit);
        List<DrawOrderVO> candidates = new ArrayList<>(rows.size());
        for (DrawOrder row : rows) {
            DrawOrderVO candidate = new DrawOrderVO();
            BeanUtils.copyProperties(row, candidate);
            candidates.add(candidate);
        }
        return candidates;
    }

    @Override
    public boolean claimFulfillmentOutbox(long orderId, int leaseSeconds) {
        return drawOrderDao.claimFulfillmentOutbox(orderId, leaseSeconds) == 1;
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
    public DrawOrderVO queryOrderByTakeId(String uId, Long takeId) {
        DrawOrder req = new DrawOrder();
        req.setuId(uId);
        req.setTakeId(takeId);
        DrawOrder drawOrderRow = drawOrderDao.queryDrawOrderByTakeId(req);
        if (drawOrderRow == null) {
            return null;
        }
        DrawOrderVO order = new DrawOrderVO();
        BeanUtils.copyProperties(drawOrderRow, order);
        return order;
    }

    private DrawOrder queryOrder(String uId, Long orderId) {
        DrawOrder req = new DrawOrder();
        req.setuId(uId);
        req.setOrderId(orderId);
        return drawOrderDao.queryDrawOrderByOrderId(req);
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
