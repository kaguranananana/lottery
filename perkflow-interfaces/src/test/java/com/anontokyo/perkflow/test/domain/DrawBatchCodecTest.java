package com.anontokyo.perkflow.test.domain;

import com.anontokyo.perkflow.domain.award.model.vo.AwardFulfillmentEvent;
import com.anontokyo.perkflow.domain.award.model.vo.DrawBatchCodec;
import com.anontokyo.perkflow.domain.award.model.vo.DrawBatchEvent;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

public class DrawBatchCodecTest {

    @Test
    public void roundTripDrawBatchPreservesWinAndLoseEvents() {
        DrawBatchEvent win = new DrawBatchEvent();
        win.setWin(true);
        win.setActivityId(990001L);
        win.setuId("user-001");
        win.setRequestId("req-1");
        win.setTakeCount(100);
        win.setTakeId(1001L);
        win.setOrderId(2001L);
        win.setParticipatedAtMs(1700000000000L);
        win.setAwardId("p990001_0");
        win.setAwardType(3);
        win.setAwardName("模拟券0");
        win.setAwardContent("项目现有本地模拟发奖");

        DrawBatchEvent lose = new DrawBatchEvent();
        lose.setWin(false);
        lose.setActivityId(990001L);
        lose.setuId("user-002");
        lose.setRequestId("req-2");
        lose.setTakeCount(100);
        lose.setTakeId(1002L);
        lose.setOrderId(0L);
        lose.setParticipatedAtMs(1700000000123L);

        byte[] encoded = DrawBatchCodec.encodeDrawBatch(Arrays.asList(win, lose));
        List<DrawBatchEvent> decoded = DrawBatchCodec.decodeDrawBatch(encoded);

        assertEquals(2, decoded.size());
        DrawBatchEvent d0 = decoded.get(0);
        assertTrue(d0.isWin());
        assertEquals(Long.valueOf(990001L), d0.getActivityId());
        assertEquals("user-001", d0.getuId());
        assertEquals("req-1", d0.getRequestId());
        assertEquals(Long.valueOf(1001L), d0.getTakeId());
        assertEquals(Long.valueOf(2001L), d0.getOrderId());
        assertEquals("p990001_0", d0.getAwardId());
        assertEquals(Integer.valueOf(3), d0.getAwardType());
        assertEquals("模拟券0", d0.getAwardName());
        assertEquals("项目现有本地模拟发奖", d0.getAwardContent());

        DrawBatchEvent d1 = decoded.get(1);
        assertFalse(d1.isWin());
        assertEquals(Long.valueOf(1002L), d1.getTakeId());
        assertEquals(Long.valueOf(0L), d1.getOrderId());
        assertNull(d1.getAwardId());
    }

    @Test
    public void roundTripWalHandlesWinAndSoldOutDowngrade() {
        String base = DrawBatchCodec.encodeWalPayload(
                10L, "u1", "r1", 5, 111L, 222L, 1700000000000L, "a1", 3, "券", "内容");
        DrawBatchEvent win = DrawBatchCodec.decodeWalPayload("W|" + base);
        assertNotNull(win);
        assertTrue(win.isWin());
        assertEquals(Long.valueOf(222L), win.getOrderId());
        assertEquals("a1", win.getAwardId());
        assertEquals(Integer.valueOf(3), win.getAwardType());
        assertEquals("券", win.getAwardName());
        assertEquals("内容", win.getAwardContent());

        DrawBatchEvent lose = DrawBatchCodec.decodeWalPayload("L|" + base);
        assertNotNull(lose);
        assertFalse(lose.isWin());
        assertEquals(Long.valueOf(0L), lose.getOrderId());
        assertNull(lose.getAwardId());
    }

    @Test
    public void specialControlCharsAndDelimitersRoundTripLosslessly() {
        String trickyReq = "req\u001e\u001f|0:1:2\n\r\t中文";
        DrawBatchEvent e1 = new DrawBatchEvent();
        e1.setWin(true);
        e1.setActivityId(100L);
        e1.setuId("u\u001f:1");
        e1.setRequestId(trickyReq);
        e1.setTakeCount(3);
        e1.setTakeId(501L);
        e1.setOrderId(601L);
        e1.setParticipatedAtMs(1700000000999L);
        e1.setAwardId("a|:\u001e1");
        e1.setAwardType(2);
        e1.setAwardName("奖品\u001f名");
        e1.setAwardContent("码:A\u001eB|C");

        DrawBatchEvent e2 = new DrawBatchEvent();
        e2.setWin(false);
        e2.setActivityId(100L);
        e2.setuId("u2");
        e2.setRequestId("normal-2");
        e2.setTakeCount(3);
        e2.setTakeId(502L);
        e2.setOrderId(0L);
        e2.setParticipatedAtMs(1700000001000L);

        List<DrawBatchEvent> decoded = DrawBatchCodec.decodeDrawBatch(
                DrawBatchCodec.encodeDrawBatch(Arrays.asList(e1, e2)));
        assertEquals(2, decoded.size());
        assertEquals(trickyReq, decoded.get(0).getRequestId());
        assertEquals("u\u001f:1", decoded.get(0).getuId());
        assertEquals("码:A\u001eB|C", decoded.get(0).getAwardContent());
        assertEquals("normal-2", decoded.get(1).getRequestId());

        String wal = DrawBatchCodec.encodeWalPayload(
                100L, "u\u001f:1", trickyReq, 3, 501L, 601L, 1700000000999L,
                "a|:\u001e1", 2, "奖品\u001f名", "码:A\u001eB|C");
        DrawBatchEvent walDecoded = DrawBatchCodec.decodeWalPayload("W|" + wal);
        assertNotNull(walDecoded);
        assertEquals(trickyReq, walDecoded.getRequestId());
        assertEquals("奖品\u001f名", walDecoded.getAwardName());
        assertEquals("码:A\u001eB|C", walDecoded.getAwardContent());
    }

    @Test
    public void nullAndEmptyAwardFieldsArePreservedDistinctly() {
        DrawBatchEvent withNulls = new DrawBatchEvent();
        withNulls.setWin(true);
        withNulls.setActivityId(101L);
        withNulls.setuId("u1");
        withNulls.setRequestId("req-null");
        withNulls.setTakeCount(5);
        withNulls.setTakeId(701L);
        withNulls.setOrderId(801L);
        withNulls.setParticipatedAtMs(1700000000000L);
        withNulls.setAwardId("a-null");
        withNulls.setAwardType(1);
        withNulls.setAwardName(null);
        withNulls.setAwardContent("");

        List<DrawBatchEvent> decoded = DrawBatchCodec.decodeDrawBatch(
                DrawBatchCodec.encodeDrawBatch(Collections.singletonList(withNulls)));
        assertEquals(1, decoded.size());
        assertNull(decoded.get(0).getAwardName());
        assertEquals("", decoded.get(0).getAwardContent());

        String wal = DrawBatchCodec.encodeWalPayload(
                101L, "u1", "req-null", 5, 701L, 801L, 1700000000000L, "a-null", 1, null, "");
        DrawBatchEvent walDecoded = DrawBatchCodec.decodeWalPayload("W|" + wal);
        assertNotNull(walDecoded);
        assertNull(walDecoded.getAwardName());
        assertEquals("", walDecoded.getAwardContent());
    }

    @Test
    public void roundTripFulfillmentBatch() {
        AwardFulfillmentEvent a = new AwardFulfillmentEvent();
        a.setOrderId(3001L);
        a.setAwardType(3);
        AwardFulfillmentEvent b = new AwardFulfillmentEvent();
        b.setOrderId(3002L);
        b.setAwardType(1);

        List<AwardFulfillmentEvent> decoded =
                DrawBatchCodec.decodeFulfillmentBatch(DrawBatchCodec.encodeFulfillmentBatch(Arrays.asList(a, b)));
        assertEquals(2, decoded.size());
        assertEquals(Long.valueOf(3001L), decoded.get(0).getOrderId());
        assertEquals(Integer.valueOf(3), decoded.get(0).getAwardType());
        assertEquals(Long.valueOf(3002L), decoded.get(1).getOrderId());
        assertEquals(Integer.valueOf(1), decoded.get(1).getAwardType());
    }
}
