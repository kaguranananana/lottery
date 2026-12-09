package com.anontokyo.perkflow.infrastructure.repository;

import com.anontokyo.perkflow.domain.activity.model.vo.DrawParticipationVO;
import com.anontokyo.perkflow.domain.activity.repository.IDrawParticipationRepository;
import com.anontokyo.perkflow.infrastructure.dao.IDrawParticipationDao;
import com.anontokyo.perkflow.infrastructure.po.DrawParticipation;
import org.springframework.stereotype.Repository;

import javax.annotation.Resource;

@Repository
public class DrawParticipationRepository implements IDrawParticipationRepository {

    @Resource
    private IDrawParticipationDao drawParticipationDao;

    @Override
    public DrawParticipationVO queryParticipationByRequestId(Long activityId, String uId, String requestId) {
        DrawParticipation req = new DrawParticipation();
        req.setuId(uId);
        req.setActivityId(activityId);
        req.setRequestId(requestId);
        DrawParticipation row = drawParticipationDao.queryParticipationByRequestId(req);
        if (row == null) {
            return null;
        }
        DrawParticipationVO vo = new DrawParticipationVO();
        vo.setActivityId(row.getActivityId());
        vo.setTakeId(row.getTakeId());
        vo.setRequestId(row.getRequestId());
        return vo;
    }
}
