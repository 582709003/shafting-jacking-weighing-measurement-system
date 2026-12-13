package com.shafting.weighing.alarm.service;

import com.shafting.weighing.control.dto.ControlDto;
import com.shafting.weighing.control.service.ControlStateService;
import com.shafting.weighing.device.config.PlcProperties;
import com.shafting.weighing.device.service.PlcAlarmCatalog;
import com.shafting.weighing.device.service.S7PlcClient;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/** 向 PLC 请求单条 DB12 报警的定向复位，并以该报警位清零作为成功依据。 */
@Service
public class AlarmResetService {

    private final PlcProperties properties;
    private final S7PlcClient plcClient;
    private final ControlStateService stateService;

    public AlarmResetService(PlcProperties properties, S7PlcClient plcClient, ControlStateService stateService) {
        this.properties = properties;
        this.plcClient = plcClient;
        this.stateService = stateService;
    }

    /**
     * 目标编号由 DB12 字节和位地址确定，范围 1 到 15；现场 PLC 须实现相同映射。
     * 点位未回填时拒绝真实动作，绝不改用通用复位。
     */
    public void reset(String alarmCode) {
        PlcAlarmCatalog.AlarmTag tag = PlcAlarmCatalog.tags().stream()
                .filter(candidate -> candidate.code().equals(alarmCode))
                .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "该 PLC 报警尚无定向复位映射"));
        String target = properties.getAlarmResetTarget();
        String pulse = properties.getAlarmResetPulse();
        if (target == null || target.isBlank() || pulse == null || pulse.isBlank()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "PLC 定向复位点位尚未配置");
        }
        if (properties.isPlcMode()) {
            stateService.requirePlcPermission(ControlDto.PlcPermission.RESET);
        }
        int targetId = tag.resetTarget();
        plcClient.writeValues(Map.of(target, targetId));
        if (plcClient.readInt(target) != targetId) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "PLC 定向复位目标回读不一致");
        }
        plcClient.pulse(pulse);
        plcClient.awaitInt(tag.address(), 0, properties.getFeedbackTimeoutMs());
    }
}
