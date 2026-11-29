# 领克穿戴端功能识别排查

**基线** `216a7e065bf962dda3f3d91f20ebed6d94785bb2`（v0.3.8）。2026-11-29 刷新 `origin/main` 后，主工作树的 `HEAD`、`main` 和 `origin/main` 一致。本次核对 APK 资源、源码、现有测试和文档，设备证据来自用户描述。

## 结论

用户 2026-11-29 12:29 的 Watch 5（SPP）截图描述显示「已连接」、447 km、电量 62%、油量 42%，控制项依次为「车锁」「功能2 状态未知」「车窗」。本轮未取得独立原图、同一时刻的手机卡片、两端安装版本、车型、按钮采集记录或 SPP 原始回包。

- **「功能2」固定对应第二个容器 `fr_window`（`lynk_window`）。** v0.3.8 的 Watch 和手环都用这个名字填补缺失的短标签。容器名和穿戴端位置只标识槽位，第二槽实际配置的功能仍待验证。
- **「状态未知」来自手机的槽位识别结果 `controlStates.lynk_window = "unknown"`。** 手机保留了槽位，但这一轮扫描未建立可用按钮，或按钮缺少有效的分类证据。该提示与总续航、电量、油量、驻车文案和更新时间分开传输。现有材料能定位到这个分支，无法据此确定第二槽的图标、描述或标记具体在哪一步失效。
- 主线已有领克独立分类表，七种候选功能都已有图标候选名和描述词。旧参考副本里的空图标前缀仍反映在通用 `WidgetIcons` 路径上。当前主要缺口是**运行时图标变体覆盖、单槽失败原因可见性，以及官方图标状态与实车动作的对照样本**。初始 XML 和资源名称不足以判定开关方向。

## 1. 材料核对

| 材料 | 核对结果与范围 |
| --- | --- |
| 车主 APK `base.apk.1`，4.2.9 / 402090100 | 已验证。读取 `D:\zzz\outputs\muse-jobs\01a2134c-d256-70d3-b3c9-305d0ac0cfbf` 下的 `lynk-widget-parse.md`、`summary.json`、`drawable-names.txt`，并核对 `resources.txt`、中型布局 XML 和原包。重算 SHA-256 为 `62f87947a43090620fb96d058a5092a037093f1a57cfc37966a2bea4f3ab53c3`，与记录一致。 |
| 4.3.0 镜像包 / 403101250 | 已查阅 2026-11-25 的 androguard 4.1.4 交叉核对记录。记录显示两个 provider、receiver action 集、布局 ID 名集合、确认节点及九个候选图标名（含两个空槽图标）与 4.2.9 一致，版本和部分资源编号不同。本轮在输出目录未找到镜像包文件，4.3.0 以归档结论为依据。 [交叉核对记录（第 1 节）](discovery.md) |
| 4.3.1 / 403101550 | 已做本地静态复核。使用现有 `lynk-official-4.3.1.apk`，SHA-256 为 `3d0e3460504a9b1e37b0dbcb312dbde47d97c31f910312a125ee178d59bdf0a2`。以 aapt2 36.1.0 核实包名 `com.lynkco.customer`、两个 provider、各自初始布局、七个控制选择器的两态引用和设置页三项。中型布局 62 节点 / 56 ID、小型布局 42 节点 / 39 ID，资源 ID **名称集合**分别与 4.2.9 相同。这一结论覆盖静态资源，运行时绑定和实车行为待验。旧文档中「4.3.1 未核对」是当时的记录。 |
| 本地移植副本与仓库文档 | 已找到 `D:\zzz\lynkco-port-reference`，核对其中的 `BrandConfig`、`LynkWidgets`、`WidgetIcons`、`WidgetReadings`。参考副本 `ICON_RESOURCE_PREFIX = null`，无独立的领克轮廓目录。评审旧段落曾写「7 选 4」与「仅手机人工确认」。v0.3.8 以当前 `CONFIGURABLE` 扫描和 `GarageApp` 为准。当前语音分支只开放 TEST 和锁、窗、后备箱切换。车主实车反馈覆盖语音文档所记的那次锁切换。 [发现](discovery.md) · [兼容性](compatibility.md) · [语音](voice.md) · [整合评审](../lynk-integration-review.md) |

4.2.9 和 4.3.1 的 `activity_widget` 都显示「车控功能1、2、3」。同一 APK 的中型卡 `ListWidgetProvider` 用 `layout_widget`，布局依次定义 `fr_unlock`、`fr_window`、`fr_kjck`、`fr_ccqk`，第四项初始为 `gone`。代码兼容这四个容器，正常只回传可见项，加载或确认期间可以保留之前的槽位。小型 `SmallWidget` 用 `layout_small_widget`，主线的控车宿主只绑定指定的中型 provider。七个选择器的存在与三项配置页面可以同时成立。车型能选哪些功能、第四容器何时出现、是否存在别的配置形态，仍需逐车型采集。 [BrandConfig 的领克映射](../../android/app/src/main/java/com/otrong/carcontrol/phone/BrandConfig.java#L99) · [可见槽位回传](../../android/app/src/main/java/com/otrong/carcontrol/phone/GalaxyWidgets.java#L544)

## 2. 七种候选功能的识别矩阵

**已验证**表示 APK 资源、源码或用户描述中能直接复核的事实。**文档推断**表示名称、文案或历史材料提示的关联。**待验证**表示已有线索，需取本车型运行时证据。**无证据**表示目前没有该项关联的记录。

表中选择器是 `@drawable/selector_widget_control_*`。每个 XML 都是 `<selector>`，声明 `state_selected=false / true` 两个 `@mipmap` 子项。表内两项的顺序只表示 XML 的选中条件，`off/on` 是资源名的一部分。当前实际绘制哪张图、对应车的什么状态，以及点按是打开、关闭还是无动作，均需真机确认。四个控制 ImageView 初始 XML 未声明 `src`、控制图标背景或 `contentDescription`，控制容器内只有 ImageView 和加载进度节点。描述列给出**代码接受的示例**，实际文案须记录运行时的点击节点及图标节点。

| 候选功能 | 图标名 / 选择器后缀 | Drawable 子项（`mipmap/`，false → true） | `contentDescription` | 槽位容器 | 状态字段或方向 | v0.3.8 手表显示 |
| --- | --- | --- | --- | --- | --- | --- |
| 车锁 | **已验证** `lock` | **已验证** `ic_ck_js_off` → `ic_ck_js_on`，代码两项均在表 | **待验证** 运行时可核对「车锁」「锁车」「车门已上锁」等 | **文档推断** `fr_unlock` 的命名和确认标题提示锁。截图第 1 槽标签与此相符，重配后须看该槽实际内容 | **待验证** 已上锁/已解锁、下一次切换及弹窗方向。代码能区分已知锁扣轮廓，未由此写入锁态或方向 | **已识别（截图标签）**「车锁」。匹配的方向标记可显示「上锁」或「解锁」 |
| 车窗 | **已验证** `window` | **已验证** `ic_ck_cc_off` → `ic_ck_cc_on`，代码两项均在表 | **待验证** 检查「车窗」「关闭车窗」「车窗微开」「车窗全开」等是否实际出现 | **文档推断** `fr_window` 有窗的命名线索。截图第三槽显示「车窗」，其容器仍待核对，第二槽的类别未知 | **待验证** 关闭、微开、全开及下一次方向。一般窗图只给类别，明确描述或匹配的车主标记才能细分 | **已识别（截图第 3 槽标签）**「车窗」。细分可显示「窗微开」「窗全开」「关窗」。第 2 槽实际显示「功能2 状态未知」 |
| 发动机 | **已验证** `engine` | **已验证** `ic_ck_yq_off` → `ic_ck_yq_on`，代码两项均在表 | **待验证** 「发动机」「启动发动机」「关闭发动机」 | **无证据** 本车型的分配和可见性未确认 | **待验证** 启动/停止/拒绝及对应图标，未找到独立槽位状态字段 | **待验证**。若分类命中则显示「发动机」 |
| 快速降温 | **已验证** `fast_down_temperature` | **已验证** `ic_hj_jsjw_off` → `ic_hj_jsjw_on`，代码两项均在表 | **待验证** 「快速降温」「极速降温」 | **无证据** 本车型的分配和可见性未确认 | **待验证** 降温启动/停止/被限制，未找到独立槽位状态字段 | **待验证**。若分类命中则显示「快降温」 |
| 快速升温 | **已验证** `fast_up_temperature` | **已验证** `ic_hj_jssw_off` → `ic_hj_jssw_on`，代码两项均在表 | **待验证** 「快速升温」「极速升温」 | **无证据** 本车型的分配和可见性未确认 | **待验证** 升温启动/停止/被限制，未找到独立槽位状态字段 | **待验证**。若分类命中则显示「快升温」 |
| 天窗 | **已验证** `sky_window` | **已验证** `ic_ck_tc_off` → `ic_ck_tc_on`，代码两项均在表 | **待验证** 「天窗」「打开天窗」「关闭天窗」 | **无证据** 本车型的分配和可见性未确认 | **待验证** 实际开合、是否只支持某个方向，未找到独立槽位状态字段 | **待验证**。若分类命中则显示「天窗」 |
| 后备箱 | **已验证** `trunk` | **已验证** `ic_ck_hbx_off3` → `ic_ck_hbx_on3`，代码两项均在表 | **待验证** 「打开后备箱」「关闭后备箱」「电动尾门」等 | **无证据** 本车型的分配和可见性未确认 | **待验证** 解闩、开启、关闭及车辆支持情况，未找到独立槽位状态字段 | **待验证**。若分类命中则显示「后备箱」 |

七类遵循同一套回退规则。可见槽位当前无可用按钮，或有按钮却无分类、无匹配标记时，使用 `unknown`。有缓存短标签时可能看到「〈原标签〉 状态未知」，没有短标签时显示「功能N 状态未知」。矩阵中的「待验证」表示证据状态，现有穿戴界面用「状态未知」提示。隐藏槽位正常不显示。主线另外支持「寻车」「充电口」分类。 [描述与轮廓目录](../../android/app/src/main/java/com/otrong/carcontrol/phone/LynkWidgetIcons.java#L52) · [短标签生成](../../android/app/src/main/java/com/otrong/carcontrol/phone/GalaxyWidgets.java#L68) · [Watch 标签与状态](../../android/watch/src/main/java/com/otrong/carcontrol/watch/WatchProtocol.java#L277)

## 3. 截图槽位与失败分支

### 截图上的三个位置

手机按固定容器顺序生成 `mapped`，Watch 接收后保序过滤品牌、最多取四项。手环走相同的槽位 ID 与回退标签。手机上的卡片有可配置的功能，穿戴端会用本次返回的短标签渲染该 ID。 [槽位到 action](../../android/app/src/main/java/com/otrong/carcontrol/phone/LynkWidgets.java#L28) · [Watch 回包消费](../../android/watch/src/main/java/com/otrong/carcontrol/watch/WatchActivity.java#L772) · [手环回退标签](../../band/src/common/garage-page.js#L22)

| 截图位置 | v0.3.8 容器定位 | 标签来源与证据 |
| --- | --- | --- |
| 1 · 车锁 | 当前回包保持主线顺序且第二项为 `lynk_window` 时，前一项只能是 `fr_unlock` / `unlock` / `lynk_unlock` | 有类别标签。明确描述或锁图标能产生「车锁」，车主标记「锁」且方向为空也能产生同样文字，旧短标签还可能被缓存。截图无法区分这三种来源，也无法断定上锁或解锁。 |
| 2 · 功能2 状态未知 | **`fr_window` / `window` / `lynk_window`**。这一项可由文字反查协议 ID。`kjck`、`ccqk` 的默认名分别是「功能3」「功能4」 | `controlStates` 中该项为 `unknown`，没有可用的 `controlLabels` 值。固定槽位映射已参与生成回包。具体是扫描跳过，还是扫描成功但识别或标记失效，截图无法区分。 |
| 3 · 车窗 | 位于 `fr_window` 后，候选为 `fr_kjck` / `kjck` / `lynk_kjck`，或 `fr_ccqk` / `ccqk_on` / `lynk_ccqk`。按初始可见布局推断前者，实际需拿到 `mapped[2]` 或手机容器名 | 正常标记入口只允许「车窗微开」「车窗全开」，其短标签为「窗微开」「窗全开」或「关窗」。截图的纯「车窗」在正常数据路径上指向自动分类 `Kind.WINDOW` 或该分类的缓存。仍不能区分图标和描述，也不能证明这个容器在其他配置里仍为车窗。 |
| 未显示的兼容位置 | `fr_ccqk` 初始隐藏。若本车显示了这个容器，第三项也有可能是它，届时需核对 `fr_kjck` 的可见性 | 未找到此次两容器可见性、功能配置或点击结果。两者的功能和方向均需核实，资源 ID 的拼音不能填入映射。 |

### 手机到穿戴端的代码路径

1. **产生按钮候选。** `GalaxyWidgets.buttons()` 确认官方卡片、正常布局和 provider 版本，再让 `WidgetTree.buttons()` 扫描。每项需要唯一可见容器、未加载、指定 ImageView 有 drawable 和非零尺寸，以及唯一可点击且有监听的节点。可见性、父级 enabled、尺寸和监听都为条件。重复点击节点、图标缺失、布局未量出尺寸或渲染异常均可使 `current.get(slot)` 为空。当前 `catch (RuntimeException)` 不记录原因。 [宿主扫描](../../android/app/src/main/java/com/otrong/carcontrol/phone/GalaxyWidgets.java#L329) · [按钮过滤与渲染](../../android/app/src/main/java/com/otrong/carcontrol/phone/WidgetTree.java#L126) · [点击节点要求](../../android/app/src/main/java/com/otrong/carcontrol/phone/WidgetTree.java#L244)
2. **分类证据。** 扫描读取点击节点的 `contentDescription`，为空才读图标节点的描述，只做 trim，再匹配明确字符串。领克的 `iconPrefix = null` 使共享 `WidgetIcons.identify()` 返回空。独立 `LynkWidgetIcons.identify()` 会检查当前 drawable 的 `getCurrent()`，若是可读的 `BitmapDrawable`，按 96×96、alpha ≥ 128 的轮廓，与从领克 APK 已命名的 mipmap 读出的轮廓等值比较。变体未列入、轮廓变化、缺少有效 alpha、当前子图非 BitmapDrawable 或跨类别撞轮廓可造成图标无法分类。已命中的描述可以独立提供分类。当描述、图标同时有判定且类别不同，整体分类返回空。未取得第二槽的原始描述、drawable 类型或图标判定。 [通用 WidgetIcons](../../android/app/src/main/java/com/otrong/carcontrol/phone/WidgetIcons.java#L31) · [领克分类](../../android/app/src/main/java/com/otrong/carcontrol/phone/LynkWidgetIcons.java#L52) · [轮廓提取](../../android/app/src/main/java/com/otrong/carcontrol/phone/LynkWidgetIcons.java#L145)
3. **车主标记与签名。** `lynkcoWidgetCards` 的卡片 `bindings` 持久化 `LynkMark`。当前 `slot`、签名、描述都相同才匹配。签名含 provider versionCode、官方包最后更新时间、日夜模式、槽位名、点击资源名、描述和 48×48 渲染像素的 SHA-256。正常扫描得到同槽的新按钮且签名不同时，会移除旧标记并持久化。单纯隐藏、加载或暂时没组成按钮时可能保留旧标记，但当次没有可用匹配。一次点按换图、切日夜、重新配置或更新官方包都可能使标记失效。领克 widget 变更回调还会清空待确认令牌。没有证据表明用户原先为第二槽做过标记。 [标记匹配](../../android/app/src/main/java/com/otrong/carcontrol/phone/LynkMark.java#L3) · [签名字段](../../android/app/src/main/java/com/otrong/carcontrol/phone/WidgetTree.java#L159) · [版本信号](../../android/app/src/main/java/com/otrong/carcontrol/phone/GalaxyWidgets.java#L680) · [画面签名](../../android/app/src/main/java/com/otrong/carcontrol/phone/WidgetTree.java#L297) · [令牌失效](../../android/app/src/main/java/com/otrong/carcontrol/phone/GarageApp.java#L468)
4. **形成画面。** `LynkWidgets.slotState()` 优先判确认和加载。若两者都没有，`button == null`，或 `match`、`lynkIcon`、有效标记均无，即为 `UNKNOWN`。 `GalaxyWidgets.lynkControls()` 为可见槽返回 `Control(target=null, …, "unknown", 缓存标签或空)`。 `GarageApp.withState()` 把位置、短标签和状态分别放入 `mapped`、`controlLabels`、`controlStates`。Watch 遇到无有效短标签时用固定名，遇到 `unknown` 显示「状态未知」并禁用点按。手机端 `prepare/execute` 也会拦截。手环消费同一组字段。整体载荷过长时编码器可以裁掉 `controlStates`，该分支会使提示丢失，无法产生截图已有的「状态未知」。 [槽位判定](../../android/app/src/main/java/com/otrong/carcontrol/phone/LynkWidgets.java#L38) · [手机回包](../../android/app/src/main/java/com/otrong/carcontrol/phone/GarageApp.java#L1045) · [Watch 显示与禁用](../../android/watch/src/main/java/com/otrong/carcontrol/watch/WatchActivity.java#L1603) · [手环状态解析](../../band/src/common/garage-page.js#L170) · [回包裁剪](../../android/app/src/main/java/com/otrong/carcontrol/phone/BandMessage.java#L113)

**车况读数。** `WidgetTree.read()` 从 `condition_ll/condition_txt` 取车况文字，从 `time` 取更新时间。 `WidgetReadings` 使用月日+时分（支持部分年月日和上午/下午写法）的通用解析，并丢弃无有效时间、未来超限或无任何有效续航/能源值的读数。 `condition_txt` 作为 `motion` 文本透传，未建立七种功能的逐项开关状态。旧有效读数可随 `vehicleCached` 回传，穿戴端也有上次快照。447 km 对应车况总续航显示（用户截图描述中的「总里程」）。三项数值说明车况有可显示内容，不能恢复当时原始 `time` 或证明槽位状态已读出。配置为 `CONFIGURABLE` 时，`validReading=false` 不走动态品牌的提前退出，仍能扫描领克槽位。有效车况另用于某些语音和官方确认判断。 [读数入口](../../android/app/src/main/java/com/otrong/carcontrol/phone/WidgetTree.java#L44) · [读数解析](../../android/app/src/main/java/com/otrong/carcontrol/phone/WidgetReadings.java#L52) · [车况保留](../../android/app/src/main/java/com/otrong/carcontrol/phone/GalaxyWidgets.java#L449)

**确认流程。** `verify` 初始隐藏，静态标题「确认解锁车辆吗？」旁有 `tv_verify`、`tv_cancel`。穿戴手动操作经 prepare/token 流程。启用穿戴确认时，Watch 界面限时 13 秒，手机令牌有效期 15 秒。主线允许已识别的锁/窗/后备箱切换或匹配的锁窗方向标记，在授权有效、派发前车况有效、同卡新 revision、5 秒内且标题匹配时提交一次官方卡内确认。条件不满足时回退到手机处理。其余分类名称可能显示，官方浮层何时出现、是否要求指纹或跳 App 和实车是否执行，仍需现场核对。已转交回执记录的是已提交的点击。 [派发与匹配](../../android/app/src/main/java/com/otrong/carcontrol/phone/GarageApp.java#L760) · [官方确认判定](../../android/app/src/main/java/com/otrong/carcontrol/phone/GarageApp.java#L836) · [标题规则](../../android/app/src/main/java/com/otrong/carcontrol/phone/LynkConfirmation.java)

## 4. 根因分类与优先级

优先级从 P0 到 P2。S 为局部改动或一组取证，M 为跨模块或覆盖多个状态，L 为多车型联合验收。

| 分类 | 已定位的缺口或所需证据 | 优先级 / 工作量 |
| --- | --- | --- |
| 代码能修 | 一个 `unknown` 折叠了扫描跳过、分类不明、描述与图标冲突、标记失效等原因，穿戴端只回退到「功能N」。可为缺图/尺寸/唯一点击等分支增加可观测结果，以及明确的待验证文案。处理识别异常时保留可诊断信息。 | P0 / S–M |
| 代码能修 | 领克分类依赖可读位图和固定的 mipmap 名单。两份 APK 均有表外 `ic_hj_jsjw`、`ic_hj_jssw`，寻车的 `ic_ck_xc` 系列也未列入本版寻车候选（本版只列 `ic_kjck_cx`）。空调资源系列存在，但本版无独立领克空调分类。资源名缺席可直接复核，是否碰巧匹配其他等轮廓、是否被本车卡使用仍要采样。补分支按实际命中的变体及描述做。 | P1 / M |
| 要真机采样 | 为实际出现的功能采图标在两个状态下的渲染、资源或可复对的像素特征、点击节点/描述和 `condition_txt/time` 原文。需要记录配置更换、日夜模式、状态切换前后的签名。 | P0 / M |
| 要车主真机点按 | 用设置页与实车反馈确认第二槽、`kjck`、`ccqk` 的功能与下一动作。锁窗分别核对两个方向及窗的微开/全开。记录 `verify` 的标题、触发条件、取消及授权确认后实际结果。一个车型只确认该车型、版本和配置。 | P0 / M（本次目标车）。P2 / L（不同车型和动力版本） |

## 5. 真机点按矩阵

先在已驻车、已登录且绑定目标车的**同一张官方中型卡**上做第 1–3 项。优先保留当前配置。若手机桌面卡与伴侣托管卡为不同实例，各自记录设置、槽位名与截图。Watch 对照伴侣当前绑定实例。使用官方卡上已由设置页或明确文字认出的动作，未知项先取证再点。发动机、窗、天窗和尾门只在车主现场、车型支持且周围条件适合时操作。

为每次点按建立一组记录，包含车型/年款/动力、领克 App 版本、伴侣和穿戴版本、连接通道、日夜模式、设置页配置、显示位置、容器/图标/点击节点名（拿不到写未取得）、本地时间和时区、官方卡/伴侣/Watch 前后截图、按钮文字及描述、车的实际前后状态、弹窗原文与回执。 `time` 与 `condition_txt` 原样抄录，另记拍摄时间。可用伴侣预览的标记对话框抄下容器名、描述、签名和自动类别，采集时取消对话框即可。按钮进不了预览对话框时，记录这个现象和可见图标。截图可做视觉比对，像素指纹还需采集入口提供可重现的渲染数据。 [现有预览入口](../../android/app/src/main/java/com/otrong/carcontrol/phone/MainActivity.java#L1049)

| 顺序 / 点击位置 | 点前记录 | 点后记录 | 可以确认什么 |
| --- | --- | --- | --- |
| 1 · 手机官方中卡齿轮与刷新 | 截当前设置页「车控功能1、2、3」、手机整卡、Watch 全屏，记录截图第二槽和第三槽。保留现有标记 | 刷新完成后再次记录同三处画面，抄 `condition_txt/time`、伴侣预览提供的 ID 和签名。若后来要换槽，只改一个配置并记录改动 | 同一回包或容器 ID 可锁定第三槽。刷新前后可排查暂态或旧值。仅有截图可缩小图标范围 |
| 2 · 原配置第二槽及其官方控制 | 用设置页核对官方中卡第二槽实际配置，记录 `fr_window` 是否有图标/描述/签名，截 Watch「功能2」 | 官方功能明确后再点。拍加载、弹窗或跳转、刷新后的图标和文字，记录车是否变化。若不能辨明控制，结束于记录可见性和描述 | 两态、同一容器、可复对位图和实车结果齐备可填该车型的单槽条目。仅发现容器或单帧不足以填方向 |
| 3 · 第三槽及出现的第四容器（`kjck` / `ccqk`） | 分别对照设置名、伴侣容器名和 Watch 标签。第四项未出现时记录车型及该配置下不可见 | 对设置已确认的控制逐个点，记录各自图标、描述、确认和车的动作。另做一次经车主允许的单槽换位并比对标签是否随功能走 | 同卡 ID + 配置 + 实车变化可填此配置的容器与方向。单次不可见只说明该配置未展示 |
| 4 · 官方卡锁按钮 | 先在车辆或官方 App 核实已锁/已解锁，截锁扣图和文字 | 两个起始状态各做一次，记录是否直接切换、`verify` 原文、实际锁态和复刷图标 | 两向可填锁的状态及动作样本。只有锁扣图只能填候选类别 |
| 5 · 官方卡车窗微开、全开及关窗（有哪项做哪项） | 记录实际闭合、微开或全开，分别保存起始图和文字 | 核实窗位实际变化，分开记录微开、全开、关闭和对应回传。记录明确方向文案 | 可填该车型窗的各状态，区分普通窗图、微开与全开。只看到「车窗」只能填类别 |
| 6 · 官方卡发动机 | 车主确认车型具备该控制及当前启动状态 | 分别记录允许的启动和停止动作、卡片提示与实际车辆状态。没有停止入口或被拒绝时按实记录 | 两态可填当前车型映射。拒绝/无入口仅缩小支持范围 |
| 7 · 官方卡快速降温、快速升温（分开记录） | 记录当前空调与功能开关，分别截图实际可选项 | 核对开启/结束时的图、文字、进度和官方 App/车辆空调状态。观察另一温控项是否连带变化 | 有各自两态和实车反馈可填两项。同一轮廓或只有一次点击时仅确认候选和触发记录 |
| 8 · 官方卡天窗 | 实车核实当前开度和支持的方向 | 截实际开合、卡片状态及确认/拒绝文案 | 可填已测方向和对应图。只出现功能项则只确认本配置能看到 |
| 9 · 官方卡后备箱 | 实车核实是否关闭、是否为电动尾门 | 核对是仅解闩、打开、关闭还是拒绝，分别留图、提示及实际尾门状态 | 有两态才填方向。只有一次开启或一次图标变化时仅记录那次动作 |
| 10 · 对已识别动作复测 `verify` | 按同一功能和方向记录是否首次、当前授权、网络/车辆状态和采集时刻 | 有卡内确认时先拍标题和按钮，首次可取消并记录车无变化。车主允许再做一次正式确认，记录时间和实车回执。跳 App、指纹/密码、授权提示、直接执行也独立记结果 | 确认该次路径与时间。首次/再次、两个方向、不同车型都实际复测后才可总结触发规律 |
| 11 · 跨状态及穿戴对照 | 记录已知类别、签名、描述和现有标记。用同一受控状态核对 Watch 5 SPP，另选已适配手环 | 在日夜/配置变化或自然状态切换后重读签名。若后续允许测试，按同样顺序记录准备文案、超时或取消及同步结果 | 分清旧标记、轮廓变体与传输显示。仅穿戴截图不能还原官方位图、状态或确认触发 |

填表所需的最小组合为**同一实例中可确认的功能和容器 + 点按前后真实车况 + 两态图标/描述及时间 + 可复对的资源或渲染数据**。样本不足时保留候选。同一个测试动作的「已转交」提示和实车结果分别记录。

## 6. 修复清单和验收

| 优先级 / 工作量 | 后续改动建议 | 验收与真机条件 |
| --- | --- | --- |
| P0 / S | 统一 Watch 和手环的未知项文案。类别尚未确认时主标签用「待验证」，位置可作为辅助信息。已知类别但反馈未确认可显示类别和独立状态。加载/官方确认用各自提示。保留稳定 wire ID 与手机侧拦截，并校验长回包时的状态优先级。 | 静态/回包样例覆盖无标签、旧标签、加载、确认、隐藏和四槽满载。Watch 5 SPP 与一台现有手环都可复现未知槽展示且不能发出执行。已识别相邻槽仍显示正确标签。 |
| P0 / M | 扩充现有手机预览的只读采样入口。逐容器记录扫描结果、点击节点数量、可见性、drawable/current 类型、描述来源、轮廓和渲染指纹、版本和 revision、标记命中/失效以及读数原文。即使没有 `Button` 也能查看容器原因。用一份手机记录与穿戴 `mapped/controlLabels/controlStates` 对齐。 | 用缺图、零尺寸、重复点击节点、分类冲突、标记失效样例分别得到可区分的原因。在用户当前同一品牌卡片和 Watch SPP 上捕获第二槽，把截图归入一个具体分支。 |
| P1 / M | 按实测补 `LynkWidgetIcons` 的资源变体、必要的 drawable 类型和描述分支。为当前子图缺失/位图不可读独立判空，保留已验证描述的分类能力。将分类、实际状态和下一动作分别表示，轮廓冲突保持待核对。 | 先用 4.2.9 / 4.3.1 的真实资源样例做回归，再用实机日夜模式和开关两态对照。七类逐项验证标签和命中来源。新列入的名称来自实际卡样本，开关方向仍需车主以真实状态确认。 |
| P1 / M | 完善 `LynkMark` 和缓存标签的失效。把加载、暂不可读、已观察到签名变更分别记录。已证实身份变化时同步清除旧标签及操作授权目标。可考虑为同一已确认功能保存分别验证过的状态签名，原签名与旧数据仍按精确匹配约束。 | 真机覆盖同槽换功能、换槽、日夜切换、点按换图、官方包更新、重启恢复和短暂隐藏。旧确认 token 一律不能用于新签名。重新认出时只恢复通过核对的类别/方向。 |
| P2 / M | 以真机原文补充 `condition_txt/time` 解析和采样测试。车况新鲜度、类别、动作状态分别展示和判定。 | 至少取得本车型两次刷新及无车况样本，覆盖实测日期格式、占位、旧值和逆序更新。无效时间保持未知。对照官方 App 与 Watch/手环逐项回传。 |
| P2 / L | 用车主点按记录验证 `verify` 的匹配规则和车型配置边界，按已验证的条件补充规则或保留人工确认。 | 用目标车型和至少一种不同配置覆盖锁窗两向、后备箱、出现的其他功能。确认同卡/新 revision/5 秒/匹配标题的行为，再验取消、过期、切卡、权限变化、无弹窗、跳 App 或指纹的回退。保留每次实车反馈。 |

后续采集须核实截图所用的实际包版本和车型、第二槽的具体失败分支和车主标记历史、第一槽标签来源、第三槽确切容器、`kjck/ccqk` 的可见条件及功能方向、七类运行时两态和车型菜单范围、`condition_txt/time` 的原始格式、`verify` 的真实触发规律，以及手环端的对应实机表现。现有测试源码覆盖模拟缺图/加载/换槽/确认和官方窗图资源的注入场景，本轮仅阅读其断言。 [现有测试](../../android/app/src/androidTest/java/com/otrong/carcontrol/phone/LynkCardInstrumentation.java#L87)
