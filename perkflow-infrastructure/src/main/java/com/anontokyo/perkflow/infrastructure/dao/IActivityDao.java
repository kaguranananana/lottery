package com.anontokyo.perkflow.infrastructure.dao;

import com.anontokyo.perkflow.domain.activity.model.vo.AlterStateVO;
import com.anontokyo.perkflow.infrastructure.po.Activity;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

/**
 * @description:
 * @author：anontokyo
 * @date: 2026/1/12
 */
@Mapper
public interface IActivityDao {

    void insert(Activity req);

    Activity queryActivityById(Long activityId);

    /** 在本地事务中锁定活动行，串行化预热和启动。 */
    Activity queryActivityForUpdate(Long activityId);

    /**
     * 活动状态变更（乐观更新：必须匹配变更前状态）。
     */
    int alterState(AlterStateVO alterStateVO);

    List<Activity> scanToDoActivityList(Long id);

    /**
     * 查询运行中的活动列表（state=5 且在有效期内）
     * 
     * @return 运行中的活动列表
     */
    List<Activity> queryRunningActivityList();

}
