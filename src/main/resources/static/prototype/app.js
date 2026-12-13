const channels = ["尾轴", "中轴1", "中轴2", "飞轮", "1#", "2#"];
const pointCodes = ["TAIL_SHAFT", "INTERMEDIATE_1", "INTERMEDIATE_2", "FLYWHEEL", "MAIN_ENGINE_1", "MAIN_ENGINE_2"];
const shaftChannels = ["尾轴", "中轴1", "中轴2", "飞轮"];
const schematicPoints = [
    { pointCode: "TAIL_SHAFT", label: "尾轴", position: "13%" },
    { pointCode: "INTERMEDIATE_2", label: "中轴2", position: "30%" },
    { pointCode: "INTERMEDIATE_1", label: "中轴1", position: "44%" },
    { pointCode: "FLYWHEEL", label: "飞轮", position: "60%" },
    { pointCode: "MAIN_ENGINE_1", label: "1#", position: "74%" },
    { pointCode: "MAIN_ENGINE_2", label: "2#", position: "87%" }
];
const plcRunStateLabels = {
    0: "初始化", 10: "待机", 20: "启动中", 25: "已启动", 30: "运行中", 40: "暂停中",
    50: "已暂停", 60: "停止中", 70: "已停止", 80: "已完成", 90: "故障", 100: "急停"
};
const channelTaskLabels = { ASCENDING: "手动上升", DESCENDING: "手动下降",
    MANUAL_QUICK_RELEASE: "手动快泄", AUTO_TEST: "自动测试" };
const parameterRows = [
    ["标准值", "kN", "standardForce", "0.01"],
    ["总值", "kN", "totalValue", "0.01"],
    ["顶升系数", "", "jackingCoefficient", "0.0001"],
    ["自动目标位移", "mm", "maxDisplacement", "0.01"],
    ["顶升速度", "r/min", "motorRpm", "1"],
    ["压力间隔", "MPa", "pressureIntervalMpa", "1"],
    ["时间间隔", "s", "holdSeconds", "1"]
];
let samples = [];
let curveMaximumDisplacement = 0;

const q = (selector, root = document) => root.querySelector(selector);
const qa = (selector, root = document) => [...root.querySelectorAll(selector)];
const rawFetch = window.fetch.bind(window);

async function apiFetch(...args) {
    const response = await rawFetch(...args);
    if (response.status === 401) {
        location.replace("/login?expired");
        throw new Error("登录已过期");
    }
    return response;
}

let sessionContext;
let currentConfigVersion = 1;
let activePointCode = pointCodes[0];
let initialWorkChannelSelected = false;
let activeSettingsPointCode = pointCodes[0];
let currentRun;
let currentCurveRun;
let currentValueResult;
let activeResultPointCode = pointCodes[0];
let realtimeEvents;
let realtimePollTimer;
let lastRealtimeEventAt = 0;
let realtimePolling = false;
let recordRows = [];
const RECORD_PAGE_SIZE = 10;
let recordPage = 1;
let recordTotalPages = 1;
let recordSearchTimer;
const ALARM_PAGE_SIZE = 10;
let alarmPage = 1;
let alarmTotalPages = 1;
let operationLogPage = 1;
let operationLogTotalPages = 1;
let alarmGroup = "ACTIVE";
let alarmEvents;
let alarmAudioContext;
const notifiedAlarmIds = new Set();
let managedUsers = [];
let availableUserRoles = [];
let controlState;
let configByPoint = new Map();
let controlErrorMessage = "";
let controlErrorUntil = 0;
let controlCommandPending = 0;
let controlRequestVersion = 0;
let appliedControlVersion = 0;
let controlStateReceivedAt = 0;
let settingsSaving = false;
const curveTasksBySelect = new Map();
const curvePages = {
    shaftCurveTabs: {
        selectId: "shaftCurveTaskSelect", metaId: "shaftCurveTaskMeta", chartId: "shaftCurveChart",
        tableTitleId: "curveTableTitle", bodySelector: "#curveDataBody", exportButtonId: "exportCurveCsvButton"
    },
    mainCurveTabs: {
        selectId: "mainCurveTaskSelect", metaId: "mainCurveTaskMeta", chartId: "mainCurveChart",
        tableTitleId: "mainCurveTableTitle", bodySelector: ".shared-data-body"
    }
};

function escapeHtml(value) {
    return String(value ?? "").replace(/[&<>"']/g, character => ({
        "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;"
    })[character]);
}

function renderSettingsTabs() {
    const tabs = q("#settingsChannelTabs");
    channels.forEach((channel, index) => {
        const button = document.createElement("button");
        button.type = "button";
        button.className = pointCodes[index] === activeSettingsPointCode ? "active" : "";
        button.textContent = channel;
        button.addEventListener("click", () => {
            activeSettingsPointCode = pointCodes[index];
            qa("button", tabs).forEach((item, itemIndex) => item.classList.toggle("active", itemIndex === index));
            renderSettingsForm();
            showSettingsNotice("info", `正在编辑${channel}参数，保存只影响当前通道。`);
        });
        tabs.append(button);
    });
}

function showSettingsNotice(type, message) {
    const notice = q("#settingsNotice");
    notice.className = `notice notice-${type}`;
    notice.textContent = message;
}

function renderSettingsForm() {
    const form = q("#settingsForm");
    const channelIndex = pointCodes.indexOf(activeSettingsPointCode);
    const point = configByPoint.get(activeSettingsPointCode) || {};
    const defaults = { standardForce: 0, totalValue: 0, jackingCoefficient: 1,
        maxDisplacement: 0, motorRpm: 0, pressureIntervalMpa: 1, holdSeconds: 0 };
    form.innerHTML = `<div class="settings-form-head"><div><p>当前通道</p><h2>${channels[channelIndex]}</h2></div><span>单通道新增或更新</span></div>
        <div class="settings-field-grid">${parameterRows.map(([name, unit, field, step]) => `
            <label class="settings-field"><span>${name}</span><div><input type="number" min="${field === "pressureIntervalMpa" ? 1 : step}" step="${step}" data-field="${field}" aria-label="${channels[channelIndex]}${name}" value="${point[field] ?? defaults[field]}" required><small>${unit}</small></div></label>`).join("")}</div>`;
    const canEdit = sessionContext?.roles.some(role => role === "ADMIN" || role === "ENGINEER");
    qa("input", form).forEach(input => input.disabled = !canEdit);
}

async function loadSession() {
    const response = await apiFetch("/api/session");
    if (!response.ok) throw new Error("读取登录信息失败");
    sessionContext = await response.json();
    const role = sessionContext.roles.includes("ADMIN") ? "ADMIN" : sessionContext.roles[0];
    document.body.dataset.role = role || "VIEWER";
    q("#logoutButton").textContent = `${sessionContext.username} · 退出`;
    q("#adjustmentCoefficientCard").hidden = !sessionContext.roles.includes("ADMIN");
    q("#userManagementNavButton").hidden = !sessionContext.roles.includes("ADMIN");
    q("#operationLogNavButton").hidden = !sessionContext.roles.some(role => role === "ADMIN" || role === "ENGINEER");
}

async function loadSettingsConfig() {
    const response = await apiFetch("/api/configs/1");
    if (!response.ok) throw new Error("读取参数失败");
    const config = await response.json();
    currentConfigVersion = config.configVersion;
    configByPoint = new Map(config.points.map(point => [point.pointCode, point]));
    renderSettingsForm();
    const canEdit = sessionContext.roles.some(role => role === "ADMIN" || role === "ENGINEER");
    q("#saveSettingsButton").disabled = !canEdit;
    showSettingsNotice("info", canEdit
            ? `已加载“${config.configName}”第 ${config.configVersion} 版，保存后自动记录审计日志。`
            : `当前账号只读，正在查看“${config.configName}”第 ${config.configVersion} 版。`);
    renderChannelLimits();
}

async function saveSettingsConfig() {
    if (settingsSaving) return;
    const channel = channels[pointCodes.indexOf(activeSettingsPointCode)];
    const saveButton = q("#saveSettingsButton");
    const point = { pointCode: activeSettingsPointCode };
    for (const [name, , field] of parameterRows) {
        const input = q(`#settingsForm [data-field="${field}"]`);
        if (input.value.trim() === "") {
            input.focus();
            showSettingsNotice("error", `${channel}${name}不能为空。`);
            return;
        }
        const value = Number(input.value);
        if (!Number.isFinite(value) || value <= 0) {
            input.focus();
            showSettingsNotice("error", `${channel}${name}必须大于 0。`);
            return;
        }
        if (field === "pressureIntervalMpa" && (!Number.isInteger(value) || value > 32767)) {
            input.focus();
            showSettingsNotice("error", `${channel}压力间隔必须是 1～32767 MPa 的整数。`);
            return;
        }
        point[field] = value;
    }
    settingsSaving = true;
    saveButton.disabled = true;
    showSettingsNotice("info", `正在保存${channel}参数……`);
    try {
        const response = await apiFetch(`/api/configs/1/points/${activeSettingsPointCode}`, {
            method: "PUT",
            headers: {
                "Content-Type": "application/json",
                [sessionContext.csrfHeaderName]: sessionContext.csrfToken
            },
            body: JSON.stringify(point)
        });
        if (!response.ok) throw new Error(await responseError(response, "参数保存失败，请稍后重试。"));
        const config = await response.json();
        currentConfigVersion = config.configVersion;
        configByPoint = new Map(config.points.map(item => [item.pointCode, item]));
        renderSettingsForm();
        renderControlState();
        showSettingsNotice("success",
                `${channel}参数保存成功，当前方案版本为第 ${currentConfigVersion} 版。`);
    } catch (error) {
        const message = error instanceof TypeError
                ? "参数保存失败，请检查网络连接后重试。"
                : (error.message || "参数保存失败，请稍后重试。");
        showSettingsNotice("error", message);
    } finally {
        settingsSaving = false;
        saveButton.disabled = !sessionContext.roles.some(role => role === "ADMIN" || role === "ENGINEER");
    }
}

async function sendControlCommand(commandType, options = {}) {
    const stop = ["MANUAL_STOP", "AUTO_STOP"].includes(commandType);
    if (controlCommandPending && !stop) return controlState;
    const version = ++controlRequestVersion;
    controlCommandPending++;
    renderControlState();
    const commandNo = crypto.randomUUID ? crypto.randomUUID() : `${Date.now()}-${Math.random()}`;
    try {
        const response = await apiFetch("/api/control/commands", {
            method: "POST",
            headers: {
                "Content-Type": "application/json",
                [sessionContext.csrfHeaderName]: sessionContext.csrfToken
            },
            body: JSON.stringify({
                commandNo,
                commandType,
                pointCode: options.global ? null : (options.pointCode || activePointCode),
                targetDisplacementMm: options.targetDisplacementMm ?? null,
                configId: 1
            })
        });
        if (!response.ok) {
            const error = await response.json().catch(() => ({}));
            throw new Error(error.detail || error.message || `控制命令执行失败（${response.status}）`);
        }
        const nextState = await response.json();
        if (version >= appliedControlVersion) {
            appliedControlVersion = version;
            controlState = nextState;
            controlStateReceivedAt = Date.now();
            syncCurrentRun();
        }
        return controlState;
    } finally {
        controlCommandPending--;
        renderControlState();
    }
}

async function loadControlState() {
    const commandVersionAtStart = controlRequestVersion;
    try {
        const response = await apiFetch("/api/control/state");
        if (!response.ok) throw new Error("读取控制状态失败");
        const nextState = await response.json();
        if (commandVersionAtStart !== controlRequestVersion || controlCommandPending) return;
        controlState = nextState;
        controlStateReceivedAt = Date.now();
        if (!initialWorkChannelSelected) {
            initialWorkChannelSelected = true;
            const workingPointCode = initialWorkingPointCode(controlState);
            if (workingPointCode !== activePointCode) {
                showWorkChannel(pointCodes.indexOf(workingPointCode));
            }
        }
        syncCurrentRun();
        renderControlState();
    } catch (error) {
        controlStateReceivedAt = 0;
        renderControlState();
        throw error;
    }
}

function initialWorkingPointCode(state) {
    return state.channels.find(channel => channel.action !== "IDLE"
            && pointCodes.includes(channel.pointCode))?.pointCode || pointCodes[0];
}

function selectedChannelState() {
    return controlState?.channels.find(channel => channel.pointCode === activePointCode);
}

function syncCurrentRun() {
    const selected = selectedChannelState();
    const manualAction = ["ASCENDING", "DESCENDING", "MANUAL_QUICK_RELEASE"].includes(selected?.action);
    const globalQuickRelease = controlState?.globalAction === "AUTO_QUICK_RELEASE";
    const subscriptionKey = selected?.runId ? `run:${selected.runId}`
            : (manualAction || globalQuickRelease) ? `point:${selected.pointCode}` : undefined;
    // 待机不属于运行态，否则通道点击会被误判为动作中并禁止切换。
    if (!subscriptionKey) {
        closeRealtimeSubscription();
        currentRun = undefined;
        return;
    }
    const state = selected.paused || (globalQuickRelease && controlState.globalPaused) ? "PAUSED" : "RUNNING";
    if (currentRun?.subscriptionKey !== subscriptionKey) {
        currentRun = { runId: selected.runId, pointCode: selected.pointCode,
            subscriptionKey, state, processStage: "WAITING" };
        subscribeRealtime(selected.runId
                ? `/api/runs/${selected.runId}/events`
                : `/api/points/${selected.pointCode}/events`);
    } else {
        currentRun.state = state;
    }
}

function subscribeRealtime(url) {
    closeRealtimeSubscription();
    lastRealtimeEventAt = 0;
    realtimeEvents = new EventSource(url);
    realtimeEvents.addEventListener("measurement", event => {
        lastRealtimeEventAt = Date.now();
        renderRealtime(JSON.parse(event.data));
    });
    if (currentRun?.subscriptionKey) {
        const subscriptionKey = currentRun.subscriptionKey;
        realtimePollTimer = setInterval(() => {
            if (!realtimePolling && currentRun?.subscriptionKey === subscriptionKey
                    && Date.now() - lastRealtimeEventAt > 1500) {
                realtimePolling = true;
                pollRealtimeSnapshot(subscriptionKey).catch(() => {}).finally(() => { realtimePolling = false; });
            }
        }, 1000);
    }
    realtimeEvents.onerror = () => {
        q("#runStateLabel").textContent = "实时连接中断，正在自动重连";
        q("#runStateLabel").classList.remove("live");
    };
}

function closeRealtimeSubscription() {
    realtimeEvents?.close();
    realtimeEvents = undefined;
    clearInterval(realtimePollTimer);
    realtimePollTimer = undefined;
}

async function pollRealtimeSnapshot(subscriptionKey) {
    const [kind, id] = subscriptionKey.split(":");
    const url = kind === "run" ? `/api/runs/${id}/realtime` : `/api/points/${id}/realtime`;
    const response = await apiFetch(url, { cache: "no-store" });
    if (!response.ok || response.status === 204) return;
    const snapshot = await response.json();
    if (currentRun?.subscriptionKey === subscriptionKey) renderRealtime(snapshot);
}

function renderRealtime(snapshot) {
    q('[data-reading="displacement"]').textContent = Number(snapshot.displacementMm).toFixed(2);
    q('[data-reading="rpm"]').textContent = String(snapshot.motorRpm);
    q('[data-reading="force"]').textContent = Number(snapshot.forceKn).toFixed(1);
    q("#simulatorStatus").innerHTML = "<i></i>实时数据推送中";
    q("#runStateLabel").textContent = `${stateName(snapshot.state)} · ${new Date(snapshot.capturedAt).toLocaleTimeString("zh-CN", { hour12: false })}`;
    q("#runStateLabel").classList.add("live");
    if (currentRun) {
        currentRun.state = snapshot.state;
        currentRun.processStage = snapshot.processStage;
    }
    renderShaftVisual();
    renderProcessStage(snapshot.processStage);
    if (snapshot.state === "COMPLETED") {
        currentRun = { ...currentRun, state: "COMPLETED", processStage: snapshot.processStage };
        closeRealtimeSubscription();
        loadControlState().catch(() => {});
        finalizeCompletedRun().catch(error => q("#runStateLabel").textContent = error.message);
    }
}

function renderProcessStage(processStage) {
    const stages = ["PRECHECK", "LIFTING", "HOLDING", "LOWERING"];
    const index = processStage === "COMPLETED" ? stages.length : Math.max(0, stages.indexOf(processStage));
    qa(".sequence [data-stage]").forEach((item, itemIndex) => {
        item.classList.toggle("current", itemIndex === Math.min(index, stages.length - 1));
    });
    q("#processStageCounter").textContent = `${index} / ${stages.length}`;
}

function stateName(state) {
    return { IDLE: "待启动", RUNNING: "运行中", PAUSED: "已暂停", STOPPED: "已停止", COMPLETED: "已完成" }[state] || state;
}

function isChannelLifting(channel, run) {
    if (!channel || channel.paused) return false;
    if (channel.action === "ASCENDING") return true;
    return channel.action === "AUTO_TEST" && run?.pointCode === channel.pointCode
            && run.state === "RUNNING" && run.processStage === "LIFTING";
}

function isChannelLowering(channel) {
    return channel?.action === "DESCENDING" && !channel.paused;
}

function renderShaftVisual() {
    qa(".shaft-node").forEach(node => {
        const channel = controlState?.channels.find(item => item.pointCode === node.dataset.pointCode);
        const plcRunStateCode = controlState?.plcRunStateCode;
        const running = plcRunStateCode == null || plcRunStateCode === 30;
        const lifting = running && isChannelLifting(channel, currentRun);
        const lowering = running && isChannelLowering(channel);
        const current = node.dataset.pointCode === activePointCode;
        node.classList.toggle("lifting", lifting);
        node.classList.toggle("lowering", lowering);
        node.classList.toggle("fault", current && plcRunStateCode >= 90);
        qa(".flow-arrow", node).forEach(arrow => arrow.textContent = lowering ? "↓" : "↑");
        const status = q("small", node);
        const simulatedState = controlState?.alarmLocked ? "故障"
                : channel?.paused || controlState?.globalPaused ? "已暂停"
                : channel?.action !== "IDLE" || controlState?.globalAction !== "IDLE" ? "运行中"
                : channel?.manualStarted ? "已启动" : "待机";
        status.textContent = current ? (plcRunStateCode == null
                ? simulatedState : `${plcRunStateCode} ${plcRunStateLabels[plcRunStateCode]}`) : "待机";
        status.title = current && plcRunStateCode != null ? `PLC RunState ${plcRunStateCode}` : "";
        const task = q(".task-label", node);
        task.textContent = controlState?.globalAction === "AUTO_QUICK_RELEASE"
                ? "自动快泄" : channelTaskLabels[channel?.action] || "无任务";
    });
}

function renderRunState() {
    renderControlState();
}

function renderControlState() {
    if (!controlState || !sessionContext) return;
    const canControl = sessionContext.roles.some(role => ["ADMIN", "ENGINEER", "OPERATOR"].includes(role));
    const channel = selectedChannelState();
    const globalQuickRelease = controlState.globalAction === "AUTO_QUICK_RELEASE";
    const plcTransitioning = [0, 20, 40, 60, 90, 100].includes(controlState.plcRunStateCode);
    const anyAction = controlState.channels.some(item => item.action !== "IDLE") || plcTransitioning;
    const manual = channel.mode === "MANUAL";
    const automatic = channel.mode === "AUTO";
    const idle = channel.action === "IDLE";
    const available = !controlState.alarmLocked;
    const plcPermissionFresh = controlState.plcPermissionFresh && Date.now() - controlStateReceivedAt <= 3000;
    const globalPaused = controlState.globalPaused;
    const config = configByPoint.get(activePointCode);
    const target = Number(config?.maxDisplacement || 0);
    const automaticTargetConfigured = Number(config?.maxDisplacement) > 0;
    const automaticConfigured = automaticTargetConfigured && Number(config?.pressureIntervalMpa) > 0;
    const targetValid = target > 0;

    setButtonState(q("#manualModeButton"), manual);
    q("#manualModeButton b").textContent = manual ? "断开手动" : "接通手动";
    q("#manualModeButton").disabled = !canControl || !available || globalQuickRelease || anyAction
            || (!manual && !idle);
    setButtonState(q("#autoModeButton"), automatic);
    q("#autoModeButton b").textContent = automatic ? "断开自动" : "接通自动";
    q("#autoModeButton").disabled = !canControl || !available || globalQuickRelease || anyAction
            || (!automatic && !idle);

    setButtonState(q("#manualStartButton"), channel.manualStarted);
    q("#manualStartButton b").textContent = channel.manualStarted ? "手动控制已启动" : "启动手动控制";
    q("#manualStartButton").disabled = !canControl || !available || !manual || !idle
            || anyAction || globalQuickRelease || channel.manualStarted;
    setButtonState(q("#autoStartButton"), channel.automaticStarted);
    q("#autoStartButton b").textContent = channel.automaticStarted ? "自动控制已启动" : "启动自动控制";
    q("#autoStartButton").disabled = !canControl || !available || !automatic || !idle
            || anyAction || globalQuickRelease || channel.automaticStarted;

    q("#zeroDisplacementButton").disabled = !canControl || !available || channel.mode === "OFF"
            || !idle || globalQuickRelease || plcTransitioning;
    q("#zeroDisplacementButton").classList.toggle("zeroed", channel.zeroed);
    q("#zeroDisplacementButton").textContent = channel.zeroed ? "位移已清零" : "本通道位移清零";

    setButtonState(q("#manualAscendButton"), channel.action === "ASCENDING");
    setButtonState(q("#manualDescendButton"), channel.action === "DESCENDING");
    setButtonState(q("#manualQuickReleaseButton"), channel.action === "MANUAL_QUICK_RELEASE");
    const manualAction = ["ASCENDING", "DESCENDING", "MANUAL_QUICK_RELEASE"].includes(channel.action);
    const manualActionAllowed = canControl && available && manual && channel.manualStarted
            && idle && !anyAction && !globalQuickRelease;
    q("#manualAscendButton").disabled = !manualActionAllowed || !channel.zeroed
            || !targetValid;
    q("#manualAscendButton").title = !targetValid
            ? "请先在轴系设置中配置自动目标位移"
            : !channel.zeroed ? "请在手动模式下重新执行本通道位移清零" : "";
    q("#manualDescendButton").disabled = !manualActionAllowed;
    q("#manualQuickReleaseButton").disabled = !manualActionAllowed;
    setButtonState(q("#manualPauseButton"), manualAction && channel.paused);
    q("#manualPauseButton b").textContent = channel.paused ? "继续" : "暂停";
    q("#manualPauseButton").disabled = !canControl || !available || plcTransitioning || !manualAction;
    q("#manualStopButton").disabled = !canControl || !available || !manualAction;
    setButtonState(q("#manualStopButton"), false);

    const autoTestActive = channel.action === "AUTO_TEST";
    setButtonState(q("#startAutoTestButton"), autoTestActive);
    q("#startAutoTestButton").disabled = !canControl || !available || !automatic || !channel.automaticStarted || !idle
            || anyAction || !channel.zeroed || globalQuickRelease || !automaticConfigured;
    q("#startAutoTestButton").title = !channel.zeroed
            ? "请在自动模式下重新执行本通道位移清零"
            : !automaticConfigured ? "请先配置自动目标位移和压力间隔" : "";
    setButtonState(q("#autoQuickReleaseButton"), globalQuickRelease);
    q("#autoQuickReleaseButton").disabled = !canControl || !available || !automatic || !channel.automaticStarted
            || globalQuickRelease || anyAction;
    setButtonState(q("#autoPauseButton"), autoTestActive && channel.paused);
    q("#autoPauseButton b").textContent = channel.paused ? "继续" : "暂停";
    q("#autoPauseButton").disabled = !canControl || !available || plcTransitioning || !autoTestActive;
    q("#autoStopButton").disabled = !canControl || !available || !autoTestActive;
    setButtonState(q("#autoStopButton"), false);
    setButtonState(q("#globalQuickReleasePauseButton"), globalQuickRelease && globalPaused);
    q("#globalQuickReleasePauseButton b").textContent = globalPaused ? "继续全部快泄" : "暂停全部快泄";
    q("#globalQuickReleasePauseButton").disabled = !canControl || !available || plcTransitioning || !globalQuickRelease;
    q("#globalQuickReleaseStopButton").disabled = !canControl || !available || !globalQuickRelease;
    setButtonState(q("#globalQuickReleaseStopButton"), false);

    qa("#workChannelStrip button").forEach(button => button.disabled = !canControl || anyAction || globalQuickRelease
            || controlState.alarmLocked || controlState.channels.some(item => item.manualStarted || item.automaticStarted)
            || (controlState.plcMode && (!canControl || !plcPermissionFresh
                    || controlState.operationPermission?.allowSelectAxis !== true)));
    if (controlState.plcMode) {
        const permission = controlState.operationPermission || {};
        const allowed = key => plcPermissionFresh && permission[key] === true;
        const gate = (id, key, softwareBlocked = false) => {
            const button = q(id);
            const blocked = button.disabled || softwareBlocked;
            button.disabled = blocked || !allowed(key);
            if (button.disabled && !blocked && canControl && available) {
                button.title = plcPermissionFresh
                        ? "PLC 当前未许可该操作" : "PLC 操作许可缺失或已过期";
            }
        };
        gate("#manualModeButton", "allowManualMode", !manual && !allowed("allowSelectAxis"));
        gate("#autoModeButton", "allowAutoMode", !automatic && !allowed("allowSelectAxis"));
        gate("#manualStartButton", "allowStart", !manual || channel.manualStarted);
        gate("#autoStartButton", "allowStart", !automatic || channel.automaticStarted);
        gate("#zeroDisplacementButton", "allowZero", channel.mode === "OFF");
        gate("#manualAscendButton", "allowRise", !targetValid);
        gate("#manualDescendButton", "allowFall");
        gate("#manualQuickReleaseButton", "allowManualRelease");
        gate("#startAutoTestButton", "allowAutoTest", !automaticConfigured || !channel.zeroed);
        gate("#autoQuickReleaseButton", "allowAutoRelease");
        gate("#manualPauseButton", channel.paused ? "allowResume" : "allowPause", !manualAction);
        gate("#autoPauseButton", channel.paused ? "allowResume" : "allowPause", !autoTestActive);
        gate("#globalQuickReleasePauseButton", globalPaused ? "allowResume" : "allowPause", !globalQuickRelease);
        ["#manualStopButton", "#autoStopButton", "#globalQuickReleaseStopButton"].forEach((id, index) => {
            q(id).disabled = !canControl || ![manualAction, autoTestActive, globalQuickRelease][index];
        });
    }
    renderShaftVisual();
    qa("[data-alarm-reset-required]").forEach(button => {
        button.disabled = !(controlState.plcMode === false || plcPermissionFresh
                && controlState.operationPermission?.allowReset === true);
        button.title = button.disabled ? "PLC 故障复位许可缺失、过期或被拒绝" : "";
    });
    q("#runStateLabel").textContent = Date.now() < controlErrorUntil ? controlErrorMessage
            : controlCommandPending ? "指令下发中，请等待 PLC 确认"
            : controlState.alarmLocked ? "报警锁定：请关闭全部报警后重新启用"
            : controlState.plcMode && !plcPermissionFresh ? "PLC 操作许可缺失或已过期"
            : globalQuickRelease ? (globalPaused ? "全部通道自动快泄已暂停" : "全部通道自动快泄中")
            : channel.action !== "IDLE" ? (channel.paused ? `${actionName(channel.action)} · 已暂停` : actionName(channel.action))
            : channel.automaticStarted ? "自动控制已启动，等待任务"
            : channel.zeroed ? "位移已清零，等待启动" : `${modeName(channel.mode)} · 就绪`;
    q("#runStateLabel").classList.toggle("live", anyAction || globalQuickRelease);
    if (controlCommandPending) {
        qa("#workChannelStrip button, #zeroDisplacementButton, .control-panel button")
                .forEach(button => {
                    if (!button.matches("#manualStopButton, #autoStopButton, #globalQuickReleaseStopButton")) {
                        button.disabled = true;
                    }
                });
    }
    renderChannelLimits();
}

function setButtonState(button, active) {
    button.classList.toggle("is-on", active);
    button.classList.toggle("is-off", !active);
}

function actionName(action) {
    return { ASCENDING: "手动上升中", DESCENDING: "手动下降中", MANUAL_QUICK_RELEASE: "手动快泄中",
        AUTO_TEST: "自动测试运行中" }[action] || "就绪";
}

function modeName(mode) {
    return { OFF: "模式断开", MANUAL: "手动模式", AUTO: "自动模式" }[mode] || mode;
}

function renderChannelLimits() {
    const config = configByPoint.get(activePointCode);
    if (!config) return;
    const displacement = Number(config.maxDisplacement);
    const pressureInterval = Number(config.pressureIntervalMpa);
    const missing = [displacement <= 0 ? "自动目标位移" : "",
        pressureInterval <= 0 ? "压力间隔" : ""].filter(Boolean);
    q("#channelLimitText").textContent = missing.length > 0
            ? `${missing.join("、")}未配置，相关上升动作不可用`
            : `压力间隔 ${pressureInterval.toFixed(0)} MPa`;
}

function renderValueChannelSelector() {
    const strip = q("#valueChannelStrip");
    channels.forEach((channel, index) => {
        const button = document.createElement("button");
        button.className = index === 0 ? "active" : "";
        button.innerHTML = `<span>${channel}</span><small>选择任务</small>`;
        button.addEventListener("click", () => {
            qa("button", strip).forEach(item => item.classList.remove("active"));
            button.classList.add("active");
            activeResultPointCode = pointCodes[index];
            currentValueResult = undefined;
            loadCompletedValueTasks(button).catch(showValueResultError);
        });
        strip.append(button);
    });
    q("#valueTaskSelect").addEventListener("change", event => {
        if (!event.target.value) {
            renderValueResultEmpty("请选择一条已完成测量任务");
            return;
        }
        loadValueResultByRun(Number(event.target.value)).catch(showValueResultError);
    });
}

async function loadCompletedValueTasks(button) {
    const response = await apiFetch(`/api/records/completed?pointCode=${encodeURIComponent(activeResultPointCode)}`);
    if (!response.ok) throw new Error(await responseError(response, "读取已完成测量任务失败"));
    const tasks = await response.json();
    const selectedRunId = q("#valueTaskSelect").value;
    setTaskOptions("valueTaskSelect", tasks);
    button.querySelector("small").textContent = tasks.length ? `${tasks.length} 条已完成` : "暂无已完成任务";
    q("#valueTaskMeta").textContent = tasks.length
            ? `共 ${tasks.length} 条，按完成时间从新到旧排列` : "该通道暂无已完成自动测试";
    const selectedTask = tasks.find(task => String(task.runId) === selectedRunId);
    if (selectedTask) await loadValueResultByRun(selectedTask.runId);
    else {
        currentValueResult = undefined;
        renderValueResultEmpty(tasks.length ? "请选择一条已完成测量任务" : "该通道暂无完整测量数据");
    }
}

async function loadValueResultByRun(runId) {
    q("#valueResultNotice").textContent = "正在读取所选任务的计算结果。";
    const response = await apiFetch(`/api/runs/${runId}/result`);
    if (response.status === 404) {
        currentValueResult = undefined;
        renderValueResultEmpty("所选任务尚未生成计算结果");
        return;
    }
    if (!response.ok) throw new Error(await responseError(response, "所选任务尚未生成计算结果"));
    currentValueResult = await response.json();
    renderValueResult(currentValueResult);
}

function renderValueResult(pageResult) {
    q("#resultPointName").textContent = pageResult.pointName;
    q("#resultTaskNo").textContent = pageResult.taskNo;
    q("#resultSavedAt").textContent = pageResult.savedAt
            ? `保存于 ${new Date(pageResult.savedAt).toLocaleString("zh-CN", { hour12: false })}`
            : "计算完成，等待保存确认";
    const status = q("#valueResultStatus");
    const saved = pageResult.resultStatus === "SAVED";
    status.textContent = saved ? "已保存" : "待保存";
    status.className = `result-status ${saved ? "saved" : "draft"}`;
    renderMeasuredResult(pageResult.result);
    const canSave = sessionContext.roles.some(role => ["ADMIN", "ENGINEER", "OPERATOR"].includes(role));
    q("#saveResultButton").disabled = !canSave || saved;
    q("#saveAdjustmentCoefficientButton").disabled = !sessionContext.roles.includes("ADMIN");
    q("#valueResultNotice").textContent = saved
            ? "该任务结果已保存。"
            : "请确认所选任务的标准值、测量值和偏差后保存。";
}

function renderValueResultEmpty(message) {
    q("#resultPointName").textContent = channels[pointCodes.indexOf(activeResultPointCode)];
    q("#resultTaskNo").textContent = "--";
    q("#resultSavedAt").textContent = message;
    renderMeasuredResult();
    q("#valueResultStatus").textContent = "无结果";
    q("#valueResultStatus").className = "result-status draft";
    q("#saveResultButton").disabled = true;
    q("#saveAdjustmentCoefficientButton").disabled = true;
    q("#valueResultNotice").textContent = message;
}

function showValueResultError(error) {
    if (!currentValueResult) renderValueResultEmpty(error.message);
    else q("#valueResultNotice").textContent = error.message;
}

async function saveCurrentValueResult() {
    if (!currentValueResult) throw new Error("当前通道没有可保存结果");
    const response = await apiFetch(`/api/runs/${currentValueResult.runId}/result/save`, {
        method: "POST",
        headers: { [sessionContext.csrfHeaderName]: sessionContext.csrfToken }
    });
    if (!response.ok) throw new Error(await responseError(response, "保存结果失败"));
    currentValueResult = await response.json();
    renderValueResult(currentValueResult);
}

async function saveAdjustmentCoefficient() {
    if (!sessionContext.roles.includes("ADMIN")) throw new Error("仅管理员可修改调整系数");
    if (!currentValueResult) throw new Error("当前通道没有可修改的测量结果");
    const coefficient = Number(q("#adjustmentCoefficientResult").value);
    if (!Number.isFinite(coefficient) || coefficient <= 0) throw new Error("调整系数必须大于 0");
    const response = await apiFetch(
            `/api/runs/${currentValueResult.runId}/result/adjustment-coefficient`, {
                method: "PATCH",
                headers: {
                    "Content-Type": "application/json",
                    [sessionContext.csrfHeaderName]: sessionContext.csrfToken
                },
                body: JSON.stringify({ adjustmentCoefficient: coefficient })
            });
    if (!response.ok) throw new Error(await responseError(response, "保存调整系数失败"));
    currentValueResult = await response.json();
    renderValueResult(currentValueResult);
}

async function responseError(response, fallback) {
    const error = await response.json().catch(() => ({}));
    return error.detail || error.message || fallback;
}

function showWorkChannel(index) {
    const channel = channels[index];
    activePointCode = pointCodes[index];
    qa("#workChannelStrip button").forEach((item, itemIndex) =>
        item.classList.toggle("active", itemIndex === index));
    q("#activeChannelLabel").textContent = channel;
    q(".readings-panel h2").textContent = `${channel}实时数据`;
    qa(".shaft-node", q("#shaftVisual")).forEach(item =>
        item.classList.toggle("active", item.dataset.pointCode === activePointCode));
    syncCurrentRun();
    renderControlState();
    renderChannelLimits();
}

function renderChannelSelectors() {
    const workStrip = q("#workChannelStrip");
    const shaftVisual = q("#shaftVisual");
    channels.forEach((channel, index) => {
        const button = document.createElement("button");
        button.className = index === 0 ? "active" : "";
        button.disabled = true;
        button.innerHTML = `<span>${channel}</span><small>就绪</small>`;
        button.addEventListener("click", async () => {
            if (!controlState || button.disabled || controlCommandPending || activePointCode === pointCodes[index]) return;
            try {
                await sendControlCommand("SELECT_AXIS", { pointCode: pointCodes[index] });
                showWorkChannel(index);
            } catch (error) {
                showControlError(error);
            }
        });
        workStrip.append(button);
    });

    schematicPoints.forEach(point => {
        const node = document.createElement("div");
        node.className = `shaft-node ${point.pointCode === activePointCode ? "active" : ""}`;
        node.dataset.pointCode = point.pointCode;
        node.style.setProperty("--station-x", point.position);
        node.innerHTML = `<b class="station-marker" aria-hidden="true"></b>
            <i class="hydraulic-cylinder" aria-hidden="true">
                <span class="flow-arrow" style="--flow-index: 0">↑</span>
                <span class="flow-arrow" style="--flow-index: 1">↑</span>
                <span class="flow-arrow" style="--flow-index: 2">↑</span>
            </i><strong>${point.label}</strong><small>待机</small><span class="task-label">无任务</span>`;
        shaftVisual.append(node);
    });
}

function sparkline() {
    return `<svg viewBox="0 0 80 45" aria-hidden="true"><polyline points="2,39 15,34 28,29 38,16 52,9 66,8 78,4" fill="none" stroke="#23a6a8" stroke-width="2"/><polyline points="2,40 18,37 32,34 46,27 60,14 78,5" fill="none" stroke="#176b87" stroke-width="2"/></svg>`;
}

function renderCurveTabs() {
    const render = (container, list) => {
        const page = curvePages[container.id];
        list.forEach((channel, index) => {
            const button = document.createElement("button");
            button.className = `curve-tab ${index === 0 ? "active" : ""}`;
            button.innerHTML = `<span>${channel}</span><strong>--</strong><small>选择已完成测量任务</small>${sparkline()}`;
            button.addEventListener("click", () => {
                qa(".curve-tab", container).forEach(item => item.classList.remove("active"));
                button.classList.add("active");
                q(`#${page.tableTitleId}`).textContent = `${channel}升降数据`;
                loadCompletedCurveTasks(pointCodes[channels.indexOf(channel)], page, button)
                        .catch(error => showCurveLoadError(error, page));
            });
            container.append(button);
        });
        q(`#${page.selectId}`).addEventListener("change", event => {
            const task = (curveTasksBySelect.get(page.selectId) || [])
                    .find(item => item.runId === Number(event.target.value));
            if (!task) {
                clearCurvePage(page, "请选择一条已完成测量任务");
                return;
            }
            loadCurveTask(task, page).catch(error => showCurveLoadError(error, page));
        });
    };
    render(q("#shaftCurveTabs"), shaftChannels);
    render(q("#mainCurveTabs"), ["1#", "2#"]);
}

function taskOptionLabel(task) {
    return `${task.taskName}｜${task.taskNo}｜${formatCurveTaskTime(task.completedAt)}`;
}

function taskSearchText(task) {
    return taskOptionLabel(task).toLocaleLowerCase("zh-CN");
}

function filterTaskOptions(selectId, keyword) {
    const select = q(`#${selectId}`);
    const tasks = curveTasksBySelect.get(selectId) || [];
    const normalizedKeyword = keyword.trim().toLocaleLowerCase("zh-CN");
    const matches = normalizedKeyword
            ? tasks.filter(task => taskSearchText(task).includes(normalizedKeyword)) : tasks;
    const selectedRunId = select.value;
    const placeholder = tasks.length === 0 ? "该通道暂无已完成任务"
            : matches.length === 0 ? "未找到匹配任务" : "请选择测量任务";
    select.disabled = matches.length === 0;
    select.innerHTML = `<option value="">${placeholder}</option>`
            + matches.map(task => `<option value="${task.runId}">${escapeHtml(taskOptionLabel(task))}</option>`).join("");
    if (matches.some(task => String(task.runId) === selectedRunId)) {
        select.value = selectedRunId;
    } else if (selectedRunId) {
        select.dispatchEvent(new Event("change"));
    }
}

function setTaskOptions(selectId, tasks) {
    curveTasksBySelect.set(selectId, tasks);
    const input = q(`[data-task-search="${selectId}"]`);
    input.value = "";
    input.disabled = tasks.length === 0;
    filterTaskOptions(selectId, "");
}

function bindTaskSearch() {
    qa("[data-task-search]").forEach(input => input.addEventListener("input", () =>
        filterTaskOptions(input.dataset.taskSearch, input.value)));
}

function renderSampleTable(page) {
    const rows = samples.map(row => `<tr><td>${row[0]}</td><td>${row[2].toFixed(2)}</td><td>${row[1].toFixed(1)}</td><td>${row[4].toFixed(2)}</td><td>${row[3].toFixed(1)}</td></tr>`).join("");
    q(page.bodySelector).innerHTML = rows;
}

function exportCurveCsv() {
    if (!currentCurveRun || samples.length === 0) return;
    const rows = samples.map(row => [row[0], row[2].toFixed(2), row[1].toFixed(1),
        row[4].toFixed(2), row[3].toFixed(1)].join(","));
    const csv = ["序号,上升位移(mm),上升力(kN),下降位移(mm),下降力(kN)", ...rows].join("\r\n");
    const url = URL.createObjectURL(new Blob(["\uFEFF", csv], { type: "text/csv;charset=utf-8" }));
    const link = document.createElement("a");
    link.href = url;
    link.download = `${String(currentCurveRun.taskNo).replace(/[\\/:*?"<>|]/g, "_")}-升降数据.csv`;
    link.click();
    URL.revokeObjectURL(url);
}

async function loadCompletedCurveTasks(pointCode, page, button) {
    const response = await apiFetch(`/api/records/completed?pointCode=${encodeURIComponent(pointCode)}`);
    if (!response.ok) throw new Error(await responseError(response, "读取已完成测量任务失败"));
    const tasks = await response.json();
    const select = q(`#${page.selectId}`);
    const selectedRunId = select.value;
    select.dataset.pointCode = pointCode;
    setTaskOptions(page.selectId, tasks);
    button.querySelector("strong").textContent = String(tasks.length);
    button.querySelector("small").textContent = tasks.length ? "条已完成任务" : "暂无已完成任务";
    q(`#${page.metaId}`).textContent = tasks.length
            ? `共 ${tasks.length} 条，按完成时间从新到旧排列` : "该通道暂无已完成自动测试";
    const selectedTask = tasks.find(task => String(task.runId) === selectedRunId);
    if (selectedTask) {
        await loadCurveTask(selectedTask, page);
    } else {
        clearCurvePage(page, tasks.length ? "请选择一条已完成测量任务" : "该通道暂无完整测量数据");
    }
}

function formatCurveTaskTime(value) {
    return value ? new Date(value).toLocaleString("zh-CN", { hour12: false }) : "完成时间未知";
}

async function loadCurveTask(task, page) {
    currentCurveRun = task;
    q(`[data-chart-notice="${page.chartId}"]`).hidden = true;
    if (!await loadRunSamples(task.runId, page)) return;
    await loadSavedCurveFit(task.runId, page.chartId);
    q(`#${page.metaId}`).textContent = `${task.taskNo}｜完成于 ${formatCurveTaskTime(task.completedAt)}`;
}

async function loadSavedCurveFit(runId, chartId) {
    const response = await apiFetch(`/api/runs/${runId}/curve-fit`);
    if (response.status === 404) return;
    if (!response.ok) throw new Error(await responseError(response, "读取已保存拟合结果失败"));
    q(`#${chartId}`).setFitState?.(await response.json());
}

function showCurveLoadError(error, page) {
    currentCurveRun = undefined;
    if (page.exportButtonId) q(`#${page.exportButtonId}`).disabled = true;
    const emptyRow = `<tr><td colspan="7">${escapeHtml(error.message)}</td></tr>`;
    q(page.bodySelector).innerHTML = emptyRow;
    q(`#${page.chartId}`).innerHTML = `<div class="curve-empty">${escapeHtml(error.message)}</div>`;
    q(`[data-chart-editor="${page.chartId}"]`).hidden = true;
    q("#runStateLabel").textContent = error.message;
}

function clearCurvePage(page, message) {
    currentCurveRun = undefined;
    samples = [];
    curveMaximumDisplacement = 0;
    if (page.exportButtonId) q(`#${page.exportButtonId}`).disabled = true;
    q(page.bodySelector).innerHTML = `<tr><td colspan="7">${escapeHtml(message)}</td></tr>`;
    q(`#${page.chartId}`).innerHTML = `<div class="curve-empty">${escapeHtml(message)}</div>`;
    q(`[data-chart-editor="${page.chartId}"]`).hidden = true;
    const panel = q(`#${page.chartId}`).closest(".chart-panel");
    qa("[data-fit]", panel).forEach(value => { value.textContent = "--"; });
}

async function loadRunSamples(runId, page) {
    const response = await apiFetch(`/api/runs/${runId}/samples`);
    if (response.status === 409) {
        clearCurvePage(page, "该任务尚无完整流程采样，无法绘制曲线");
        return false;
    }
    if (!response.ok) throw new Error(await responseError(response, "读取采样数据失败"));
    const raw = await response.json();
    const lifting = raw.filter(item => item.stage === "LIFTING");
    const lowering = raw.filter(item => item.stage === "LOWERING");
    const size = Math.min(lifting.length, lowering.length);
    if (size < 2) {
        clearCurvePage(page, "该任务有效升降采样不足，无法绘制曲线");
        return false;
    }
    samples = Array.from({ length: size }, (_, index) => [
        index + 1,
        Number(lifting[index].forceKn), Number(lifting[index].displacementMm),
        Number(lowering[index].forceKn), Number(lowering[index].displacementMm)
    ]);
    curveMaximumDisplacement = Math.max(...raw.map(item => Number(item.displacementMm)));
    if (!(curveMaximumDisplacement > 0)) throw new Error("本次任务没有有效位移数据");
    renderSampleTable(page);
    if (page.exportButtonId) q(`#${page.exportButtonId}`).disabled = false;
    rebuildCurveChart(page.chartId);
    return true;
}

function rebuildCurveChart(chartId) {
    const chart = q(`#${chartId}`);
    chart.innerHTML = "";
    createCurveChart(chart);
}

function svgElement(tag, attrs = {}) {
    const element = document.createElementNS("http://www.w3.org/2000/svg", tag);
    Object.entries(attrs).forEach(([name, value]) => element.setAttribute(name, value));
    return element;
}

function createCurveChart(container) {
    const editor = q(`[data-chart-editor="${container.id}"]`);
    editor.hidden = true;
    if (samples.length < 2) {
        container.innerHTML = '<div class="curve-empty">请选择一条已完成测量任务</div>';
        return;
    }
    const canEditCurve = document.body.dataset.role === "ADMIN";
    editor.hidden = !canEditCurve;
    let selected = null;
    const width = 720;
    const height = 420;
    const plot = { left: 64, top: 20, width: 620, height: 330 };
    const maxX = 200;
    const maximumDisplacement = curveMaximumDisplacement;
    // 纵轴预留 20% 上方空间，保证自动生成在最高采样位移处的上端点仍可向上调整。
    const maxY = Math.max(0.05, Math.ceil(maximumDisplacement * 1.2 * 20) / 20);
    const defaults = {
        down: CurveMath.anchorSegment(CurveMath.findMaxSlopeSegment(samples, 3, 4), maximumDisplacement),
        up: CurveMath.anchorSegment(CurveMath.findMaxSlopeSegment(samples, 1, 2), maximumDisplacement)
    };
    const state = JSON.parse(JSON.stringify(defaults));
    const colors = { down: "#7b4d9d", up: "#118b8d", mean: "#172f45" };
    const svg = svgElement("svg", { viewBox: `0 0 ${width} ${height}`, role: "group", "aria-label": "顶升力与位移交互曲线" });
    container.append(svg);

    const xPixel = value => plot.left + value / maxX * plot.width;
    const yPixel = value => plot.top + plot.height - value / maxY * plot.height;
    const xValue = pixel => Math.max(0, Math.min(maxX, (pixel - plot.left) / plot.width * maxX));
    const yValue = pixel => CurveMath.quantizeDisplacement(Math.max(0.01,
            Math.min(maxY, (plot.top + plot.height - pixel) / plot.height * maxY)));

    const grid = svgElement("g", { stroke: "#dfe6eb", "stroke-width": "1" });
    for (let i = 0; i <= 10; i++) {
        const x = plot.left + i * plot.width / 10;
        grid.append(svgElement("line", { x1: x, y1: plot.top, x2: x, y2: plot.top + plot.height }));
        const label = svgElement("text", { x, y: plot.top + plot.height + 24, "text-anchor": "middle", fill: "#6b7c8f", "font-size": "11" });
        label.textContent = String(i * 20);
        svg.append(label);
    }
    for (let i = 0; i <= 8; i++) {
        const y = plot.top + i * plot.height / 8;
        grid.append(svgElement("line", { x1: plot.left, y1: y, x2: plot.left + plot.width, y2: y }));
        const label = svgElement("text", { x: plot.left - 10, y: y + 4, "text-anchor": "end", fill: "#6b7c8f", "font-size": "11" });
        label.textContent = (maxY - i * maxY / 8).toFixed(2);
        svg.append(label);
    }
    svg.append(grid);
    svg.append(svgElement("line", { x1: plot.left, y1: plot.top + plot.height, x2: plot.left + plot.width + 8, y2: plot.top + plot.height, stroke: "#102a43", "stroke-width": "1.5" }));
    svg.append(svgElement("line", { x1: plot.left, y1: plot.top - 4, x2: plot.left, y2: plot.top + plot.height, stroke: "#102a43", "stroke-width": "1.5" }));
    const xTitle = svgElement("text", { x: plot.left + plot.width, y: height - 12, "text-anchor": "end", fill: "#334e68", "font-size": "12" });
    xTitle.textContent = "顶升力 / kN";
    svg.append(xTitle);
    const yTitle = svgElement("text", { x: 18, y: 16, fill: "#334e68", "font-size": "12" });
    yTitle.textContent = "位移 / mm";
    svg.append(yTitle);

    const curveLayer = svgElement("g");
    const risePoints = samples.map(row => [xPixel(row[1]), yPixel(row[2])]);
    const fallPoints = samples.map(row => [xPixel(row[3]), yPixel(row[4])]);
    curveLayer.append(svgElement("path", { d: CurveMath.buildSmoothPath(risePoints), fill: "none", stroke: "#176b87", "stroke-width": "3", "stroke-linecap": "round" }));
    curveLayer.append(svgElement("path", { d: CurveMath.buildSmoothPath(fallPoints), fill: "none", stroke: "#23a6a8", "stroke-width": "3", "stroke-linecap": "round" }));
    samples.forEach(row => {
        curveLayer.append(svgElement("circle", { cx: xPixel(row[1]), cy: yPixel(row[2]), r: 3.5, fill: "#176b87" }));
        curveLayer.append(svgElement("circle", { cx: xPixel(row[3]), cy: yPixel(row[4]), r: 3.5, fill: "#23a6a8" }));
    });
    svg.append(curveLayer);

    const lines = {
        down: svgElement("line", { stroke: colors.down, "stroke-width": "3" }),
        up: svgElement("line", { stroke: colors.up, "stroke-width": "3" }),
        mean: svgElement("line", { stroke: colors.mean, "stroke-width": "3", "stroke-dasharray": "9 7" })
    };
    svg.append(lines.down, lines.up, lines.mean);

    const handles = [];
    ["down", "up"].forEach(kind => {
        state[kind].forEach((point, index) => {
            const endpointName = index === 0 ? "横轴端点" : "最高位移端点";
            const handle = svgElement("circle", { r: 8, fill: "#fff", stroke: colors[kind], "stroke-width": "4", tabindex: canEditCurve ? "0" : "-1", role: "button", "aria-disabled": String(!canEditCurve), "aria-label": `${kind === "up" ? "上升" : "下降"}拟合线${endpointName}` });
            handle.classList.add("curve-handle");
            handle.style.cursor = canEditCurve ? (index === 0 ? "ew-resize" : "move") : "not-allowed";
            handle.addEventListener("focus", () => { if (canEditCurve) selectEndpoint(kind, index); });
            handle.addEventListener("keydown", event => {
                if (!canEditCurve || !["ArrowLeft", "ArrowRight", "ArrowUp", "ArrowDown"].includes(event.key)) return;
                event.preventDefault();
                selectEndpoint(kind, index);
                state[kind][index] = CurveMath.nudgeEndpoint(state[kind][index], index,
                        event.key, maxY, event.shiftKey);
                update();
            });
            handle.addEventListener("pointerdown", event => {
                if (!canEditCurve) return;
                selectEndpoint(kind, index);
                handle.focus();
                handle.setPointerCapture(event.pointerId);
            });
            handle.addEventListener("pointermove", event => {
                if (!handle.hasPointerCapture(event.pointerId)) return;
                const rect = svg.getBoundingClientRect();
                const pixelX = (event.clientX - rect.left) * width / rect.width;
                const pixelY = (event.clientY - rect.top) * height / rect.height;
                // 下端点保持在横轴；上升、下降拟合线的上端点可在图内上下左右调整。
                state[kind][index] = [xValue(pixelX),
                    index === 0 ? state[kind][index][1] : yValue(pixelY)];
                update();
            });
            handle.addEventListener("pointerup", event => {
                handle.releasePointerCapture(event.pointerId);
            });
            svg.append(handle);
            handles.push({ kind, index, handle });
        });
    });

    function selectEndpoint(kind, index) {
        selected = { kind, index };
        renderEditor();
    }

    function renderEditor() {
        handles.forEach(({ kind, index, handle }) => {
            const active = selected?.kind === kind && selected.index === index;
            handle.classList.toggle("selected", active);
            handle.setAttribute("aria-pressed", String(active));
        });
        const forceInput = q("[data-endpoint-force]", editor);
        const displacementInput = q("[data-endpoint-displacement]", editor);
        q("[data-endpoint-name]", editor).textContent = selected
                ? `${selected.kind === "up" ? "上升" : "下降"}拟合线 · ${selected.index === 0 ? "下端点" : "上端点"}`
                : "请选择拟合线端点";
        forceInput.disabled = !selected;
        displacementInput.disabled = !selected || selected.index === 0;
        q('button[type="submit"]', editor).disabled = !selected;
        forceInput.value = selected ? state[selected.kind][selected.index][0].toFixed(2) : "";
        displacementInput.value = selected ? state[selected.kind][selected.index][1].toFixed(2) : "";
        const error = q("[data-endpoint-error]", editor);
        error.hidden = true;
        error.textContent = "";
    }

    editor.onsubmit = event => {
        event.preventDefault();
        if (!canEditCurve || !selected) return;
        try {
            state[selected.kind][selected.index] = CurveMath.parseEndpoint(
                    q("[data-endpoint-force]", editor).value,
                    q("[data-endpoint-displacement]", editor).value, selected.index, maxY);
            update();
        } catch (error) {
            const notice = q("[data-endpoint-error]", editor);
            notice.textContent = error.message;
            notice.hidden = false;
        }
    };

    const meanPoints = () => CurveMath.meanPoints(state.down, state.up);
    const setLine = (line, points) => {
        const [[x1, y1], [x2, y2]] = points;
        line.setAttribute("x1", xPixel(x1));
        line.setAttribute("y1", yPixel(y1));
        line.setAttribute("x2", xPixel(x2));
        line.setAttribute("y2", yPixel(y2));
    };
    function update() {
        setLine(lines.down, state.down);
        setLine(lines.up, state.up);
        setLine(lines.mean, meanPoints());
        handles.forEach(({ kind, index, handle }) => {
            handle.setAttribute("cx", xPixel(state[kind][index][0]));
            handle.setAttribute("cy", yPixel(state[kind][index][1]));
            handle.setAttribute("aria-description", `${state[kind][index][0].toFixed(2)} kN, ${state[kind][index][1].toFixed(2)} mm`);
        });
        renderEditor();
        const panel = container.closest(".chart-panel");
        q('[data-fit="down"]', panel).textContent = CurveMath.lineIntercept(state.down).toFixed(1);
        q('[data-fit="up"]', panel).textContent = CurveMath.lineIntercept(state.up).toFixed(1);
        q('[data-fit="mean"]', panel).textContent = CurveMath.lineIntercept(meanPoints()).toFixed(1);
    }
    function reset() {
        state.down = JSON.parse(JSON.stringify(defaults.down));
        state.up = JSON.parse(JSON.stringify(defaults.up));
        update();
    }
    container.resetFit = reset;
    container.setFitState = fit => {
        const segmentPoints = segment => [segment.first, segment.second]
                .map(item => [Number(item.forceKn), Number(item.displacementMm)]);
        state.down = segmentPoints(fit.lowering);
        state.up = segmentPoints(fit.lifting);
        // 中间虚线由升、降拟合线端点计算，避免保存一份可能不一致的冗余数据。
        update();
    };
    container.getFitState = () => ({
        lifting: { first: point(state.up[0]), second: point(state.up[1]) },
        lowering: { first: point(state.down[0]), second: point(state.down[1]) }
    });
    update();

    function point(value) {
        return { forceKn: Number(value[0].toFixed(2)), displacementMm: Number(value[1].toFixed(2)) };
    }
}

async function autoFitCurrentRun() {
    if (!currentRun) throw new Error("请先选择已完成的测量任务");
    const response = await apiFetch(`/api/runs/${currentRun.runId}/curve-fit/auto`, {
        method: "POST",
        headers: { [sessionContext.csrfHeaderName]: sessionContext.csrfToken }
    });
    if (!response.ok) throw new Error("自动拟合失败");
    const result = await response.json();
    renderMeasuredResult(result);
    return result;
}

function showCurveSaveNotice(chartId, type, message) {
    const notice = q(`[data-chart-notice="${chartId}"]`);
    notice.className = `notice notice-${type} curve-save-notice`;
    notice.textContent = message;
    notice.hidden = false;
}

async function saveManualFit(button) {
    const chartId = button.dataset.chart;
    button.disabled = true;
    showCurveSaveNotice(chartId, "info", "正在保存调整结果……");
    try {
        if (document.body.dataset.role !== "ADMIN") throw new Error("仅管理员可保存人工修订");
        const run = currentCurveRun || currentRun;
        if (!run) throw new Error("请先选择测量任务");
        const response = await apiFetch(`/api/runs/${run.runId}/curve-fit/manual`, {
            method: "POST",
            headers: {
                "Content-Type": "application/json",
                [sessionContext.csrfHeaderName]: sessionContext.csrfToken
            },
            body: JSON.stringify(q(`#${chartId}`).getFitState())
        });
        if (!response.ok) throw new Error(await responseError(response, "保存调整结果失败，请稍后重试。"));
        renderMeasuredResult(await response.json());
        showCurveSaveNotice(chartId, "success", "调整结果保存成功，三条拟合线位置已记录。");
    } catch (error) {
        showCurveSaveNotice(chartId, "error", error.message);
    } finally {
        button.disabled = document.body.dataset.role !== "ADMIN";
    }
}

async function finalizeCompletedRun() {
    await autoFitCurrentRun();
    await loadRecords();
}

function renderMeasuredResult(result) {
    if (!result) {
        ["#measuredResult", "#standardResult", "#deviationResult", "#deviationRateResult",
            "#adjustmentAmountResult"]
                .forEach(selector => { q(selector).textContent = "--"; });
        q("#adjustmentCoefficientResult").value = "";
        return;
    }
    q("#measuredResult").textContent = Number(result.measuredForceKn).toFixed(2);
    q("#standardResult").textContent = Number(result.standardForceKn).toFixed(2);
    q("#deviationResult").textContent = Number(result.deviationKn).toFixed(2);
    q("#deviationRateResult").textContent = result.deviationRate == null
            ? "--" : Number(result.deviationRate).toFixed(2);
    if (sessionContext.roles.includes("ADMIN") && result.adjustmentCoefficient != null) {
        q("#adjustmentCoefficientResult").value = Number(result.adjustmentCoefficient).toFixed(4);
    }
    q("#adjustmentAmountResult").textContent = result.adjustmentAmountMm == null
            ? "待确认" : Number(result.adjustmentAmountMm).toFixed(2);
}

async function loadCurrentResult() {
    const runId = Number(q("#valueTaskSelect").value);
    if (runId) {
        await loadValueResultByRun(runId);
        return;
    }
    await loadCompletedValueTasks(q("#valueChannelStrip button.active"));
}

async function loadRecords(page = 1) {
    const keyword = q("#recordSearch").value.trim();
    const params = new URLSearchParams();
    params.set("page", String(page));
    params.set("size", String(RECORD_PAGE_SIZE));
    params.set("keyword", keyword);
    const response = await apiFetch(`/api/records?${params}`);
    if (!response.ok) throw new Error("读取测量记录失败");
    const result = await response.json();
    recordRows = result.records;
    recordPage = result.page;
    recordTotalPages = result.totalPages;
    q("#recordCount").textContent = `${result.total} 条任务`;
    q("#recordPageInfo").textContent = `第 ${recordPage} / ${recordTotalPages} 页 · 每页 ${result.pageSize} 条`;
    q("#recordPreviousPage").disabled = recordPage <= 1;
    q("#recordNextPage").disabled = recordPage >= recordTotalPages;
    renderRecords(recordRows);
}

function renderRecords(rows) {
    q("#recordTableBody").innerHTML = rows.map(row => `<tr>
        <td>${escapeHtml(row.taskNo)}</td><td>${escapeHtml(row.taskName)}</td>
        <td>${escapeHtml(row.pointName)}</td>
        <td>${row.measuredForceKn == null ? "--" : `${Number(row.measuredForceKn).toFixed(2)} kN`}</td>
        <td><span class="table-status ${row.state === "COMPLETED" ? "saved" : "draft"}">${escapeHtml(stateName(row.state))}</span></td>
        <td>${escapeHtml(row.startedAt ? new Date(row.startedAt).toLocaleString("zh-CN", { hour12: false }) : "--")}</td>
        <td>${row.state === "COMPLETED"
            ? `<button data-record-run="${row.runId}" data-record-task="${row.taskId}">查看</button>`
            : ""}${sessionContext.roles.includes("ADMIN")
            ? ` <button class="danger-text" type="button" data-record-task-delete="${row.taskId}">删除</button>`
            : ""}</td>
    </tr>`).join("") || '<tr><td colspan="7">暂无测量记录</td></tr>';
    qa("[data-record-run]").forEach(button => button.addEventListener("click", async () => {
        const row = recordRows.find(item => item.runId === Number(button.dataset.recordRun));
        try {
            if (row.state !== "COMPLETED") throw new Error("该任务尚未完成上升和下降流程");
            const pointIndex = pointCodes.indexOf(row.pointCode);
            const shaftPage = pointIndex >= 0 && pointIndex < shaftChannels.length;
            const container = q(shaftPage ? "#shaftCurveTabs" : "#mainCurveTabs");
            const page = curvePages[container.id];
            const tabIndex = shaftPage ? pointIndex : pointIndex - shaftChannels.length;
            const tab = qa(".curve-tab", container)[tabIndex];
            qa(".curve-tab", container).forEach(item => item.classList.toggle("active", item === tab));
            q(`.module-nav button[data-view="${shaftPage ? "shaft-curves" : "main-curves"}"]`).click();
            await loadCompletedCurveTasks(row.pointCode, page, tab);
            q(`#${page.selectId}`).value = String(row.runId);
            await loadCurveTask(row, page);
        } catch (error) {
            q("#recordCount").textContent = error.message;
        }
    }));
    qa("[data-record-task-delete]").forEach(button => button.addEventListener("click", async () => {
        const row = recordRows.find(item => item.taskId === Number(button.dataset.recordTaskDelete));
        if (!row || !window.confirm(`确认删除测量任务 ${row.taskNo}？任务、结果和样本将从业务页面移除。`)) return;
        button.disabled = true;
        try {
            const response = await apiFetch(`/api/records/${row.taskId}`, {
                method: "DELETE",
                headers: { [sessionContext.csrfHeaderName]: sessionContext.csrfToken }
            });
            if (!response.ok) throw new Error(await responseError(response, "删除测量任务失败"));
            await loadRecords(recordPage);
            q("#recordActionNotice").textContent = `任务 ${row.taskNo} 已删除。`;
        } catch (error) {
            q("#recordActionNotice").textContent = error.message;
        } finally {
            q("#recordActionNotice").hidden = false;
            button.disabled = false;
        }
    }));
}

async function loadAlarms() {
    const params = new URLSearchParams();
    params.set("statusGroup", alarmGroup);
    params.set("keyword", q("#alarmKeyword").value.trim());
    params.set("alarmLevel", q("#alarmLevel").value);
    params.set("page", String(alarmPage));
    params.set("size", String(ALARM_PAGE_SIZE));
    if (q("#alarmStartTime").value) params.set("startTime", q("#alarmStartTime").value);
    if (q("#alarmEndTime").value) params.set("endTime", q("#alarmEndTime").value);
    const response = await apiFetch(`/api/alarms?${params}`);
    if (!response.ok) throw new Error(await responseError(response, "读取报警失败"));
    const result = await response.json();
    alarmPage = result.page;
    alarmTotalPages = result.totalPages;
    updateAlarmCounts(result.activeCount, result.processingCount, result.closedCount);
    q("#alarmResultCount").textContent = `${result.total} 条`;
    q("#alarmPageInfo").textContent = `第 ${result.page} / ${result.totalPages} 页`;
    q("#alarmPreviousPage").disabled = result.page <= 1;
    q("#alarmNextPage").disabled = result.page >= result.totalPages;
    const canHandle = document.body.dataset.role === "ADMIN";
    q("#alarmTableBody").innerHTML = result.events.map(alarm => {
        const actions = { ACTIVE: ["acknowledge", "close"], ACKNOWLEDGED: ["close"], RECOVERED: ["close"] }[alarm.status] || [];
        const labels = { acknowledge: "标记", close: "关闭" };
        const resetRequired = alarm.deduplicationKey && !["PLC_COMMUNICATION", "PLC_DATA_PROCESSING"]
                .includes(alarm.alarmCode);
        const buttons = canHandle ? actions.map(action =>
            `<button data-alarm-id="${alarm.id}" data-alarm-action="${action}"${action === "close" && resetRequired
                    ? ' data-alarm-reset-required="true"' : ""}>${labels[action]}</button>`).join("") : "";
        return `<tr><td><span class="alarm-level ${alarm.alarmLevel === "CRITICAL" ? "high" : "medium"}">${escapeHtml(alarm.alarmLevel)}</span></td>
            <td>${escapeHtml(new Date(alarm.occurredAt).toLocaleString("zh-CN", { hour12: false }))}</td>
            <td>${escapeHtml(alarm.alarmCode)}</td><td>${escapeHtml(alarm.sourceName)}</td><td>${escapeHtml(alarm.message)}</td>
            <td>${escapeHtml(alarm.status)}</td><td class="alarm-row-actions">${buttons || (alarm.status === "CLOSED" ? "已结束" : "—")}</td></tr>`;
    }).join("") || '<tr><td colspan="7">当前条件下暂无报警</td></tr>';
    qa("[data-alarm-action]").forEach(button => {
        button.addEventListener("click", () => handleAlarm(button.dataset.alarmId, button.dataset.alarmAction, button)
                .catch(showAlarmError));
    });
    qa("[data-alarm-reset-required]").forEach(button => button.disabled = true);
    renderControlState();
}

async function handleAlarm(id, action, button) {
    const rowButtons = button.closest("tr").querySelectorAll("[data-alarm-action]");
    rowButtons.forEach(item => item.disabled = true);
    try {
        const response = await apiFetch(`/api/alarms/${id}/${action}`, {
            method: "POST",
            headers: { "Content-Type": "application/json", [sessionContext.csrfHeaderName]: sessionContext.csrfToken },
            body: JSON.stringify({ remark: "Web 界面处理" })
        });
        if (!response.ok) throw new Error(await responseError(response, "报警处理失败"));
        await loadAlarms();
    } catch (error) {
        await loadAlarms().catch(() => {});
        throw error;
    } finally {
        rowButtons.forEach(item => item.disabled = false);
    }
}

function updateAlarmCounts(activeCount, processingCount, closedCount) {
    q("#activeAlarmCount").textContent = activeCount;
    q("#processingAlarmCount").textContent = processingCount;
    q("#closedAlarmCount").textContent = closedCount;
    q("#alarmNavCount").textContent = activeCount;
    q("#alarmNavButton").classList.toggle("has-active-alarm", activeCount > 0);
}

function connectAlarmEvents() {
    alarmEvents?.close();
    alarmEvents = new EventSource("/api/alarms/events");
    alarmEvents.addEventListener("alarm", event => {
        const alarm = JSON.parse(event.data);
        if (notifiedAlarmIds.has(alarm.id)) return;
        notifiedAlarmIds.add(alarm.id);
        q("#alarmNavCount").textContent = alarm.activeCount;
        q("#alarmNavButton").classList.toggle("has-active-alarm", alarm.activeCount > 0);
        q("#activeAlarmCount").textContent = alarm.activeCount;
        showAlarmNotification(alarm);
        playAlarmSound();
    });
}

function showAlarmNotification(alarm) {
    q("#alarmNotificationTitle").textContent = `${alarm.sourceName} · ${alarm.alarmCode}`;
    q("#alarmNotificationMessage").textContent = alarm.message;
    q("#alarmNotificationTime").textContent = new Date(alarm.occurredAt)
            .toLocaleString("zh-CN", { hour12: false });
    q("#alarmNotification").hidden = false;
}

function playAlarmSound() {
    const AudioContextClass = window.AudioContext || window.webkitAudioContext;
    if (!AudioContextClass) return;
    alarmAudioContext ||= new AudioContextClass();
    const sound = () => {
        const oscillator = alarmAudioContext.createOscillator();
        const gain = alarmAudioContext.createGain();
        oscillator.type = "square";
        oscillator.frequency.setValueAtTime(740, alarmAudioContext.currentTime);
        oscillator.frequency.setValueAtTime(520, alarmAudioContext.currentTime + 0.22);
        gain.gain.setValueAtTime(0.08, alarmAudioContext.currentTime);
        gain.gain.exponentialRampToValueAtTime(0.001, alarmAudioContext.currentTime + 0.48);
        oscillator.connect(gain).connect(alarmAudioContext.destination);
        oscillator.start();
        oscillator.stop(alarmAudioContext.currentTime + 0.5);
    };
    if (alarmAudioContext.state === "running") sound();
    else alarmAudioContext.resume().then(sound).catch(() => {});
}

function armAlarmSound() {
    const AudioContextClass = window.AudioContext || window.webkitAudioContext;
    if (!AudioContextClass) return;
    alarmAudioContext ||= new AudioContextClass();
    alarmAudioContext.resume().catch(() => {});
}

function showUserNotice(type, message) {
    const notice = q("#userManagementNotice");
    notice.className = `notice notice-${type}`;
    notice.textContent = message;
}

async function loadUsers() {
    const [usersResponse, rolesResponse] = await Promise.all([
        apiFetch("/api/users"), apiFetch("/api/users/roles")
    ]);
    if (!usersResponse.ok) throw new Error(await responseError(usersResponse, "读取用户失败"));
    if (!rolesResponse.ok) throw new Error(await responseError(rolesResponse, "读取角色失败"));
    managedUsers = await usersResponse.json();
    availableUserRoles = await rolesResponse.json();
    q("#userCount").textContent = `${managedUsers.length} 个用户`;
    q("#userTableBody").innerHTML = managedUsers.map(user => {
        const isSelf = user.username === sessionContext.username;
        const roleTags = user.roles.map(role => `<span>${escapeHtml(role)}</span>`).join("");
        return `<tr><td><strong>${escapeHtml(user.username)}</strong></td><td>${escapeHtml(user.displayName)}</td>
            <td><span class="table-status ${user.status === 1 ? "saved" : "draft"}">${user.status === 1 ? "启用" : "停用"}</span></td>
            <td><div class="role-tags">${roleTags}</div></td><td><div class="user-actions">
            <button type="button" data-user-action="roles" data-user-id="${user.id}" ${isSelf ? "disabled title=\"不能修改自己的角色\"" : ""}>修改角色</button>
            <button type="button" data-user-action="password" data-user-id="${user.id}" ${isSelf ? "disabled title=\"请使用顶部修改密码功能\"" : ""}>重置密码</button>
            </div></td></tr>`;
    }).join("");
    qa("[data-user-action]").forEach(button => button.addEventListener("click", () => {
        const user = managedUsers.find(item => item.id === Number(button.dataset.userId));
        if (!user) return;
        if (button.dataset.userAction === "roles") openEditUserRolesDialog(user);
        else openResetUserPasswordDialog(user);
    }));
}

function renderRoleOptions(containerId, selectedRoles = []) {
    const selected = new Set(selectedRoles);
    q(`#${containerId}`).innerHTML = availableUserRoles.map(role => `
        <label><input type="checkbox" value="${escapeHtml(role.roleCode)}" ${selected.has(role.roleCode) ? "checked" : ""}>
        <span>${escapeHtml(role.roleName)}<small>${escapeHtml(role.roleCode)}</small></span></label>`).join("");
}

function selectedRoles(containerId) {
    return qa(`#${containerId} input:checked`).map(input => input.value);
}

function setDialogMessage(id, message, success = false) {
    const element = q(`#${id}`);
    element.textContent = message;
    element.classList.toggle("success", success);
}

function passwordsMatch(newPassword, confirmPassword, messageId) {
    if (newPassword !== confirmPassword) {
        setDialogMessage(messageId, "两次输入的新密码不一致");
        return false;
    }
    return true;
}

async function requestUserUpdate(url, method, body) {
    const response = await apiFetch(url, {
        method,
        headers: {
            "Content-Type": "application/json",
            [sessionContext.csrfHeaderName]: sessionContext.csrfToken
        },
        body: JSON.stringify(body)
    });
    if (!response.ok) throw new Error(await responseError(response, "用户操作失败"));
    return response.status === 204 ? undefined : response.json();
}

async function openCreateUserDialog() {
    if (!availableUserRoles.length) await loadUsers();
    q("#createUserForm").reset();
    renderRoleOptions("createUserRoleOptions");
    setDialogMessage("createUserMessage", "");
    q("#createUserDialog").showModal();
}

function openEditUserRolesDialog(user) {
    q("#editUserRolesId").value = user.id;
    q("#editUserRolesTarget").textContent = `${user.displayName}（${user.username}）`;
    renderRoleOptions("editUserRoleOptions", user.roles);
    setDialogMessage("editUserRolesMessage", "");
    q("#editUserRolesDialog").showModal();
}

function openResetUserPasswordDialog(user) {
    q("#resetUserPasswordForm").reset();
    q("#resetUserPasswordId").value = user.id;
    q("#resetUserPasswordTarget").textContent = `${user.displayName}（${user.username}）`;
    setDialogMessage("resetUserPasswordMessage", "");
    q("#resetUserPasswordDialog").showModal();
}

async function createUser(event) {
    event.preventDefault();
    const password = q("#createPassword").value;
    const confirmPassword = q("#createPasswordConfirm").value;
    if (!passwordsMatch(password, confirmPassword, "createUserMessage")) return;
    const roles = selectedRoles("createUserRoleOptions");
    if (!roles.length) {
        setDialogMessage("createUserMessage", "至少选择一个角色");
        return;
    }
    try {
        const user = await requestUserUpdate("/api/users", "POST", {
            username: q("#createUsername").value,
            displayName: q("#createDisplayName").value,
            password,
            roles
        });
        q("#createUserDialog").close();
        await loadUsers();
        showUserNotice("success", `用户 ${user.username} 创建成功。`);
    } catch (error) {
        setDialogMessage("createUserMessage", error.message);
    }
}

async function updateUserRoles(event) {
    event.preventDefault();
    const userId = q("#editUserRolesId").value;
    const roles = selectedRoles("editUserRoleOptions");
    if (!roles.length) {
        setDialogMessage("editUserRolesMessage", "至少选择一个角色");
        return;
    }
    try {
        const user = await requestUserUpdate(`/api/users/${userId}/roles`, "PUT", { roles });
        q("#editUserRolesDialog").close();
        await loadUsers();
        showUserNotice("success", `${user.username} 的角色已更新，下次登录时生效。`);
    } catch (error) {
        setDialogMessage("editUserRolesMessage", error.message);
    }
}

async function resetUserPassword(event) {
    event.preventDefault();
    const newPassword = q("#resetUserPassword").value;
    const confirmPassword = q("#resetUserPasswordConfirm").value;
    if (!passwordsMatch(newPassword, confirmPassword, "resetUserPasswordMessage")) return;
    const userId = q("#resetUserPasswordId").value;
    try {
        await requestUserUpdate(`/api/users/${userId}/password`, "PUT", { newPassword });
        const target = q("#resetUserPasswordTarget").textContent;
        q("#resetUserPasswordDialog").close();
        showUserNotice("success", `${target} 密码已重置，已登录会话不会立即退出。`);
    } catch (error) {
        setDialogMessage("resetUserPasswordMessage", error.message);
    }
}

async function changeOwnPassword(event) {
    event.preventDefault();
    const currentPassword = q("#currentPassword").value;
    const newPassword = q("#newPassword").value;
    const confirmPassword = q("#confirmPassword").value;
    if (!passwordsMatch(newPassword, confirmPassword, "changePasswordMessage")) return;
    try {
        await requestUserUpdate("/api/users/me/password", "PUT", { currentPassword, newPassword });
        location.href = "/login?passwordChanged";
    } catch (error) {
        setDialogMessage("changePasswordMessage", error.message);
    }
}

const operationResultLabels = { PENDING: "待执行", DISPATCHING: "执行中", SUCCESS: "成功",
    REJECTED: "未下发", FAILED: "下发失败", UNCONFIRMED: "未确认" };
const operationSourceLabels = { PLC: "PLC", SIMULATOR: "模拟器", PLATFORM: "平台", LEGACY: "历史" };

async function loadOperationLogs() {
    const params = new URLSearchParams({ page: String(operationLogPage), size: "20" });
    for (const [key, id] of Object.entries({ module: "operationLogModule", result: "operationLogResult",
        source: "operationLogSource", operator: "operationLogOperator", start: "operationLogStart", end: "operationLogEnd" })) {
        const value = q(`#${id}`).value.trim();
        if (value) params.set(key, value);
    }
    const response = await apiFetch(`/api/operation-logs?${params}`);
    if (!response.ok) throw new Error(await responseError(response, "读取操作日志失败"));
    const data = await response.json();
    operationLogPage = data.page;
    operationLogTotalPages = data.totalPages;
    q("#operationLogCount").textContent = `${data.total} 条`;
    q("#operationLogPageInfo").textContent = `第 ${data.page} / ${data.totalPages} 页`;
    q("#operationLogPreviousPage").disabled = data.page <= 1;
    q("#operationLogNextPage").disabled = data.page >= data.totalPages;
    const notice = q("#operationAuditNotice");
    notice.hidden = !data.auditFault;
    if (data.auditFault) notice.textContent = "停止命令审计曾写入失败，正在补偿或需要现场核查。";
    q("#operationLogBody").innerHTML = data.entries.map(entry => `<tr>
        <td>${escapeHtml(new Date(entry.operatedAt).toLocaleString("zh-CN", { hour12: false }))}</td>
        <td>${escapeHtml(entry.operator || "系统")}</td><td>${escapeHtml(entry.module)}</td>
        <td>${escapeHtml(entry.operation)}</td><td>${escapeHtml(entry.pointCode || "—")}</td>
        <td>${escapeHtml(operationSourceLabels[entry.deviceSource] || "历史未标注")}</td>
        <td>${escapeHtml(operationResultLabels[entry.result] || entry.result)}</td>
        <td><button type="button" data-operation-log-id="${entry.id}">详情</button></td></tr>`).join("")
        || '<tr><td colspan="8">当前条件下暂无操作日志</td></tr>';
    qa("[data-operation-log-id]").forEach(button => button.addEventListener("click", () =>
        showOperationLogDetail(button.dataset.operationLogId).catch(showOperationLogError)));
}

async function showOperationLogDetail(id) {
    const response = await apiFetch(`/api/operation-logs/${id}`);
    if (!response.ok) throw new Error(await responseError(response, "读取操作详情失败"));
    const entry = await response.json();
    const detail = entry.detail || {};
    const steps = Array.isArray(detail.steps) ? detail.steps : [];
    q("#operationLogDetail").innerHTML = `<div class="operation-log-details">
        <div><span>操作人</span><br>${escapeHtml(entry.operator || "系统")}</div>
        <div><span>结果</span><br>${escapeHtml(operationResultLabels[entry.result] || entry.result)}</div>
        <div><span>请求编号</span><br>${escapeHtml(detail.requestId || entry.eventKey || "—")}</div>
        <div><span>业务关联</span><br>${escapeHtml(entry.businessId ?? "—")}</div>
        <div><span>模块与操作</span><br>${escapeHtml(`${entry.module} / ${entry.operation}`)}</div>
        <div><span>来源与通道</span><br>${escapeHtml(`${operationSourceLabels[entry.deviceSource] || "历史未标注"} / ${entry.pointCode || "—"}`)}</div>
    </div><p>${escapeHtml(detail.reason || "")}</p><h3>执行步骤</h3>
    ${steps.map(step => `<div class="operation-log-step"><strong>${escapeHtml(step.kind || "步骤")} · ${escapeHtml(step.status || "")}</strong>
        <small>${escapeHtml(step.at || "")}</small>${escapeHtml(JSON.stringify(step.values ?? step.reason ?? ""))}</div>`).join("")
        || `<div class="operation-log-step">${escapeHtml(JSON.stringify(detail))}</div>`}`;
    q("#operationLogDialog").showModal();
}

function showOperationLogError(error) {
    const notice = q("#operationAuditNotice");
    notice.hidden = false;
    notice.textContent = error.message;
}

function setupNavigation() {
    qa(".module-nav button").forEach(button => {
        button.addEventListener("click", () => {
            qa(".module-nav button").forEach(item => item.classList.remove("active"));
            button.classList.add("active");
            qa(".page").forEach(page => page.classList.toggle("active", page.dataset.page === button.dataset.view));
            if (button.dataset.view === "records") loadRecords().catch(() => {});
            if (button.dataset.view === "alarms") loadAlarms().catch(() => {});
            if (button.dataset.view === "operation-logs") loadOperationLogs().catch(showOperationLogError);
            if (button.dataset.view === "users") loadUsers().catch(showUserError);
            if (button.dataset.view === "values") q("#valueChannelStrip button.active")?.click();
            if (button.dataset.view === "shaft-curves") q("#shaftCurveTabs .curve-tab.active")?.click();
            if (button.dataset.view === "main-curves") q("#mainCurveTabs .curve-tab.active")?.click();
        });
    });
    const requestedView = new URLSearchParams(location.search).get("view");
    const requestedButton = requestedView && q(`.module-nav button[data-view="${requestedView}"]`);
    if (requestedButton && !requestedButton.hidden) requestedButton.click();
}

function selectAlarmGroup(group) {
    alarmGroup = group;
    alarmPage = 1;
    const titles = { ACTIVE: "活动报警", PROCESSING: "处理中报警", CLOSED: "已关闭报警" };
    q("#alarmTableTitle").textContent = titles[group];
    qa("[data-alarm-group]").forEach(button => {
        const active = button.dataset.alarmGroup === group;
        button.classList.toggle("active", active);
        button.setAttribute("aria-selected", String(active));
    });
    return loadAlarms();
}

function setupAuthenticatedActions() {
    q("#saveSettingsButton").addEventListener("click", saveSettingsConfig);
    q("#changePasswordButton").addEventListener("click", () => {
        q("#changePasswordForm").reset();
        setDialogMessage("changePasswordMessage", "");
        q("#changePasswordDialog").showModal();
    });
    q("#logoutButton").addEventListener("click", async () => {
        await apiFetch("/logout", {
            method: "POST",
            headers: { [sessionContext.csrfHeaderName]: sessionContext.csrfToken }
        });
        location.href = "/login?logout";
    });
    q("#refreshUsersButton").addEventListener("click", () => loadUsers()
            .then(() => showUserNotice("success", "用户列表已刷新。"))
            .catch(showUserError));
    q("#openCreateUserDialogButton").addEventListener("click", () => openCreateUserDialog()
            .catch(showUserError));
    q("#createUserForm").addEventListener("submit", createUser);
    q("#editUserRolesForm").addEventListener("submit", updateUserRoles);
    q("#resetUserPasswordForm").addEventListener("submit", resetUserPassword);
    q("#changePasswordForm").addEventListener("submit", changeOwnPassword);
    qa("[data-dialog-close]").forEach(button => button.addEventListener("click", () => button.closest("dialog").close()));
    q("#manualModeButton").addEventListener("click", () => sendControlCommand(
            selectedChannelState().mode === "MANUAL" ? "MANUAL_DISCONNECT" : "MANUAL_CONNECT")
            .catch(showControlError));
    q("#autoModeButton").addEventListener("click", () => sendControlCommand(
            selectedChannelState().mode === "AUTO" ? "AUTO_DISCONNECT" : "AUTO_CONNECT")
            .catch(showControlError));
    q("#zeroDisplacementButton").addEventListener("click", () => sendControlCommand("ZERO_DISPLACEMENT")
            .then(() => q('[data-reading="displacement"]').textContent = "0.00")
            .catch(showControlError));
    q("#manualStartButton").addEventListener("click", () => sendControlCommand("MANUAL_ENABLE")
            .catch(showControlError));
    q("#autoStartButton").addEventListener("click", () => sendControlCommand("AUTO_ENABLE")
            .catch(showControlError));
    q("#manualAscendButton").addEventListener("click", () => sendControlCommand("MANUAL_ASCEND", {
        targetDisplacementMm: null
    }).catch(showControlError));
    q("#manualDescendButton").addEventListener("click", () => sendControlCommand("MANUAL_DESCEND")
            .catch(showControlError));
    q("#manualQuickReleaseButton").addEventListener("click", () => sendControlCommand("MANUAL_QUICK_RELEASE")
            .catch(showControlError));
    q("#manualPauseButton").addEventListener("click", () => sendControlCommand(
            selectedChannelState().paused ? "MANUAL_RESUME" : "MANUAL_PAUSE").catch(showControlError));
    q("#manualStopButton").addEventListener("click", () => sendControlCommand("MANUAL_STOP")
            .catch(showControlError));
    q("#startAutoTestButton").addEventListener("click", () => sendControlCommand("AUTO_TEST_START")
            .catch(showControlError));
    q("#autoQuickReleaseButton").addEventListener("click", () => q("#autoQuickReleaseDialog").showModal());
    q("#confirmAutoQuickReleaseButton").addEventListener("click", () => {
        q("#autoQuickReleaseDialog").close();
        sendControlCommand("AUTO_QUICK_RELEASE").catch(showControlError);
    });
    q("#autoPauseButton").addEventListener("click", () => sendControlCommand(
            selectedChannelState().paused ? "AUTO_RESUME" : "AUTO_PAUSE")
            .catch(showControlError));
    q("#autoStopButton").addEventListener("click", () => sendControlCommand("AUTO_STOP")
            .catch(showControlError));
    q("#globalQuickReleasePauseButton").addEventListener("click", () => sendControlCommand(
            controlState.globalPaused ? "AUTO_RESUME" : "AUTO_PAUSE").catch(showControlError));
    q("#globalQuickReleaseStopButton").addEventListener("click", () => sendControlCommand("AUTO_STOP")
            .catch(showControlError));
    q("#refreshResultButton").addEventListener("click", () => loadCurrentResult()
            .catch(showValueResultError));
    q("#saveResultButton").addEventListener("click", () => saveCurrentValueResult()
            .catch(showValueResultError));
    q("#saveAdjustmentCoefficientButton").addEventListener("click", () => saveAdjustmentCoefficient()
            .catch(showValueResultError));
    q("#exportRecordsButton").addEventListener("click", () => { location.href = "/api/records/export"; });
    q("#exportCurveCsvButton").addEventListener("click", exportCurveCsv);
    q("#newTaskFromRecordsButton").addEventListener("click", () => q('.module-nav button[data-view="work"]').click());
    q("#recordPreviousPage").addEventListener("click", () => loadRecords(recordPage - 1).catch(showRecordError));
    q("#recordNextPage").addEventListener("click", () => loadRecords(recordPage + 1).catch(showRecordError));
    q("#recordSearch").addEventListener("input", () => {
        clearTimeout(recordSearchTimer);
        recordSearchTimer = setTimeout(() => loadRecords(1).catch(showRecordError), 250);
    });
    q("#refreshAlarmsButton").addEventListener("click", () => loadAlarms().catch(showAlarmError));
    q("#refreshOperationLogsButton").addEventListener("click", () => loadOperationLogs().catch(showOperationLogError));
    q("#queryOperationLogsButton").addEventListener("click", () => {
        operationLogPage = 1;
        loadOperationLogs().catch(showOperationLogError);
    });
    q("#resetOperationLogsButton").addEventListener("click", () => {
        for (const id of ["operationLogStart", "operationLogEnd", "operationLogOperator",
            "operationLogModule", "operationLogResult", "operationLogSource"]) q(`#${id}`).value = "";
        operationLogPage = 1;
        loadOperationLogs().catch(showOperationLogError);
    });
    q("#operationLogPreviousPage").addEventListener("click", () => {
        operationLogPage = Math.max(1, operationLogPage - 1);
        loadOperationLogs().catch(showOperationLogError);
    });
    q("#operationLogNextPage").addEventListener("click", () => {
        operationLogPage = Math.min(operationLogTotalPages, operationLogPage + 1);
        loadOperationLogs().catch(showOperationLogError);
    });
    qa("[data-alarm-group]").forEach(button => button.addEventListener("click", () =>
        selectAlarmGroup(button.dataset.alarmGroup).catch(showAlarmError)));
    q("#queryAlarmsButton").addEventListener("click", () => {
        alarmPage = 1;
        loadAlarms().catch(showAlarmError);
    });
    q("#resetAlarmFiltersButton").addEventListener("click", () => {
        for (const id of ["alarmKeyword", "alarmLevel", "alarmStartTime", "alarmEndTime"]) q(`#${id}`).value = "";
        alarmPage = 1;
        loadAlarms().catch(showAlarmError);
    });
    q("#alarmPreviousPage").addEventListener("click", () => {
        alarmPage = Math.max(1, alarmPage - 1);
        loadAlarms().catch(showAlarmError);
    });
    q("#alarmNextPage").addEventListener("click", () => {
        alarmPage = Math.min(alarmTotalPages, alarmPage + 1);
        loadAlarms().catch(showAlarmError);
    });
    q("#closeAlarmNotification").addEventListener("click", () => q("#alarmNotification").hidden = true);
    qa(".save-fit").forEach(button => {
        button.disabled = document.body.dataset.role !== "ADMIN";
        button.addEventListener("click", () => saveManualFit(button));
    });
    renderRunState();
}

function showControlError(error) {
    controlErrorMessage = error.message;
    controlErrorUntil = Date.now() + 4000;
    loadControlState().catch(() => {
        q("#runStateLabel").textContent = error.message;
    });
}

function showRecordError(error) {
    q("#recordCount").textContent = error.message;
}

function showAlarmError(error) {
    q("#alarmResultCount").textContent = error.message;
}

function showUserError(error) {
    showUserNotice("error", error.message);
}

function startClock() {
    const render = () => q("#clock").textContent = new Intl.DateTimeFormat("zh-CN", { hour: "2-digit", minute: "2-digit", second: "2-digit", hour12: false }).format(new Date());
    render();
    setInterval(render, 1000);
}

async function init() {
    window.addEventListener("pointerdown", armAlarmSound, { once: true });
    window.addEventListener("keydown", armAlarmSound, { once: true });
    // 报警监听优先建立，不能因其他页面数据初始化失败而失效。
    connectAlarmEvents();
    renderChannelSelectors();
    renderSettingsTabs();
    renderSettingsForm();
    renderValueChannelSelector();
    renderCurveTabs();
    bindTaskSearch();
    clearCurvePage(curvePages.shaftCurveTabs, "请选择通道和已完成测量任务");
    clearCurvePage(curvePages.mainCurveTabs, "请选择通道和已完成测量任务");
    await loadSession();
    await loadSettingsConfig();
    await loadControlState();
    const canEditCurve = document.body.dataset.role === "ADMIN";
    qa(".reset-fit").forEach(button => button.addEventListener("click", () => {
        if (!canEditCurve) return;
        // 只撤销当前页面未保存的拖动，原始端点已由所选任务的测量记录计算得出。
        q(`#${button.dataset.chart}`).resetFit?.();
    }));
    setupNavigation();
    setupAuthenticatedActions();
    await Promise.all([loadRecords(), loadAlarms()]);
    setInterval(() => loadControlState().catch(() => {}), 1000);
    startClock();
}

init().catch(error => {
    const notice = q("#settingsNotice");
    if (notice) showSettingsNotice("error", error.message);
});
