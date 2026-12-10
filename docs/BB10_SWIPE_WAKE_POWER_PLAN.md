# Zinwa P26 熄屏底部上滑唤醒（BB10 Swipe-to-Wake）待机功耗优化设计方案（v3.0）

> **状态**：架构设计已批准实施（v3.0 Final · 按推荐方案 Option A 定稿）
> **评审归档**：Opus 5.5 (High) 完整对抗评审报告见同目录 [BB10_SWIPE_WAKE_POWER_PLAN_REVIEW.md](BB10_SWIPE_WAKE_POWER_PLAN_REVIEW.md)（共识别 `1 CRITICAL / 4 HIGH / 6 MEDIUM / 7 LOW`，已在本版全部闭环修正）
> **适用设备**：Zinwa P26（`q30_v1`，黑莓 Passport 原装 `1440×1440` LTPS Hybrid In-Cell 屏幕 + Synaptics S3320T 触控 IC `0-0067` + MT6789 SCP SensorHub）
> **涉及仓库**（均位于 `p26-lab` 个人分支，**零上游仓库污染**）：
> - `kernel/xelex/mt6789`（`drivers/misc/mediatek/sensor/2.0/sensorhub/transceiver.c`、`drivers/input/touchscreen/mtk_touchscreen_hodafonehw/synaptics_dsx/`）
> - `frameworks/base`（`services/core/java/com/android/server/policy/PhoneWindowManager.java`）
> - `device/xelex/P26`（`devicesettings/src/org/lineageos/settings/device/bb10/BB10UiSettingsFragment.java`、中英文 `strings.xml`）

---

## 1. 背景与根因总结（源码 + 固件二进制交叉定位）

Zinwa P26（`q30_v1`）复用了黑莓 Passport 原装 **1440×1440 LTPS Hybrid In-Cell 屏幕总成**（触控 IC 为 **Synaptics S3320T** `0-0067` + `passport_display.bin`，显示驱动为 In-Cell DDIC）。由于触控电极与液晶玻璃共用 VCOM 偏置与 TSYNC 同步信号，触控就绪态（`LP_ACTIVE`）下 DDIC 不能进入 `0x10`（`Sleep In`）或拉低复位脚 `GPIO 85 = 0`，必须维持在 **`0x11 Sleep Out` + `0x28 Display Off`**。

夜间平放床头待机大量耗电由以下 **5 个具体根因** 叠加造成：

| 编号 | 现状与真实代码/固件定位 | 功耗与体验影响 |
| :--- | :--- | :--- |
| **1. 默认 `mode=0` 整晚卡在 `LP_ACTIVE`**<br>([PhoneWindowManager.java](file:///home/wayne/LineageOS_P26/frameworks/base/services/core/java/com/android/server/policy/PhoneWindowManager.java#L839-L842), [BB10UiSettingsFragment.java](file:///home/wayne/LineageOS_P26/device/xelex/P26/devicesettings/src/org/lineageos/settings/device/bb10/BB10UiSettingsFragment.java#L72)) | 提交 `ebdfda3` / `f4b78f1fe` 将默认省电策略从 `300s` 强制迁移至 `0`（仅口袋与遮挡断电，平放常驻）。夜间屏幕朝上平放床头（距离传感器 `FAR`）时，**整晚 8~10 小时永不进入 `STATIONARY_DEEP_SLEEP`**，In-Cell DDIC 整晚维持 `0x11 Sleep Out`（内部振荡器、高压电荷泵、VCOM 放大器与 TCON 时序全开）。 | **+8 ~ 15+ mA 持续底电流**<br>（占夜间额外耗电 >80%） |
| **2. SCP 倾斜唤醒缺失 Wakeup Source + 固件无平放微震传感器 + 监听序号逻辑竞态**<br>([transceiver.c](file:///home/wayne/LineageOS_P26/kernel/xelex/mt6789/drivers/misc/mediatek/sensor/2.0/sensorhub/transceiver.c#L137-L156), [scp.img](file:///home/wayne/LineageOS_P26/vendor/xelex/P26/radio/scp.img)) | ① 反编译 `scp.img` 的 `scp_to_ap[]`（`0x78b3c`）与 `sensors.mt6789.so`（`SensorListV2`）确认：P26 实际编译 `CONFIG_MTK_SENSORHUB=m`（`sensorhub/transceiver.c`，未编译 `mtk_nanohub`）；`icm4n607_any_motion`（`scp_type=16`）仅供 SCP 内部 `tilt`（Type 22）、`wake`（Type 23）、`significant`（Type 17）、`step_detect`（Type 18）消费，**并未向 AP 导出 Type 25 (`PICK_UP`) 或 Type 30 (`MOTION_DETECT`)**；<br>② **内核唤醒锁遗漏 Bug**：`transceiver_wakeup_check()` 注释写明 `oneshot proximity tiledetect should wakeup source when data action`，但代码**漏写 `sensor_type == SENSOR_TYPE_TILT_DETECTOR`**（且 `hf_manager` 自身无 wakeup source），导致 AP 深度休眠期间 `tilt` 事件无法唤醒 AP，只能滞留在 `hf_manager` FIFO 中直到下一次其他中断唤醒才迟延送达；<br>③ **`TriggerEventListener` 序号捕获竞态**：主线程 `cancelTriggerSensorImpl` 完成后读取 `slot.armSeq` 期间，若 `PolicyHandler` 恰好完成 `disarm + re-arm`，主线程会捕获新 `armSeq` 并把有效的新注册误标为 `armed = false`。 | 深度休眠后拿起/倾斜无法及时唤醒 AP 重武装触控，迫使此前默认策略退化为 `mode=0` 整晚常驻 |
| **3. `STATIONARY_DEEP_SLEEP` 常开距离传感器导致红外功耗与深夜温漂误唤醒循环**<br>([PhoneWindowManager.java](file:///home/wayne/LineageOS_P26/frameworks/base/services/core/java/com/android/server/policy/PhoneWindowManager.java#L4586-L4660)) | 在 `STATIONARY_DEEP_SLEEP` 期间，DDIC 已处于 `GPIO 85 = 0` 断电复位态，继续保持 `hx32062se_ps` 注册不仅整晚持续消耗红外 LED 脉冲电流，且一旦夜间温漂触发 `NEAR` 归零复校：① 复校后回 `FAR` 会命中第 4597 行 `enterBB10LpActiveOnHandler("stationary-proximity-FAR")` 直接拉起 DDIC；② 若漂移持续超过 300ms 复校进入 `POCKET_DEEP_SLEEP`（`proximity-NEAR-recalib-confirmed`），后续温漂回落上报 `FAR` 同样会在 `POCKET` 分支无条件拉起 DDIC，甚至整夜循环复校唤醒 AP！ | 半夜温漂把 DDIC 从复位态反向拉回 `0x11` 高耗电态 + 整夜红外脉冲与复校唤醒 |
| **4. S3320T `F01` Doze 参数未核查调优 + `reinit_device` 遗漏 `F12_2D_CTRL20`**<br>([synaptics_dsx_core.c](file:///home/wayne/LineageOS_P26/kernel/xelex/mt6789/drivers/input/touchscreen/mtk_touchscreen_hodafonehw/synaptics_dsx/synaptics_dsx_core.c#L3802-L3835)) | ① `synaptics_rmi4_sensor_doze()` 仅写 `F01 = NORMAL_OPERATION \| NO_SLEEP_OFF`，尚未读取核查 `passport_display.bin` NVM 默认 `orig_doze_interval / wakeup_threshold / doze_holdoff` 及可调收益；<br>② **既有恢复缺陷**：`synaptics_rmi4_reinit_device()` 虽通过 `f12_set_enables` 恢复了 `CTRL28`，但**遗漏了仅在 `f12_init()` 写入的 `F12_2D_CTRL20 = {1, 1, 0}`**，影响 ESD 恢复与 `rst_changed > 0` 暗屏重武装的一致性。 | `LP_ACTIVE` 窗口期触控扫描占空比与恢复一致性待收敛 |
| **5. 多用户 `USER_CURRENT` 混用、共享 `IoThread` 长时间阻塞与 UI 线程 sysfs 竞态**<br>([PhoneWindowManager.java](file:///home/wayne/LineageOS_P26/frameworks/base/services/core/java/com/android/server/policy/PhoneWindowManager.java#L3852-L3917), [BB10UiSettingsFragment.java](file:///home/wayne/LineageOS_P26/device/xelex/P26/devicesettings/src/org/lineageos/settings/device/bb10/BB10UiSettingsFragment.java#L815-L868)) | ① `PhoneWindowManager` 与 `BB10UiSettingsFragment` 混用 `userId` 与 `UserHandle.USER_CURRENT`；<br>② sysfs 暗屏唤醒在 `system_server` 全局共享 `IoThread` 上同步执行 `160ms+ mdelay/msleep` 及 `3 × 200ms` 重试，阻塞系统其他 I/O 任务；<br>③ `BB10UiSettingsFragment.syncSwipeWakeupNode()` 在 UI 主线程裸写 sysfs，且 `mBB10SwipeWakeSysfsUnavailable` 遇单次早期 `ENOENT` 会永久锁存死锁。 | 多用户串扰、`system_server` `IoThread` 抖动、设置变更无谓持 `3000ms` IO WakeLock |

---

## 2. 对标黑莓原生 BB10 的架构设计

由于 P26 硬件上不存在平放桌面 `< 25°` 不拿起的微震唤醒传感器，若白天亮光下短短 5 分钟就切入 `STATIONARY_DEEP_SLEEP`，平放办公桌不拿起来单指滑屏幕就会失效；而**在夜间关灯睡觉（暗光 `lux <= 3.0f`）或长时间无人值守（30 分钟）场景下，用户查看手机必然伴随拿起/倾斜机身（触发修复后的 `WAKE_GESTURE` / `TILT_DETECTOR` / `SIGNIFICANT_MOTION`）**。

因此，我们采用最贴合黑莓原生 BB10 体感与真实硬件物理边界的 **「日夜光感自适应 + 充电桌面免断电 + 修复 SCP 唤醒链路 + 静止深睡零红外温漂」** 架构：

1. **推荐默认策略升级为「智能日夜省电（`1800s` 日间窗口 / `60s` 暗光快睡）」**：
   - **口袋 / 皮套 / 扣放桌面（`hx32062se_ps` `NEAR`）**：`0.35s / 0.8s` 立即切入 `POCKET_DEEP_SLEEP`（DDIC `GPIO 85 = 0` 硬件复位 + S3320T `SENSOR_SLEEP`），掏出（`FAR`）**0 ms** 瞬时启动暗屏重武装。
   - **充电 / 外接电源连接时（`isPowered`）**：插线置于桌面或床头支架充电时无电池耗电焦虑，自动保持 `LP_ACTIVE` 平放随时可滑（不触发静止超时断电；扣放或入袋遮挡 `NEAR` 仍正常进入 `POCKET_DEEP_SLEEP` 防误触）。拔掉充电器后自动重新计时并做一次单次 ALS 采样。
   - **夜间暗光环境（单次持锁 ALS 采样 `lux <= 3.0f`）**：静止超时自动收敛至 **`60 秒`**！关灯放床头 1 分钟即拉低 DDIC `GPIO 85 = 0`、切换 S3320T 至 `F01 SENSOR_SLEEP`（`~20~35 µA`），并**注销 `hx32062se_ps` 距离传感器**（彻底归零红外 LED 脉冲电流与半夜温漂唤醒风险），**整晚剩余 7 小时 59 分钟 0 闹钟、0 温漂唤醒**（仅保留面板 `VCI/IOVCC` 硬件复位静态漏电，实机量化验收）；半夜或清晨拿起手机看时间时，`WAKE_GESTURE` / 修复后的 `TILT_DETECTOR` 唤醒 AP，经 `100ms` 距离防误触校验后执行 `~160ms` DDIC 暗屏初始化（背光为 0 不闪屏；含传感器检测窗口的端到端拿起重武装时延约 **`0.5 ~ 2.0s`**），落指下边框顺畅 1:1 掀帘。
   - **“先锁屏放床头、后关卧室灯”场景全覆盖**：在亮光 `LP_ACTIVE` 窗口（`1800s` = 30 分钟）期间，于第 15 分钟（`900s`，`180s` 合并窗口）执行一次 `PHASE_MID_RECHECK` 单次 ALS 复核——一旦发现房间已关灯（`lux <= 3.0f`），60 秒内立即转入 `STATIONARY_DEEP_SLEEP`；即便开着床头夜灯睡觉（`lux > 3.0f`），满 **30 分钟** 无交互后同样转入 `STATIONARY_DEEP_SLEEP`！若单次 ALS 采样超时（`AMBIENT_UNKNOWN`），不静默假定亮光 30 分钟，而是安排 **`300s`（5 分钟）** 复核点重试一次。
   - **白天办公桌亮光场景（`lux > 3.0f`）**：每次熄屏或交互后享有长达 **30 分钟** 的 `LP_ACTIVE` 平放零死角响应，完全不拿起来单指轻滑下边框也能 0ms 掀帘。
2. **保留完整的用户可选档位**：
   - `1800`（**默认推荐**：智能日夜省电：暗光 1 分钟 / 亮光 30 分钟断电，充电常驻，拿起即醒）
   - `300`（均衡省电：暗光 1 分钟 / 亮光 5 分钟断电，充电常驻，拿起即醒）
   - `120`（极致省电：暗光 1 分钟 / 亮光 2 分钟断电，充电常驻，拿起即醒）
   - `0`（仅口袋与遮挡断电：全天平放常驻）
   - `-1`（始终就绪：不省电）

```mermaid
stateDiagram-v2
    [*] --> INACTIVE: 亮屏 / 功能关闭
    INACTIVE --> LP_ACTIVE: startedGoingToSleep\n(finishedGoingToSleep 持独立 BB10AlsSample 锁做 750ms 单次 ALS)
    LP_ACTIVE --> LP_ACTIVE: 900s(亮光) / 300s(未知) PHASE_MID_RECHECK\n单次 ALS 复核重算剩余超时 (充电时暂停静止超时)
    LP_ACTIVE --> POCKET_DEEP_SLEEP: Proximity NEAR 防抖确认 (0.35s/0.8s)\n[DDIC GPIO85=0, S3320T Sleep, 保留 PS + 退避 Tilt]
    LP_ACTIVE --> STATIONARY_DEEP_SLEEP: PHASE_FINAL_SLEEP 超时到达\n(暗光 <=3 lux: 60s / 亮光 >3 lux: 1800s 或 300s/120s)\n[DDIC GPIO85=0, S3320T Sleep, 注销 PS 消除红外与温漂, 0 后续闹钟]
    POCKET_DEEP_SLEEP --> LP_ACTIVE: Proximity FAR (非温漂来源: 掏出口袋 0ms 重武装 + 单次 ALS)
    POCKET_DEEP_SLEEP --> VERIFYING_PROXIMITY: Tilt / WakeGesture 防漂移复核 (带指数退避)
    STATIONARY_DEEP_SLEEP --> VERIFYING_PROXIMITY: 修复后的 Tilt / WakeGesture / SigMotion / Step\n(动态开启 PS 做 100ms 防口袋误触校验)
    VERIFYING_PROXIMITY --> LP_ACTIVE: Proximity FAR (~160ms DDIC 暗屏重武装 + 单次 ALS)
    VERIFYING_PROXIMITY --> POCKET_DEEP_SLEEP: Proximity NEAR (确认处于包内/口袋移动)
```

---

## 3. 分阶段实施细则（Phased Implementation Plan）

### Phase 1：修复 SCP 唤醒链路、独立锁 ALS 日夜自适应、零温漂深睡与专用 I/O 线程

#### 1.1 修复 MTK SensorHub 内核 `SENSOR_TYPE_TILT_DETECTOR` 唤醒锁遗漏
- **修改文件**：[transceiver.c](file:///home/wayne/LineageOS_P26/kernel/xelex/mt6789/drivers/misc/mediatek/sensor/2.0/sensorhub/transceiver.c#L137-L156)（仓库 `kernel/xelex/mt6789`，分支 `p26-lab`）
- **具体修改**：
  - 在 `transceiver_wakeup_check()` 的 `DATA_ACTION` 判断中补入 `sensor_type == SENSOR_TYPE_TILT_DETECTOR`，确保 Linux `suspend-to-RAM` 期间 SCP `tilt` 事件触发 `__pm_wakeup_event(dev->wakeup_src, 250)` 立即唤醒 AP 投递，不再滞留于 `hf_manager` FIFO。
  - **全局影响说明（零副作用基线的有意合规例外）**：`SENSOR_TYPE_TILT_DETECTOR`（Type 22）在 AOSP Sensors HAL 规范中定义为标准 **wake-up 传感器**。此修复对系统所有 `TILT_DETECTOR` 订阅者（如 Doze 抬手亮屏等）统一生效，属于修复 MTK BSP 违背唤醒契约的通用内核缺陷；当无客户端订阅 `TILT_DETECTOR` 时（如关闭 BB10 上滑且关闭系统抬手唤醒），SCP 根本不激活 `tilt` 算法，耗电与基线 100% 一致。

#### 1.2 修复 `TriggerEventListener` 序号逻辑竞态、温漂误唤醒闭环与口袋步行退避
- **修改文件**：[PhoneWindowManager.java](file:///home/wayne/LineageOS_P26/frameworks/base/services/core/java/com/android/server/policy/PhoneWindowManager.java)（仓库 `frameworks/base`，分支 `p26-lab`）
- **具体修改**：
  1. **每次 `arm()` 绑定独立 `TriggerEventListener` 实例消除序号竞态（修正 `M1`）**：
     - `SystemSensorManager` 的 `synchronized (mTriggerListeners)` 虽已提供 JMM 可见性保证，但主线程在 `cancelTriggerSensorImpl` 返回后读取可变 `slot.armSeq` 存在跨线程重武装逻辑竞态；
     - 改为在 `BB10MotionSensorSlot.arm()` 每次注册时递增 `final int expectedSeq = ++armSeq` 并构造持有 `expectedSeq` `final` 字段的专用 `TriggerEventListener` 实例，回调投递到 `PolicyHandler` 后严格比对 `this.armSeq == expectedSeq` 才清零 `armed = false`。
     - 将 `WAKE_GESTURE_ENABLED` 读取统一修正为 `currentUserId`；`mBB10StandbyState` 明确为 `PolicyHandler` 单线程权威读写（跨线程入口统一直接 `mHandler.post` 由 Handler 求值，不依赖非原子的“先读状态再 post”检查）；保留 `TYPE_MOTION_DETECT` / `TYPE_PICK_UP_GESTURE` 空安全探测（仅在非 `null` 时用于 `STATIONARY_DEEP_SLEEP`）。
  2. **彻底根除 `STATIONARY_DEEP_SLEEP` 距离传感器红外耗电与温漂唤醒循环（修正 `H2`）**：
     - **核心策略（推荐默认方案 Option A）**：进入 `enterBB10StationaryDeepSleepOnHandler()` 时调用 `unregisterBB10ProximityOnHandler()` **注销 `hx32062se_ps`**！既然 `STATIONARY_DEEP_SLEEP` 与 `POCKET_DEEP_SLEEP` 下 DDIC 与 S3320T 均已断电休眠，静止深睡期间保持距离传感器常开没有任何省电收益，注销后可**同时消灭红外 LED 夜间持续脉冲耗电与一切 `STATIONARY -> recalib / POCKET -> FAR -> LP_ACTIVE` 半夜温漂误唤醒路径**。当用户拿起或移动手机触发运动传感器时，复用现有 `!wasProxRegistered -> BB10_STANDBY_STATE_VERIFYING_PROXIMITY`（`100ms` 快速校验）路径：若 `FAR` 则立即进入 `LP_ACTIVE` 暗屏重武装；若 `NEAR`（在背包/口袋中晃动）则转入 `POCKET_DEEP_SLEEP`。
     - **双重纵深防御**：同时保留 `onBB10ProximitySensorChangedOnHandler()` 入口快照守卫（`wasKnown / wasNear / wasRecalibVerify`）以及 `mBB10PocketEnteredViaDrift` 标记（若任何路径经温漂复校进入 `POCKET_DEEP_SLEEP`，后续收到 `FAR` 时只退回 `STATIONARY_DEEP_SLEEP` 而不拉起 DDIC）。
  3. **口袋态 `POCKET_DEEP_SLEEP` 运动复核指数退避（修正 `M4`）**：
     - Phase 1.1 修复 `TILT_DETECTOR` 唤醒后，揣在裤兜步行或坐下会频繁触发 `tilt`。将 `POCKET_DEEP_SLEEP` 下的运动防漂移复核最小间隔从固定 `1500ms` 升级为**指数退避**（连续复核仍确认 `NEAR` 时，冷却间隔按 `1.5s -> 3s -> 6s -> 15s -> 30s -> 60s` 递增；一旦距离传感器真实变为 `FAR` 或亮屏交互则立即清零退避计数），防止步行期间频繁唤醒 AP 重启距离传感器。

#### 1.3 独立 `BB10AlsSample` WakeLock、单次 `750ms` ALS 判定与显式双阶段静止闹钟状态机
- **修改文件**：[PhoneWindowManager.java](file:///home/wayne/LineageOS_P26/frameworks/base/services/core/java/com/android/server/policy/PhoneWindowManager.java)
- **具体修改**：
  1. **新建专用 `PhoneWindowManager:BB10AlsSample` WakeLock + 升级 `BB10SensorEval` 为 Deadline-Max 语义（修正 `C1`）**：
     - **严禁复用共享的 `mBB10SensorEvalWakeLock`**（现有代码中有 13+ 处基于 `!mBB10PocketDebounceScheduled && !mBB10MotionVerifyScheduled` 的释放点，且非引用计数锁每次 `acquire(timeout)` 会直接覆盖缩短已有超时，会导致 ALS 采样中途掉锁被休眠冻结、监听泄漏整晚）！
     - 新建独立非引用计数锁 `mBB10AlsSampleWakeLock`（tag: `"PhoneWindowManager:BB10AlsSample"`，由 `mBB10AlsWakeLockGuard` 保护）：
       - 在 `finishedGoingToSleep()` 返回前（Notifier 线程同步点），**仅当 `mSystemReady && mBB10SwipeToWakeEffective && mBB10SwipeWakePowerModeSec > 0 && !isBB10DevicePluggedOnEntry()` 时**预持 `mBB10AlsSampleWakeLock.acquire(BB10_ALS_SAMPLE_TIMEOUT_MS + 200L)`（`950ms`）；
       - 在 `startBB10AlsSampleOnHandler()` 成功 `registerListener` 时刷新持有 `950ms`（统一覆盖 `finishedGoingToSleep`、暗屏重入 `LP_ACTIVE`、拔掉充电器以及中期复核 `OnAlarmListener` 回调）；
       - **唯一释放入口**严格限定在：① `evaluateBB10StandbyOnHandler("finishedGoingToSleep")` 判定本次无需启动 ALS 采样时；② `startBB10AlsSampleOnHandler()` 无传感器或 `registerListener` 返回 `false` 时；③ ALS 采样拿到有效帧完成解绑时；④ ALS 采样 `750ms` 超时回调解绑时；⑤ `cancelBB10AlsSampleOnHandler()`（由 `teardown` / `enterPocket` / `enterStationary` / `ALWAYS_READY` 对称调用）时。现有 13 处 `SensorEval` 释放点完全不触碰该锁！
     - 顺带加固现有 `acquireBB10SensorEvalWakeLock(timeoutMs)`：记录 `mBB10SensorEvalWakeLockDeadlineElapsedMs`，**仅当 `!wl.isHeld() || now + timeoutMs > deadline` 时才重新 `wl.acquire(timeoutMs)`**，杜绝短锁覆盖长锁（如 `1100ms` 口袋防抖锁）。
  2. **`750ms` 采样窗口、`AMBIENT_UNKNOWN` 超时回退与背光余晖防护（修正 `M2`）**：
     - AOSP Sensors HAL 要求 `ON_CHANGE` 传感器在激活后立即上报首帧（`SensorService` 仅在其他客户端已激活 `TYPE_LIGHT` 时才会立即回放当前激活周期的最近缓存帧），真正的工程风险是：① `hx32062se_als` 首帧积分 + SCP IPI 投递耗时超过 `350ms`；② 其他客户端恰好持有 `TYPE_LIGHT` 时回放了熄屏前背光余晖缓存帧。
     - 将 `BB10_ALS_SAMPLE_TIMEOUT_MS` 放宽至 **`750L`（`750ms`）**，`mIsGoingToSleep == true` 期间不采样，待 `finishedGoingToSleep()` 背光归零后记录 `mBB10AlsSampleStartNanos = SystemClock.elapsedRealtimeNanos()` 启动：
       - 若收到 `lux <= 3.0f`：立即判定 `mBB10AmbientDarkState = AMBIENT_DARK` 并解绑释放 `BB10AlsSample` 锁；
       - 若收到 `lux > 3.0f` 且 `event.timestamp < mBB10AlsSampleStartNanos`：视为熄屏前陈旧亮光帧忽略，继续等待新帧至 `750ms`；若收到 `event.timestamp >= mBB10AlsSampleStartNanos` 的 `> 3.0f` 新帧（或超时前仅收到过陈旧亮光帧且已过背光衰减期），判定为 `AMBIENT_BRIGHT` 并立即解绑；
       - 若 `750ms` 超时且**一帧事件都未收到**：置为 **`mBB10AmbientDarkState = AMBIENT_UNKNOWN`**（递增 `mBB10AlsTimeoutCount`），绝不静默等同于 `1800s` 亮光，而是由闹钟调度器安排 **`300s`（5 分钟）** 早期复核点重试！同时在 `dumpsys window policy` 中输出 `alsFirstFrameLatencyMs` 与 `alsTimeoutCount`。
  3. **显式 `mBB10LpActiveEnterElapsedMs` 计时基线与双阶段静止闹钟入口 `rescheduleBB10StationaryAlarmOnHandler()`（修正 `H1`, `L5`）**：
     - 新增状态字段：
       - `mBB10LpActiveEnterElapsedMs`：**仅在从非 `LP_ACTIVE` 状态进入 `LP_ACTIVE`（或熄屏会话起点 / 充电器拔出时刻）记录 `SystemClock.elapsedRealtime()`**；在已处于 `LP_ACTIVE` 期间因 `updateSettings`、`wakeGestureChanged` 等触发幂等 `evaluate` 时**保留该起点不重置**，防止把已收敛到 `60s` 的暗光闹钟冲回 `1800s`！
       - `mBB10StationaryAlarmPhase`：`PHASE_NONE (0)`、`PHASE_MID_RECHECK (1)`、`PHASE_FINAL_SLEEP (2)`，以及 `mBB10MidRecheckDone` 布尔标记。
     - 所有静止闹钟的设置与更新（`enterBB10LpActiveOnHandler`、`evaluate` 的 `LP_ACTIVE` 分支、ALS 采样回调完成/超时、充电状态变化）**100% 统一收敛至单一方法 `rescheduleBB10StationaryAlarmOnHandler(String reason)`**：
       - 若当前外接电源充电中（`isPowered == true`）或 `modeSec <= 0`：取消静止闹钟（`PHASE_NONE`），维持桌面 `LP_ACTIVE` 常驻；
       - 计算 `elapsedSec = max(0, (nowElapsed - mBB10LpActiveEnterElapsedMs) / 1000)`，`targetTotalSec = (mBB10AmbientDarkState == AMBIENT_DARK) ? Math.min(modeSec, 60) : modeSec`，`remainingSec = targetTotalSec - elapsedSec`（若 `<= 0` 则立即转入 `STATIONARY_DEEP_SLEEP`）；
       - 阶段决策（无空窗兜底）：
         1. 在 `ALS` 仍在采样中（`mBB10AlsSampling == true`）时，先按 `remainingSec` 挂上 `PHASE_FINAL_SLEEP` 兜底闹钟（保证哪怕无光感硬件也绝无悬空 `LP_ACTIVE`）；
         2. 采样得出 `AMBIENT_DARK` 后，重排为 `Math.min(remainingSec, 60)` 秒后的 `PHASE_FINAL_SLEEP`；
         3. 采样超时为 `AMBIENT_UNKNOWN` 且 `remainingSec > 300 && !mBB10MidRecheckDone` 时，排 `300s`（窗口 `60s`）的 `PHASE_MID_RECHECK`；
         4. 采样得出 `AMBIENT_BRIGHT` 且 `remainingSec > 900 && !mBB10MidRecheckDone` 时，排 `Math.min(900, remainingSec - 60)` 秒（窗口 `180s`）的 `PHASE_MID_RECHECK`；其余情况排 `remainingSec` 秒后的 `PHASE_FINAL_SLEEP`。
     - 在 `onBB10StationaryAlarmFiredOnHandler()` 中显式分支：
       - 若 `phase == PHASE_MID_RECHECK`：置 `mBB10MidRecheckDone = true`，**先立即排好剩余 `remainingSec` 的 `PHASE_FINAL_SLEEP` 兜底闹钟**，再调用 `startBB10AlsSampleOnHandler("mid-recheck")`（内部持 `BB10AlsSample` 锁防冻结）；
       - 若 `phase == PHASE_FINAL_SLEEP`：直接调用 `enterBB10StationaryDeepSleepOnHandler("stationary-timeout")`，此后 **0 后续闹钟**。

#### 1.4 多用户隔离、设置迁移策略（`migrated_v3`）、专用 `BB10StandbyIo` 线程与完整 UI 文案清单
- **修改文件**：
  - [PhoneWindowManager.java](file:///home/wayne/LineageOS_P26/frameworks/base/services/core/java/com/android/server/policy/PhoneWindowManager.java)
  - [BB10UiSettingsFragment.java](file:///home/wayne/LineageOS_P26/device/xelex/P26/devicesettings/src/org/lineageos/settings/device/bb10/BB10UiSettingsFragment.java)
  - [values/strings.xml](file:///home/wayne/LineageOS_P26/device/xelex/P26/devicesettings/res/values/strings.xml) 与 [values-zh-rCN/strings.xml](file:///home/wayne/LineageOS_P26/device/xelex/P26/devicesettings/res/values-zh-rCN/strings.xml)
- **具体修改**：
  1. **专用 `HandlerThread("BB10StandbyIo")` 替代全局 `IoThread` + 移除永久 `SysfsUnavailable` 锁存（修正 `M6`, `L3`）**：
     - 新建惰性初始化的专用后台线程 `HandlerThread("BB10StandbyIo")`，将 `mSyncBB10SwipeToWakeSysfsRunnable` 从 `system_server` 共享 `IoThread` 迁出，彻底避免 `160ms+ mdelay/msleep` 与 `3 × 200ms` 重试阻塞系统全局 I/O 队列；
     - 移除 `BB10UiSettingsFragment.syncSwipeWakeupNode()` 的 UI 主线程裸写 sysfs，并移除 `SettingsObserver` 对 `bb10_swipe_wake_power_mode` 的无条件 `scheduleBB10SwipeToWakeSysfsSync()` 触发；
     - 将 `mBB10SwipeWakeSysfsUnavailable = true` 永久死锁改为**有限退避重探测**（若早期启动节点尚未就绪返回 `null`，在后续熄屏周期允许重新探测路径，不永久封死 sysfs 同步）。
  2. **多用户统一 `userId` 与无竞态 `migrated_v3` 写入顺序（修正 `M3`）**：
     - 全链路统一使用 `userId` / `context.getUserId()` 替代 `UserHandle.USER_CURRENT`；
     - `BB10UiSettingsFragment.writeBB10SwipeWakePowerMode()` 必须在写入 `bb10_swipe_wake_power_mode` **之前**先写入 `bb10_swipe_wake_power_mode_migrated_v3 = 1`；`PhoneWindowManager` 执行迁移写入前二次重读确认 `migrated_v3 == 0`，彻底消除并发覆盖竞态。
     - **存量 `"0"` 迁移策略（已确认采用推荐方案 A）**：因历史 `v2` 无条件写入了 `migrated_v2 = 1` 且旧 UI 将 `"0"` 标为“推荐”，在 `migrated_v3 == 0` 时：对 `null`（直接使用默认 `1800` 不脏写 DB，仅置 `migrated_v3 = 1`）及已存 `"0"` 一次性迁移至 `1800` 并置 `migrated_v3 = 1`（保留用户主动选过的 `-1 / 120 / 300 / 900` 不动；若用户此后在设置中重新点选 `0`，因 `migrated_v3 == 1` 将永久保留）。
  3. **完整 UI 字符串与旧档位摘要兼容清单（修正 `L2`）**：
     - 在 [values/strings.xml](file:///home/wayne/LineageOS_P26/device/xelex/P26/devicesettings/res/values/strings.xml) 与 [values-zh-rCN/strings.xml](file:///home/wayne/LineageOS_P26/device/xelex/P26/devicesettings/res/values-zh-rCN/strings.xml) 中同步新增 `bb10_swipe_wake_power_mode_1800`（标注“推荐 / Recommended”），并将 `bb10_swipe_wake_power_mode_0` 文案中的“（推荐）/ (Recommended)”移除；
     - 在 `BB10UiSettingsFragment.resolveSwipeWakePowerModeSummary()` 中新增 `case 1800:` 分支，同时**保留历史 `case 900:` 的友好摘要回退显示**（避免曾手选 `900s` 的存量用户升级后看到生硬的 `"Custom: 900 s"`）。

---

### Phase 2：补齐 `F12_2D_CTRL20` 重置恢复 + S3320T `F01` Adjustable Doze 前置测量与安全调优

#### 2.1 修复既有 `synaptics_rmi4_reinit_device()` 遗漏 `F12_2D_CTRL20` Bug（由 Phase 3 提至 Phase 2，修正 `H4.6`）
- **修改文件**：[synaptics_dsx_core.c](file:///home/wayne/LineageOS_P26/kernel/xelex/mt6789/drivers/input/touchscreen/mtk_touchscreen_hodafonehw/synaptics_dsx/synaptics_dsx_core.c#L2997-L3005)
- **具体修改**：
  - `synaptics_rmi4_reinit_device()` 虽已通过 `synaptics_rmi4_f12_set_enables()` 恢复 `F12_2D_CTRL28`，但遗漏了仅在 `synaptics_rmi4_f12_init()` 中写入的 `F12_2D_CTRL20 = {1, 1, 0}`（报点模式配置）。抽取出 `synaptics_rmi4_f12_restore_ctrl20()` 并在 `reinit_device()` 中同步调用，一次性修复当前 ESD 恢复路径与 `rst_changed > 0` 暗屏重武装路径的寄存器一致性缺陷。

#### 2.2 `F01` Adjustable Doze 严谨基线管理、独立叶锁序列化与起滑余量补偿（修正 `H3`, `M5`, `L7`）
- **修改文件**：
  - [synaptics_dsx_core.h](file:///home/wayne/LineageOS_P26/kernel/xelex/mt6789/drivers/input/touchscreen/mtk_touchscreen_hodafonehw/synaptics_dsx/synaptics_dsx_core.h)
  - [synaptics_dsx_core.c](file:///home/wayne/LineageOS_P26/kernel/xelex/mt6789/drivers/input/touchscreen/mtk_touchscreen_hodafonehw/synaptics_dsx/synaptics_dsx_core.c)
- **关键工程约束与防回归设计**：
  1. **前置实机基线测量优先（拒绝无依据功耗宣称，修正 `M5`）**：
     - 在 `probe -> query_device` 首次读取 `passport_display.bin` NVM 默认值时，通过 `dev_info` 打印 `has_adj_doze`、`has_adj_doze_holdoff` 及原厂 `orig_doze_interval / orig_wakeup_threshold / orig_doze_holdoff`。刷入后先核查 dmesg 原厂基线（若原厂 `orig_doze_interval` 已 `>= 2`，则不虚报电流收益，仅按实测微调门限过滤静电误唤醒）。
  2. **叶锁 `rmi4_doze_mutex` 序列化与入口无条件失效（修正 `H3`, `L7`）**：
     - 因 `apply_gesture_state` 持 `input_dev->mutex` 调 `reinit_device`（内部持 `rmi4_reset_mutex` 再调 `sensor_doze`），而 `irq_work` 仅持 `rmi4_reset_mutex` 调 `reinit_device -> sensor_doze`、`suspend/resume` 持 `input_dev->mutex` 调 `sensor_doze/wake`，直接在 `sensor_doze` 内抢 `rmi4_reset_mutex` 会与 `reinit_device` 发生递归自死锁！
     - 因此新增**专用叶级互斥锁 `rmi4_doze_mutex`**（严格锁序：`standby_ctrl_mutex -> input_dev->mutex -> rmi4_reset_mutex -> rmi4_doze_mutex -> rmi4_io_ctrl_mutex`），所有对 `f01_doze_valid / f01_doze_tuned / orig_*` 及 F01 Doze 寄存器的读写均在 `rmi4_doze_mutex` 保护下执行；
     - 在 `synaptics_rmi4_query_device()` **最入口处**（任何 `flash_prog_mode` 分支或错误早退 `return retval` 之前）无条件置 `f01_doze_valid = false; f01_doze_tuned = false;`；仅在末尾 `!flash_prog_mode && !bdata->touchpad` 成功解析 `f01_query[1]`（BIT5/BIT6）并缓存三个寄存器的绝对地址（`f01_ctrl_base_addr + 1 + num_of_intr_regs`）与 `orig_*` 后才置 `f01_doze_valid = true`（并在注释中注明该原厂基线前提依赖 `q30_v1_factory.dts` 未配置 `pwr-reg-name`，`probe` 硬复位 `GPIO 152` 与 `reset_device` 软复位均保证读取时为 NVM 默认值）；
     - `synaptics_rmi4_sensor_doze()` 与 `synaptics_rmi4_sensor_wake()` 必须同时满足 `f01_doze_valid && !rmi4_data->flash_prog_mode && !bdata->touchpad` 才允许读写寄存器；`sensor_wake()` 只要 `f01_doze_tuned == true`（含 `LP_ACTIVE -> DEEP_SLEEP -> 电源键亮屏` 路径）即完整恢复 `orig_*`，全部写成功后才清零 `f01_doze_tuned = false`。
  3. **Doze 唤醒首帧延迟与起滑区边界补偿（修正 `M5`）**：
     - `20ms`（`lp_doze_interval = 2`）Doze 下的最坏首帧报点延迟为 `20ms (Doze 扫描) + 8~16ms (唤醒切 Active + 首个 2D 帧) = 28~36ms`，`500 mm/s` 快滑下首帧位移达 `14~18 mm`，恰好压在 `80%`（`y >= 1152`，底边 `16.0 mm`）临界线上；
     - 当 `f01_doze_tuned` 生效且 `target_doze_interval >= 2` 时，仅将暗屏手势**首帧落点阈值**从 `80%`（`1152 px`）适度放宽至 **`76%`（`1094 px`，底边 `19.2 mm`，可通过 `module_param` 调整）**，同时保持后续单调上行位移量（`TRIGGER_DY`）、最大横向偏移与超时门禁不变，兼顾 `500 mm/s` 极速盲滑 100% 捕获率与屏幕中上部防误触。

---

### Phase 3（暂缓合入主线 / 独立实验分支门控）：`GPIO 27` 物理断电与 S3320T 硬件 LPWG 探测

> **评审决策（采纳 Opus `H4`）**：鉴于 S3320T 在 `F01 SENSOR_SLEEP` 下静态电流本身仅 `~20~35 µA`，而物理拉低 `GPIO 27 = 0` 冷启动至少引入 `260ms + I2C` 硬延时（`power-delay-ms = 200` + `reset-delay-ms = 60`，会推迟暗屏重武装与电源键亮屏首帧触控响应 `300ms+`），**Phase 1~2 正式交付中不合入 `GPIO 27` 断电代码**。

若后续实机电流表证明确需在独立实验分支测试 `GPIO 27` 物理切电，必须同时满足以下 **5 项硬性架构门禁** 方可编写：
1. **严格全局锁序（严禁跨面板回调持任何 Touch Mutex）**：全局锁序固定为 `standby_ctrl_mutex -> input_dev->mutex -> rmi4_power_mutex -> rmi4_reset_mutex -> rmi4_doze_mutex -> rmi4_report_mutex / rmi4_irq_mutex`，**严禁在持有任何 touch mutex 期间调用 `mtk_panel_tch_set_gesture_active()`**（避免与 DRM `MTK_DISP_EARLY_EVENT_BLANK` 同步 `suspend()` 路径形成 ABBA 死锁）。
2. **显式校验面板 `GPIO 85 == 0` 真实落地**：因 `lcm_tch_unprepared_reset()` 在面板仍处于 `prepared / preparing / unpreparing` 时返回 `0` 而不拉低 `GPIO 85`，切电前必须显式校验面板已确认处于 `reset_low == true` 状态。
3. **全路径 `power_gpio_disabled` I2C 访问门控**：在底层 `reg_read / reg_write`、所有 sysfs 节点（`productinfo`、`f01_reset_store` 等）、`fw_update`、`exp_data` 及 `irq_work` 统一拦截 `power_gpio_disabled`，干净返回 `-ESHUTDOWN` 防止 I2C NACK 风暴或误触发 ESD 恢复。
4. **全引脚防倒灌 Pinctrl 切换**：断电期间必须将 **`I2C0`（`SDA/SCL`）与中断脚 `GPIO 9`（ATTN EINT 上拉）** 一并切换至 pull-down / 高阻 pinctrl 状态，阻断 `VIO18` 经 ESD 保护二极管倒灌芯片。
5. **实机探测 S3320T `F12` 硬件 LPWG**：可独立通过只读日志/寄存器实验验证 `F12_SWIPE_WAKEUP` 是否支持手指未抬起时中途触发中断，不影响主线稳定性。

---

## 4. 实机验证与交付门禁（Verification Matrix）

1. **快速模块部署（`p26-dev`）**：
   - `p26-dev kernel` 刷入内核改动（`transceiver.c` + `synaptics_dsx`）；
   - `p26-dev push services DeviceSettings --soft-reboot` 部署 Framework 与设置面板改动。
2. **核心对抗场景与量化指标实测清单**：
   - **S3320T 原厂 NVM Doze 基线核查**：开机抓取 `dmesg | grep -i doze` 记录 `passport_display.bin` 的 `has_adj_doze` 与 `orig_doze_*` 真实初值，据此确认 Phase 2 参数。
   - **夜间暗光 60s 断电 & ALS 首帧延迟观测**：关灯（`<= 3 lux`）平放熄屏 -> `dumpsys window policy` 核查 `BB10AlsSample` 锁在采样完成后立即释放（`alsSampling=false`），记录 `alsFirstFrameLatencyMs`（应 `< 750ms`）与 `alsTimeoutCount` -> **60s** 准时进入 `STATIONARY_DEEP_SLEEP`（`swipe_standby_active=0`, `GPIO 85=0`, `proximityRegistered=false`），`/sys/kernel/debug/wakeup_sources` 零残留活跃锁、无后续 `BB10` 待机闹钟。
   - **ALS 并发距离事件抗干扰测试（验证 `C1` 修复）**：熄屏后 `750ms` ALS 采样窗口内人为快速晃过距离传感器产生 `NEAR -> FAR` 事件，验证 `onBB10ProximitySensorChangedOnHandler` 绝不会提前释放 `BB10AlsSample` 锁，ALS 监听 100% 正常解绑无泄漏。
   - **“先锁屏后关灯” & 充电桌面常驻测试（验证 `H1`, `L5`）**：① 开灯锁屏平放 -> 关灯 -> 15 分钟 `PHASE_MID_RECHECK` 自动识别暗光并在 60s 内转入 `STATIONARY_DEEP_SLEEP`；② 插上充电器平放桌面 -> 确认维持 `LP_ACTIVE` 不进静止深睡，拔掉充电器后自动重跑 ALS 与静止超时。
   - **拿起端到端重武装时延 & 500 mm/s 快滑 1:1 掀帘测试（验证 `M4`, `M5`）**：在 `STATIONARY_DEEP_SLEEP` 下自然拿起手机，从日志精确测量 `SensorEvent.timestamp`（`TILT` / `WAKE_GESTURE`）到 `dark LP gesture re-armed` 的**端到端总时延**（目标预期 `0.5 ~ 2.0s`，其中 DDIC 初始化 `~160ms` 背光零闪烁），随后从底边快速上滑（含 `500 mm/s` 快滑）100% 触发唤醒并无缝接力 1:1 锁屏幕布。
   - **口袋步行 30 分钟唤醒计数测试（验证 `M4` 退避）**：手机揣入裤兜进入 `POCKET_DEEP_SLEEP` 后正常步行 30 分钟，统计 `dumpsys` / 内核日志中 `BB10` 运动复核唤醒次数，确认指数退避生效、无高频 `1.5s` 周期唤醒耗电；掏出口袋瞬间（`FAR`）仍 0ms 瞬时恢复上滑。
   - **亮屏零副作用与开关关闭基线测试**：① 经 `LP_ACTIVE -> STATIONARY_DEEP_SLEEP -> 电源键亮屏` 后确认 `orig_doze_*` 与 `F12_2D_CTRL20` 100% 恢复；② 关闭 BB10 UI 或熄屏上滑开关时，全链路零传感器注册、零 `BB10AlsSample` 预持锁、零闹钟调度。
