package com.shafting.weighing.device.dto;

import java.math.BigDecimal;

/** PLC 自动测试历史样本缓冲区的批次和单点反馈。 */
public final class PlcBatchDto {

    private PlcBatchDto() { }

    /** 平台读取一批已公布样本前后的批次头。 */
    public record Header(
            /** PLC 回显的平台任务编号；空串表示尚无批次。 */ String taskNo,
            /** 本批次测量通道编号，1～6。 */ int channelValue,
            /** 上升数组已完整写入且有效的记录条数，0～101。 */ int upCount,
            /** 下降数组已完整写入且有效的记录条数，0～101。 */ int downCount) { }

    /** PLC 缓冲区中一条已公布的原始测量记录。 */
    public record Sample(
            /** 本批次从 1 连续递增的记录序号。 */ long sequence,
            /** 顶升位移，单位 mm，平台按 0.01 mm 入库。 */ BigDecimal displacementMm,
            /** 顶升力，单位 kN，平台按 0.1 kN 入库。 */ BigDecimal forceKn) { }
}
