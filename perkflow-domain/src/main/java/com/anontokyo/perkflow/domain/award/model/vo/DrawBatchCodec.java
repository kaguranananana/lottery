package com.anontokyo.perkflow.domain.award.model.vo;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 无反射长度前缀编解码器（len:value）：
 * 支持任意 UTF-8 字符（含控制字符与分隔符）的无损编解码，避免字符冲突破坏整批消息或 WAL 恢复。
 */
public final class DrawBatchCodec {

    private DrawBatchCodec() {
    }

    public static String encodeWalPayload(Long activityId, String uId, String requestId, int takeCount,
                                          long takeId, long orderId, long participatedAtMs,
                                          String awardId, Integer awardType, String awardName, String awardContent) {
        StringBuilder sb = new StringBuilder(160);
        appendField(sb, Long.toString(activityId));
        appendField(sb, uId);
        appendField(sb, requestId);
        appendField(sb, Integer.toString(takeCount));
        appendField(sb, Long.toString(takeId));
        appendField(sb, Long.toString(orderId));
        appendField(sb, Long.toString(participatedAtMs));
        appendField(sb, awardId);
        appendField(sb, awardType == null ? "" : Integer.toString(awardType));
        appendField(sb, awardName);
        appendField(sb, awardContent);
        return sb.toString();
    }

    public static DrawBatchEvent decodeWalPayload(String raw) {
        if (raw == null || raw.length() < 3 || raw.charAt(1) != '|') {
            return null;
        }
        boolean win = raw.charAt(0) == 'W';
        Reader r = new Reader(raw, 2);
        String activityId = r.next();
        String uId = r.next();
        String requestId = r.next();
        String takeCount = r.next();
        String takeId = r.next();
        String orderId = r.next();
        String participatedAtMs = r.next();
        String awardId = r.next();
        String awardType = r.next();
        String awardName = r.next();
        String awardContent = r.next();
        if (activityId == null || takeId == null || participatedAtMs == null) {
            return null;
        }
        DrawBatchEvent e = new DrawBatchEvent();
        e.setActivityId(Long.valueOf(activityId));
        e.setuId(uId);
        e.setRequestId(requestId);
        e.setTakeCount(Integer.valueOf(takeCount));
        e.setTakeId(Long.valueOf(takeId));
        e.setParticipatedAtMs(Long.valueOf(participatedAtMs));
        e.setWin(win);
        if (win) {
            e.setOrderId(Long.valueOf(orderId));
            e.setAwardId(awardId);
            e.setAwardType(awardType == null || awardType.isEmpty() ? null : Integer.valueOf(awardType));
            e.setAwardName(awardName);
            e.setAwardContent(awardContent);
        } else {
            e.setOrderId(0L);
        }
        return e;
    }

    public static byte[] encodeDrawBatch(List<DrawBatchEvent> events) {
        StringBuilder sb = new StringBuilder(events.size() * 140 + 16);
        appendField(sb, Integer.toString(events.size()));
        for (int i = 0; i < events.size(); i++) {
            DrawBatchEvent e = events.get(i);
            appendField(sb, e.isWin() ? "1" : "0");
            appendField(sb, Long.toString(e.getActivityId()));
            appendField(sb, e.getuId());
            appendField(sb, e.getRequestId());
            appendField(sb, Integer.toString(e.getTakeCount()));
            appendField(sb, Long.toString(e.getTakeId()));
            appendField(sb, Long.toString(e.getOrderId() == null ? 0L : e.getOrderId()));
            appendField(sb, Long.toString(e.getParticipatedAtMs()));
            appendField(sb, e.isWin() ? e.getAwardId() : "");
            appendField(sb, e.isWin() && e.getAwardType() != null ? Integer.toString(e.getAwardType()) : "");
            appendField(sb, e.isWin() ? e.getAwardName() : "");
            appendField(sb, e.isWin() ? e.getAwardContent() : "");
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    public static List<DrawBatchEvent> decodeDrawBatch(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return new ArrayList<>(0);
        }
        String text = new String(bytes, StandardCharsets.UTF_8);
        Reader r = new Reader(text, 0);
        String countStr = r.next();
        if (countStr == null || countStr.isEmpty()) {
            return new ArrayList<>(0);
        }
        int count = Integer.parseInt(countStr);
        List<DrawBatchEvent> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String winStr = r.next();
            String activityId = r.next();
            String uId = r.next();
            String requestId = r.next();
            String takeCount = r.next();
            String takeId = r.next();
            String orderId = r.next();
            String participatedAtMs = r.next();
            String awardId = r.next();
            String awardType = r.next();
            String awardName = r.next();
            String awardContent = r.next();
            if (activityId == null || takeId == null) {
                throw new IllegalStateException("批量抽奖消息截断或格式损坏 index=" + i);
            }
            DrawBatchEvent e = new DrawBatchEvent();
            boolean win = "1".equals(winStr);
            e.setWin(win);
            e.setActivityId(Long.valueOf(activityId));
            e.setuId(uId);
            e.setRequestId(requestId);
            e.setTakeCount(Integer.valueOf(takeCount));
            e.setTakeId(Long.valueOf(takeId));
            e.setOrderId(Long.valueOf(orderId));
            e.setParticipatedAtMs(Long.valueOf(participatedAtMs));
            if (win) {
                e.setAwardId(awardId);
                e.setAwardType(awardType == null || awardType.isEmpty() ? null : Integer.valueOf(awardType));
                e.setAwardName(awardName);
                e.setAwardContent(awardContent);
            }
            list.add(e);
        }
        return list;
    }

    public static byte[] encodeFulfillmentBatch(List<AwardFulfillmentEvent> events) {
        StringBuilder sb = new StringBuilder(events.size() * 28 + 16);
        appendField(sb, Integer.toString(events.size()));
        for (int i = 0; i < events.size(); i++) {
            AwardFulfillmentEvent e = events.get(i);
            appendField(sb, Long.toString(e.getOrderId()));
            appendField(sb, e.getAwardType() == null ? "" : Integer.toString(e.getAwardType()));
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    public static List<AwardFulfillmentEvent> decodeFulfillmentBatch(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return new ArrayList<>(0);
        }
        String text = new String(bytes, StandardCharsets.UTF_8);
        Reader r = new Reader(text, 0);
        String countStr = r.next();
        if (countStr == null || countStr.isEmpty()) {
            return new ArrayList<>(0);
        }
        int count = Integer.parseInt(countStr);
        List<AwardFulfillmentEvent> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String orderId = r.next();
            String awardType = r.next();
            if (orderId == null) {
                throw new IllegalStateException("批量发奖消息截断或格式损坏 index=" + i);
            }
            AwardFulfillmentEvent e = new AwardFulfillmentEvent();
            e.setOrderId(Long.valueOf(orderId));
            e.setAwardType(awardType == null || awardType.isEmpty() ? null : Integer.valueOf(awardType));
            list.add(e);
        }
        return list;
    }

    private static void appendField(StringBuilder sb, String value) {
        if (value == null) {
            sb.append("-1:");
            return;
        }
        sb.append(value.length()).append(':').append(value);
    }

    private static final class Reader {
        private final String s;
        private int pos;

        Reader(String s, int start) {
            this.s = s;
            this.pos = start;
        }

        String next() {
            if (pos >= s.length()) {
                return null;
            }
            int colon = s.indexOf(':', pos);
            if (colon < 0) {
                throw new IllegalStateException("长度前缀缺少冒号分隔符 pos=" + pos);
            }
            int len = Integer.parseInt(s.substring(pos, colon));
            if (len == -1) {
                pos = colon + 1;
                return null;
            }
            if (len < 0) {
                throw new IllegalStateException("非法字段长度 pos=" + pos + " len=" + len);
            }
            int valueStart = colon + 1;
            int valueEnd = valueStart + len;
            if (valueEnd > s.length()) {
                throw new IllegalStateException("字段长度越界 pos=" + pos + " len=" + len);
            }
            pos = valueEnd;
            return s.substring(valueStart, valueEnd);
        }
    }
}
