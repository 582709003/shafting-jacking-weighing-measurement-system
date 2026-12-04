package com.shafting.weighing.device.service;

import com.shafting.weighing.device.dto.PlcBatchDto;
import com.shafting.weighing.device.entity.MeasurementSample;
import com.shafting.weighing.device.mapper.MeasurementSampleMapper;
import com.shafting.weighing.task.entity.TestRun;
import org.springframework.stereotype.Component;

import java.math.RoundingMode;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

/** 从 PLC 按有效数量补读自动测试历史样本，校验批次后才入库和确认。 */
@Component
public class PlcBatchImporter {

    private static final int MAX_STAGE_SAMPLES = 101;
    private static final int PAGE_SIZE = 8;

    private final DeviceCommandGateway gateway;
    private final MeasurementSampleMapper sampleMapper;

    public PlcBatchImporter(DeviceCommandGateway gateway, MeasurementSampleMapper sampleMapper) {
        this.gateway = gateway;
        this.sampleMapper = sampleMapper;
    }

    /**
     * 补齐本次快照中尚未入库的连续样本；数据库写入成功后确认最高连续序号。
     * PLC 必须先写完数值和序号、最后增加有效数量，且已公布的前缀在平台确认前不可覆盖。
     *
     * @return PLC 已完成且两阶段样本均已补齐时为 true
     */
    public boolean importPublished(TestRun run, String taskNo, int channelValue,
                                   PlcBatchDto.Header header, boolean completed) {
        validateHeader(header, taskNo, channelValue);
        int upCount = header.upCount();
        int downCount = header.downCount();
        if (completed && (upCount < 2 || downCount < 2)) {
            throw new IllegalStateException("PLC 完成反馈缺少上升或下降有效记录");
        }
        Map<Long, MeasurementSample> saved = new HashMap<>();
        for (MeasurementSample sample : sampleMapper.selectByRunId(run.getId())) {
            long sequence = sample.getSequenceNo();
            String stage = sequence <= upCount ? "LIFTING" : "LOWERING";
            if (sequence < 1 || sequence > upCount + downCount || !stage.equals(sample.getStage())) {
                throw new IllegalStateException("PLC 已保存记录序号或阶段与当前有效数量不一致");
            }
            saved.put(sequence, sample);
        }
        importStage(run, taskNo, channelValue, header, "LIFTING", upCount, 0, saved);
        importStage(run, taskNo, channelValue, header, "LOWERING", downCount, upCount, saved);
        long published = (long) upCount + downCount;
        for (long sequence = 1; sequence <= published; sequence++) {
            if (!saved.containsKey(sequence)) {
                throw new IllegalStateException("PLC 已公布记录存在序号缺口：" + sequence);
            }
        }
        if (published > 0) {
            // 单条 INSERT 在轮询线程中已提交；确认失败时下轮以数据库唯一序号重试。
            gateway.ackBatch(taskNo, published);
        }
        if (!completed) {
            return false;
        }
        // 完成反馈后再次核对最终有效数量；读取期间新增的尾记录留待本轮补读。
        PlcBatchDto.Header finalHeader = gateway.readBatchHeader();
        validateStableHeader(header, finalHeader, taskNo, channelValue);
        return finalHeader.upCount() == upCount && finalHeader.downCount() == downCount;
    }

    private void importStage(TestRun run, String taskNo, int channelValue, PlcBatchDto.Header header,
                             String stage, int count, int sequenceOffset, Map<Long, MeasurementSample> saved) {
        for (int start = 0; start < count; start += PAGE_SIZE) {
            Map<Long, PlcBatchDto.Sample> page = new HashMap<>();
            for (int index = start; index < Math.min(start + PAGE_SIZE, count); index++) {
                long sequence = (long) sequenceOffset + index + 1;
                if (saved.containsKey(sequence)) {
                    continue;
                }
                PlcBatchDto.Sample sample = gateway.readBatchSample(stage, index);
                if (sample == null || sample.sequence() != sequence
                        || sample.displacementMm() == null || sample.forceKn() == null) {
                    throw new IllegalStateException("PLC 记录序号或测量值无效：" + sequence);
                }
                page.put(sequence, sample);
            }
            // 分段读取可能跨越 PLC 新批次；整页核验通过后才允许持久化。
            validateStableHeader(header, gateway.readBatchHeader(), taskNo, channelValue);
            for (int index = start; index < Math.min(start + PAGE_SIZE, count); index++) {
                long sequence = (long) sequenceOffset + index + 1;
                PlcBatchDto.Sample data = page.get(sequence);
                if (data == null) {
                    continue;
                }
                MeasurementSample sample = new MeasurementSample();
                sample.setRunId(run.getId());
                sample.setPointId(run.getPointId());
                sample.setStage(stage);
                sample.setSequenceNo(sequence);
                sample.setCapturedAt(Instant.now());
                sample.setDisplacementMm(data.displacementMm().setScale(2, RoundingMode.HALF_UP));
                sample.setForceKn(data.forceKn().setScale(1, RoundingMode.HALF_UP));
                sample.setRawPayloadJson("{\"source\":\"PLC_BUFFER\"}");
                sample.setValid(1);
                sampleMapper.insert(sample);
                saved.put(sequence, sample);
            }
        }
    }

    private void validateHeader(PlcBatchDto.Header header, String taskNo, int channelValue) {
        if (header == null || !taskNo.equals(header.taskNo()) || header.channelValue() != channelValue) {
            throw new IllegalStateException("PLC 采样批次任务编号或通道不匹配");
        }
        if (header.upCount() < 0 || header.upCount() > MAX_STAGE_SAMPLES
                || header.downCount() < 0 || header.downCount() > MAX_STAGE_SAMPLES
                || (header.downCount() > 0 && header.upCount() == 0)) {
            throw new IllegalStateException("PLC 批次有效数量越界或阶段顺序错误");
        }
    }

    private void validateStableHeader(PlcBatchDto.Header before, PlcBatchDto.Header after,
                                      String taskNo, int channelValue) {
        validateHeader(after, taskNo, channelValue);
        if (after.upCount() < before.upCount() || after.downCount() < before.downCount()
                || (before.downCount() > 0 && after.upCount() != before.upCount())) {
            throw new IllegalStateException("PLC 批次有效数量在分段读取期间回退或改写");
        }
    }
}
