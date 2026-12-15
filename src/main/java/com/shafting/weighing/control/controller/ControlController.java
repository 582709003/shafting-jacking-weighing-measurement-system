package com.shafting.weighing.control.controller;

import com.shafting.weighing.control.dto.ControlDto;
import com.shafting.weighing.control.service.ControlCommandService;

import com.shafting.weighing.device.config.PlcProperties;
import com.shafting.weighing.device.service.S7PlcClient;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 工作页动作控制接口，对应互斥的手动模式区和自动模式区。 */
@RestController
@RequestMapping("/api/control")
public class ControlController {

    private final ControlCommandService commandService;

    public ControlController(ControlCommandService commandService) {
        this.commandService = commandService;
    }

    /**
     * 工作页加载或命令完成后读取后端权威控制状态。
     *
     * @return 报警锁定、PLC 全局状态、操作许可及六个通道的模式、动作、启动、暂停、清零和运行关联，所有登录角色可读
     */
    @GetMapping("/state")
    public ControlDto.ControlStateResponse state() {
        return commandService.state();
    }

    /**
     * 处理工作页选轴、模式、清零、启动、手动上升/下降/快顶/快泄、暂停继续、停止和自动测试命令。
     *
     * <p>ADMIN、ENGINEER、OPERATOR 可调用，VIEWER 返回 403。参数或前置条件不满足返回
     * 400/409；响应始终是命令执行后的完整权威状态。</p>
     *
     * @param request 命令号、命令类型、当前测量点和参数方案，手动上升与快顶均采用保存的自动目标位移
     * @param authentication 当前登录用户，用于任务创建和操作审计
     * @return 命令完成后的控制状态
     */
    @PostMapping("/commands")
    @PreAuthorize("hasAnyRole('ADMIN', 'ENGINEER', 'OPERATOR')")
    public ControlDto.ControlStateResponse command(@Valid @RequestBody ControlDto.CommandRequest request,
                                                    Authentication authentication) {
        return commandService.execute(request, authentication.getName());
    }



    @GetMapping("/test")
    public String test(String command) {
        PlcProperties properties = new PlcProperties();
        properties.setMode(PlcProperties.Mode.PLC);
        properties.setHost(System.getProperty("plc.host", "192.168.0.1"));
        properties.setRack(Integer.getInteger("plc.rack", 0));
        properties.setSlot(Integer.getInteger("plc.slot", 1));
        properties.setPulseMs(200);

        S7PlcClient client = new S7PlcClient(properties);
        try {
            client.pulse("%" + command + ":BOOL");
            return "success";
        } finally {
            client.close();
        }
    }
}
