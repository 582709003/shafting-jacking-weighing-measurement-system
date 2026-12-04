package com.shafting.weighing.task.mapper;

import com.shafting.weighing.task.entity.TestRun;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
/** 测量运行数据访问接口。 */
public interface TestRunMapper extends BaseMapper<TestRun> {

    /** 当前单运行模型下，读取任务的第一条有效运行。 */
    @Select("SELECT * FROM test_run WHERE task_id = #{taskId} AND deleted = 0 ORDER BY id LIMIT 1")
    TestRun selectFirstByTaskId(@Param("taskId") Long taskId);

    /** 统计运行中或暂停中的任务，用于全局单通道互斥。 */
    @Select("SELECT COUNT(*) FROM test_run WHERE deleted = 0 AND state IN ('RUNNING', 'PAUSED')")
    int countActiveRuns();

    /** 按 PLC 回显任务编号找未完成自动运行；通信报警已停机的任务只补数据、不恢复控制。 */
    @Select("""
            SELECT r.* FROM test_run r
            JOIN test_task t ON t.id = r.task_id AND t.deleted = 0
            WHERE t.task_no = #{taskNo} AND r.deleted = 0 AND r.mode = 'AUTOMATIC'
              AND (r.state IN ('RUNNING', 'PAUSED')
                   OR (r.state = 'STOPPED' AND r.fault_code IN ('PLC_COMMUNICATION', 'PLC_DATA_PROCESSING')))
            ORDER BY r.id DESC LIMIT 1
            """)
    TestRun selectRecoverableByTaskNo(@Param("taskNo") String taskNo);

    /** 按测量点读取最新一条尚未删除计算结果的运行，供显示数值页切换通道。 */
    @Select("""
            SELECT r.*
            FROM test_run r
            JOIN measurement_result mr ON mr.run_id = r.id AND mr.deleted = 0
            JOIN measurement_point p ON p.id = r.point_id AND p.deleted = 0
            WHERE r.deleted = 0 AND p.point_code = #{pointCode}
            ORDER BY r.id DESC
            LIMIT 1
            """)
    TestRun selectLatestResultRunByPointCode(@Param("pointCode") String pointCode);
}
