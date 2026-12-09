package com.anontokyo.perkflow.infrastructure.utils;

import com.anontokyo.perkflow.common.Constants;
import com.anontokyo.perkflow.domain.award.model.vo.DrawBatchCodec;
import com.anontokyo.perkflow.domain.award.model.vo.DrawBatchEvent;
import com.anontokyo.perkflow.domain.draw.repository.IFastDrawGateway;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 热路径 Redis 批量单 Lua 原子决策引擎：
 * - req Hash 32 分片、quota Hash 16 分片，消除单 Big Hash rehash 尖峰；
 * - 批内奖品库存缓存并在循环后统一 DECRBY，将每批数百次库存读写压为 5 次 GET + 5 次 DECRBY；
 * - 批内新产生的 WAL 条目通过单条 HSET 批量写入。
 */
@Component
public class RedisDrawGateway implements IFastDrawGateway {

    private static final int REQ_SHARDS = 32;
    private static final int QUOTA_SHARDS = 16;

    private static final String BATCH_DRAW_LUA =
            "local walKey = KEYS[1]\n"
            + "local n = tonumber(ARGV[1])\n"
            + "local res = {}\n"
            + "local stockCache = {}\n"
            + "local stockDecr = {}\n"
            + "local walArgs = {}\n"
            + "local walLen = 0\n"
            + "for i = 0, n - 1 do\n"
            + "  local b = 1 + i * 10\n"
            + "  local reqKey = KEYS[tonumber(ARGV[b + 1])]\n"
            + "  local quotaKey = KEYS[tonumber(ARGV[b + 2])]\n"
            + "  local stockIdx = tonumber(ARGV[b + 3])\n"
            + "  local reqField = ARGV[b + 4]\n"
            + "  local uId = ARGV[b + 5]\n"
            + "  local takeCount = tonumber(ARGV[b + 6])\n"
            + "  local takeId = ARGV[b + 7]\n"
            + "  local orderId = ARGV[b + 8]\n"
            + "  local awardId = ARGV[b + 9]\n"
            + "  local walPayload = ARGV[b + 10]\n"
            + "  local prev = redis.call('HGET', reqKey, reqField)\n"
            + "  if prev then\n"
            + "    res[i + 1] = 'REPLAY|' .. prev\n"
            + "  else\n"
            + "    local missing = false\n"
            + "    local stockVal = 0\n"
            + "    if stockIdx > 0 then\n"
            + "      local cached = stockCache[stockIdx]\n"
            + "      if cached == nil then\n"
            + "        local s = redis.call('GET', KEYS[stockIdx])\n"
            + "        if not s then\n"
            + "          stockCache[stockIdx] = -1\n"
            + "          missing = true\n"
            + "        else\n"
            + "          stockVal = tonumber(s)\n"
            + "          stockCache[stockIdx] = stockVal\n"
            + "        end\n"
            + "      elseif cached == -1 then\n"
            + "        missing = true\n"
            + "      else\n"
            + "        stockVal = cached\n"
            + "      end\n"
            + "    end\n"
            + "    if missing then\n"
            + "      res[i + 1] = 'MISSING_STOCK'\n"
            + "    else\n"
            + "      local leftStr = redis.call('HGET', quotaKey, uId)\n"
            + "      local left = leftStr and tonumber(leftStr) or takeCount\n"
            + "      if not left or left <= 0 then\n"
            + "        res[i + 1] = 'NO_QUOTA'\n"
            + "      else\n"
            + "        local code, finalOrderId, finalAwardId, walPrefix\n"
            + "        if stockIdx > 0 and stockVal > 0 then\n"
            + "          stockCache[stockIdx] = stockVal - 1\n"
            + "          stockDecr[stockIdx] = (stockDecr[stockIdx] or 0) + 1\n"
            + "          code = '0000'\n"
            + "          finalOrderId = orderId\n"
            + "          finalAwardId = awardId\n"
            + "          walPrefix = 'W|'\n"
            + "        else\n"
            + "          code = 'D001'\n"
            + "          finalOrderId = '0'\n"
            + "          finalAwardId = ''\n"
            + "          walPrefix = 'L|'\n"
            + "        end\n"
            + "        redis.call('HSET', quotaKey, uId, left - 1)\n"
            + "        local record = code .. '|' .. takeId .. '|' .. finalOrderId .. '|' .. finalAwardId\n"
            + "        redis.call('HSET', reqKey, reqField, record)\n"
            + "        walLen = walLen + 1\n"
            + "        walArgs[walLen] = takeId\n"
            + "        walLen = walLen + 1\n"
            + "        walArgs[walLen] = walPrefix .. walPayload\n"
            + "        res[i + 1] = 'NEW|' .. record\n"
            + "      end\n"
            + "    end\n"
            + "  end\n"
            + "end\n"
            + "for idx, dec in pairs(stockDecr) do\n"
            + "  redis.call('DECRBY', KEYS[idx], dec)\n"
            + "end\n"
            + "if walLen > 0 then\n"
            + "  redis.call('HSET', walKey, unpack(walArgs))\n"
            + "end\n"
            + "return res\n";

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> BATCH_DRAW_SCRIPT =
            new DefaultRedisScript<>(BATCH_DRAW_LUA, List.class);

    private final StringRedisTemplate redis;

    public RedisDrawGateway(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<FastDrawOutcome> executeBatch(List<FastDrawCommand> commands) {
        if (commands.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> keys = new ArrayList<>(64);
        Map<String, Integer> keyIndex = new HashMap<>(64);
        keys.add(Constants.RedisKey.PERKFLOW_FAST_WAL);

        int n = commands.size();
        Object[] argv = new Object[1 + n * 10];
        argv[0] = Integer.toString(n);

        for (int i = 0; i < n; i++) {
            FastDrawCommand cmd = commands.get(i);
            // 长度前缀编码避免 uId / requestId 含任意字符时拼接碰撞。
            String reqField = buildReqField(cmd.getuId(), cmd.getRequestId());
            int reqIdx = indexOfKey(keys, keyIndex, shardedReqKey(cmd.getActivityId(), reqField));
            int quotaIdx = indexOfKey(keys, keyIndex, shardedQuotaKey(cmd.getActivityId(), cmd.getuId()));
            int stockIdx = 0;
            String awardId = cmd.getCandidateAwardId();
            if (awardId != null && !awardId.isEmpty()) {
                stockIdx = indexOfKey(keys, keyIndex,
                        Constants.RedisKey.KEY_PERKFLOW_ACTIVITY_PRIZE_STOCK_COUNT(cmd.getActivityId(), awardId));
            }
            int base = 1 + i * 10;
            argv[base] = Integer.toString(reqIdx);
            argv[base + 1] = Integer.toString(quotaIdx);
            argv[base + 2] = Integer.toString(stockIdx);
            argv[base + 3] = reqField;
            argv[base + 4] = cmd.getuId();
            argv[base + 5] = Integer.toString(cmd.getTakeCount());
            argv[base + 6] = Long.toString(cmd.getTakeId());
            argv[base + 7] = Long.toString(cmd.getOrderId());
            argv[base + 8] = awardId == null ? "" : awardId;
            argv[base + 9] = DrawBatchCodec.encodeWalPayload(
                    cmd.getActivityId(), cmd.getuId(), cmd.getRequestId(), cmd.getTakeCount(),
                    cmd.getTakeId(), cmd.getOrderId(), cmd.getParticipatedAtMs(), awardId,
                    cmd.getCandidateAwardType(), cmd.getCandidateAwardName(), cmd.getCandidateAwardContent());
        }

        List<Object> rawResults = redis.execute(BATCH_DRAW_SCRIPT, keys, argv);
        if (rawResults == null || rawResults.size() != n) {
            throw new IllegalStateException("Redis 批量抽奖脚本返回数量异常 expected=" + n
                    + " actual=" + (rawResults == null ? "null" : rawResults.size()));
        }

        List<FastDrawOutcome> outcomes = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            outcomes.add(parseOutcome(String.valueOf(rawResults.get(i))));
        }
        return outcomes;
    }

    @Override
    public void ackDispatchedWal(List<Long> takeIds) {
        if (takeIds == null || takeIds.isEmpty()) {
            return;
        }
        Object[] fields = new Object[takeIds.size()];
        for (int i = 0; i < takeIds.size(); i++) {
            fields[i] = Long.toString(takeIds.get(i));
        }
        redis.opsForHash().delete(Constants.RedisKey.PERKFLOW_FAST_WAL, fields);
    }

    @Override
    public List<DrawBatchEvent> scanExpiredWal(long olderThanMs, int limit) {
        List<DrawBatchEvent> expired = new ArrayList<>();
        ScanOptions options = ScanOptions.scanOptions().count(Math.max(limit, 64)).build();
        try (Cursor<Map.Entry<Object, Object>> cursor =
                     redis.opsForHash().scan(Constants.RedisKey.PERKFLOW_FAST_WAL, options)) {
            while (cursor.hasNext() && expired.size() < limit) {
                Map.Entry<Object, Object> entry = cursor.next();
                DrawBatchEvent event = DrawBatchCodec.decodeWalPayload(String.valueOf(entry.getValue()));
                if (event != null && event.getParticipatedAtMs() != null
                        && event.getParticipatedAtMs() <= olderThanMs) {
                    expired.add(event);
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("扫描 Redis 抽奖 WAL 失败", e);
        }
        return expired;
    }

    @Override
    public Integer queryRemainingQuota(Long activityId, String uId) {
        Object val = redis.opsForHash().get(shardedQuotaKey(activityId, uId), uId);
        return val == null ? null : Integer.valueOf(String.valueOf(val));
    }

    @Override
    public FastDrawOutcome queryRecordedOutcome(Long activityId, String uId, String requestId) {
        String reqField = buildReqField(uId, requestId);
        Object val = redis.opsForHash().get(shardedReqKey(activityId, reqField), reqField);
        if (val == null) {
            return null;
        }
        return parseOutcome("REPLAY|" + val);
    }

    @Override
    public DrawBatchEvent queryWalEvent(long takeId) {
        Object val = redis.opsForHash().get(Constants.RedisKey.PERKFLOW_FAST_WAL, Long.toString(takeId));
        return val == null ? null : DrawBatchCodec.decodeWalPayload(String.valueOf(val));
    }

    private static String buildReqField(String uId, String requestId) {
        return uId.length() + ":" + uId + requestId;
    }

    private static String shardedReqKey(Long activityId, String reqField) {
        return Constants.RedisKey.KEY_PERKFLOW_FAST_REQ(activityId) + "_" + (reqField.hashCode() & (REQ_SHARDS - 1));
    }

    private static String shardedQuotaKey(Long activityId, String uId) {
        return Constants.RedisKey.KEY_PERKFLOW_FAST_QUOTA(activityId) + "_" + (uId.hashCode() & (QUOTA_SHARDS - 1));
    }

    private static int indexOfKey(List<String> keys, Map<String, Integer> keyIndex, String key) {
        Integer existing = keyIndex.get(key);
        if (existing != null) {
            return existing;
        }
        int idx = keys.size() + 1;
        keys.add(key);
        keyIndex.put(key, idx);
        return idx;
    }

    private static FastDrawOutcome parseOutcome(String raw) {
        if ("NO_QUOTA".equals(raw)) {
            return new FastDrawOutcome(OutcomeStatus.NO_QUOTA, 0L, 0L, null);
        }
        if ("MISSING_STOCK".equals(raw)) {
            return new FastDrawOutcome(OutcomeStatus.MISSING_STOCK, 0L, 0L, null);
        }
        String[] parts = raw.split("\\|", 5);
        if (parts.length < 5) {
            throw new IllegalStateException("无法解析 Redis 抽奖返回: " + raw);
        }
        boolean isNew = "NEW".equals(parts[0]);
        boolean win = Constants.ResponseCode.SUCCESS.getCode().equals(parts[1]);
        long takeId = Long.parseLong(parts[2]);
        long orderId = Long.parseLong(parts[3]);
        String awardId = parts[4].isEmpty() ? null : parts[4];
        OutcomeStatus status;
        if (isNew) {
            status = win ? OutcomeStatus.NEW_WIN : OutcomeStatus.NEW_LOSE;
        } else {
            status = win ? OutcomeStatus.REPLAY_WIN : OutcomeStatus.REPLAY_LOSE;
        }
        return new FastDrawOutcome(status, takeId, orderId, awardId);
    }
}
