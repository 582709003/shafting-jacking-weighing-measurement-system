package com.shafting.weighing.record.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.shafting.weighing.curve.entity.MeasurementResult;
import com.shafting.weighing.curve.mapper.MeasurementResultMapper;
import com.shafting.weighing.device.mapper.MeasurementSampleMapper;
import com.shafting.weighing.measurement.mapper.OperationLogMapper;
import com.shafting.weighing.security.mapper.SysUserMapper;
import com.shafting.weighing.task.entity.MeasurementTask;
import com.shafting.weighing.task.entity.TestRun;
import com.shafting.weighing.task.mapper.MeasurementTaskMapper;
import com.shafting.weighing.task.mapper.TestRunMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

/** 测量记录页的任务删除业务，保留原始历史用于审计。 */
@Service
public class RecordService {

    private final MeasurementTaskMapper taskMapper;
    private final TestRunMapper runMapper;
    private final MeasurementResultMapper resultMapper;
    private final MeasurementSampleMapper sampleMapper;
    private final OperationLogMapper operationLogMapper;
    private final SysUserMapper userMapper;

    public RecordService(MeasurementTaskMapper taskMapper, TestRunMapper runMapper,
                         MeasurementResultMapper resultMapper, MeasurementSampleMapper sampleMapper,
                         OperationLogMapper operationLogMapper, SysUserMapper userMapper) {
        this.taskMapper = taskMapper;
        this.runMapper = runMapper;
        this.resultMapper = resultMapper;
        this.sampleMapper = sampleMapper;
        this.operationLogMapper = operationLogMapper;
        this.userMapper = userMapper;
    }

    /**
     * 管理员删除记录页的指定自动测试任务；已完成和已停止的任务均可删除。
     * 运行、结果和任务逻辑删除，采样标记失效，曲线修订及操作历史保留。
     *
     * @param taskId 记录页所选任务主键
     * @param username 当前管理员账号，用于记录删除操作
     */
    @Transactional
    public void deleteRecord(Long taskId, String username) {
        MeasurementTask task = taskMapper.selectById(taskId);
        if (task == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "测量任务不存在");
        }
        List<TestRun> runs = runMapper.selectList(Wrappers.<TestRun>lambdaQuery()
                .eq(TestRun::getTaskId, taskId));
        if (runs.isEmpty() || runs.stream().anyMatch(run -> !"AUTOMATIC".equals(run.getMode())
                || !("COMPLETED".equals(run.getState()) || "STOPPED".equals(run.getState())))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仅可删除已完成或已停止的自动测试任务");
        }
        for (TestRun run : runs) {
            sampleMapper.invalidateByRunId(run.getId());
            MeasurementResult result = resultMapper.selectByRunId(run.getId());
            if (result != null) {
                resultMapper.deleteById(result.getId());
            }
            runMapper.deleteById(run.getId());
        }
        if (taskMapper.deleteById(taskId) != 1) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "测量任务已删除");
        }
        operationLogMapper.insertOperation(userMapper.selectIdByUsername(username), "TASK", "DELETE",
                taskId, "{\"runCount\":" + runs.size() + "}");
    }
}
