# BB10 Swipe-to-Wake 待机功耗方案 · Claude Opus 5.5 (High) 零上下文对抗评审报告

> **评审模型**：`Claude Opus 5.5 (High)`（`claude-opus-5-5-high`，通过本地 `agy --mode plan` 只读沙箱执行）
> **评审对象**：[BB10_SWIPE_WAKE_POWER_PLAN.md](BB10_SWIPE_WAKE_POWER_PLAN.md)（v2.1 初版 -> 已全部闭环合入 v3.0 定稿）
> **评审方式**：只读源码比对。范围：kernel SensorHub / Synaptics DSX / DRM panel / DTS、`PhoneWindowManager`、`DeviceSettings`，并延伸核对了 `SystemSensorManager`、`PowerManager.WakeLock`、`SensorService.cpp`、`AlarmManagerService`、`mtk_tpd.c`。
> **闭环状态**：全部 `1 CRITICAL / 4 HIGH / 6 MEDIUM / 7 LOW` 均已在 [BB10_SWIPE_WAKE_POWER_PLAN.md](BB10_SWIPE_WAKE_POWER_PLAN.md) v3.0 定稿中采纳修正（其中 `H2` 与 `M3` 均按推荐方案 Option A 拍板落地，`H4` Phase 3 `GPIO 27` 断电按建议暂不合入主线）。

---

## 1. 初版评审结论：**BLOCK**（v3.0 已完成全部修订闭环）

| 阶段 | 初审结论 | 主要原因 | v3.0 闭环状态 |
| :--- | :--- | :--- | :--- |
| Phase 1.1 `transceiver.c` 补 TILT | **PASS** | 修复点正确，P26 实际编译的就是这一路（见不变量 V1） | 已保留并补充全局合规例外说明（L1） |
| Phase 1.2 监听序号 + 温漂误唤醒 | **PASS WITH FIXES** | volatile 的根因归因有误；温漂修复只覆盖了一条路径（H2） | 已改为每次 `arm()` 构造独立 Listener（M1）+ `STATIONARY` 注销 PS（H2 Option A）+ 口袋退避（M4） |
| Phase 1.3 单次 ALS + 900s 复核 | **BLOCK** | 共享的非引用计数 WakeLock 会被提前释放或缩短超时（C1）；闹钟阶段的语义没有定义（H1） | 已新建独立 `BB10AlsSample` 锁（C1）+ 显式双阶段闹钟状态机（H1）+ `750ms/UNKNOWN`（M2） |
| Phase 1.4 多用户 / 迁移 / sysfs | **PASS WITH FIXES** | `migrated_v3` 写入顺序与存量 `0` 策略需明确（M3）；共享 `IoThread` 阻塞（M6） | 已采用推荐 Option A 一次性迁移存量 `"0"` + Fragment 先写 `v3=1`（M3）+ 专用 `BB10StandbyIo` 线程（M6） |
| Phase 2 F01 Adjustable Doze | **PASS WITH FIXES** | 基线失效与 ESD 并发（H3）；起滑延迟算法偏乐观（M5）；`CTRL20` 缺失应提前修（H4.6） | 已引入叶锁 `rmi4_doze_mutex` 与入口清零 `valid`（H3）+ 补齐 `CTRL20`（H4.6）+ `76%` 起滑补偿与前置日志（M5） |
| Phase 3 GPIO27 断电 | **BLOCK**（暂不合入） | 锁序、GPIO85 前置条件、冷启动时延、I2C 访问门控（H4） | 已暂缓合入主线，5 项硬性前置门禁归档备查 |

---

## 2. 问题清单（按严重级别）

### CRITICAL

#### C1. ALS 采样复用共享的非引用计数 `SensorEval` WakeLock：会被提前释放、超时会被覆盖，导致采样冻结、监听泄漏过夜
- **证据**
  - `frameworks/base/services/core/java/com/android/server/policy/PhoneWindowManager.java`（L4108-L4133）：只有一把 `setReferenceCounted(false)` 锁，由 `mBB10SensorEvalWakeLockGuard` 保护。
  - `frameworks/base/core/java/android/os/PowerManager.java`（L4438-L4455）：非引用计数锁每次 `acquire(timeout)` 都会先 `removeCallbacks(mReleaser)` 再重新 `postDelayed`，**后一次调用的超时会直接覆盖前一次**，而不是取两者中较晚的那个。
  - 现有代码里至少 13 处无条件或半条件的 `releaseBB10SensorEvalWakeLock()`，判断条件只看 `mBB10PocketDebounceScheduled` / `mBB10MotionVerifyScheduled`（L4353, L4416, L4442, L4486, L4615-L4617, L4662-L4664, L4698-L4701, L4712, L4721, L4739, L4753, L4769, L4782，以及主线程 `onTrigger` 中的 L4047）。
- **失败场景**
  1. ALS 采样进行中（锁超时 500ms），距离传感器来了一帧事件。`onBB10ProximitySensorChangedOnHandler` 的 `finally` 发现没有挂起的防抖或复核，就把锁释放了。随后 AP 挂起，非唤醒型 `TYPE_LIGHT` 的事件被屏蔽，`postDelayed` 超时（uptime）也被冻结。结果是 **ALS 监听一直留在注册状态，SCP 持续采样过夜**，`nightDark` 得不出结论，回退到亮光 1800s，正好和方案要省电的目标相反。
  2. `enterBB10LpActiveOnHandler` 在 NEAR 时调用 `scheduleBB10PocketDebounceOnHandler`，持锁 1100ms。紧接着如果 ALS 启动又 `acquire(500)`，超时就被缩短成 500ms，800ms 的口袋防抖 runnable 可能被冻结。
  3. `finishedGoingToSleep` 在 Notifier 线程预持的锁，可能在 `evaluate("finishedGoingToSleep")` 出队之前，就被 PolicyHandler 上任何一处 release 清掉。
- **采纳方案**：为 ALS **单独建一把 WakeLock**（tag `PhoneWindowManager:BB10AlsSample`），`finishedGoingToSleep` 的预持锁也用这把。它只在 `startBB10AlsSampleOnHandler` 成功或失败、采样完成、超时、`cancelBB10AlsSampleOnHandler` 这几处释放，现有 13 处 release 完全不碰它；同时将现有共享 `BB10SensorEval` 锁升级为 deadline-max 语义。

---

### HIGH

#### H1. “静止断电闹钟”被复用为 900s 中期复核点，但阶段判别和计时基线都没有定义
- **证据**：`onBB10StationaryAlarmFiredOnHandler`（L4668-L4683）只要闹钟到点就进入 `STATIONARY_DEEP_SLEEP`。`evaluate` 的 `LP_ACTIVE` 分支（L4457-L4473）遇到 `modeChanged` 或“闹钟未调度”时会重设完整的 `modeSec`。`enterBB10LpActiveOnHandler`（L4501-L4506）每次也是重设完整的 `modeSec`。
- **问题**
  - `modeSec - elapsedSec` 没有定义计时起点；
  - 不新增 `mBB10StationaryAlarmPhase`（`RECHECK / FINAL`），900s 复核点一到就会直接进入深睡，而不是去采样 ALS；
  - `updateSettings`、`re-sleeping`、`wakeGestureChanged` 触发 `evaluate` 时，会把已经根据 ALS 收敛到 60s 的闹钟重新拉回 1800s。
- **采纳方案**：增加 `mBB10StationaryAlarmPhase` 字段和 `mBB10LpActiveEnterElapsedMs` 起点字段，统一由 `rescheduleBB10StationaryAlarmOnHandler()` 根据 `{phase, ambientDarkState, elapsed, isPowered}` 计算下一次触发时间；`evaluate` 的 `LP_ACTIVE` 分支和 `enterLpActive` 都只调用这一个入口。

#### H2. 温漂误唤醒的修复只覆盖 `STATIONARY` 下的 FAR，`STATIONARY → POCKET → 漂回 FAR` 这条路径依然会唤醒 DDIC，复校本身也可能整夜循环
- **证据**：漂移 NEAR 后，重启距离传感器复校（L4636-L4651），复校后仍为 NEAR 时会以 `proximity-NEAR-recalib-confirmed` 进入 `POCKET_DEEP_SLEEP`（L4652-L4656）。之后一旦漂回 FAR，`POCKET` 分支（L4586-L4590）就无条件调用 `enterBB10LpActiveOnHandler("proximity-FAR")`。如果温度持续振荡，重复复校会持续唤醒 AP。
- **采纳方案（推荐方案 Option A）**：在 `STATIONARY_DEEP_SLEEP` 中**注销距离传感器**（DDIC 在 `STATIONARY` 和 `POCKET` 下都已断电，距离读数对功耗没有影响）。有运动触发时，走现有的 `!wasProxRegistered → VERIFYING_PROXIMITY`（100ms）路径（L4758-L4762），同时消除漂移唤醒和红外 LED 的持续功耗；并保留 `mBB10PocketEnteredViaDrift` 纵深守卫。

#### H3. Phase 2 F01 基线缓存：失效时机不对，`f01_doze_tuned` 有多个写者且没有统一的锁
- **证据**
  - `synaptics_rmi4_query_device`（`synaptics_dsx_core.c` L3349-L3415）在 `flash_prog_mode` 时跳过 PDT 解析，中间有多处早退。仅在末尾复位 `f01_doze_tuned` 会在早退或 bootloader 模式下残留 `tuned=true` 和旧寄存器地址。
  - ESD / unconfigured 恢复：`synaptics_rmi4_sensor_report`（L2176-L2178）在 `irq_work` 中调用 `reinit_device`（只持 `rmi4_reset_mutex`），后者在 L3833 调用 `sensor_doze`；而 `suspend/resume` 持 `input_dev->mutex`，两边对 `f01_doze_tuned` 的读改写存在数据竞争。
- **采纳方案**：在 `query_device` **入口处**无条件清零 `f01_doze_valid = false; f01_doze_tuned = false;`，仅在末尾成功解析 `f01_query[1]` BIT5/BIT6 并读回 `orig_*` 后才置 `valid = true` 并缓存绝对寄存器地址；引入专用叶级互斥锁 `rmi4_doze_mutex`（位于 `rmi4_reset_mutex` 与 `input_dev->mutex` 之下，避免递归自死锁）保护全部 `f01_doze_*` 读写。

#### H4. Phase 3（GPIO 27 断电）的设计缺陷：暂不合入主线代码
1. **锁序和死锁风险**：跨 `mtk_panel_tch_set_gesture_active` 持有任何 touch mutex 会与 `MTK_DISP_EARLY_EVENT_BLANK` 同步 `suspend()`（DRM 锁 → `input_dev->mutex`）形成 ABBA 死锁。
2. **“GPIO85 已拉低”前提需显式校验**：`lcm_tch_unprepared_reset` 在 `prepared / preparing / unpreparing` 下返回 0 不拉低复位脚。
3. **时延**：`power-delay-ms = 200` + `reset-delay-ms = 60` 冷恢复至少 260ms+，推迟亮屏与暗屏重武装触控响应 300ms+。
4. **断电期间 I2C 访问门控**：sysfs、`fw_update`、`exp_data`、`irq_work` 需全面拦截 `power_gpio_disabled`。
5. **倒灌路径**：除 `I2C0 SDA/SCL` 外，ATTN `GPIO 9` 的 EINT 上拉同样可能经 ESD 二极管倒灌。
6. **`reinit_device` 遗漏 `F12_2D_CTRL20`**：`reinit_device` 已通过 `f12_set_enables` 重写 `CTRL28`，真正缺失的是 `F12_2D_CTRL20 = {1, 1, 0}` —— **已拆出并在 Phase 2 直接修复**。

---

### MEDIUM & LOW

- **M1（`TriggerEventListener` 序号竞态）**：`SystemSensorManager` 的 `mTriggerListeners` 锁已保证 JMM 可见性，真实竞态是 `cancelTriggerSensorImpl` 后读取可变 `slot.armSeq` 时的重武装交错。**采纳**：每次 `arm()` 新建携带 `final int expectedSeq` 的 `TriggerEventListener`。
- **M2（ALS 窗口与超时语义）**：将采样窗口放宽至 **`750ms`**；超时无帧记为 `AMBIENT_UNKNOWN` 并排 `300s` 复核点重试；`dumpsys` 输出 `alsFirstFrameLatencyMs` 与 `alsTimeoutCount`。
- **M3（`migrated_v3` 迁移与并发写入顺序）**：按推荐方案 Option A 一次性将存量 `"0"` 迁至 `1800`（保留 `-1 / 120 / 300 / 900`）；`BB10UiSettingsFragment` 写档位前**先写 `migrated_v3 = 1` 再写档位**，PWM 写迁移前二次重读 `migrated_v3`。
- **M4（口袋步行退避与端到端时延口径）**：`POCKET_DEEP_SLEEP` 运动复核改为 `1.5s -> 3s -> 6s -> 15s -> 30s -> 60s` 指数退避；文档明确区分 DDIC 初始化（`~160ms`）与含传感器检测窗口的拿起端到端重武装时延（`~0.5~2.0s`）。
- **M5（Phase 2 前置测量与起滑余量）**：`probe` 时 `dev_info` 打印原厂 `orig_doze_*` 与 `has_adj_doze`；`20ms` Doze 激活时将首帧起滑阈值从 `80%`（`1152 px`）放宽至 `76%`（`1094 px`）补偿 `28~36ms` 首帧延迟。
- **M6（共享 `IoThread` 阻塞）**：改为专用惰性 `HandlerThread("BB10StandbyIo")`。
- **L1 ~ L7**：修正 `transceiver.c` 队列滞留描述并注明全局唤醒契约修复；补全中英文 `bb10_swipe_wake_power_mode_1800`、移除 `_0` 推荐字样并保留 `900s` 历史摘要回退；移除 `mBB10SwipeWakeSysfsUnavailable` 永久锁存改为退避重探测；将未实测的 `"0 mA"` 表述改为工程实测口径；**新增充电时保持桌面 `LP_ACTIVE` 免静止断电（L5）**；明确 `mBB10StandbyState` 为 `PolicyHandler` 单线程权威状态；补充 `q30_v1_factory.dts` 无 `pwr-reg-name` 的复位前提注释。

---

## 3. 已核实通过的 14 项架构不变量（V1 ~ V14）

- **V1**：P26 编译 `sensorhub/transceiver.c`（`CONFIG_MTK_SENSORHUB=m`），`hf_manager` 无独立 wakeup source，在 `transceiver_wakeup_check` 补 `SENSOR_TYPE_TILT_DETECTOR` 位置准确。
- **V2**：`finishedGoingToSleep` 运行在 Notifier 线程，返回前同步预持独立 `BB10AlsSample` WakeLock 可严密桥接休眠窗口。
- **V3**：温漂复校重启距离传感器会清零 `mBB10ProximityKnown`，入口快照守卫有效。
- **V4**：所有 PWM WakeLock 均带硬超时上限，无无限期锁泄漏。
- **V5**：`system_server`（core UID）闹钟自动获授 `FLAG_ALLOW_WHILE_IDLE_UNRESTRICTED`，不受 Deep Doze 推迟。
- **V6**：sysfs 锁序固定为 `mBB10SysfsLock → mBB10SysfsScheduleLock`，无反向加锁。
- **V7**：P26 DTS 无 `pwr-reg-name`，`probe` 硬复位 `GPIO 152` 与 `reset_device` 软复位均保证 `query_device` 读到 NVM 默认 `orig_*`。
- **V8**：F01 Doze 控制寄存器地址 `f01_ctrl_base_addr + 1 + num_of_intr_regs` 与 RMI4 规范完全一致。
- **V9**：关闭 BB10 或上滑开关时完全走原厂 `deep_sleep` 路径，Phase 2 保持零副作用。
- **V10**：`apply_gesture_state` 锁序为 `standby_ctrl_mutex → input_dev->mutex → report/irq`，面板回调在锁外执行。
- **V11**：`sensor_wake` 恢复 3 个 F01 寄存器仅几毫秒，不影响 `125ms` Live Curtain 接力时序。
- **V12**：上滑唤醒仅触发 `wakeUp` + `SYSTEM_NAVIGATION_UP`，不绕过锁屏鉴权（Keyguard）。
- **V13**：键盘触控使用独立 `drivers/input/keyboard/synaptics_dsx` 驱动，与屏幕触控互不干扰。
- **V14**：多用户模型按前台 `mCurrentUserId` 动态切换设备级待机状态，语义自洽。
