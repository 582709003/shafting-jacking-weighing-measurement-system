package com.shafting.weighing.measurement.mapper;

import org.apache.ibatis.annotations.Insert;

import org.apache.ibatis.annotations.Mapper;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Mapper
/** 参数修改、控制命令和人工曲线修订共用的操作审计接口。 */
public interface OperationLogMapper {

    /** 独立提交一次人工操作的初始记录；eventKey 用于停止补偿幂等回灌。 */
    @Insert("""
            INSERT INTO sys_operation_log
                (event_key, user_id, module, operation, business_id, device_source, point_code, result, detail_json)
            VALUES (#{eventKey}, #{userId}, #{module}, #{operation}, #{businessId},
                    #{source}, #{pointCode}, #{result}, #{detailJson})
            """)
    int insertAudit(@Param("eventKey") String eventKey, @Param("userId") Long userId,
                    @Param("module") String module, @Param("operation") String operation,
                    @Param("businessId") Long businessId, @Param("source") String source,
                    @Param("pointCode") String pointCode, @Param("result") String result,
                    @Param("detailJson") String detailJson);

    /** 根据唯一事件号更新最终状态，不覆盖其他业务操作。 */
    @Update("UPDATE sys_operation_log SET result=#{result}, detail_json=#{detailJson} WHERE event_key=#{eventKey}")
    int finishAudit(@Param("eventKey") String eventKey, @Param("result") String result,
                    @Param("detailJson") String detailJson);

    /** 停止补偿回灌使用；重复事件号不产生第二行。 */
    @Insert("""
            INSERT INTO sys_operation_log
                (event_key, user_id, module, operation, business_id, device_source, point_code, result, detail_json)
            VALUES (#{eventKey}, #{userId}, #{module}, #{operation}, #{businessId},
                    #{source}, #{pointCode}, #{result}, #{detailJson})
            ON DUPLICATE KEY UPDATE result=VALUES(result), detail_json=VALUES(detail_json)
            """)
    int upsertAudit(@Param("eventKey") String eventKey, @Param("userId") Long userId,
                    @Param("module") String module, @Param("operation") String operation,
                    @Param("businessId") Long businessId, @Param("source") String source,
                    @Param("pointCode") String pointCode, @Param("result") String result,
                    @Param("detailJson") String detailJson);

    /** 按筛选条件统计操作日志总数；用户名来自账号表，历史空用户仍可查看。 */
    @Select("""
            <script>SELECT COUNT(*) FROM sys_operation_log l LEFT JOIN sys_user u ON u.id=l.user_id
            WHERE (#{module}='' OR l.module=#{module}) AND (#{result}='' OR l.result=#{result})
              AND (#{source}='' OR l.device_source=#{source})
              AND (#{operator}='' OR LOWER(u.username) LIKE CONCAT('%',LOWER(#{operator}),'%'))
            <if test="start != null">AND l.operated_at &gt;= #{start}</if>
            <if test="end != null">AND l.operated_at &lt;= #{end}</if>
            </script>
            """)
    long countAudit(@Param("module") String module, @Param("result") String result,
                    @Param("source") String source, @Param("operator") String operator,
                    @Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    /** 按时间及主键倒序分页，避免同一毫秒内排序不稳定。 */
    @Select("""
            <script>SELECT l.id, l.event_key AS eventKey, u.username AS operator, l.module, l.operation,
                   l.business_id AS businessId, l.device_source AS deviceSource, l.point_code AS pointCode,
                   l.result, l.detail_json AS detailJson, l.operated_at AS operatedAt
            FROM sys_operation_log l LEFT JOIN sys_user u ON u.id=l.user_id
            WHERE (#{module}='' OR l.module=#{module}) AND (#{result}='' OR l.result=#{result})
              AND (#{source}='' OR l.device_source=#{source})
              AND (#{operator}='' OR LOWER(u.username) LIKE CONCAT('%',LOWER(#{operator}),'%'))
            <if test="start != null">AND l.operated_at &gt;= #{start}</if>
            <if test="end != null">AND l.operated_at &lt;= #{end}</if>
            ORDER BY l.operated_at DESC, l.id DESC LIMIT #{size} OFFSET #{offset}</script>
            """)
    List<Map<String, Object>> pageAudit(@Param("module") String module, @Param("result") String result,
                    @Param("source") String source, @Param("operator") String operator,
                    @Param("start") LocalDateTime start, @Param("end") LocalDateTime end,
                    @Param("size") int size, @Param("offset") long offset);

    /** 读取单条完整操作及步骤；不允许通过接口修改或删除。 */
    @Select("""
            SELECT l.id, l.event_key AS eventKey, u.username AS operator, l.module, l.operation,
                   l.business_id AS businessId, l.device_source AS deviceSource, l.point_code AS pointCode,
                   l.result, l.detail_json AS detailJson, l.operated_at AS operatedAt
            FROM sys_operation_log l LEFT JOIN sys_user u ON u.id=l.user_id WHERE l.id=#{id}
            """)
    Map<String, Object> selectAudit(@Param("id") Long id);

    /** 保存一次六点参数方案更新及完整请求快照。 */
    @Insert("""
            INSERT INTO sys_operation_log
                (user_id, module, operation, business_id, result, detail_json)
            VALUES
                (#{userId}, 'CONFIG', 'UPDATE_CONFIG', #{businessId}, 'SUCCESS', #{detailJson})
            """)
    int insertConfigUpdate(@Param("userId") Long userId,
                           @Param("businessId") Long businessId,
                           @Param("detailJson") String detailJson);

    /** 保存通用业务操作审计。 */
    @Insert("""
            INSERT INTO sys_operation_log
                (user_id, module, operation, business_id, result, detail_json)
            VALUES
                (#{userId}, #{module}, #{operation}, #{businessId}, 'SUCCESS', #{detailJson})
            """)
    int insertOperation(@Param("userId") Long userId,
                        @Param("module") String module,
                        @Param("operation") String operation,
                        @Param("businessId") Long businessId,
                        @Param("detailJson") String detailJson);
}
