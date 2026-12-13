package com.shafting.weighing.record.mapper;

import com.shafting.weighing.record.dto.RecordRow;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
/** 记录页面任务摘要的关联查询接口。 */
public interface RecordMapper {
    /** 导出已完成或已停止的自动测试任务，按最新任务优先。 */
    @Select("""
            SELECT t.id AS task_id, r.id AS run_id, t.task_no, t.task_name,
                   p.point_code, p.point_name, r.state, mr.measured_force_kn,
                   t.started_at, t.completed_at
            FROM test_task t
            JOIN test_run r ON r.task_id=t.id AND r.deleted=0
            JOIN measurement_point p ON p.id=r.point_id
            LEFT JOIN measurement_result mr ON mr.run_id=r.id AND mr.deleted=0
            WHERE t.deleted=0 AND r.mode='AUTOMATIC' AND r.state IN ('COMPLETED', 'STOPPED')
            ORDER BY t.id DESC
            """)
    List<RecordRow> selectRecords();

    /**
     * 分页查询已完成或已停止的自动测试任务；关键字匹配任务编号、任务名称或测量点名称，最新任务优先。
     *
     * @param keyword 搜索关键字，空字符串表示不筛选
     * @param offset 从零开始的数据库偏移量
     * @param pageSize 本页最多返回的记录数
     * @return 当前页任务摘要
     */
    @Select("""
            SELECT t.id AS task_id, r.id AS run_id, t.task_no, t.task_name,
                   p.point_code, p.point_name, r.state, mr.measured_force_kn,
                   t.started_at, t.completed_at
            FROM test_task t
            JOIN test_run r ON r.task_id = t.id AND r.deleted = 0
            JOIN measurement_point p ON p.id = r.point_id
            LEFT JOIN measurement_result mr ON mr.run_id = r.id AND mr.deleted = 0
            WHERE t.deleted = 0
              AND r.mode = 'AUTOMATIC'
              AND r.state IN ('COMPLETED', 'STOPPED')
              AND (#{keyword} = ''
                   OR LOWER(t.task_no) LIKE CONCAT('%', LOWER(#{keyword}), '%')
                   OR LOWER(t.task_name) LIKE CONCAT('%', LOWER(#{keyword}), '%')
                   OR LOWER(p.point_name) LIKE CONCAT('%', LOWER(#{keyword}), '%'))
            ORDER BY t.id DESC
            LIMIT #{pageSize} OFFSET #{offset}
            """)
    List<RecordRow> selectRecordPage(@Param("keyword") String keyword,
                                     @Param("offset") long offset,
                                     @Param("pageSize") int pageSize);

    /** 统计已完成或已停止的自动测试任务数，供记录页分页使用。 */
    @Select("""
            SELECT COUNT(*)
            FROM test_task t
            JOIN test_run r ON r.task_id = t.id AND r.deleted = 0
            JOIN measurement_point p ON p.id = r.point_id
            WHERE t.deleted = 0
              AND r.mode = 'AUTOMATIC'
              AND r.state IN ('COMPLETED', 'STOPPED')
              AND (#{keyword} = ''
                   OR LOWER(t.task_no) LIKE CONCAT('%', LOWER(#{keyword}), '%')
                   OR LOWER(t.task_name) LIKE CONCAT('%', LOWER(#{keyword}), '%')
                   OR LOWER(p.point_name) LIKE CONCAT('%', LOWER(#{keyword}), '%'))
            """)
    long countRecords(@Param("keyword") String keyword);

    /**
     * 按通道读取已完成的自动测试，供曲线和测量数值页的任务下拉框共用。
     * 不以有效采样数或计算结果限制候选，最近完成的任务排在前面。
     */
    @Select("""
            SELECT t.id AS task_id, r.id AS run_id, t.task_no, t.task_name,
                   p.point_code, p.point_name, r.state, mr.measured_force_kn,
                   t.started_at, t.completed_at
            FROM test_task t
            JOIN test_run r ON r.task_id = t.id AND r.deleted = 0
            JOIN measurement_point p ON p.id = r.point_id AND p.deleted = 0
            LEFT JOIN measurement_result mr ON mr.run_id = r.id AND mr.deleted = 0
            WHERE t.deleted = 0
              AND p.point_code = #{pointCode}
              AND r.mode = 'AUTOMATIC'
              AND r.state = 'COMPLETED'
            ORDER BY COALESCE(r.ended_at, t.completed_at) DESC, r.id DESC
            """)
    List<RecordRow> selectCompletedByPointCode(@Param("pointCode") String pointCode);
}
