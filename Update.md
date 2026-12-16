# Update — v0.6.6.0 Beta

> 本版本主线：
> 1. **卫戍协议（autochess）战斗服协议全量对齐 + 对局流程打通**（见 §二）。
> 2. **生息演算（sandboxPerm / SANDBOX_V3「重启锚点」）修复：从 404/半成品 stub 到全流程可玩**（见 §三）；含 **蚀刻章（13 枚 `medal_sandbox_2_*`）接入 `MedalHelper`** 与 **21 个端点拆为独立 `@PostMapping`**。
>
> 真机：卫戍可连续打到 r10+；生息演算 21 个端点全部实现、官方 4 会话 99 步回放 0 BUG、HTTP 全链路冒烟 PASS（最终部署 jar 21:14:28）。

---

## 一、总体结果

| 指标 | 数值 |
|---|---|
| 6101 战斗服 op 解析 | **40 / 40 = 100% 严格**（s2c 14 op / 5087 帧；c2s 26 op / 5698 帧；parse 正好消费完 + rebuild 逐字节一致） |
| 战斗服帧合成 | 300 / 302(f5..f14) / 306 / 310(三形态) / 320 / 328 / 332 / 348 / 354 / 364 / 366 / 379 全部按官方字节布局 |
| 生息演算端点 | **21 / 21**（21 个独立 `@PostMapping`：19 个 `sandboxV3/*` + `changeTopic` + `pinTopic`；`/**` 兜底 `sandboxV2/*` 等，不 404/500） |
| 生息演算蚀刻章 | **13 / 13 接入 `MedalHelper`**（10 个 `Sbv3*` 模板 + 02 时装 + 01 合成章；seed/解锁/`medalFinish` 弹窗统一走 helper） |
| 生息演算官方回放 | **99 步（4 会话）0 BUG / 0 FAIL**；medal 事件 3/4/0/17 逐条 == 官方；终态 13 枚 == 官方；delta 自洽 0 mismatch |
| 生息演算 HTTP 冒烟 | 79 步、**21/21 路由**（+4 未知路由 `/**` 兜底 200）、**BUG=0 WARN=5**；sandboxPerm 与 medal 持久化 0 差异；medal 强制项 12/12；非 sandbox_2 奖章 0 变化 |
| 采购平台（sandbox_2 token 商店） | `getGoodList` 与官方 data 语义+键序一致；`SANDBOX_TOKEN` 购买分支生效（冒烟 PASS=9 FAIL=0） |
| 离线回归 | **130 类 / 1611 项断言 FAIL=0**（含 T86 124、T87 99、T88 80） |
| 编译/部署 | `mvnw -o compile` exit 0；jar 重建 21:14:28 并重启（10029/6101/6001，22 个 `@PostMapping` 无冲突） |

---

## 二、修复清单（卫戍协议 autochess）

### 1. 协议解析（6101 全 op，新增/定稿）
- **s2c**：`2`(HB) `6` `300` `302`(f5..f14 全字段) `306` `310`(16B/30B/58B) `320` `328` `332` `348` `354` `364` `366` `379`；
  **c2s**：`1` `5` `303` `307` `311` `313` `315` `317` `319` `321` `323` `325` `327` `331` `335` `337` `339` `341` `355` `357` `363` `367` `369` `371` `376` `378`。
- 关键语义更正：`307`=**PreparationReadyUp**；`315`=**ShopRefreshUp**；`376`=**UsePlayerSkillUp**；`311`=**SelfBattleFinishUp**；`313`=**HelpBattleFinishUp**；`319/320`=冻结；`327/328`=换位；`378/379`=QuickView 等。
- 客户端版本差异兼容：`311` A 布局优先（12 月客户端）/ 官方 B 布局兜底；`319` 容忍 0B 与 1B。

### 2. 帧合成与流程
- `302`：`selfIndex/state/round/forceEndTs` + 玩家块 + f5..f14；f5 敌人组数对齐官方；f10 漏怪清单来自 311 真实上报；f12 `{uidIndex, hpCost}`。
- `310` 三形态；`306`/`354`/`328`/`320`/`366`/`332`/`379`/`348`；`300` 合成按官方字节布局。
- 全员 AUTH 后只推一次首回合；准备等 `307 READY` 或 `normalPhaseTime`；`311`→有漏怪 state5 / 无漏怪下一回合；`313`→下一回合+hpCost；SP 轮 25s；Boss kind6/7+348 tick。
- **302 逐玩家下发**（`obUidIndex`=接收者自己）；**ready 双通道**（310 16B 单帧 + 逐玩家 302 kind3：块 state ready=3/其余=2、沿用原 `forceEndTs`）；**倒计时** `forceEndTs`=阶段截止时间。
- 顺带修复：`reslock.inventory` 整数形态；`T25`/`T49`/`T64`/`T80` 断言同步。

---

## 三、修复清单（生息演算 sandboxPerm / SANDBOX_V3「重启锚点」）

> 依据：2026-12-16 官服 4 个抓包会话（`2612161424`/`2612161500`/`2612161538`/`2612161541`，99 条 sandbox 请求 + 全程 syncData）；规范 `work/notes/_S_sandbox.md`、验收 `_S_sandbox_acceptance.md`、验证 `_S_sandbox_verify.md`。

### 1. 新增/重写文件
- `game/sandboxPerm.java`：**21 个端点各一个独立 `@PostMapping` 方法**（19×`/sandboxPerm/sandboxV3/*` + `/changeTopic` + `/pinTopic`）+ `/**` 兜底；`handle` 逻辑不变（账号锁/锁内重读/`apply`/`setUserData`/错误不写库/`[sandboxPerm]` 日志）。
- 新增 `game/sandbox/`：`SandboxV3Engine`（`apply`、before→after diff 自动生成 modified/deleted、`applySandboxMedals`、老账号深补齐、`-Dsandbox.now` 钉钟）、`SandboxV3Ops`（21 端点状态迁移 + 跨模块 tshop/medal/status/inventory + 成就/任务/商店/章节）、`SandboxDefaults`（fresh 模板）、`SandboxTutorialRoster`（node_01 教学 5 人）。
- `core/function/MedalHelper.java`：**+10 个 `Sbv3*` 模板**（`Sbv3BaseUpgrade` / `Sbv3QuestFinish` / `Sbv3BattleTaskCount` / `Sbv3GainCookbook` / `Sbv3ElectricScore` / `Sbv3ClearDebris` / `Sbv3PassDungeon` / `Sbv3DeployBuilding` / `Sbv3TechUnlock` / `Sbv3DungeonKillEnemyType`）；`EvalContext` 加 `sandboxPerm`/`sandboxPermMeta`；`medal_sandbox_2_` 前缀 seed（0 进度也落条目；合成章 01 seed `val:[]`）；4 参前缀版 `syncAndPutDelta(..., medalIdPrefix)`；`syncOnLogin` 保持通用（`/account/syncData` 自动补 13 枚，落库）。
- `LocalArknights_rootlocation/data/defaultSyncData.json`：`sandboxPerm` 补 `template.SANDBOX_V2.sandbox_1:null`、`sandbox_2.current:null`（现 == 官方 fresh 态）。其余 12 枚 sandbox 奖章由 helper seed（不写死 default）。
- `game/templateShop.java` + `data/shop/templateShop.json`：新增 `sandbox_2`「采购平台」（60 商品/5 组 preGroup）+ `buyGood` `SANDBOX_TOKEN` 分支（扣 `tshop.sandbox_2.coin`、记 `info`、发物品）。

### 2. 关键语义/逻辑（均经官方回放验证）
- `modified` 深合并；`deleted` 叶子 = 要删除的 key 列表。
- 单局 `current` 全生命周期：`createGame` → `chooseBand` →（node_01 自动教学队）→ `initRecruit` → `battleStart` → `battleFinish` → `settleGame`（`current=null`+结算）。
- 状态机 `0→1→2→3|6`；`3→nextDay→4→eventChoice→5→battleStart→2`；`6→settleGame→null`；`success=(power ≥ targetPowerValue)`。
- 公式（6/6 精确）：`battleFinish` `bag=prev+gain−cost`；`settleGame` score/reward/coin/token/tshop。
- 持久项：`base`/`inventory`/`tech`/`band`/`map.node/zone`/`quest`/`npc`/`dungeon`/`collect`/`game.modeId`/`summary`/`tshop`；表驱动 `sandbox_perm_table.json`（约 90 子表）。
- 老账号深补齐（缺 `current`/`V2.sandbox_1`/子树从 fresh 填，已有进度保留）。

### 3. 蚀刻章接入 `MedalHelper`（13 枚 `medal_sandbox_2_*`）
| 奖章 | 模板 / 前置 | 进度公式 | 状态 |
|---|---|---|---|
| 01 | 合成章（pre=02..12） | 前置全解锁 → 解锁（val `[]`、fts>0、`medalFinish` push） | 单测 |
| 02 | `GotItemBeforeTime`（时装 `char_264_f12yin@marthe#13`） | 拥有 → 1/1 | 模板沿用；抓包恒 0 |
| 03 | `Sbv3BaseUpgrade` [5] | `base.level/5` | **精确**（官方 1→2→3→4） |
| 04 | `Sbv3QuestFinish` [mainline4_7] | pending `state>=1` 或 complete 含之 → 1/1 | 抓包恒 0 |
| 05 | `Sbv3BattleTaskCount` [20] | `achieve_3_26[0]/20` | **精确**（3/5/8/10/11/13；未变强制下发） |
| 06 | `Sbv3GainCookbook` [10] | `max(0, inventory.cookbook.size()-4)/10` | **UNKNOWN**（抓包恒 0） |
| 07 | `Sbv3ElectricScore` [3000] | `achieve_2_3[0]/3000` | **精确**（1015→1060；未变强制） |
| 08 | `Sbv3ClearDebris` [43] | `base.debris.size()/43` | **精确**（1→2→3→4→5；未变强制） |
| 09 | `Sbv3PassDungeon` [3,0] | `max(0, #{dungeon.difficulty.*.state>=1}-1)/3` | **UNKNOWN** |
| 10 | `Sbv3DeployBuilding` [DECORATION,3] | `base.building` 按 `baseTrapData.itemId→trapType` 映射后 DECORATION 不同建筑数/3 | 表映射；抓包恒 0 |
| 11 | `Sbv3TechUnlock` [30] | `tech.unlock.size()/30` | **精确**（1..7） |
| 12 | `Sbv3DungeonKillEnemyType` [0,BOSS,3] | `sum(sandboxPermMeta.bossKillsByDiff[d≥0])/3` | **UNKNOWN**（待开发区战斗未模拟→恒 0） |
| 125 | `Sbv3DungeonKillEnemyType` [3,BOSS,3]（origin=12） | 同上 `d≥3`；需 12 已解锁 | **UNKNOWN** |
- 官方 medal delta 规律：battleFinish→05；homeSave→07+08；homeUpgrade→03；unlockTech→11；其它端点无；**强制项**（值未变也下发）：battleFinish 05、homeSave 07/08 —— 已保留（值取 helper 后终态完整 entry `{id,val,fts,rts}`）。
- 沙盒端点只做 `medal_sandbox_2_` 前缀评估 → 非 sandbox_2 奖章 0 变化；`syncOnLogin`（登录/`syncData`）走通用评估，老账号补齐 13 枚（`10000001` 实测 13 枚已补、`10000000` 下次登录补）。

### 4. 验证
- 离线回放 99 步：**0 BUG / 0 FAIL**（WARN=85 均为已分类近似：`shop.slots` 随机、`windDir`、`productionHarvest` 产量 72 vs 69、时间戳 ≤1s、`dexNav` 省略、私有 `sandboxPermMeta` 不下发）。
- 蚀刻章专项：**PASS 0 BUG/0 WARN**（seed 旧账号 0→13、default 1→13；事件 3/4/0/17 逐条 == 官方；终态 13 枚 == 官方；非 s2 0/0/0）。
- HTTP 冒烟（最终 jar 21:14:28，uid=10000002，`--restore`）：79 步、21/21 路由、**BUG=0 WARN=5**、持久化 0 差异、changeTopic struct_diff=0、medal 强制项 12/12、空 body×17 不 500、未知路由兜底 200。
- 采购平台冒烟：PASS=9 FAIL=0。
- 回归：**130 类 / 1611 项 FAIL=0**（T86=124、T87=99、T88=80）。

---

## 四、仍然有的问题 / 已知近似

### 卫戍协议（沿用）
1. **无法买干员**：商店 `store` 仍静态空表（coin=0、goods 空）；`315/321/319` 及 `341/371/367` 等只记日志，不写棋盘。
2. **开局不发资金**：未按官方初始金币/商店/商品表生成 `store`。
3. **倒计时**：已按阶段截止时间显示；战斗/联防/Boss 为近似上限；阶段可因“全员准备/战斗结束/联防结束”提前切换（设计如此）；SP 25s 为折中值。
4. 地图无干员/无法布阵；单方准备仍等满；观战/表情/装备/技能只记日志；服务端不模拟战斗、hpCost 只写 f12 不实际扣 hp；f5 细节近似；断线重连等未验证。

### 生息演算
1. **`沙洲遗闻`（sandbox_1 / SANDBOX_V2）未实现玩法**：只做 `/**` 兜底空 delta/`result`；本轮只修 **`重启锚点`（sandbox_2 / SANDBOX_V3）**。
2. **蚀刻章 UNKNOWN**：`06`（食谱基准 4）、`09`（待开发区建设基准）、`12/125`（待开发区 BOSS 击杀；`sandboxPermMeta.bossKillsByDiff` 暂无写入方 → 恒 0）、`01/02/04` 抓包未触发解锁（已单测）、`medalFinish` push 形状无抓包样本（沿用 helper 约定）。
3. **近似项**：`shop.slots`/天气/风向随机；`productionHarvest` 产量公式近似（72 vs 官方 69）；时间戳 ±1s；`dexNav` 不下发；`medal` 仅 sandbox_2 13 枚接入（其它既有奖章逻辑未动）；事件仅抓包 2 个；部分 band/科技开局效果仅覆盖抓包项。
4. **`sandboxPermMeta` 私有节点**：`{nextIdx}`（+预留 `bossKillsByDiff`），不下发、客户端忽略；`/account/syncData` 多一节点；老账号无 meta 时首局 `game.idx` 可能从 1 重计。
5. **`changeTopic` 对已有进度**：保留进度（官方只证明空账号 `sandbox_2:null→fresh`）。
6. **采购平台购买**：官方无 `buyGood sandbox_2` 抓包；扣 `tshop.sandbox_2.coin`/记 `info`/发物品/`modified` 形状按 `ACTIVITY_ITEM`+tshop 类比；真机扣款购买与名片解锁表现待验。
7. **未抓到/未验证**：错误响应兜底（非法参数 `{result:1,msg}` 不写库）；成就/音乐/任务推进条件部分常量；真机逐项 UI 体验；`sandboxV2` 全部。

---

## 五、验证记录 & 部署

- `mvnw -o compile` exit 0；`_regress_all.py` → **130 类 / 1611 项 FAIL=0**（T86 124、T87 99、T88 80）。
- 卫戍：`PacingVerify` 268/268、`validate_pacing` 237/237、`Op300` 自检；真机 2 人 funny 连续到 r10+。
- 生息演算：离线 99 步 0 BUG；medal 专项 0 BUG/0 WARN；HTTP 冒烟 BUG=0（最终 jar 21:14:28）；采购平台 PASS=9；BUG 台账 6/6 verified（B01–B06）。
- **部署**：本版最终 jar **21:14:28**（42457235B）→ 21:14:46 启动（pid 12636/40748）；22 个 `@PostMapping` 启动无冲突；10029/6101/6001 监听；`Started ArknightsApplication in 1.49 seconds`。
- 账号：测试号 10000002 已 `--restore` 回旧骨架；`10000001` 登录后 13 枚 sandbox 奖章已自动补齐（05=[[5,20]] 等）；`10000000` 下次登录/syncData 补 13 枚；主账号未被测试流程写入。

## 六、相关文件

- 服务端：`game/autochessBattle/*`、`game/autoChessPerm.java`、`game/reslock.java`；生息演算：`game/sandboxPerm.java`、`game/sandbox/*`、`core/function/MedalHelper.java`、`game/templateShop.java`、`data/shop/templateShop.json`、`data/defaultSyncData.json`、`data/sandbox/*`。
- 笔记：卫戍 `work/notes/_S_ops*.md`、`_S_pacing.md`、`autochess-802-progress.md`；生息演算 `_S_sandbox.md`（规范/delta/表映射/medal 接入/UNKNOWN）、`_S_sandbox_verify.md`、`_S_sandbox_acceptance.md`（lead 验收/部署）。
- 自检/回放：`work/tmp/pacing/*`；`work/tmp/sandbox/{spec,verify,impl,shop}/*`；`work/tools/_sbx_*.py`（含 `_sbx_verify_medal.py`）、`_sbx_replay.py`、`DbSandboxInfo.java`、`DbMedalInfo.java`、`DbRestoreUser.java`。
- 测试：`work/tools/arknights-tests/src/T86SandboxTest.java`、`T87SandboxReplayTest.java`、`T88SandboxMedalTest.java`、`T51Test.java`（sandbox_2 preGroup）。
- 抓包：`capture-kit/captures/2612161541-1797406906/` 等 4 会话（生息演算）、`2611171848-1794912497/`（卫戍 6101）。
