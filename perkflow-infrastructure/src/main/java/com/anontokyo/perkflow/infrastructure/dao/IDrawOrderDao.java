package com.anontokyo.perkflow.infrastructure.dao;

import com.anontokyo.perkflow.infrastructure.po.DrawOrder;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface IDrawOrderDao {

    int insertSettled(DrawOrder row);

    DrawOrder queryDrawOrderByOrderId(DrawOrder drawOrderRow);

    DrawOrder queryDrawOrderByTakeId(DrawOrder drawOrderRow);

    int markUserAwardGranted(DrawOrder drawOrderRow);

    int updateFulfillmentEventStatus(DrawOrder drawOrderRow);

    List<DrawOrder> scanFulfillmentEventStatus(@Param("limit") int limit);

    int claimFulfillmentOutbox(@Param("orderId") long orderId, @Param("leaseSeconds") int leaseSeconds);
}
