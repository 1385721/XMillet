# 冻结链路遗留问题：分类、二分验证与修复计划

本文汇总 2026-12-09 实机日志复核中发现的六项问题及一项官方行为判定（Check Binder），按「代码正确性 / 策略决策 / 可观测性」分类，给出代码定位、二分验证矩阵、修复批次与验收判据。所有行号与当前工作区代码一致；设备基准为 miro（HyperOS 4 / Android 17），日志 Tag 统一为 `XMillet`。

## 一、问题总表

| 编号 | 分类 | 现象 | 代码定位 | 性质 |
| --- | --- | --- | --- | --- |
| ① | 正确性 | `回放延后 Alarm 失败(...): InvocationTargetException`，被延后的闹钟永久丢失 | `system/FrozenAlarmDeferral.kt:376-442` | 真 bug，P0 |
| ② | 正确性（待复核） | 连续 4 次「拒绝[Excute Service]解冻」后第 5 次放行 | `core/GateDecision.kt:244-304` | 疑似短路次序问题，P1 |
| ③ | 策略缺陷（已修复，待验证） | 微信 `拒绝[broadcast]` 34 次、`拒绝[Check Binder]` 20 次、0 次 handoff | `core/GateDecision.kt:276-279`、`core/WakeGovernancePolicy.kt` | 广播解冻被过度拦截 |
| ④ | 策略决策 | `com.kooritea.fcmfix` 拉起 11 秒后被 `[tobg]` 冻结 | 无需改码，依赖链盲区 | 策略/文档 |
| ⑤ | 可观测性 | `com.fankes.apperrorstracking` 约每 5 秒被冻结一次，窗口内 38 次 | `core/LogThrottle.kt`、`system/FreezeGateHooks.kt`（冻结日志） | 抖动，已修复 |
| ⑥ | 可观测性 | 1247 行日志中 552 行（44%）为重复的冻结列表/明细/墓碑行 | `core/LogThrottle.kt`、`system/FreezeGateHooks.kt`（冻结列表）、`system/SystemState.kt`（墓碑日志） | 日志膨胀，已修复 |

## 二、逐条根因

### 1. 延后 Alarm 回放异常导致永久丢失

数据流在 `system/FrozenAlarmDeferral.kt`：

- `replayForUid()`（:376-393）在 `synchronized(deferredLock)` 内**先把匹配项 `it.remove()` 出表**，再调用 `deliverBatch()`。
- `deliverBatch()`（:395-442）逐条投递；:431 的 `catch (t: Throwable)` 只打一条 debug，循环继续。
- `isEntryReplayable()`（:445 起）只校验 `operation`/`listener` 非空、`PendingIntent` 未取消，**无法保证 `deliverLocked` 不抛**。

因此 `InvocationTargetException`（反射包装的 `deliverLocked` 内部异常）发生时，表项已被移除，该次触发永久丢失，用户侧只有一条 debug 可查。

修复设计：

1. 失败回填：`DeferredAlarmEntry` 增加 `replayAttempts`，`deliverBatch()` 投递抛异常时把表项放回延后表（`requeueFailedReplay()`），下一次解冻/待机退出再补发；重试上限 2 次，超限或延后表已满才丢弃并用 `Logger.warn` 记录原因。
2. 解包异常：`InvocationTargetException` 取 `targetException`，记录真实 `class + message`，不再只记包装类名。
3. 同键已有更新的延后项时以新项为准，避免旧项覆盖新项或被重复投递。

### 2. `decideThaw` 的「未冻结」短路

`core/GateDecision.kt:244-304` 的判定顺序里，:273-275：

```kotlin
if (!ctx.isUidFrozen()) return ThawGateVerdict.Allow(ThawAllowReason.NOT_FROZEN)
```

位于 :291 的 `BLOCK_THAW` 之前。若「缓存显示未冻结、系统实际仍冻结」，`禁后台解冻` 会被绕过。

但「4 次拒绝后第 5 次放行」也可能只是中间被其他通道（亮屏、通知、`USER_OPEN`）合法解冻。**先验证、后修改**：若改为「先算 rule，仅 `rule == null` 时才用 `NOT_FROZEN`」，会改变未冻结目标的裁决语义（对系统 thaw 调用方而言拦截无副作用，但日志会出现「未冻结也被拒」的噪声），需要确认。

### 3. 微信零 handoff（广播解冻被过度拦截）

根因已定位：`4c3c917` 为消除 QQ 重复通知，在 `core/GateDecision.kt` 的 `BLOCK_THAW` 条件里追加了「广播类解冻一律拦截」：

```kotlin
(!FreezeReasonClassifier.isAllowedThawReason(reason) ||
    FreezeReasonClassifier.isBroadcastThawReason(reason))
```

v1.5.1 的对应条件是 `!isAllowedThawReason(reason)`，而 `isAllowedThawReason()` 本身把 `broadcast` / `receiver` 视为允许原因。微信没有官方推送，靠自建 MSF 的广播唤醒收消息，于是「强冻消息唤醒」模板（`FORCE_FREEZE + BLOCK_THAW + FORBID_SYNC + MESSAGE`）下广播解冻全被拦，深睡息屏收不到即时消息。

修复（已实现）：把「广播一律拦」收窄为「仅当推送服务刚替该应用代发过通知时拦」：

- `system/SystemState.kt` 新增 `markProxyNotifyCovered()` / `isProxyNotifyCovered()`：`isAllowBroadcast` 识别到代理推送发送方（`PUSH_PROXY_NOTIFY_SENDERS`）时标记目标 UID；标记由 `system/PushProxyNotifyStore.kt` 持久化到 `/data/system/XMillet/push_proxy.v1`，有效期 24 小时、容量 64，重启与热重载后仍有效，避免重启后到下一次代发通知之间漏拦；
- `system/FreezeGateHooks.kt` 的推送分支对 `isProxyNotifyPushSender` 命中者打标记；
- `core/GateDecision.kt` 的 `BLOCK_THAW` 条件改为 `!isAllowedThawReason(reason) || (proxyNotifyCovered && isBroadcastThawReason(reason))`。

效果：微信等自建推送应用恢复 v1.5.1 的广播唤醒；QQ 这类由 MiPush 代发通知的应用一旦被观察到一次代发通知，其自身广播唤醒会持续被拦（等价于 v1.5.1 的 QQ 固定拦截），不会重复通知。

待验证（E3）。

### 4. fcmfix 被冻结

`com.kooritea.fcmfix` 是 FCM 保活工具，被 `[tobg]` 冻结后，依赖它的应用会断链。这是策略与依赖关系的盲区，不是代码错误。建议在自检/文档中提示「检测到 fcmfix 时请将其加入白名单」，不默认豁免。

### 5. 高频冻结事件

`com.fankes.apperrorstracking` 每约 5 秒被冻结一次。策略正确，但日志与唤醒抖动明显。修正：同 UID 冻结事件 30–60 秒合并窗口，窗口内只记首条并累计次数。

修法（已实现）：冻结日志按「原因 + 包列表」在 `core/LogThrottle` 的 60 秒窗口内只输出首条，窗口结束时补「合并 N 条」，重复冻结不再逐条刷屏。

### 6. 日志重复

两个打印点：

- `system/FreezeGateHooks.kt:419-425`：`isLog` 时每条冻结事件都追加一次完整 `冻结列表`（:421）；`simplifyLog` 时每条仍输出含完整包列表的 `++冻结日志`（:424）。
- `system/SystemState.kt:1104-1113`：每次冻结/解冻都打 `墓碑日志`，`isLog` 时附 `getFrozenAppNames()` 全表。

修法（已实现）：新增 `core/LogThrottle`，对三类高频行统一做 60 秒窗口合并——冻结日志（`system/FreezeGateHooks.kt` 的冻结 Uids/冻结列表/`++冻结日志`）、解冻拦截（`--系统[解冻uid]`，Check Binder 等保护性解冻的主要噪声源）、墓碑日志（`system/SystemState.kt` 的冻结/解冻翻转）。窗口内重复次数在下一条输出行尾以「（合并 N 条）」呈现；统计计数不受影响（`FreezeStatsRecorder` 仍逐次记录）。选窗口合并而不是「快照 diff」的原因：diff 只能消掉内容相同的整表行，对同 UID 反复冻结、Check Binder 反复解冻这类「内容不同但语义重复」的行无效。

### 7. Check Binder 是官方保护性解冻，不适合默认拦截

ROM 证据：

- OS2（A15）`GreezeManagerService.java:116`：`GREEZE_UNF_REASON_CHECK_BINDER = "Check Binder"`，与 `Activity Start`、`broadcast`、`PACKET` 并列，是官方解冻原因常量。
- OS3/OS4 `greeze/power/ActionExecute.java:181`（`dealBinderState`）：`delayFreeze(pkgs, PolicyMaker.BINDER_DELAYED_TIME, "check binder", true)`，而 `PolicyMaker.java:42` 中 `BINDER_DELAYED_TIME = 5000`。

语义：冻结进程还有在途 Binder 事务（其他进程正在调它的 Binder 服务）时，系统先解冻让事务完成，5 秒后再冻结；不这么做，调用方会阻塞到 Binder 超时（约 5 秒）。因此「几秒一次 Check Binder」是官方正常节奏，不是异常。

决策（A+C，C 已回退）：

- A：`InterceptRule.FORBID_SYNC_BINDER` 的拦截日志走 `LogThrottle` 60 秒合并；统计侧本就按「禁止同步 Binder」单列，不并入总拦截。
- C（按维护者决定回退）：内置模板继续预设 `FORBID_SYNC`（`builtin_force_message`/`builtin_offline` 保持原有位），避免已套用模板的用户在模板未变的情况下被静默改行为；选项描述保留「拦截后调用方可能等待 5 秒超时」的风险说明。1.6.0 删除 `builtin_battery` 内置模板，升级时由 `RetiredTemplateMigration` 迁成自定义模板。
- 保留拦截能力本身：已套模板的用户策略不变，新用户套用模板也得到同样的「压制同步 Binder」语义，是否取消由用户自行决定。

## 三、二分验证矩阵

通用前置：模块日志开启（`isLog`）、`simplifyLog` 关闭（保留原始行）、`adb logcat -s XMillet` 或模块内日志导出；每轮窗口固定 10 分钟；一次只改一个变量。

| 实验 | 目标 | 控制变量 | 步骤 | 观测点 | 判据 |
| --- | --- | --- | --- | --- | --- |
| E1 | ① 回放丢失 | QQ 冻结 + 禁后台解冻 | 触发 MSF 闹钟（QQ 收消息）→ 解冻回放 | `回放延后 Alarm 失败`、`已回放 N 条` | 出现失败行且该 tag 未被计入 `N` → 确认丢失 |
| E2 | ② 短路 | QQ 冻结，同一窗口内多次 Excute Service | 观察拒绝/放行序列，同时刻对照 `冻结数` 与 `dumpsys` 状态 | 放行时刻系统是否仍冻结 | 若仍冻结 → (b) 成立；若已解冻 → 属合法放行，不改 |
| E3 | ③ 微信广播解冻收窄 | 「强冻消息唤醒」下冻结微信，同时 QQ 保持 MiPush 代理通知 | 各发 3 次消息/1 次语音通话；QQ 另测 3 次 | 微信通知到达时延、`拒绝[broadcast]` 是否归零；QQ 通知条数 | 微信息屏深睡即时到达；QQ 仍只有一条通知 → 通过 |
| E4 | ④ fcmfix | fcmfix 冻结 vs 白名单 | 依赖 FCM 的应用收发消息 | FCM 送达时延 | 冻结组断链 → 文档提示成立 |
| E5 | ⑤ 抖动 | 无（只观测） | 统计 5 分钟窗口 | apperrorstracking 冻结次数 | 合并窗口后条数应显著下降 |
| E6 | ⑥ 日志 | `simplifyLog` 开/关 × 冻结 20 个应用 | 同窗口采集 | 总行数、重复行占比、每次冻结事件行数 | 去重后重复行占比应从 44% 降至个位数 |

## 四、修复批次与提交规范

| 批次 | 内容 | 提交类型 | 验收 |
| --- | --- | --- | --- |
| A | ①（回放丢失）+ ②（若 E2 证实） | `fix:` | E1 复测通过；`./gradlew assembleDebug` 成功 |
| B | ⑥（日志去重）+ ⑤（合并窗口）+ Check Binder 日志聚合，已实现 | `fix:` | E6 复测重复行占比下降（待设备） |
| C | ③（广播解冻收窄，已实现）④（fcmfix 提示） | `fix:` / `docs:` | E3/E4 |

每批一个提交：`versionCode` 末位 +1、`versionName` 不变、不 push；提交前跑 `./gradlew assembleDebug` 并在提交正文注明验证命令与结果。

## 五、待确认

1. ② 是否接受「未冻结也按禁解冻拦截」的语义：当前决定先复核（E2）不改。
2. 设备侧二分实验（E1–E6）需要用户配合操作与观察，开始前先确认时间窗口。
3. ③ 已按「代发通知应用持续拦截」实现（`system/PushProxyNotifyStore.kt`，持久化、24 小时 TTL、容量 64），需 E3 验证微信恢复即时收消息且 QQ 不再重复通知。
4. ④ 不做：fcmfix 与冻结策略不冲突，交由用户自行决定。
5. A 已实现（Check Binder 拦截日志聚合）；C 已回退（内置模板保持原有 `FORBID_SYNC` 预设，防止旧用户被静默改行为）；④ 不做（与 fcmfix 不冲突，交给用户自行决定）。

## 六、GMS 与 FCM：系统推送服务免冻（设备实验记录）

用户报告「1.5.1 息屏深睡时 GMS 推送能响、新版本不响」，随后在真机（OS3.0.304.0，Android 16）上做了五轮对照：

| 实验 | 配置 | 结果 |
| --- | --- | --- |
| 2 | GMS 在「消息应用」，照常冻结 | 息屏即冻结；仅收到广播性解冻，通知要亮屏才看到 |
| 4 | 同上，息屏 3 分钟后再发 | 16:20:27–16:20:52 全冻结且零推送；按电源键亮屏**同一秒** FCM 到达 |
| 5 | GMS 加入「免冻白名单」 | 16:30:02 进入深度睡眠（IDLE）后，16:31:02–16:32:50 六次推送全部在息屏到达，通知正常入队 |

结论：**GMS 被冻结，FCM 套接字就断，推送只能等亮屏补投**；「消息应用」身份只提供广播放行，不保活 GMS 连接。另外观察到 Greeze 解冻后固定 5 秒重冻（`PolicyMaker.BINDER_DELAYED_TIME`），FCM 应用来不及建连，会触发推送重试（实验 5 中同一消息重试 5 次才成功）。

实现（不加新开关）：

- `GateReason.SYSTEM_PUSH_SERVICE`：`com.google.android.gms` / `com.google.android.gsf` 出现在 `messageAppSet` 中时保持免冻（`BuiltinProtect.SYSTEM_PUSH_PACKAGES`），等价于用户手动加白名单。
- `GateReason.PUSH_WAKE_GRACE`：被验证过的系统推送唤醒后给该 UID 20 秒免冻宽限（`SystemState.markPushWakeGrace`），让应用有时间建连、拉消息、构建通知；窗口结束照常回冻。宽限**只对 `messageAppSet` 内的应用生效**：其他应用（尤其强制冻结/省电优先）解冻后仍按系统 5 秒重冻，不替用户推翻其冻结选择。
- 两个原因均 `recordsProtectStat = false`，不污染「保护统计」。
