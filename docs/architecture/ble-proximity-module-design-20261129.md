# 口袋车控 BLE 靠近模块设计

2026-11-29 修订，触发路径改走小组件点按/唤醒官方蓝牙钥匙，不走通知

**2026-11-29 · 待决策。** 建议把 BLE 靠近检测和被动钥匙能力包做成手机 APK 内的按需模块，先验证「手动上锁／解锁 + 只读 TEST」。自动靠近解锁和离开上锁分别按车开通，初始均关闭。自动解锁是否允许进入试点，由用户在原型验证后单独决定。实车兼容性以星耀 8 的测试结果为准。

## 1. 基线与出处

- 口袋车控基线为 `origin/feature/modular-on-demand` 的 `79d5fa03d7737645a9fd67b220054e3c88cd9d09`。预检时本地 `main`、`origin/main` 和 `v0.3.8` 都指向 `216a7e065bf962dda3f3d91f20ebed6d94785bb2`。调研报告 §2 定义模块边界，§5 规定授权与确认红线，§8 提出多车和自动化候选，§9 将能力包安排在 P3。本文以该基线的 P0 源码核对复用点。 [模块化调研][research]
- 上游是 `yangyongyongyong/GeelyPassiveKey`。在本机常用目录未找到源码副本后，只读克隆至系统临时目录。GitHub 最新 Release、Git 标签和克隆的 HEAD 一致，为 **`v4.6.15-min`，build 615，`0bbaec283682b32da73fff79a2dd6ba6b33d4442`**。本文的「615」均指这个固定提交。源码核对与 Release 元数据查询均为静态操作。 [上游仓库][pk-repo] · [Release][pk-release] · [615 Manifest][pk-manifest]
- **614** 是 `v4.6.14-min`，提交 `993ec5937c702e1a7077d0e23b4b9516a0698937`，加入银河／吉利汽车双客户端和可锁定单车的多车车库。615 更新官方小组件配置入口和图标锁态识别。两端包名分别为 `com.geelygalaxy.customer`、`com.geely.consumer`。口袋车控首试采用显式单车绑定，双客户端共存按两个独立适配组合验证。 [614 变更说明][pk-614] · [615 品牌策略][pk-brands] · [615 发布说明][pk-615]

## 2. 状态机与口袋车控映射

车端无线状态和车控请求各有生命周期。无线主线为 **停用 → 等待广播 → 候选 → 近场会话 → 离开确认 → 结束会话／等待返回**。已选唤醒路径的会话可经过 **提前唤醒 → 等待官方连接**。广播停止后可以用合格的连接态 RSSI 继续测距。小组件请求走 **提议 → 等待准入／卡片就绪 → 一次点按 → 等待车况 → 终态**。唤醒路径走 **核对官方被动解锁条件 → 请求唤醒 → 观察官方连接及车况 → 终态**。失联或证据缺失时撤销尚未交付的提议。已点按或已请求唤醒且结果未核对时，按 §5 结束本轮。

| 状态与转移条件 | 上游行为（615） | 口袋车控的归属、复用与新增 |
| --- | --- | --- |
| **停用 → 等待广播**。用户选车并启用监测，权限、适配和蓝牙就绪 | `PassiveKeyService.startBleScan()` 使用硬件过滤，回调按采集时间、物理地址去重。未学习走发现，已学习收窄过滤。 [扫描与回调][pk-scan] | 扩展 **`ModuleRegistry`** 的静态工厂，在启用时创建新增的 **`CarTransport`** BLE 适配器及靠近状态机。复用注册和生命周期模式。扫描器、按车身份绑定、样本缓存均新增。 [P0 注册][pc-registry] |
| **等待广播 → 候选**。比较当前广播与用户已绑定车辆 | `VehicleTargetSelector` 选择单一当前候选。厂商、名称、尾号等弱线索可用于发现。通过验证的地址与唯一主目标才进入 RSSI，地址变化靠真实连接补验证。614 的车库可按广播匹配切换当前档案。 [候选选择][pk-target] · [614 车库][pk-614] | 新增按车绑定和代次，每一时刻仅监测显式选中的一个车辆。复用 `GarageApp.selectBrand()` 的撤销和生命周期方式，以及 `BrandAdapter.config()` 的官方包与宿主归属。车型名、尾号或相邻车辆强信号不足以授权。所选入口无法可靠归属到该车时，只提供诊断和官方入口。 [品牌切换][pc-garage] · [品牌接口][pc-brand] |
| **候选 → 提前唤醒 → 等待官方连接**。连接触发可早于近场判定 | `VehicleWakeGate` 管单一在途候选、冷却和同地址 ACL 保护。已学习完整名与厂商线索吻合，或稳定的被动广播线索通过门槛时可提前尝试。弱线索只授予唤醒资格。上游 `GeelyBridge.wakeAndConnect()` 把真实扫描结果交给官方兼容服务。615 在 1.2 秒仍无同车 ACL 时可以按品牌与会话条件补拉兼容入口。 [唤醒门控][pk-wake] · [唤醒调用][pk-wake-flow] · [官方服务桥接][pk-bridge] | 只有按 §5 选定唤醒路径、确认同车并获按车授权时，才可按 §3 的门槛提前准备连接。弱线索在原型仅用于观察。官方可按自身时机被动解锁，因此本轮开始唤醒后锁存该路径。后台可用且获准的入口未证实，需核对。原型由用户打开官方 App／钥匙。 |
| **可信样本 → 近场候选**。过滤、回滞后达到接近阈值 | `RssiFilter` 三点中值加按时间差计算的非对称 EMA。靠近阈值与离开阈值构成缓冲带，夹在两者之间时清零离开计时。上游手机遮挡补偿只加在接近判定。 [滤波][pk-filter] · [样本与门控][pk-rssi] · [状态机][pk-logic] | 新增按车滤波、回滞和距离证据。原型记录可信样本及拟议判定。自动路径要求当前代次连续的新鲜近场样本或经实测的同车连接态近场证据。切地址、切源或信号断档重新计连续样本。首试将遮挡补偿留在 TEST 观察。 |
| **ACL 已连 → 官方连接观测／连接态测距**。车机连上后可能停止广播 | 单槽条件下扫描期抢连会占住官方钥匙的链路。上游收到匹配的 `ACL_CONNECTED` 后延迟 **1.5 秒**挂载鉴权观察，观察超时 **7 秒**。它订阅 GATT 特征（写订阅描述符）并解析鉴权事件，特定帧可提前标记就绪。普通 GATT RSSI 挂载等待官方就绪及身份确认，使用同一物理链路，优先采用新鲜 GATT 样本。仅收到 ACL 或 GATT 连通事件不足以证明鉴权完成。 [ACL 与观察][pk-gatt] · [挂载门控][pk-gatt-rssi] · [上游单槽记录][pk-slot] | `CarTransport` 负责同车 ACL 和距离证据，官方钥匙适配器只回报可获准取得的连接与就绪观测。原型只看广播和可公开取得的连接观测。验证已连接链路可安全共享后，才试只读 `readRemoteRssi()`，禁止扫描期主动占槽。私有鉴权特征与事件仅作上游故障分析依据。官方连接造成的广播静默保持「待测距」，不会解释为离开。 |
| **近场 → 选择解锁路径**。同一会话至多一次常规接近机会 | `OfficialReadyGate` 在连接边沿给一次机会，身份稍后到达可补处理。上游还有仅拒绝新鲜远场、允许在未采到近场时用官方就绪边沿快速提议的路径。 [官方边沿][pk-ready] · [单次就绪机会][pk-ready-gate] · [快速解锁逻辑][pk-logic] | BLE 提交证据给核心。默认走 **(a) 小组件**，`ActionRouter` 在核对近场、同车、授权及锁态后按解锁方向点按。连接边沿可唤起重判，点按仍须有近场证据。**(b) 唤醒官方蓝牙钥匙** 仅按 §5 的条件选用，核心只批准唤醒，由官方被动钥匙自行鉴权和解锁。已提前唤醒时，本轮解锁只观察官方结果。 [核心派发][pc-router] |
| **近场 → 离开确认 → 小组件上锁**。必须有本轮到过近场和持续远离的正向证据 | 上游要求曾靠近、未行驶／未被充电条件拦截。持续远场默认 **2.0 秒**、至少 **3 个**新样本，距上次近场至少 **6 秒**。提前解锁后直接转身，需同一采样源的距离信号从峰值下降至少 6 dB，才能用这条分支确认离开。缺样本会清空驻留。 [离开判定][pk-logic] | 新增 `CapabilityPack` 中的自动上锁前置条件。状态机给出停留证据和可取消的延迟，核心在延迟结束时复核远场、同车、可信停车、可上锁状态和小组件方向，再按 §5 点按。车辆条件未证实或远场样本停更即取消。唤醒路径没有上锁动作。 |
| **已交付／手动上锁 → 等待返回**。新一轮须重新取得距离和锁态证据 | 上游手动上锁锁存本次会话。正常离开断开后，持续远场或足够久无近场可重新武装，静默路径只重置资格。持续连接且曾解锁时，RSSI 深谷再回流的二次解锁要求最近 **90 秒**明确 `LOCKED`。原生 PE 误锁事件是上游另一条纠偏分支。 [锁存、断连与纠偏][pk-logic] · [锁态新鲜度][pk-recovery] · [原生事件观察][pk-auth-event] | 复用核心枚举方向，新增每车回程锁存与上锁后的抑制。停止扫描、重启或断连只撤销证据或解除旧会话，下一次须重新观察。早期只在 TEST 记录二次候选。若批准验证，限一次独立回流事件，派发时必须有同车新鲜 `LOCKED`，且该状态应是前次解锁之后的独立观测。旧卡片重绘、送达回执、原生 PE 事件均不能单独满足该门控。 |
| **任意运行态 → 信号未知／恢复**。区分扫描器停滞、有效广播缺失和官方已连 | 上游零回调按软重启、重建系统扫描代理、离车退避处理。亮屏／手机解锁可强制检查，并在近期本车广播、官方未就绪且无近期同车 ACL 的条件下补拉。断连、蓝牙重启、权限失效要清理挂载与待发。 [扫描健康][pk-health] · [亮屏调用][pk-interactive-flow] · [亮屏策略][pk-interactive] | 新增蓝牙健康状态与有界恢复。调度只恢复观测、获准的官方连接准备或状态读取。恢复回调携带代次，不能恢复旧点按或唤醒请求。使用现有 `GarageApp` 诊断区域展示分因状态。 [现有诊断入口][pc-garage] |

上游 `onSample()` 中的二次回流还要求首次解锁送达后静置至少 60 秒，距离信号先低于或等于解锁阈值减 2 dB，再涨回解锁阈值。相对谷值回升至少 8 dB，8 到不足 12 dB 时还需两样本且持续至少 1 秒。口袋车控沿用「同源完整轨迹 + 新鲜锁态」的判据设计。原型不把这条纠偏纳入执行范围。 [二次回流逻辑][pk-logic]

## 3. 参数与版本差异

以下 dBm 按带符号数值解释，`-75` 比 `-85` 强。RSSI 阈值用于同车、同采样源标定。新安装的参考值用源码常量，既存配置的实际值以本机保存为准。上游 615 通过 `VehicleIdentityStore` 保存全局阈值，`VehicleProfile` 存车型、品牌和身份等字段。下表「按车」指本设计的配置范围。 [615 默认值][pk-default] · [615 设置存储][pk-store] · [615 车辆档案][pk-profile]

| 参数 | 已核对的默认值与作用 | 调高／调低的后果 | 设计配置范围与来源 |
| --- | --- | --- | --- |
| 连接触发阈值 | 615 **≥ -95 dBm**。普通候选预唤醒。长时无车 **5 分钟**后，强身份的首轮机会可放宽 **7 dB**（默认到 -102 dBm），仅供唤醒 | 阈值升高会更迟开始鉴权，门口等待可能更长。降低会增加空唤醒、耗电、信号误匹配压力 | **按车**设置普通阈值，弱信号宽限由策略控制，首试仅记录。 [默认值][pk-default] · [唤醒门控][pk-wake] |
| 靠近解锁阈值 | 615 接近信号 **≥ -75 dBm**，且距离信号 **>** 上锁阈值 | 升高通常须走得更近，可能出现罚站。降低会更早判近，提高错判和误解锁风险 | **按车**。 [默认值][pk-default] · [状态机][pk-logic] |
| 远离上锁阈值 | 615 未补偿距离信号 **≤ -85 dBm**。默认近离差 10 dB，设置最小差 **6 dB** | 升高会较早判远，车旁遮挡更易误锁。降低要更弱的信号，可能先断连而漏锁 | **按车**，校验阈值顺序和最小差。上游连接阈值还要求比解锁阈值低至少 5 dB。 [默认值][pk-default] · [设置校验][pk-form] |
| 被动广播提前唤醒 | **首个强包 ≥ -76 dBm，或同一候选累计至少 3 包且当前包 ≥ -83 dBm**。前提是已学习、有匹配厂商与稳定线索、样本新鲜、无优先的已学地址等，限唤醒。该路径针对密集车场主动扫描响应难取 | 门槛升高／包数增加，唤醒更保守且更迟。降低／减少会增加邻车候选的唤醒 | **策略固定**，原型只观察。613 引入这组门槛，615 源码保留。 [613 变更][pk-613] · [615 候选门控][pk-target] |
| 滤波与样本新鲜度 | 615 最多 3 点／2.5 秒窗口，中值后 EMA 上行 350 ms、下行 750 ms。间隔超过 3 秒重建滤波。状态机用 3 秒新鲜度，遮挡稳定 800 ms 后仅接近信号加 8 dB | 变大更稳但拖慢到达和离开。变小更快但多径尖峰更易过阈。增大遮挡补偿会提早判近 | **策略固定**。遮挡补偿先记录、后校准。 [滤波][pk-filter] · [状态机][pk-logic] · [遮挡处理][pk-interactive-flow] |
| 离开确认／驻留 | 615 **2.0 秒**是远场确认，表单范围 1.5–20 秒。另需 **3 个远场样本**、距最后近场至少 **6 秒**，两道时间门可并行，且需满足离开资格 | 增大驻留／样本数减少误锁，也增加错过无线窗口的概率。减小更快，但遮挡或短时深衰落更易误锁 | **驻留按车**。样本下限和近场保护由策略固定。 [默认值][pk-default] · [设置校验][pk-form] · [离开判定][pk-logic] |
| 确认离开后的额外上锁延迟 | **本设计建议 0 秒**，确认后可另设等待秒数。615 中的 2.0 秒是连续远场驻留，未确认有独立的同义延迟项 | 增大会再等，方便在车旁返回，但更可能超出连接范围。降到 0 秒可在前置条件齐全时尽快交付 | **按车**。等待中回近、缺样、状态变化或撤权即取消。 |
| 断连和回程保护 | 615 样本失联抑制上锁 **10 秒**，蓝牙重置 **15 秒**。通常需断连且持续远场 **8 秒**，或断连后距最后近场至少 **12 秒**并满足断连／静默条件才重武装。锁后未结束的会话重新确认近场至少两样本、1 秒 | 增大会减少抖动和重复动作，但快速往返更容易需手动。缩短可能因暂时断连或信号回摆重复解锁 | **策略固定**。 [状态机][pk-logic] |
| 扫描方式／采样间隔 | 615 `SCAN_MODE_LOW_LATENCY`、ALL_MATCHES、`reportDelay=0`。无线扫描间隔由 Android／控制器决定，源码未声明固定射频间隔。连接态 GATT 读 RSSI 的调度与运行维护 tick 均为 **500 ms** | 延长读取周期更省电、远场凑齐三样本更慢。缩短会增加唤醒与无线负荷，未必有更多有效样本 | **设备策略**。原型量测低延迟窗口与电量，避免把维护 tick 当成扫描周期。 [扫描配置][pk-scan] · [GATT 与维护][pk-gatt-rssi] · [维护 tick][pk-tick] |
| 扫描停滞与巡检退避 | 615 **后台 30 秒，正常亮屏 8 秒**。连续两次停滞恢复后，常规离车零回调检查／节流为 **180 秒**，收到真实回调才清计数。亮屏／解锁的强制路径可在静默满 8 秒时硬恢复，仍有 8 秒节流及启动预算。常规首轮重启节流 25 秒 | 更短可早发现停滞，但会提高误重启和系统限频概率。更长可能延误扫码恢复。已官方连上时停滞检查跳过 | **按手机策略**。610（`7306513760a42f86b5e2342eaf331548a406e346`）为 10／4 秒。612（`cc359761cdcee79bd3d535b8ac7a20524ee77da4`）改 30／8 秒、离车退避 60 秒。613（`861176cbbfee97c8f8884a12d29d65dd53b55854`）把 60 改为 180 秒。615 README 和个别注释混有旧值，实际判断以代码为准。 [610 策略][pk-health-610] · [612 策略][pk-health-612] · [613 策略][pk-health-613] · [615 策略][pk-health] |
| 扫描异常与启动预算 | 615 错误 2／3／5 重建系统扫描代理，策略重试延时 **3 秒**。错误 6 延时 **6.5 秒**，普通失败 **1.8 秒**。30 秒至多 4 次启动、间隔至少 1 秒，还有未扫描时的维护检查 | 提高退避或间隔会减轻限频但中断更长。降低会放大故障、耗电和重启间隙 | **按手机策略**，口袋车控的恢复统一受一个预算约束。 [错误恢复策略][pk-scan-fail] · [扫描预算][pk-scan-budget] · [维护 tick][pk-tick] |
| 亮屏补拉、ACL 与 GATT | 615 允许在最后目标广播 **≤30 秒**、有完整身份、服务开启、官方 App 已安装而未就绪、且无近期同车 ACL 时补拉。补拉间隔至少 **5 秒**。同地址 ACL 握手保护 **5 秒**，旁路观察延迟 **1.5 秒**。连接态 RSSI 挂载超时 **3.5 秒**，重试间隔 **4.5 秒** | 扩大广播年龄或缩短 ACL 保护会增大过时唤醒和干扰鉴权概率。延长延迟／重试间隔可避让，但近场测距可能较晚 | **按手机／适配版本策略**。口袋车控同时核对拟使用的那条样本的时间和车辆代次，30 秒只用于补拉。 [亮屏门控][pk-interactive] · [补拉调用][pk-interactive-flow] · [ACL 保护][pk-wake] · [GATT 调度][pk-gatt] |
| 二次解锁与 Widget 锁态窗口 | 615 同连接回流要求 **≤90 秒**、明确 `LOCKED`。Widget 使用开关型按钮须 **≤45 秒**的相反锁态、方向明确。待发车控队列还有独立 **12 秒**寿命 | 窗口变长更容易用到陈旧状态。变短会更常因状态迟到拒绝。各窗口仅限定其自身证据 | **策略固定**。回流要在发送前复核。走 Widget 时须同时满足更紧的 Widget 门槛。 [回流锁态][pk-recovery] · [Widget 方向门控][pk-widget] · [待发期限][pk-pending] |

60 → 180 秒只指 BLE 扫描离车退避。615 的 `ServiceWatchdogReceiver` 另有 120 秒服务保活调度。口袋车控原型只验证用户已启动服务中的扫描恢复。 [服务保活][pk-service-watchdog]

## 4. 新增契约和授权

| 边界 | 拟议契约与现有落点 |
| --- | --- |
| **`CarTransport` / BLE 靠近适配器** | 查询可用性，按选中车和运行代次启动、订阅、停止。事件携带本机匿名车辆标识、采集单调时间、样本来源/质量、已验证身份或候选类别、BLE 链路与扫描健康。扫描、监听 ACL、可选连接态 RSSI 属于这里。停止应取消回调、定时和观察连接。该契约只产出观测。 |
| **`WearTransport`** | P0 的 `probe/connect/send/close` 和带代次的 `Session` 服务于手机与已配对穿戴节点的消息。Vela 的 `XiaomiLink` 和经典蓝牙 SPP 的 `BluetoothWatchLink` 由现有 `ModuleRegistry` 注册。BLE 车端的样本生命周期和可信对象独立。 [穿戴接口][pc-wear] · [通道注册][pc-registry] |
| **官方小组件** | 现有 `BrandAdapter.resolve()/read()` 读取当前官方卡片与动作，`GalaxyWidgets.clickAuthorizedControl()` 复核授权目标后点按。为靠近来源新增同车绑定、锁态新鲜度和实时图标方向校验。 [品牌接口][pc-brand] · [Widget 目标解析][pc-widget-resolve] · [Widget 派发][pc-widget] |
| **官方钥匙适配器** | 拟新增扫描后的受限唤醒和连接观测，按车探测可用入口，核对已配对的官方钥匙与原生被动解锁状态。可用性无法证明时报告「未证实，需核对」，由用户打开官方 App 核对。适配器只准备连接与回报观测，官方 App 负责认证及实际解锁。 |
| **`CapabilityPack`** | §2/§8 的概念在 P0 尚无实现。新增被动钥匙包，声明动作、允许方向、来源、最低风险、车辆和状态证据、回退选项，交由核心求交集和授权。锁动作用现有 `CarAction.LOCK` 配 `ControlDirection.LOCK` 或 `UNLOCK`。TEST 是只读请求。小组件当前锁态可用于方向推断，`VehicleStatus` 现有字段不足以提供按车、带来源与新鲜度的可信锁态记录。 [能力包边界][research] · [动作及方向][pc-action] · [方向解析][pc-direction] · [车况字段][pc-status] |
| **路由与诊断** | `ActionRouter` 新增靠近来源和手机按钮来源。当前私有 `AuthorizedTarget` 只接入米家或穿戴，执行器只派发 Widget。应复用核心集中准入、临发送重验和回执的方式，扩展获准通道、车粒度和请求仲裁。诊断复用 `GarageApp.appendEvent()/exportDiagnostics()` 与手机复制入口的呈现方式，新增 BLE 事件、脱敏过滤和手动文件导出。 [路由][pc-router] · [诊断][pc-garage] · [手机入口][pc-ui] |

### 能力包声明

| 能力 | 方向与风险 | 前置条件 |
| --- | --- | --- |
| 链路 TEST／状态 | 只读，低风险 | 当前车和适配选定。显示扫描、样本年龄、ACL、小组件可用性、唤醒准入和拟议动作。仅观测与演算。 |
| 提前唤醒 | 准备连接，独立授权，可能引发官方被动解锁 | 本轮选定唤醒备选、同车身份已验证、有新鲜接近证据且满足唤醒预算。官方被动解锁已开启并可用，入口须获准并经验证。原型由用户打开官方钥匙。 |
| 手机手动解锁 | `UNLOCK`，高风险 | 用户前台解锁手机后点明确按钮、已开通该车控车、车辆与当前小组件方向可核对。遇到官方要求验证时由用户完成。 |
| 手机手动上锁 | `LOCK`，敏感 | 同车同动作、手机用户显式触发、小组件方向与状态可核对，行驶或禁控时停用。 |
| 靠近解锁 | `UNLOCK`，高风险 | P3 产品决策已批准、该车单独 opt-in。小组件点按要求可信近场、同车锁态和有效解锁方向。唤醒备选须独立授权，按 §5 选用并交由官方被动钥匙执行。 |
| 离开上锁 | `LOCK`，敏感 | 该车另行 opt-in、本轮到过近场、持续远场、停车和可锁状态证据、同车小组件上锁方向仍可用。延迟结束复核。 |

**按车授权。** 在手机前台展示明确的车辆别名、官方客户端、绑定卡片、动作和风险。记录「允许车控」和新模块的靠近解锁、离开上锁、允许唤醒备选，后三项分别默认关闭。小组件派发沿用 `GarageApp.isArmed()` 的当前品牌及当前卡片授权。另建按车授权记录，绑定本地车辆 ID、Android 用户、已验证 BLE 身份、官方包/账号上下文（可获得时）、卡片 ID（小组件路径）、绑定代次及配置版本。唤醒备选须同时开启该车靠近解锁及备选授权。应用更新不继承未授予的靠近权限。显式切车、换卡、官方账号或目标变化、用户关闭、系统拒权、适配失效时作废旧提议。BLE MAC 或 RSSI 可被干扰，核心要求所选官方入口能唯一归属到该车，保留官方认证。归属缺证据时标「未证实，需核对」。 [现有授权][pc-garage] · [调研安全边界][research]

**绑定流程。** 用户先在官方 App 选车并连上已配对的钥匙，再在口袋车控选择对应卡片，进行短时只读核对。启用唤醒备选前另核对同车钥匙与官方被动解锁开关。遇到同名邻车、地址变化或官方切车，须重新核对同一物理车和官方控制对象。若平台只给出「某辆车已连接」，没有可靠的本车证据，TEST 说明缺口，手机按钮提供进入官方 App 的路径。按车设置记录连接／解锁／上锁阈值、离开驻留、额外上锁延迟、两项自动动作开关及唤醒备选授权。改动生效时提升配置代次并取消旧计时。

**与确认并存。** 需求中的 **13 秒**是 Watch/Vela 的确认界面等待。手机 `ConfirmationCoordinator` 转交 `Confirmation` 发放 15 秒穿戴票据，验证 `WearTransport.Session`、动作和 `BrandAdapter.Target.key()`，消费一次。米家手机确认窗口为 30 秒，小布试点只提供 TEST 和打开核对页。BLE 样本、亮屏或 ACL 都没有人的确认动作，不能套用 `prepare → execute`、借用穿戴会话或生成免确认票据。核心基于按车批准和当前证据准入小组件动作或唤醒请求。手机手动按钮采用显式前台确认，穿戴和语音继续通过各自原有入口。调研 §5 的最低确认级别及 §8 对通用自动化的解锁限制仍是审核依据。若批准 BLE 自动解锁试点，需限定为经验证的本地近场入口，通用自动化保持人工核准，官方二次确认交给车主。 [Watch 等待][pc-watch] · [Vela 等待][pc-vela] · [手机协调器][pc-confirm] · [手机票据][pc-ticket] · [调研红线][research]

**并发与撤销。** 以车辆、绑定代次、来源、会话和方向标识请求，使用单调时间限制待发期，初始可参考上游 12 秒。核心每车只容许一个有副作用的在途请求，官方钥匙唤醒也纳入靠近解锁的会话锁存。当前台手动和近场提议竞争时，先取消未交付的自动提议，已交付或结果未知的请求保留互斥直到核对或结束。行驶状态或可锁条件未知时，自动路径停在提示。进程重启重新建观测会话，只恢复配置。任何重复回调读取已记录结果，撤回会立即停止本模块派发和唤醒，官方钥匙的开关由官方 App 管理。

### 安全

- 小组件的锁图标可能被误当成动作方向。按官方 App 版本和卡片实测图标与锁态映射，派发前读取实时图标，核对同车的新鲜锁态、方向、卡片修订及按钮指纹。P0 解析可能使用绑定中的锁态，旧绑定或单次重绘不足以提供新鲜锁态。方向与独立车况冲突、加载中、切卡、官方弹层或映射未验证时阻断，交由用户核对。实际映射和锁屏可读性未证实，需核对。 [Widget 目标解析][pc-widget-resolve] · [方向解析][pc-direction] · [Widget 派发][pc-widget]
- 唤醒后官方可能已连但未解锁，或按自己的时机独立解锁。记录唤醒、同车连接、官方就绪和实际锁态各自的证据。连接成功或等待超时只更新观测状态。无车况确认时提示用户核对。官方解锁可能已开始时停止同轮 Widget 自动跟进。
- 官方能力只通过当前 Android 用户已绑定的官方卡片或获准的唤醒入口使用。遇到私有鉴权、官方 App 二次确认或车辆归属无法证明，由车主在官方 App 或实车处理。 [Android Widget Host][android-widget]

## 5. 用户行为和通道回退

| 操作 | 设计行为 |
| --- | --- |
| 靠近解锁开关 | 默认关。可只开启 TEST 看触发原因。经单独批准和按车确认后，每次有效接近只提议一次，主路径为小组件解锁。唤醒备选按车另行开启。重复回调、同会话手动上锁、旧锁态和接近抖动均阻止再次解锁。 |
| 离开上锁开关与延迟 | 默认关。可独立开启。页面展示「连续远场确认秒数」及「确认后再等几秒」，并显示近场保护、样本不足等等待理由。停留期间回到近场或状态变未知即撤销。自动上锁只走小组件。 |
| 手机手动按钮 | 两个明确按钮「上锁」「解锁」，标明选中车与可用通道。前台点按后核心重新解析目标。手动路径不等待自动近离驻留。手动上锁后抑制本轮靠近解锁。原型用现有授权小组件建立双方向基线，入口不可用时可打开官方 App。 |
| 语音／手环／手表触发 | 复用 `VoiceAdapter`、`VoiceIngress` 与 `WearTransport`，沿用各自的来源约束、指令白名单和确认。米家已有 `LOCK`／`UNLOCK` 命令，穿戴用车锁动作加方向，仍须当前匹配车辆和可用方向。小布保留 TEST 与核对页。BLE 开关只管近场自动化。新入口若展示被动钥匙动作，由核心执行调研报告 §5 的手机／官方确认要求。 [语音接口][pc-voice] · [米家方向][pc-mi] · [路由][pc-router] · [穿戴入口][pc-garage] |
| 状态未知或失败 | 显示「未点按」「已点按，待核对车况」「已唤醒，未观察到解锁」或「结果未知」。最后一类提示去官方 App 或检查实车。恢复后不重放，用户核对真实状态后可发起新动作。 |

### 自动动作的选择与回退

1. **(a) 小组件为主路径，负责双向车控。** 优先复用口袋车控已有的官方小组件托管和按方向执行能力。当前官方版本和卡片须完成适配，卡片须绑定到目标车、已获授权并能读取新鲜锁态和实时图标。已锁才允许按解锁方向，已解锁才允许按上锁方向，已达目标锁态则结束。核心在同一次派发中重读方向并匹配当前卡片、修订、槽位和按钮指纹，再调用 `GalaxyWidgets.clickAuthorizedControl()` 进入官方 View 的 `performClick()`。点按回执只确认宿主点按，最终以独立车况或实车锁态确认。 [P0 路由][pc-router] · [Widget 派发][pc-widget] · [方向解析][pc-direction]
2. **(b) 唤醒官方蓝牙钥匙仅作为靠近侧备选。** 若 (a) 的宿主等入口不可用且已确认尚未点按（`NOT_SENT`），仍有可信的同车、距离和车况证据，才可改选按车授权的 (b)。若在候选阶段就满足这些条件，可按 §3 做提前唤醒。须已配对同车官方钥匙，官方被动解锁明确开启且当前组合可用，并已验证获准的唤醒方式。模块只做扫描、唤醒和连接稳定性。认证及实际解锁由官方决定，时机与结果可能不同于本地 RSSI 判定。该路径无法按本模块的远场与延迟策略上锁。后台唤醒能力及官方被动解锁的可观察性未证实，需核对。原型可由用户打开官方 App 核验。
3. **失败回退。** 车辆、锁态、安全条件缺证据或互相冲突时，停止自动尝试并提示核对。遇到官方确认，由车主完成。靠近侧无可用备选或离开侧小组件不可用时，提示核对车况后使用手机手动入口或官方 App。一次靠近解锁意图只允许一条可能生效的路径。点按或唤醒已发起时，只观察车况直至确认或超时。动作可能已发起、超时或车况未知均禁止重试或切换。现有布尔回执不足以区分所有未点按与可能交付的情形，只有明确证据表明在点按前终止才允许改选。扫描恢复、卡片重绘或晚到回执只更新观测。

## 6. 整合形态、权限与数据

| 形态 | 裁决 |
| --- | --- |
| **内嵌手机 APK，静态注册并按需启动** | **推荐原型与首轮真机验证。** 可复用同一车控授权、活动卡片、Widget Host 和单一派发器，用户少装一个包。BLE 扫描、服务与诊断随模块开关停止。新增系统权限会声明在手机包中，按需向用户请求。组件共用 UID，隔离依赖模块契约和审查。 |
| **独立伴侣包 + 签名 IPC** | 保留为调研 §3/§9 的重型模块拆包选项。当扫描权限需要系统级包隔离、常驻成本明显或兼容组件有单独升级节奏时再评估。伴侣持有扫描与后台运行权限，只向核心提供版本化观测和状态。核心负责车辆、授权、确认及唤醒准入，小组件派发仍在原 Widget Host。各包无需共享 UID。通信须显式绑定，服务受 `signature` 权限保护，核对调用 UID/包及发行签名，校验协议版本、车辆、代次和时效。伴侣停用、卸载、断 IPC 或版本不符即时撤销会话。该形态需要再做签名轮换、配套升级和权限引导，并承担独立后台限制。 [调研拆包备选][research] · [Android 签名权限][android-signature] |

靠近模块的判定、状态读取和动作交付使用 BLE 观测、官方小组件及获准的钥匙唤醒入口。系统通知使用权及 `NotificationListenerService` 属于米家语音既有链路。靠近模块无需授权、绑定或调用该服务，可在通知使用权关闭时运行。

| 权限／系统设置 | 用途与申请条件 | 用户撤回方式 |
| --- | --- | --- |
| BLE 扫描和连接 | Android 12+ 用「附近设备」的 `BLUETOOTH_SCAN` 做广播扫描、`BLUETOOTH_CONNECT` 观察 ACL 及可选 GATT RSSI。当前 P0 已声明 `BLUETOOTH_CONNECT`，未声明扫描。仅在满足平台条件时使用 `neverForLocation` 并核对广播过滤，否则按适用场景申请 `ACCESS_FINE_LOCATION`。 | 关闭模块或在系统应用权限撤掉「附近设备」及按需授予的位置权。撤销系统共享的连接权可能影响现有 SPP，模块开关可单独停止 BLE 靠近。 [P0 Manifest][pc-manifest] · [Android 蓝牙权限][android-bt] |
| Android 9–11 兼容扫描 | 声明旧版 `BLUETOOTH`、`BLUETOOTH_ADMIN` 并取得扫描所需的 `ACCESS_FINE_LOCATION`。Android 10/11 若需由后台服务发现设备，另核对和申请 `ACCESS_BACKGROUND_LOCATION`。首试优先 Android 12+。旧系统未完成权限与 ROM 验证时只考虑前台 TEST 或手动路径。 | 在系统应用权限撤去位置或后台位置，可关闭蓝牙或停用模块。相应观测随即停用。 [Android 蓝牙权限][android-bt] |
| 后台运行／前台服务 | 用户开启监测后从可见页面启动独立靠近服务，使锁屏后可继续观察。声明 `FOREGROUND_SERVICE`，按适用的 Android 14+ 要求声明 `connectedDevice` 类型及 `FOREGROUND_SERVICE_CONNECTED_DEVICE` 并满足运行条件。P0 `BandService` 已用此类型服务穿戴。Android 12+ 限制后台启动 FGS，亮屏事件只处理已有服务，服务被系统停止后提示用户重新开启。 | 关闭模块、从本应用的运行状态入口或系统任务管理停止服务，或强制停止 App。未交付的请求随服务终止。 [P0 Manifest][pc-manifest] · [FGS 类型][android-fgs] · [后台启动限制][android-fgs-start] |
| 本应用通知显示（可选） | FGS 按系统要求提供本应用的运行状态通知。Android 13+ 的 `POST_NOTIFICATIONS` 仅用于显示该状态、停止入口和本应用提醒。拒绝显示时通过应用内状态和系统任务管理操作，车控链路照常按各自准入判断。 | 在系统应用通知页关闭权限或对应渠道。 [Android 通知权限][android-fgs-notification] |
| 电池优化白名单／ROM 保活（按需） | 仅在对照测试证实需要时，沿 `MainActivity` 现有引导由用户在系统设置调整电池优化及 ROM 后台设置。帮助特定 ROM 保持扫描和连接观察，效果待实测。后台启动和强停限制仍适用。原型不开机自启、周期保活唤醒和长时间唤醒锁。 | 在系统电池页恢复「优化」并关闭厂商自启动／后台保留。应用内关闭监测即时释放资源。 [P0 电池引导][pc-ui] · [Android Doze][android-doze] |
| Widget 授权和导出 | (a) 由用户通过系统 AppWidget Host 绑定指定官方卡片。导出用系统文件选择器写用户选定文件。 | 解绑卡片或撤销该车车控授权。文件由用户管理。 [Android Widget Host][android-widget] |
| 官方钥匙设置 | (b) 需同车的官方蓝牙钥匙已配对、官方被动解锁已开启且可用。 | 在口袋车控关闭该车的唤醒备选。如需停止官方自主解锁，可在官方 App 撤销被动解锁或解绑钥匙。 |

**数据流。** 车广播与可选连接态 RSSI → 手机 BLE 适配器 → 本机车辆匹配、滤波与状态机 → 核心准入。(a) 由宿主读卡片并点按，官方 App 将动作交给车辆。(b) 将唤醒交给官方钥匙，后续连接、认证与被动解锁由官方 App 处理。车况用可验证的同车锁态观察或实车核对。BLE 模块只保留按车配置和必要的本地身份映射。原始广播只为当次判断短暂使用，密钥和官方会话由官方 App 持有。伴侣方案的 IPC 仅传最小观测、车辆匿名 ID、时间和代次。两种形态的 BLE 观测、动作及诊断均在本机处理。穿戴入口只传现有控车业务消息。

**日志与撤回。** 本机滚动保存动作来源、匿名车 ID、来源类型与样本年龄、RSSI、配置快照、状态转移、阻断原因、点按或唤醒结果及后续车况观测。建议诊断保留上限为 7 天或 2 MiB，任一达到即轮转。界面允许清空、复制摘要、主动导出脱敏 ZIP。导出前二次清洗，去掉 MAC、VIN／尾号、车牌、账号、设备标识、原始 BLE 载荷、密钥和按钮句柄，每次导出重新匿名化车 ID。关闭模块停止写入，解绑可清除该车的本机记录。上游有动作时段快照和本机导出，口袋车控复用设计思想。 [上游诊断存储][pk-log] · [P0 诊断入口][pc-garage]

## 7. 固有限制与星耀 8 验证矩阵

- **车机 BLE 单连接槽位。** 上游记录一条物理连接会使车机停止广播，断开后才恢复。模块无法增加槽位。共享已有 ACL 的可行性和干扰程度要在星耀 8 上量测。已连无广播、扫描停滞和离开是三个不同的诊断结果。 [上游实车记录][pk-slot]
- **官方 App 自身的连接、鉴权和按钮。** 车主手机、车钥匙版本、官方 App、车机 OTA、系统限制、其他手机或钱包可能改变连接时机、被动解锁可用性与小组件按钮。上游一次记录中的握手耗时不能直接套用到星耀 8。后台唤醒、同车归属和旁路测距未证实，需核对。 [上游连接记录][pk-slot] · [Android BLE 后台行为][android-bg]
- **RSSI 硬件噪声。** 手机天线、握持方向、隔墙、人体遮挡和多径会改变 dBm。阈值只定义相对近／远，无法保证等价于固定米数或证明使用者身份。隔墙误判、二次回流与车旁误锁都需要负样本对照。 [上游滤波设计][pk-filter]

所有项目均待真机。先记录星耀 8 车机版本、原生 PE 开关、使用的官方 App/钥匙版本、手机及 ROM、授权与电量模式，再按车况作基线。分别采集 (a)「首次可信包 → 距离判定 → 小组件方向复核 → 点按 → 车锁实际变化」和 (b)「首次可信包 → 唤醒 → ACL／官方就绪 → 车锁实际变化」，并记录到车门口的时刻和取消原因。先测仅官方 App 的基线，再测运行 TEST，获准后才测自动动作。两项自动动作的验收均关闭系统通知使用权，全程无需点按或读取官方通知。小组件验证组关闭唤醒备选，并通过官方设置或对照试验排除官方原生被动开关锁的影响。锁态变化无法归因时记录「未证实，需核对」。

| 场景 | 观察与验收条件 |
| --- | --- |
| 罚站／走到车门仍没解锁 | 测长时离车冷启动、刚断开后返回、钥匙已连先停广播、快走。分辨扫描无回调、握手慢、小组件未就绪、距离门控和交付结果。对比门口等待与成功率，记录 P50/P95，进放量前由用户确定可接受上限。 |
| 车旁误锁与二次误解锁 | 测站在车门边、绕车、在车内停车或上下客、短时遮挡、折返、手机仍在车内、手动锁后站在车边、状态未知或在行驶。记录零次误锁、误解锁和方向反转。另测持续连接下的深谷回流，旧锁态或空锁态不得触发。 |
| 断连、零回调与资源恢复 | 测官方先连、其他钥匙占槽、手机蓝牙重启、扫描错误和静默、车机恢复广播、ACL 观察中断、App 强停重开。无信号不触发离开上锁，恢复后无旧动作重放，官方钥匙可正常重连。 |
| 锁屏／后台到达 | 测屏幕锁定、点亮未解锁、系统省电、系统回收服务、官方 App 被系统暂停、附近设备撤权。另在 Android 13+ 拒绝本应用通知显示时核对服务状态及停止入口，并验证两向车控。记录恢复层及提示，复核授权与官方验证的阻断点。 |
| 距离、遮挡和多车 | 建议标记 1／3／5／10／20 米，测手持、裤袋、背包、隔墙、车库多径、同品牌邻车和双 App 同装。对照广播与连接态 RSSI，按实测调参。相似候选不能触发，显式切车使旧绑定的回调失效。 |
| 小组件双向与方向阻断 | 核对手动与靠近解锁、离开上锁各自的车辆锁态。测未绑卡、过期图标、错误方向、卡片刷新、同品牌切车及官方弹层。应在同车方向明确时只点按一次，并记录真实锁态。 |
| 离开延迟与通道回退 | 测慢走、快走、停顿和延迟内折返，核实远场样本及 2.0 秒确认。测明确未点按、点按结果未知、已点按但车况未更新。离开上锁无自动备选。靠近解锁只有在明确未点按且备选准入有效时切换，物理锁态单独记录。 |
| 唤醒备选与官方行为 | 对照官方被动解锁开启且可用、关闭、无可用唤醒入口、同车连接后仍未解锁、官方独立解锁。验证关闭或不可用时无唤醒派发，唤醒后无小组件补点，官方未解锁时有诊断与手动入口。核对解锁由官方触发以及实际车锁变化。 |
| 电量及现有功能 | 同手机、同官方 App 条件对比仅官方、仅 TEST、监测开启三组；覆盖通勤与一夜待机，记录耗电、扫描重启数、前台服务时间及连接态时长。关闭模块后确认资源释放，分别检查现有小组件、语音和穿戴入口。 |

## 8. 分阶段验收与决策

| 阶段 | 交付与验收 | 用户决策 |
| --- | --- | --- |
| **设计** | 核对分支、上游 Release/源码与实际参数，评审状态机、权限、动作边界和验证矩阵。 | 是否进入原型，接受内嵌默认关闭，指定首测手机、ROM、官方客户端和星耀 8。 |
| **原型** | 先做手机手动按钮与 TEST。通过当前小组件的两方向点按并标清点按／车况。用 TEST 验证身份、样本、小组件锁态与方向和唤醒候选。禁控、权限撤销、显式切车、重复事件时零误派发。在官方 App 核对被动解锁及同车证据。 | 确认手动路径和诊断信息是否满足使用。决定是否启用后台监测，以及是否继续验证公开或获准的后台唤醒。 |
| **真机验证** | 按 §7 在无通知使用权、无通知点按的条件下验证小组件靠近解锁和离开上锁，以实车结果为准。单独验证唤醒备选及官方自主解锁的归属。测试样本内零误开、误锁、错车和重放，锁屏、失败及撤回行为均有记录。记录罚站率、门口等待和耗电。 | 明确批准试点的自动动作与适用车，决定延迟、电量和等待上限。只有同车官方入口、证据与授权成立时，才推进被动执行。 |
| **放量** | 每个「车型 × 官方 App × ROM」组合独立准入。至少先完成星耀 8 单车版的诊断、降级和一键停止验证。变更后若证据不足，退回手动／TEST。按测得的耗电、覆盖和权限隔离需要再评估拆包。 | 批准首批组合和默认值，决定保留为实验功能或推进独立伴侣包。 |

[research]: modular-on-demand-loading-20261129.md
[pc-registry]: ../../android/app/src/main/java/com/otrong/carcontrol/phone/ModuleRegistry.java
[pc-garage]: ../../android/app/src/main/java/com/otrong/carcontrol/phone/GarageApp.java
[pc-brand]: ../../android/app/src/main/java/com/otrong/carcontrol/phone/BrandAdapter.java
[pc-wear]: ../../android/app/src/main/java/com/otrong/carcontrol/phone/WearTransport.java
[pc-voice]: ../../android/app/src/main/java/com/otrong/carcontrol/phone/VoiceAdapter.java
[pc-mi]: ../../android/app/src/main/java/com/otrong/carcontrol/phone/MiHomeVoice.java
[pc-router]: ../../android/app/src/main/java/com/otrong/carcontrol/phone/ActionRouter.java
[pc-widget-resolve]: ../../android/app/src/main/java/com/otrong/carcontrol/phone/GalaxyWidgets.java#L438-L470
[pc-widget]: ../../android/app/src/main/java/com/otrong/carcontrol/phone/GalaxyWidgets.java#L550-L557
[pc-action]: ../../android/app/src/main/java/com/otrong/carcontrol/phone/CarAction.java
[pc-direction]: ../../android/app/src/main/java/com/otrong/carcontrol/phone/ControlDirection.java
[pc-status]: ../../android/app/src/main/java/com/otrong/carcontrol/phone/VehicleStatus.java
[pc-confirm]: ../../android/app/src/main/java/com/otrong/carcontrol/phone/ConfirmationCoordinator.java
[pc-ticket]: ../../android/app/src/main/java/com/otrong/carcontrol/phone/Confirmation.java#L7-L25
[pc-watch]: ../../android/watch/src/main/java/com/otrong/carcontrol/watch/WatchActivity.java#L850-L862
[pc-vela]: ../../band/src/common/garage-page.js#L1934-L1949
[pc-ui]: ../../android/app/src/main/java/com/otrong/carcontrol/phone/MainActivity.java
[pc-manifest]: ../../android/app/src/main/AndroidManifest.xml
[pk-repo]: https://github.com/yangyongyongyong/GeelyPassiveKey
[pk-release]: https://github.com/yangyongyongyong/GeelyPassiveKey/releases/tag/v4.6.15-min
[pk-614]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/993ec5937c702e1a7077d0e23b4b9516a0698937/docs/88_v4_6_14_dual_brand_and_multi_car_garage.md
[pk-615]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/.github/release-notes/v4.6.15-min.md
[pk-manifest]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/AndroidManifest.xml#L2-L5
[pk-brands]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/OfficialBrandPolicy.java
[pk-scan]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/PassiveKeyService.java#L1219-L1505
[pk-target]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/VehicleTargetSelector.java
[pk-wake]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/VehicleWakeGate.java
[pk-wake-flow]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/PassiveKeyService.java#L1646-L1757
[pk-bridge]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/GeelyBridge.java
[pk-filter]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/RssiFilter.java
[pk-logic]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/PassiveKeyLogic.java
[pk-rssi]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/PassiveKeyService.java#L2036-L2085
[pk-ready]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/PassiveKeyService.java#L2542-L2611
[pk-ready-gate]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/OfficialReadyGate.java
[pk-gatt]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/PassiveKeyService.java#L2613-L2685
[pk-gatt-rssi]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/PassiveKeyService.java#L2804-L3013
[pk-auth-event]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/PassiveKeyService.java#L2737-L2786
[pk-slot]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/docs/06_real_car_field_test_and_v2_ble_findings.md
[pk-pending]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/PendingControl.java#L3-L7
[pk-recovery]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/UnlockRecoveryPolicy.java
[pk-interactive-flow]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/PassiveKeyService.java#L3080-L3213
[pk-interactive]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/InteractiveWakePolicy.java
[pk-default]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/PassiveKeyDefaults.java
[pk-store]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/VehicleIdentityStore.java
[pk-profile]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/VehicleProfile.java
[pk-form]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/ThresholdSettingsForm.java
[pk-613]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/861176cbbfee97c8f8884a12d29d65dd53b55854/docs/87_v4_6_13_dense_ble_early_wake.md
[pk-health-610]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/7306513760a42f86b5e2342eaf331548a406e346/GeelyKeyRadarApp/src/com/luca/geelykeyradar/ScanHealthPolicy.java
[pk-health-612]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/cc359761cdcee79bd3d535b8ac7a20524ee77da4/GeelyKeyRadarApp/src/com/luca/geelykeyradar/ScanHealthPolicy.java
[pk-health-613]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/861176cbbfee97c8f8884a12d29d65dd53b55854/GeelyKeyRadarApp/src/com/luca/geelykeyradar/ScanHealthPolicy.java
[pk-health]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/ScanHealthPolicy.java
[pk-service-watchdog]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/ServiceWatchdogReceiver.java#L14-L31
[pk-scan-fail]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/ScanFailurePolicy.java
[pk-scan-budget]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/VehicleScanPolicy.java#L157
[pk-tick]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/PassiveKeyService.java#L3430-L3506
[pk-widget]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/WidgetTokenPolicy.java
[pk-log]: https://github.com/yangyongyongyong/GeelyPassiveKey/blob/0bbaec283682b32da73fff79a2dd6ba6b33d4442/GeelyKeyRadarApp/src/com/luca/geelykeyradar/DiagnosticLogStore.java
[android-bt]: https://developer.android.com/develop/connectivity/bluetooth/bt-permissions
[android-bg]: https://developer.android.com/develop/connectivity/bluetooth/ble/background
[android-fgs]: https://developer.android.com/develop/background-work/services/fgs/service-types
[android-fgs-start]: https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start
[android-fgs-notification]: https://developer.android.com/develop/ui/compose/notifications/notification-permission
[android-widget]: https://developer.android.com/develop/ui/views/appwidgets/host
[android-doze]: https://developer.android.com/training/monitoring-device-state/doze-standby
[android-signature]: https://developer.android.com/guide/topics/manifest/permission-element
