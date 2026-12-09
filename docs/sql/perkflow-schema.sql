-- MySQL 8.0.16+，热路径 Redis 分片单 Lua + RocketMQ 微批异步落库版 6 表 Schema。
SET NAMES utf8mb4;
CREATE DATABASE perkflow CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

USE perkflow;

CREATE TABLE `activity` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '自增ID',
  `activity_id` bigint NOT NULL COMMENT '活动ID',
  `activity_name` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci DEFAULT NULL COMMENT '活动名称',
  `activity_desc` varchar(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci DEFAULT NULL COMMENT '活动描述',
  `begin_date_time` datetime DEFAULT NULL COMMENT '开始时间',
  `end_date_time` datetime DEFAULT NULL COMMENT '结束时间',
  `take_count` int DEFAULT NULL COMMENT '每人可参与次数',
  `state` tinyint NOT NULL COMMENT '活动状态：1草稿、4就绪、5运行、7关闭',
  `creator` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci DEFAULT NULL COMMENT '创建人',
  `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '修改时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `unique_activity_id` (`activity_id`),
  KEY `idx_activity_start` (`state`,`begin_date_time`,`id`),
  KEY `idx_activity_end` (`state`,`end_date_time`,`id`),
  CONSTRAINT `ck_activity_state` CHECK (`state` IN (1,4,5,7))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='活动配置';

CREATE TABLE `award` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '自增ID',
  `award_id` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci DEFAULT NULL COMMENT '奖品ID',
  `award_type` tinyint DEFAULT NULL COMMENT '奖品类型（1:文字描述、2:兑换码、3:优惠券、4:实物奖品）',
  `award_name` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci DEFAULT NULL COMMENT '奖品名称',
  `award_content` varchar(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci DEFAULT NULL COMMENT '奖品内容「文字描述、Key、码」',
  `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `idx_award_id` (`award_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='奖品配置';

CREATE TABLE `activity_prize` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '自增ID',
  `activity_id` bigint NOT NULL COMMENT '活动ID',
  `award_id` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NOT NULL COMMENT '奖品ID',
  `award_count` int NOT NULL COMMENT '奖品总库存',
  `award_surplus_count` int NOT NULL COMMENT '奖品剩余库存',
  `award_rate` decimal(7,6) NOT NULL COMMENT '中奖概率',
  `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '修改时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_activity_award` (`activity_id`,`award_id`),
  KEY `idx_activity_prize_award` (`award_id`),
  CONSTRAINT `fk_activity_prize_activity` FOREIGN KEY (`activity_id`) REFERENCES `activity` (`activity_id`),
  CONSTRAINT `fk_activity_prize_award` FOREIGN KEY (`award_id`) REFERENCES `award` (`award_id`),
  CONSTRAINT `ck_activity_prize_rate` CHECK (`award_rate` BETWEEN 0 AND 1),
  CONSTRAINT `ck_activity_prize_stock` CHECK (`award_surplus_count` BETWEEN 0 AND `award_count`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='活动奖品、概率及独立库存';

CREATE TABLE `user_activity_quota` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '自增ID',
  `u_id` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL COMMENT '用户ID',
  `activity_id` bigint DEFAULT NULL COMMENT '活动ID',
  `total_count` int DEFAULT NULL COMMENT '首次参与时的次数额度快照',
  `left_count` int DEFAULT NULL COMMENT '剩余参与次数',
  `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_activity` (`u_id`,`activity_id`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户活动次数额度';

CREATE TABLE `draw_participation` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '自增ID',
  `u_id` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT '用户ID',
  `take_id` bigint NOT NULL COMMENT '活动参与ID',
  `activity_id` bigint NOT NULL COMMENT '活动ID',
  `participated_at` datetime NOT NULL COMMENT '抽奖决策时间',
  `request_id` varbinary(256) NOT NULL COMMENT '逻辑抽奖请求号',
  `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `idx_take_id` (`take_id`) USING BTREE COMMENT '活动参与ID',
  UNIQUE KEY `uk_user_activity_request` (`u_id`,`activity_id`,`request_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='抽奖参与记录';

CREATE TABLE `draw_order` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '自增ID',
  `u_id` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT '用户ID',
  `activity_id` bigint NOT NULL COMMENT '活动ID',
  `order_id` bigint NOT NULL COMMENT '抽奖订单ID',
  `take_id` bigint NOT NULL COMMENT '关联参与记录',
  `fulfilled_at` datetime(3) DEFAULT NULL COMMENT '实际发奖完成时间',
  `award_fulfillment_status` tinyint NOT NULL DEFAULT '0' COMMENT '实际发奖：0待发放、1已发放',
  `award_id` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT '奖品ID',
  `award_type` tinyint DEFAULT NULL COMMENT '奖品类型（1:文字描述、2:兑换码、3:优惠券、4:实物奖品）',
  `award_name` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL COMMENT '奖品名称',
  `award_content` varchar(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL COMMENT '奖品内容「文字描述、Key、码」',
  `fulfillment_event_status` tinyint NOT NULL DEFAULT '0' COMMENT '发奖事件：0待完成、1消费完成',
  `stock_settlement_event_status` tinyint NOT NULL DEFAULT '1' COMMENT '库存结算状态：1结算完成、4库存分歧待对账',
  `fulfillment_retry_at` datetime(3) DEFAULT NULL COMMENT '未完成发奖的下次补偿扫描时间',
  `create_time` datetime(3) DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
  `update_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order_id` (`order_id`),
  UNIQUE KEY `uk_take_id` (`take_id`),
  KEY `idx_award_fulfillment_status` (`award_fulfillment_status`),
  KEY `idx_fulfillment_retry` (`fulfillment_retry_at`,`order_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户抽奖订单';
