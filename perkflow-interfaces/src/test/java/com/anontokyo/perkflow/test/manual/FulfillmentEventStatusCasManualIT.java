package com.anontokyo.perkflow.test.manual;

import com.anontokyo.perkflow.infrastructure.dao.IDrawOrderDao;
import com.anontokyo.perkflow.infrastructure.repository.OrderRepository;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.*;

/**
 * 隔离 MySQL 测试：验证生产 DrawOrder_Mapper.xml 与 OrderRepository 的发奖 CAS、批量更新及 Outbox 租约领取。
 */
public class FulfillmentEventStatusCasManualIT {
    private static DriverManagerDataSource source;
    private static JdbcTemplate jdbc;
    private static OrderRepository repository;

    @BeforeClass
    public static void database() throws Exception {
        String url = System.getProperty("perkflow.it.mysql");
        assertNotNull("请传入专用空 MySQL URL（末尾 /，不含数据库）", url);
        try (Connection connection = DriverManager.getConnection(url + "?useSSL=false&allowPublicKeyRetrieval=true", "root", "");
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE perkflow_mq_cas_it");
        }
        source = new DriverManagerDataSource(
                url + "perkflow_mq_cas_it?useSSL=false&allowPublicKeyRetrieval=true", "root", "");
        jdbc = new JdbcTemplate(source);
        jdbc.execute("CREATE TABLE draw_order (id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                + "u_id VARCHAR(32) COLLATE utf8mb4_bin, order_id BIGINT UNIQUE, take_id BIGINT, activity_id BIGINT,"
                + "fulfilled_at DATETIME(3), award_fulfillment_status INT, award_id VARCHAR(64) COLLATE utf8mb4_bin, award_type INT,"
                + "award_name VARCHAR(64), award_content VARCHAR(128),"
                + "fulfillment_event_status INT, stock_settlement_event_status INT,"
                + "fulfillment_retry_at DATETIME(3),"
                + "create_time DATETIME(3), update_time DATETIME) ENGINE=InnoDB");
        SqlSessionFactoryBean factory = new SqlSessionFactoryBean();
        factory.setDataSource(source);
        factory.setMapperLocations(new ClassPathResource("mybatis/mapper/DrawOrder_Mapper.xml"));
        org.apache.ibatis.session.Configuration configuration = new org.apache.ibatis.session.Configuration();
        configuration.setMapUnderscoreToCamelCase(true);
        factory.setConfiguration(configuration);
        IDrawOrderDao dao = new SqlSessionTemplate(factory.getObject()).getMapper(IDrawOrderDao.class);
        repository = new OrderRepository();
        ReflectionTestUtils.setField(repository, "drawOrderDao", dao);
        ReflectionTestUtils.setField(repository, "dataSource", source);
    }

    @AfterClass
    public static void cleanupDatabase() {
        if (jdbc != null) {
            jdbc.execute("DROP DATABASE perkflow_mq_cas_it");
        }
    }

    @Before
    public void order() {
        jdbc.update("DELETE FROM draw_order");
        jdbc.update("INSERT INTO draw_order (u_id,order_id,take_id,activity_id,award_id,award_type,award_fulfillment_status,"
                + "stock_settlement_event_status,fulfillment_event_status,fulfillment_retry_at,create_time,update_time) "
                + "VALUES ('mq-test',1,101,10001,'C',3,0,1,0,NOW(3),NOW(3),NOW())");
    }

    @Test
    public void concurrentRecoveryClaimsOnlyOneDueFulfillmentObligation() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Boolean>> claims = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                claims.add(() -> repository.claimFulfillmentOutbox(1L, 45));
            }
            int won = 0;
            for (Future<Boolean> result : pool.invokeAll(claims)) {
                if (result.get()) won++;
            }
            assertEquals(1, won);
            assertTrue(repository.scanFulfillmentOutbox(10).isEmpty());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void blockedOrderCannotBeFulfilledOrClaimed() {
        jdbc.update("UPDATE draw_order SET stock_settlement_event_status=4 WHERE order_id=1");
        assertTrue(repository.scanFulfillmentOutbox(10).isEmpty());
        assertFalse(repository.claimFulfillmentOutbox(1L, 45));
        assertThrows(IllegalStateException.class, () -> repository.markUserAwardGranted("mq-test", 1L, "C"));
        assertEquals(0, repository.markUserAwardGrantedBatch(Arrays.asList(1L)));
    }

    @Test
    public void fulfillmentCasAndBatchUpdateAreIdempotent() {
        assertTrue(repository.markUserAwardGranted("mq-test", 1L, "C"));
        assertFalse(repository.markUserAwardGranted("mq-test", 1L, "C"));
        assertEquals(Integer.valueOf(1), jdbc.queryForObject("SELECT fulfillment_event_status FROM draw_order WHERE order_id=1", Integer.class));
        assertNull(jdbc.queryForObject("SELECT fulfillment_retry_at FROM draw_order WHERE order_id=1", java.sql.Timestamp.class));

        jdbc.update("INSERT INTO draw_order (u_id,order_id,take_id,activity_id,award_id,award_type,award_fulfillment_status,"
                + "stock_settlement_event_status,fulfillment_event_status,fulfillment_retry_at,create_time,update_time) "
                + "VALUES ('mq-test',2,102,10001,'C',3,0,1,0,NOW(3),NOW(3),NOW())");
        assertEquals(1, repository.markUserAwardGrantedBatch(Arrays.asList(1L, 2L, 2L)));
        assertEquals(0, repository.markUserAwardGrantedBatch(Arrays.asList(1L, 2L)));
    }
}
