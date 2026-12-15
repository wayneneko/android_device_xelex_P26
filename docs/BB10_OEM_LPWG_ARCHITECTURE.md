# Zinwa P26 黑莓 Passport（BB10 OS 10.3.3）原厂硬件 LPWG 熄屏上滑解锁架构设计规范（v4.0）

> **状态**：Step 1 硬件门禁与真机 `s2idle` 深睡测流已 100% 实证通过 → 进入 Step 2 正式架构重构落地
> **适用设备**：Zinwa P26（`q30_v1`，原装 BlackBerry Passport JDI `LCD-57695-001` `1440×1440` In-Cell 面板 + Renesas `R63419` 家族 Command-Mode DDIC + Synaptics `S3320T` `0-0067` `passport_display.bin`）
> **涉及个人 Fork 仓库**（全部位于 `p26-lab` 分支，**零上游仓库污染**）：
> - `kernel/xelex/mt6789`（`mtk_panel_ext.{h,c}`、`mtk_dsi.c`、`panel-q30-hd1440-lcm-dsi-vdo.c`、`tpd.h`、`mtk_tpd.c`、`synaptics_dsx_core.{h,c}`）
> - `frameworks/base`（`PhoneWindowManager.java`、`BB10Constants.kt`、`CentralSurfacesCommandQueueCallbacks.java`、`BB10LockscreenViewController.kt`、`BB10LockscreenContainerView.kt`）
> - `device/xelex/P26`（`touch_display.kl`、`BB10UiSettingsFragment.java`、`bb10_ui_panel.xml`、中英文 `strings.xml`、本文档）

---

## 1. 背景演进与 Step 1 真机实证结论

此前 v1–v3 方案因观察到向 Passport In-Cell 面板发送 MIPI DCS `0x10 (Sleep-In)` 后触控 `0-0067` 失联（I2C NACK），被迫跳过 `0x10` 将 `R63419` DDIC 卡在 `0x11 Sleep-Out + 0x28 Display-Off`（带来 `~6–15 mA` 额外底电流），并由 AP 软件状态机处理所有触控中断，进而被迫叠加了复杂的「ALS 日夜光感采样 + 双阶段静止断电闹钟 + 6 路 SCP 运动重武装 + DSI 暗屏重武装 `mtk_dsi_panel_dark_lp_wake()`」。

通过对 **黑莓 Passport 官方 BB10 `10.3.3.498` 固件**（`displayHAL-windermere.so` + `libmtouch-synaptics.so.1`）反编译与 **P26 真机（`202611000492`）Step 1 实测** 的交叉验证，已彻底破案并锁定原厂物理机制：

| 验证维度 | 实机观测与硬件数据 | 架构结论 |
| :--- | :--- | :--- |
| **DDIC 与 `0x10` 解耦机制** | `lcm_unprepare` 正常发 `0x28 → 20ms → 0x10 (Sleep-In)` 并关断 DSI 后 `0-0067` 返回 `-6 (ENXIO)`；等待 `51 ms` 泄放后仅脉冲 **`GPIO 85 / 152`（不切 `GPIO 27`，且绝不发 `0x11`！）**，`0-0067` 以 `f01_data0 = 0x81` 干净上线 | **彻底消灭 DDIC `0x11` 空转功耗**，且无需承担切 `GPIO 27` 的 ESD 倒灌与 `260 ms` 冷启动风险 |
| **真机 `s2idle` 深睡电流实测** | 同等 Wi-Fi + 蜂窝环境下拔线实测硬件 PMIC 库仑计（`mtk-gauge/coulomb_get` `0.1 mAh` 分辨率）：<br>• **BB10 原厂 Mode 1（无 `0x11` + 硬件 LPWG `p4_56=0x05`）**：`483 s` 消耗 `4.0 mAh` = **`29.8 mA`**（`90.8%` `s2idle`，0 次触控误醒）<br>• **关闭开关基线（`0x10` + `GPIO 85 = 0` 硬断电）**：`593 s` 消耗 `5.0 mAh` = **`30.4 mA`**（`92.4%` `s2idle`） | 差值 **`ΔI ≈ -0.6 mA`**（处于网络心跳 `±1.5 mA` 波动带内），证明 `R63419` 高压驱动彻底关闭，**原厂 LPWG 自身仅 `~1 mA` 量级**（每晚 8h 不到 `0.3%`） |
| **芯片级硬件 LPWG 与轨迹** | `passport_display.bin` 原厂 NVM 已内置精确 `1440×1440` 热区（`F12_CTRL18: x=287..1154, y=730..1440, dist=5, spd=2`、`F12_CTRL27=0x02...`）。写入 `F01_CTRL2=0x02` + `F12_CTRL20[2]=0x02` + `F01_CTRL0=0x84` 后 `Page4[0x56]` 稳定进入 `0x05`：<br>• 83 秒中上部乱点/横滑 **`0` 次中断、`0` 次唤醒 AP**；<br>• 底边上滑 `~158 px` 中途即发 `F12_DATA04 (07 01 fb 00 00)` + **`Page4 F51[0x06]` 20 点高精度轨迹 `(647,1439)..(715,1122)`** | 兼具 **全天平放零盲区盲滑**、**芯片级防误触** 与 **快滑/慢滑双轨迹能力** |
| **原厂 `0x11` 前握手与画面** | `MTK_DISP_EARLY_EVENT_BLANK (UNBLANK)` 同步在 `lcm_prepare` 发 `0x11` 前把 `Page4[0x56]` 从 `0x05 → 0x00`（`48–60 ms`）+ `36 ms`；随后免硬复位发 `0x11 → 0x29`（`225 ms`），接力 `BB10 live swipe handoff (fingers_on_2d=1)` | 实机肉眼确认**画面色彩正常、无闪屏撕裂、1:1 掀帘无缝跟手** |

---

## 2. 总体端到端架构（Kernel + Framework + SystemUI）

### 2.1 全链路交互与电源状态机

```mermaid
sequenceDiagram
    participant Finger as "用户拇指"
    participant TP as "S3320T (0-0067)\nRMI4 HW LPWG"
    participant Kernel as "synaptics_dsx + mtk_tpd\n+ panel-q30 (R63419)"
    participant PWM as "PhoneWindowManager\n& PowerManager"
    participant SysUI as "BB10Lockscreen\nViewController"

    Note over TP,Kernel: 【灭屏入原厂 LPWG】
    Kernel->>TP: MTK_DISP_EARLY_EVENT_BLANK(POWERDOWN): 关 IRQ + F01=0x01(SensorSleep)
    Kernel->>Kernel: lcm_unprepare(): 标准 0x51 0x00 -> 0x28 -> 20ms -> 0x10 -> 150ms -> GPIO 85=0, 关 DSI
    Kernel->>TP: MTK_DISP_EVENT_BLANK(POWERDOWN): 等 51ms -> 脉冲 GPIO 85/152=0(15ms)->1(63ms) [绝不发 0x11!]
    Kernel->>TP: 写 F01_CTRL2=0x02, F12_CTRL20[2]=0x02, F01_CTRL0=0x84 -> 等 250ms -> 校验 Page4[0x56]!=0 -> 开 IRQ & irq_wake
    Note over TP,SysUI: 【超低功耗待命】R63419 DDIC 停在近 0mA 冷复位态；S3320T 硬件 LPWG (p4_56=0x05)；AP 0 唤醒锁、0 闹钟、0 常驻红外

    Finger->>TP: 非底边乱点/横滑 -> S3320T 芯片内直接丢弃 (0 中断, 0 AP 唤醒)
    Finger->>TP: 底边黑框区 (x=287..1154, y=730..1440) 单指上滑 (~158px 中途触发)
    TP->>Kernel: EINT9 唤醒 AP -> 读 F12_DATA04 (0x07) + Page4 F51[0x06] 20 点流式轨迹
    Kernel->>PWM: 首次 0x07 立即发 KEY_BB10_SWIPE_WAKE (297)
    PWM->>PWM: 暂存 297 待确认会话 + 调 wakeUpWithProximityCheck(WAKE_REASON_GESTURE) [仅唤醒瞬间 30ms 采样距离, 待机 0.00mA]

    alt 口袋/桌面倒扣遮挡 (Proximity NEAR)
        PWM-->>PWM: 放弃亮屏唤醒 -> 丢弃暂存会话、不转发 297、保持熄屏并留在 LPWG
    else 无遮挡 (Proximity FAR) -> 严格原厂退 LPWG 握手
        PWM->>SysUI: startedWakingUp(WAKE_REASON_GESTURE) 确认后转发 297 -> onScreenOffSwipeWakeRequested() & 激活 1500ms 快滑会话窗
        Kernel->>TP: MTK_DISP_EARLY_EVENT_BLANK(UNBLANK) [0x11 之前同步!]: 关 IRQ -> F12_CTRL20[2]&=~0x03 -> F01=0x84 -> 轮询 Page4[0x56]==0 -> +36ms
        Kernel->>Kernel: lcm_prepare(skip_hw_reset=true): 0x53..0x5E -> 0x11(125ms) -> 0x35 -> 0x29 (约 225ms)
        Kernel->>TP: MTK_DISP_EVENT_BLANK(UNBLANK): 恢复 F12_CTRL28 + CTRL20 + F01_Wake -> 调度 +125ms lp_handoff_work
        alt 分支 1：拇指仍在玻璃上 (fingers_on_2d == 1) -> 1:1 跟手掀帘偷看
            Kernel->>SysUI: 补发当前真实坐标 ACTION_DOWN/MOVE
            SysUI->>SysUI: 底边锚定 1:1 掀帘偷看 (记录峰值高度 peakLift)
            alt 偷看 >=10% 后不松手原路推回底边 <=4.5% 松手
                SysUI->>PWM: powerManager.goToSleep() -> 立即重新息屏 (Re-Sleep)
            else 跨越提交阈值 (>=34%有锁 / >=38%无锁 或上抛 >=20%)
                SysUI->>SysUI: 掀帘至 100% -> 聚焦 BB10 纯黑密码盘 / 解锁进桌面
            else 中段松手
                SysUI->>SysUI: 回落静止 BB10 锁屏查看通知/时钟
            end
        else 分支 2：极速长划/高速上抛已提前松手 (fingers_on_2d == 0 且 F51 轨迹达标)
            Kernel->>PWM: lp_handoff_work 补发 KEY_BB10_SWIPE_COMMIT (298)
            PWM->>SysUI: 校验来源 touch_display + 非注入 + 1500ms 唤醒会话 -> onScreenOffSwipeFastCommitRequested()
            SysUI->>SysUI: 对齐背光 0->100% 顺滑掀幕 -> 聚焦 BB10 密码盘(有锁) / 一笔解锁进桌面(无锁)
        else 分支 3：短促轻拂已提前松手 (fingers_on_2d == 0 且轨迹未达提交阈值)
            SysUI->>SysUI: 230ms 宽限窗后播放 0->18%->0 微弹提示并停留在 BB10 锁屏
        end
    end
```

---

## 3. Phase 1 架构设计不变量核查（`design-and-adversarial-review`）

### 3.1 零副作用基线与作用域正交
- **开关关闭零副作用**：当「BB10 UI 模式」关闭（`bb10_ui_enabled == 0`）或「熄屏底部上滑唤醒」关闭（`bb10_swipe_to_wake == 0`）时，内核 `swipe_wakeup_enable == 0`：
  - `synaptics_rmi4_suspend()` 走标准 `SensorSleep`，`lcm_unprepare()` 走标准 `0x10 + GPIO 85 = 0`，`suspend_post()` 与 `resume_early()` 直接 `O(1)` 早退，`lcm_prepare()` 走标准全硬复位——与未修改基线 **100% 行为等价**。
  - `PhoneWindowManager` 零额外 WakeLock、零传感器注册、零闹钟；`BB10LockscreenViewController` 仅在 `fromSwipeWake == true` 时启用低位渐暗遮罩与推回息屏，不影响常规亮屏锁屏操作。
- **彻底清理废弃代码**：同步移除已无必要的高危/高复杂度旧方案：
  - 内核移除 `mtk_dsi_panel_dark_lp_wake()`、`lcm_tch_dark_lp_init()`、AP 侧软件滑动状态机（`process_lp_swipe_locked`）及旧 `F01 Adjustable Doze` 参数（保留 `f01_doze_interval_addr` 解析以写 `F01_CTRL2=0x02`，保留 `f12_restore_ctrl20` 保障 ESD 一致性，保留 `transceiver.c` 标准 `SENSOR_TYPE_TILT_DETECTOR` 唤醒契约修复）；
  - Framework 移除 `PhoneWindowManager` 中约 800 行旧 `0x11` 权宜代码（ALS 750ms 采样、`BB10AlsSample` 锁、双阶段静止闹钟、6 路 SCP 运动槽位、常驻红外距离监听与温漂复校）；
  - `DeviceSettings` 移除冗余的 5 档「熄屏上滑省电策略」选择器，收敛为直观的单一开关「熄屏底部上滑唤醒」。

### 3.2 对抗性边界矩阵与对称状态清理
- **锁序（严格 DAG，杜绝 ABBA 死锁）**：
  - Touch 侧：`standby_ctrl_mutex → input_dev->mutex → rmi4_reset_mutex → { rmi4_irq_mutex, rmi4_report_mutex, exp_data.mutex } → rmi4_io_ctrl_mutex`；
  - Panel 复位回调：`mtk_panel_tch_oem_reset()` 仅获取 `panel_ext_lock → q30_lcm_rst_lock` 两个叶锁，**绝不触碰 DRM `commit.lock` / `mtk_crtc->lock`，绝不回调 touch 锁**。
- **熄屏期间动态切换开关（`1 → 0` 与 `0 → 1` 对称性）**：
  - `1 → 0`（熄屏态关闭）：关 IRQ → 同步退出硬件 LPWG（`F12_CTRL20[2] &= ~0x03`、`F01_CTRL0 = 0x84` 轮询 `Page4[0x56] == 0x00`）→ 写 `F01=0x01` → 清除 `oem_lpwg_armed` → 调 `mtk_panel_tch_oem_reset(PANEL_OEM_RST_LOW)` 拉低 `GPIO 85 = 0`；
  - `0 → 1`（熄屏态开启）：无需任何 DSI/MIPI 操作，直接复用 `synaptics_rmi4_arm_oem_lpwg_locked()`（`GPIO 85 = 1` + `63ms` + 写 4 个 LPWG 寄存器 + `250ms` + 校验 `Page4[0x56] != 0` + 开 IRQ）。
- **关机 / 热重启 In-Cell 安全撤防（杜绝 LK `0x11` 冲突黑屏）**：
  - 实机复现证实：若在亮屏且 `swipe_wakeup_enable == 1` 时执行关机/重启（电源菜单重启、OTA、`adb reboot`），`mtk_drm_shutdown()` → `lcm_unprepare()` → `MTK_DISP_EVENT_BLANK(POWERDOWN)` 会触发 `suspend_post()` 在内核关机中途重新拉高 `GPIO 85 = 1` 并武装 LPWG，导致热重启进 LK 发送 `0x11` 时与未退出的 S3320T LPWG 发生 In-Cell 状态冲突（开机后 `[P26-TE-DIAG]` 出现 `0x45=0->0 / 0x0E=-5 (-EIO)`，表现为有背光黑屏）。
  - 防护机制：① `synaptics_rmi4_is_gesture_effective()` 与 `arm_oem_lpwg_locked()` 严格门控 `!shutting_down && system_state == SYSTEM_RUNNING`；② 在非触控板实例上注册 `reboot_notifier`（执行于 `device_shutdown()` 之前，I2C 与 DRM 仍完全可用）并实现 `platform_driver.shutdown` 幂等兜底，统一调用 `synaptics_rmi4_prepare_shutdown()`：先置位 `shutting_down = true` 阻断后续 `mtk_drm_shutdown()` 重武装，若已处于 LPWG 态则同步退出 `Page4[0x56] → 0x00` → 进 `F01 SensorSleep` → 拉低 `GPIO 85 = 0`（`PANEL_OEM_RST_LOW`）→ 释放电源轨，确保以 100% 原生深睡态交接给 LK / 断电；当 `swipe_wakeup_enable == 0` 时零 I2C/GPIO 副作用。
- **异常与回退自愈（含零上下文对抗审计加固）**：
  - **`oem_lpwg_arming` 并发序列化与 GPIO 152 防卡死**：`arm_oem_lpwg_locked()` 置位 `oem_lpwg_arming`，使 `resume_early()` 不会在 sysfs 动态武装中途跳过 `input_dev->mutex`；失败回滚路径及 `resume()` 均保证释放 `GPIO 152`（绝不留低电平），并恢复被修改的 `F01_DOZE_INTERVAL` 与 `F12_CTRL20`；
  - **`mtk_tpd.c` 急睡/急醒竞态消除**：`MTK_DISP_EARLY_EVENT_BLANK(POWERDOWN)` 无条件执行 `cancel_work_sync(&touch_resume_work)` 与 `g_tpd_drv->suspend(NULL)`；`synaptics_rmi4_suspend()` 识别 `suspend && oem_lpwg_exited_early` 的半途取消唤醒，确保 `suspend_post()` 仍正确重新武装 LPWG；
  - **PM 唤醒等待与自愈回退**：所有 `pm_resume_cmpl` 等待均校验返回值防止向休眠 I2C 总线发包；若 `suspend_post` 冷复位探测失败或 `Page4[0x56] == 0x00` 立即回滚 `F01=0x01 + GPIO 85=0`；若 `lcm_prepare(skip_hw_reset=true)` 遇 DSI 错误自动回退全硬复位；
  - **口袋遮挡冷却防锁死（`1200 ms`）**：使用 `gesture_wake_jiffies` 冷却窗（`1200 ms`）而非永久锁存，掏出口袋后允许再次触发 `0x07`；同时 `PhoneWindowManager` 将 `297` 延迟至 `startedWakingUp(WAKE_REASON_GESTURE)` 通过距离传感器校验后才转发给 SystemUI 并激活 `1500 ms` 快滑窗，彻底杜绝口袋误触污染后续电源键/抬腕唤醒。
  - **轨迹粘性防误判**：`F51[0x06]` 逐点校验坐标边界；`lp_handoff_hold` 期间对掌压/多指实行粘性禁用（`lp_handoff_traj_poisoned`），正常抬手后冻结轨迹（`lp_handoff_traj_frozen`）防止二次点按伪造大位移。
- **多用户隔离**：
  - `PhoneWindowManager` 统一使用 `userId`（绝不混用 `UserHandle.USER_CURRENT`）读取 `bb10_ui_enabled` 与 `bb10_swipe_to_wake`，前台切用户时通过 `updateSettings()` 立即同步 `swipe_wakeup_enable` sysfs。
  - `BB10UiSettingsFragment` 同样遵循当前用户上下文读写 `Settings.Secure`，不再直接操作内核 sysfs。

### 3.3 最小权限与安全边界加固
- **快滑一笔提交（`KEY_BB10_SWIPE_COMMIT = 298`）严禁绕过锁屏安全鉴权**：
  1. `touch_display.kl` 仅配置 `key 298 SYSTEM_NAVIGATION_UP`（**不加 `WAKE` 标志**，只在已交互亮屏态用于接力）；
  2. `PhoneWindowManager` 严格校验 4 项条件才转发 `298` 到 SystemUI：① 内置非外设触控屏（`!device.isExternal() && device.supportsSource(SOURCE_TOUCHSCREEN) && "touch_display".equals(device.getName())`，同时不拦截外部手柄的 `BTN_BASE4/BTN_BASE5`）；② `!FLAG_INJECTED`（拒绝注入伪造）；③ `mBB10SwipeToWakeEffective && interactive && down && !canceled`；④ 距离上一次**已通过距离检查确认唤醒**的 `297` 在 `1500 ms` 内且单次消费即清零 `mBB10LastSwipeWakeElapsedMs`；
  3. `BB10LockscreenViewController.onScreenOffSwipeFastCommitRequested()` 与 `completeUnsecuredUnlock()` 严格二次校验 `canDismissWithoutBouncerNow()`：**有安全锁时只打开 BB10 密码盘（Primary Bouncer），绝不自动解锁**；仅无安全锁或处于系统可信/宽限态时才执行 `animateUnsecuredCurtainCommit()`。
- **偷看推回自动息屏防误触发**：仅在 `fromSwipeWake == true`、曾拉起 `swipeWakePeakLiftFraction >= 0.10f`、松手时 `rawLift <= 0.045f`（下行松手不做向上钳位）、非向上抛滑且无活跃 Bouncer 时才保持纯黑遮罩并调用 `powerManager.goToSleep(SystemClock.uptimeMillis())`（防亮屏回闪并在 `onScreenTurnedOff` / `onFinishedGoingToSleep` / `onShadeWindowTouchDown` 对称清零遮罩）；微弹提示启动时立即关闭接管窗，绝不劫持顶部快捷设置下拉。

---

## 4. 跨仓模块改动清单

### 4.1 `kernel/xelex/mt6789`
1. **`drivers/gpu/drm/mediatek/mediatek_v2/mtk_panel_ext.{h,c}` & `mtk_dsi.c`**：
   - 移除废弃的 `mtk_dsi_panel_dark_lp_wake()`、`mtk_panel_tch_dsi_dark_lp_wake_reg()`、`mtk_panel_tch_dark_lp_init_reg()`、`mtk_panel_tch_is_gesture_active()`、`mtk_panel_tch_set_gesture_active()`；
   - 导出单一简洁接口 `mtk_panel_tch_oem_reset(int mode)`（`PANEL_OEM_RST_LOW = 0` / `PANEL_OEM_RST_RELEASE_FULL = 1` / `PANEL_OEM_RST_RELEASE_LPWG = 2`）。
2. **`drivers/gpu/drm/panel/panel-q30-hd1440-lcm-dsi-vdo.c`**：
   - `lcm_unprepare()` 回归始终发送完整 `0x51 0x00 → tear_off → 0x28 → 20ms → 0x10 → 150ms → GPIO 85 = 0`；
   - 删除 `lcm_tch_dark_lp_init()` / `lcm_tch_dark_lp_send_seq()`；
   - `lcm_tch_unprepared_reset()` 响应 `PANEL_OEM_RST_LOW / RELEASE_FULL / RELEASE_LPWG`；
   - `lcm_prepare()` 保留 `skip_hw_reset = ctx->lp_gesture_standby && !ctx->reset_low` 免复位快速初始化与失败自动硬复位回退。
3. **`drivers/input/touchscreen/mtk_touchscreen_hodafonehw/tpd.h` & `mtk_tpd.c`**：
   - 保留 `suspend_post`（`MTK_DISP_EVENT_BLANK + POWERDOWN`）与 `resume_early`（`MTK_DISP_EARLY_EVENT_BLANK + UNBLANK`）同步回调，确保 `tpd_driver_add()` 完整拷贝。
4. **`drivers/input/touchscreen/mtk_touchscreen_hodafonehw/synaptics_dsx/synaptics_dsx_core.{h,c}`**：
   - 定义 `KEY_BB10_SWIPE_WAKE = 297` 与 `KEY_BB10_SWIPE_COMMIT = 298`（注册为 `input_dev` capability）；
   - 将 Step 1 验证通过的 Mode 1 BB10 原厂硬件 LPWG 正式接入 `swipe_wakeup_enable`（移除 `oem_lpwg_mode` 实验开关与旧 AP 软件滑动/Doze 调优代码，保留 `swipe_standby_active` sysfs 兼容接口默认 `1`）；
   - 实现 `F51[0x06]` 20 点轨迹实时解析（记录 `start_y / min_y / last_y / peak_dy / last_step_dy / pt_count`）、`1200 ms` 唤醒冷却防口袋拦截锁死、以及 `lp_handoff_work` 中的 `fingers_on_2d == 0` 快滑提交判定（阈值 `peak_dy >= 28% H` 或 `peak_dy >= 18% H && last_step_dy >= 22 px/frame`，且无反向折返 `last_y <= min_y + 40`）；
   - 实现统一退出辅助 `synaptics_rmi4_exit_oem_lpwg_locked()` 与 `reboot_notifier` + `platform_driver.shutdown`（`synaptics_rmi4_prepare_shutdown()`）关机/重启安全撤防，避免 `mtk_drm_shutdown()` 误武装 LPWG 导致热重启后 `R63419` 出现 `0x45=0->0 / 0x0E=-5`。

### 4.2 `frameworks/base`
1. **`services/core/java/com/android/server/policy/PhoneWindowManager.java`**：
   - 精简移除 ~800 行旧 `0x11` 权宜省电状态机（ALS/Alarm/6 路运动槽位/常驻距离监听/充电广播）；
   - 保留专用 `BB10StandbyIo` 线程与有限退避重试机制，同步 `swipe_wakeup_enable`（Direct Boot + 多用户 `userId` 隔离）；
   - 拦截 `297 (WAKE)` 转发至 SystemUI 并调用 `wakeUpWithProximityCheck(WAKE_REASON_GESTURE)`，拦截 `298 (COMMIT)`（严格校验来源设备、非注入、`1500ms` 唤醒窗单次消费）转发至 SystemUI；
   - 更新 `dumpsys window policy` 输出精简准确的 OEM LPWG 状态。
2. **`packages/SystemUI/src/com/android/systemui/bb10/BB10Constants.kt` & `CentralSurfacesCommandQueueCallbacks.java`**：
   - 新增 `SCAN_CODE_BB10_SWIPE_COMMIT = 298`，路由至 `bb10Ls.onScreenOffSwipeFastCommitRequested()`。
3. **`packages/SystemUI/src/com/android/systemui/bb10/lockscreen/BB10LockscreenViewController.kt` & `BB10LockscreenContainerView.kt`**：
   - 接入 `onScreenOffSwipeFastCommitRequested()`（含面板未就绪时的 `pendingSwipeWakeFastCommit` 队列与背光对齐）；
   - 在 `fromSwipeWake == true` 跟手偷看中追踪 `swipeWakePeakLiftFraction`，实现低位渐暗唤醒遮罩（`swipeWakeDimFraction`）以及**「偷看 `>= 10%` 后原路推回底边 `<= 4.5%` 松手 → `powerManager.goToSleep()` 立即重新息屏」**。

### 4.3 `device/xelex/P26`
1. **`configs/keylayout/touch_display.kl`**：新增 `key 298 SYSTEM_NAVIGATION_UP`。
2. **`devicesettings/res/xml/bb10_ui_panel.xml`、`BB10UiSettingsFragment.java`、中英文 `strings.xml`**：
   - 移除已过时的「熄屏上滑省电策略（`bb10_swipe_wake_power_mode`）」多档位选择器及相关弹窗/观察者；
   - 更新「熄屏底部上滑唤醒」摘要文案，准确反映 BB10 原厂硬件级 LPWG 超低功耗待机、跟手偷看/推回息屏与一笔解锁能力。

---

## 5. 真机验收矩阵（Verification Matrix）

1. **零副作用基线**：关闭「BB10 UI 模式」或「熄屏底部上滑唤醒」→ `swipe_wakeup_enable=0` → 熄屏后 `GPIO 85=0`、`suspend_post/resume_early` 零执行，待机电流与系统原生一致。
2. **芯片级防误触**：开启状态下黑屏中上部点击/横滑 30 秒 → `dmesg` 零触控中断、零 AP 唤醒。
3. **三分支 BB10 原生手势全验证（有密码 & 无密码）**：
   - **分支 A（慢滑按住偷看 + 推回底边重新息屏）**：底边慢滑至 `~25%` 确认 1:1 粘手掀帘偷看 → 不松手原路推回底边（看到屏幕平滑变暗）松手 → 屏幕立即 `goToSleep()` 重回黑屏并干净重进 `p4_56=0x05`；
   - **分支 B（极速一笔长划提前抬手）**：黑屏上 `~150–200 ms` 极速大幅度上滑并立刻松手 → 确认内核从 `F51[0x06]` 判定达标并发出 `298` → 亮屏顺滑掀幕直达桌面（无锁）或直接聚焦 BB10 纯黑密码盘可立即实体键盘盲打（有锁）；
   - **分支 C（短促轻拂唤醒）**：黑屏底边轻轻短拂立即松手 → 停留在静止 BB10 锁屏（轻盈微弹提示），不误解锁、不误跳密码盘。
4. **口袋遮挡与二次唤醒恢复**：遮住顶部距离传感器底边上滑 → `wakeUpWithProximityCheck` 拦截不亮屏 → 移开遮挡等待 `> 1.2s` 再次底边上滑 → 正常唤醒解锁（验证冷却解锁不锁死）。
5. **熄屏动态开关切换**：熄屏态下通过 `adb shell` 写入 `swipe_wakeup_enable` `1 → 0 → 1` → 确认 `GPIO 85` 与 `Page4[0x56]` 对称切换且零死锁、随后上滑正常。
6. **连续 20 次亮灭屏压测**：确认画面色彩、DCS `0x45` 锁相无撕裂、触控坐标响应 100% 稳定。
7. **亮屏态 & 熄屏 LPWG 态热重启回归**：开启 `bb10_swipe_to_wake=1` 分别在亮屏态与熄屏 LPWG 已武装态执行多次 `adb reboot` / 重启，确认重启后 `[P26-TE-DIAG]` 始终保持 `0x0E=0x81(1)`、`0x45` 扫描线递增、`valid=1`、`pll=494`，绝不出现有背光黑屏。
