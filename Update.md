# Update — v0.6.6.5 Beta

> 本版本主线：
> 1. **卫戍协议（autochess）战斗服协议全量对齐 + 对局流程打通**（见 §二）。
> 2. **生息演算（sandboxPerm / SANDBOX_V3「重启锚点」）修复：从 404/半成品 stub 到全流程可玩**（见 §三）；含 **蚀刻章（13 枚 medal_sandbox_2_*）接入 MedalHelper** 与 **21 个端点拆为独立 @PostMapping**。
> 3. **生息演算 V2「沙洲遗闻」接入 + V3 新抓包补齐（12-17）**（见 §三·五、§三·六）：新增 **V2 `sandbox_1`/`SANDBOX_V2` 10 端点**（官方 22 步回放逐值 0 差异）；V3 补 **`eatFood`/`giveUpGame`/`changeTopic` 双向/`applyFinishStory` + 售货部族 5 端点（`shopSell/shopBuy/shopRefresh/shopBuyRecruit/homeShopSell`）** + 长局差异修复；**`changeTopic` 按用户口径「不把另一主题置 null、保留两份进度」**；显式路由 **38 个**（V3 26 + V2 10 + changeTopic/pinTopic）。
> 4. **游戏内公告接入**（见 §四）：公告中心（`/gameBulletin` + `bulletinList`/`bulletin/{cid}`）、主界面公告/预告（`announce_meta`）接官服实时数据 + **CDN 内容本地化**（`data/cdn/` 194 文件/47.8MB，由 `communityCDN.java` 在 `/loongling/localark/**` 统一提供）+ 离线 fallback 快照。
>
> 真机：卫戍可连续打到 r10+；生息演算显式路由 38 个（V3 26 + V2 10 + changeTopic/pinTopic）全部实现；V2 官方 22 步回放逐值 0 差异、V3 旧 4 会话 99 步回放 0 回归、新抓包 S1 219/229、S2 37/38（HTTP 38/38）、**S3 62/62 干净（engine+HTTP）**；用户主号实机已试玩 V2 全流程 + V3 多局（0 ERROR/0 兜底）；游戏内公告列表/详情/弹窗/图片/公告页均正常（010029 实机 + 同刻官方对比）。

---

## 一、总体结果

| 指标 | 数值 |
|---|---|
| 6101 战斗服 op 解析 | **40 / 40 = 100% 严格**（s2c 14 op / 5087 帧；c2s 26 op / 5698 帧；parse 正好消费完 + rebuild 逐字节一致） |
| 战斗服帧合成 | 300 / 302(f5..f14) / 306 / 310(三形态) / 320 / 328 / 332 / 348 / 354 / 364 / 366 / 379 全部按官方字节布局 |
| 生息演算端点 | **38 / 38 显式路由**（26 个 `sandboxV3/*` + 10 个 `sandboxV2/*` + `changeTopic` + `pinTopic`，各一个独立 `@PostMapping`；`/**` 兜底未抓到端点，不 404/500） |
| 生息演算蚀刻章 | V3 **13 / 13 接入 MedalHelper**（10 个 Sbv3* 模板 + 02 时装 + 01 合成章；seed/解锁/medalFinish 弹窗统一走 helper）；V2 medal_sandbox_1_02 由 V2 引擎维护（val=[[1,2]]，只增不减） |
| 生息演算官方回放 | **V2：官方 22 步逐值 0 差异**（含 deleted 树/settleGame 全树）；**V3 旧 4 会话 99 步 0 回归**；V3 新抓包：**S1 219/229 干净（deltaDiff=0/stateDiff=0；9 步 dirty 均为 battleFinish 跨模块 dexNav；`sandboxPerm` 本体 0 差异）**、**S2 37/38 干净（HTTP 38/38）**、**S3 62/62 干净（engine+HTTP；5 商店端点全对）**；官方基线 S1/S2/S3 回放 0 差异（S1 终态==S2 起始、S2 终态==S3 起始、idx 7..20→21→22/23/24 连续） |
| 生息演算 HTTP 回放 | 新抓包 HTTP（10000002 备份→注入官方起始态→逐步 POST→syncData 校验→还原）：**S1 219/229、S2 38/38、S3 62/62（去时钟）**、`finishStory` **PASS 20/20**、`sandboxPermMeta` 0 泄漏、持久化==合并态、10000002 原样还原；旧 79 步冒烟基线保留 |
| 采购平台（sandbox_2 token 商店） | `getGoodList` 与官方 data 语义+键序一致；`SANDBOX_TOKEN` 购买分支生效（冒烟 PASS=9 FAIL=0） |
| 游戏内公告 | **公告中心 + 公告元数据 + 公告页 全部接官服**（live + 缓存 + fallback）；**CDN 本地镜像 194 文件/47.8MB**（cache-through 后磁盘 244 文件/51.9MB）由 `communityCDN.java` 提供；10029 最终全链路 **PASS=138 / FAIL=0**（19 详情/46 页/146 图/72 字体/缓存/安全/回归）；公告接口零 BUG |
| 离线回归 | **134 类 / 2430 项断言 FAIL=0**（含 T90 322、T91 33、T92 22、T86 124、T87 99、T88 80、T89 404；审计脚本 0 FAIL） |
| 编译/部署 | `mvnw -o compile` exit 0；12:35:09 jar（旧）；**19:16:26 jar 第一版**（V2+V3 新抓包）→ 19:16:31 重启；**19:25:48 jar 第二版**（S1 长尾 + story/MedalHelper）→ 19:26:02 重启；**20:13:29 jar 第三版**（V3 商店族 5 端点 + S3 修复，42,566,224 B）→ 20:13:32 重启 `Started` 20:13:35（10029/6101/6001）；旧 jar 备份 `work/tmp/sandbox2/{jar_before_1915,jar_v1_1916}.jar`、`work/tmp/sandbox3/jar_v2_1925.jar` |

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

## 二·五、卫戍协议 V3_1_1「规程」真实规则接入（方案 A；12-19）

> 用户 18:44 拍板：**目标 `act3autochess` V3_1_1（第三期下半，= 客户端当前版本）、不保留 V3_1 兼容、数据用 `C:\Users\lingj\Desktop\arkData\gamedata`（官方 CN 80.2.0 / 130334 / 2026-12-04）**。
> 方案 A = 在 LocalArknights 内新增 Java 真实规则层；**不移植**上游 `Stronghold-Protocol` 的 GPL `server/sim` 代码（仅参考规则/公式后重写；数据由官方表经构建脚本生成，保留来源与 NOTICE）。
> 依据：`work/tmp/stronghold/extract/{MVP_DATA,MVP_PROTO,MVP_ROOM_CONTEXT,MVP_VERIFY,MVP_RULES_API}.md`、`work/notes/_S_autochess_v3_1_1.md`、`work/tmp/stronghold/FINAL_ACCEPTANCE_AC_V3_1_1.md`。

### 1. 数据（`LocalArknights_rootlocation/data/autochess/`：16 JSON / 6,620,159 B + README）
- 由 `work/tools/_ac_build_data.py` 从 `arkData\gamedata` 调上游只读 `tools/build-data.mjs --version act3autochess@V3_1_1 --offline` 构建；与上游 commit 的 `data/versions/act3autochess-v3_1_1/*.json` **16/16 文件 SHA-256 全等**；`--check` PASS。
- 覆盖 `activity_table` V3_1_1（37 表）+ 根 `autoChessData`（34 表）+ character/skill/uniequip/battle_equip/levels 等 58 表；`config/bands/bonds/bosses/chess/items/stages/enemies/waves/tuning/choices/effects/factions/garrisons/tokens/backups`。
- `_ac_golden.mjs` 从上游 Node 只读产出 30 个 `(mode,seed)` 黄金样本 `ac_golden_r1.json`（RNG mulberry32/池/商店/ban/波次/升级/收入）。

### 2. 规则引擎（新包 `game/autochessBattle/rules/`，11 文件；纯 Java 无 Spring/DB/网络）
- `AutoChessRng`（mulberry32 + deriveSeed，与上游逐位一致）、`AutoChessData`（16 JSON 加载/索引/全部常量）、`AutoChessPositions`（棋盘 `(row<<16)|col`、手牌 `slot=-position`、部署图、PosUnit）、`AutoChessPlayerState` / `AutoChessMatchState`（`pool/itemPoolDebt/rngShopState/pendingFunds/bossOvertimeApplied/setup/offers/battle/result` 全字段快照）、`AutoChessPool`、`AutoChessBonds`（26 条基础激活/档位/调和/助力；模式生效 18/26）、`AutoChessWaves`（f5 兜底）、`AutoChessBattleReport`（311/313 输入）、`AutoChessResult`、`AutoChessRules`（init/startRound/refresh/freeze/upgrade/buy/sell/pickReward/pickChoice/movePositions/equip/reportBattle/finishRound/settle/endPrep/beginBattle/snapshot/fromJson/prepOf 等）。
- 规则要点：R1 收入 4（`single_funny`=6；`band_lmlee` R1/R2=0、R3=15）；升级价 standard `[5,8,10,11,11]`、normal+ `[5,8,11,12,13]`；刷新 1；未花完资金清零（`band_cannot` 留钱+利息）；可见棋池 142 / 精英 3 份 / 2 合 1（`chess_char_2_18_a`）；商店 copy-weighted；普通/联防漏怪 `min(10,counted)` 每只 1 LP；Boss/隐秘团队 LP 用 `lpr`、150s 后每秒 1（按剩余 LP 比例分摊）；隐藏回合仅 r14 击败 Boss 且层数解锁（P1）→ 默认 r14 结算；`hiddenUnlocked` 可强制。
- 对拍：黄金 30 用例 **1692 子项全过**；`T93AutoChessRulesTest` **723 项全过**（常量/对拍/经济/商店/布阵/羁绊/回合·LP·Boss·隐藏·淘汰/视图·SP·装备/快照回环/pendingFunds）。

### 3. 服务器接线（802 / 300 / 6101 / HTTP / DB）
- **`AutoChessPlan`**（与 802/300/规则同源、按 teamId 确定）：`stageSeed` 恒 `0x908D6AEE`；stage/boss/hidden 按 mode 池；bannedBonds（funny 2 addon / normal+hard 5 core+5 addon）、bannedChess（funny 32 / normal·hard 142）、bannedOptions、inactiveEnemyKeys、`activeBondIds`（18/26）、`bossHp=floor(blood×(alive+0.01))`。`RoomServer` 802 / `Op300` / `AutoChessBattleContext.register` 统一改用它；`actNode` 切 `V3_1_1`。
- **`AutoChessServerRules`**（会话桥）：每队一份 `AutoChessRules`；init（plan 的 stage/boss/seed/bannedBonds/bannedChess）→ R1 → 每回合同步 ctx（hp/shopLv/bandId/dead）；开局建 `autochessBattle`+玩家行、`updateRound`、结束 `finishBattle`；`finishRound` 结果 → `settleGame`。
- **`AutoChessPrepAdapter`**（规则状态 → Prep）：`302 f7 / 306 / 354` 同构同源；真实 store（level/coin/upgradePrice/refreshPrice/freeRefreshCnt/goods/refreshSeq）、charChess（instId/equipInstIds/identifier/soldPrice）、equipChess（EQUIP 全量，含已穿）、positions（上阵 `(row<<16)|col` + 手牌 `-handIdx` + 装备区 `-tempIdx, chessType=1`；已穿装备不进 positions）、bonds（funny 18 / normal 26，真实 isActive/charCnt/层数）、maxDeploymentCnt、playerSkillStatus（band effectId）、roundAnalytics。
- **6101 行为**：
  - `303`（整局刷怪表）优先驱动 f5/f9/f11；首回合等 303 就绪再推 kind3（1.2s 兜底）。
  - `302`：f8 `hp=Σ存活玩家hp`、f11 真实 bossHp、f12 真实 hpCost（下一回合）、f7 真实 Prep；`306` 主动 Prep 实时流；`354` 仅 317 应答；`328` 回真实盟约（nUpdatedBonds 不再恒 0）；`379` 真实部署/装备/盟约。
  - c2s：`315` 刷新→306(self)；`317`=ShopBuy→**仅 354**（`requestId|code 0/1|Prep 买后状态`）；`319` 冻结→320+306(+310/366)；`321` 升级→306+310+366:0002；`323` 装备→306；`325` 卖/销毁→306；`327` 布阵（整表校验归属/部署位/冲突/上限）→328+310+306；`331`→332；`376`→310+306；`355/357` 观察；`307` ready；`311/313`→规则 `reportBattle`→`finishRound`（真扣 LP/淘汰/下一回合/收入/清店/隐藏/结果，313 取最完整一份不重复计数）。
  - `getSceneInfo` 地址修为 `ip:multiServer(6101)`（原 `ip:null`）；`syncInfo` 保持 battleInfo；`PICK_MODE`/`createTeam` 落 `modeId`。
- **HTTP/结算**：`multiBattleFinish` 解密战报与规则结果 merge（补 `teamWin/killCnt/completeState/modeId/bandId/bossRecord/onStageChars/onStageBond/teamInfo/beginTs/endTs`）；`settleGame` 补 `playerDataDelta`（`autochessPerm.seasons.{act3autochess}.{farmCoin,trophyNum}` 累积值）。

### 4. 验证（12-19 19:xx）
- `mvnw -o compile` exit 0；`_regress_all.py` → **136 类 / 3189 项 FAIL=0**（新增 T93 723、T94 36；原 134 类/2430 项含 T25 19/T64 7 保持 PASS）。
- 6101 真协议 2 人 funny 端到端（`work/tools/_ac_e2e.py`；测试号 10000002/10000003；日志 `work/tmp/stronghold/e2e4.out`）：AUTH→300→303→302 kind3（f5 真实 r1/r2；store 4 槽/资金 4/18 bonds）→317 买棋（354 code=0，扣 2 金、入手牌 -9）→315 刷新（扣 1/seq2）→319 冻结（320+306 全店 F）→327 布阵 `(10,4)`（328=141B 含 18 bonds、310、306 `pos=a0004`）→321 升级（p2 R2：lv2/扣 5/新增 slot4/366:0002）→307 ready→311 漏 1→kind5→313→R2（p1 hp 24→23、f5 r2 真实、p1 收入 5）→R2 311 空→R3（p1 23、p2 24、p2 lv2、收入 6）全部符合。
- HTTP：`getSceneInfo` → `address=10.169.155.108:6101`；`syncInfo` 正常；`T94` 覆盖 Plan 确定/模式差异/禁棋/18·26 盟约/买装备装棋卖棋/306·354 字节往返/311 漏 2→LP 22→R2/快照回环。
- `PacingVerify` 期望已按真实规则更新并复跑：**260 PASS / 0 FAIL**（328 141B/nBond=18、379 18/26、r14 未击败 Boss 结束不推 r15）；`validate_pacing.py` 的旧硬断言（空 store/f7/f11、恒 26 bonds）属 V3_1 占位，不在 `_regress_all`，待 P1 更新/加 `--real-rules`。

### 5. 已知限制 / P1（本轮）
1. **规则层 P1 未做**（接口/字段已留）：羁绊层数效果（层数恒 0；隐藏核心默认不解锁）、策略指令链与多数经济钩子（仅 `coin_carry_over`/`give_coin_in_round`/`bandInitialFunds`；其余见 `MVP_DATA §12.0`）、装备/道具效果与消耗型装备、机变选项效果、驻守/召唤物/自选/补位/悬赏、协防 helper 算法、Boss 配对/部位/奖杯、单人核心选组重建池。
2. **待真机确认**：V3_1_1 真机 303↔f5 逐行（当前以 046 V3_1 303 形状验证）、`317` 失败 code 语义、`328 nUpdatedBonds` 具体内容、f8 4 人分组、f11 血池公式、`isSpecial` COMB 特招、f6/f13/f14 真值、SP 选人 `331` 全员/超时→302 kind3、`376` 技能效果。
3. **重连**：规则引擎内存态（快照可 `snapshot()/fromJson` 序列化），尚未落 DB；服重启/掉线重连恢复为 P1。
4. **旧基线**：`PacingVerify` 已更新但未入 `_regress_all`；`validate_pacing.py` 旧断言待改；`T25/T64/T93/T94` 已入全量回归。

---

## 三、修复清单（生息演算 sandboxPerm / SANDBOX_V3「重启锚点」）

> 依据：2026-12-16 官服 4 个抓包会话（`2612161424`/`2612161500`/`2612161538`/`2612161541`，99 条 sandbox 请求 + 全程 syncData）；规范 `work/notes/_S_sandbox.md`、验收 `_S_sandbox_acceptance.md`、验证 `_S_sandbox_verify.md`。

### 1. 新增/重写文件
- `game/sandboxPerm.java`：**21 个端点各一个独立 `@PostMapping` 方法**（19×`/sandboxPerm/sandboxV3/*` + `/changeTopic` + `/pinTopic`）+ `/**` 兜底；`handle` 逻辑不变。
- 新增 `game/sandbox/`：`SandboxV3Engine`（`apply`、before→after diff 自动生成 modified/deleted、`applySandboxMedals`、老账号深补齐）、`SandboxV3Ops`（21 端点状态迁移 + 跨模块 tshop/medal/status/inventory + 成就/任务/商店/章节）、`SandboxDefaults`、`SandboxTutorialRoster`。
- `core/function/MedalHelper.java`：**+10 个 `Sbv3*` 模板**；`EvalContext` 加 `sandboxPerm`/`sandboxPermMeta`；`medal_sandbox_2_` 前缀 seed（0 进度也落条目；合成章 01 seed `val:[]`）；4 参前缀版 `syncAndPutDelta(..., medalIdPrefix)`；`syncOnLogin` 保持通用。
- `LocalArknights_rootlocation/data/defaultSyncData.json`：`sandboxPerm` 补 `template.SANDBOX_V2.sandbox_1:null`、`sandbox_2.current:null`（== 官方 fresh 态）。
- `game/templateShop.java` + `data/shop/templateShop.json`：新增 `sandbox_2`「采购平台」（60 商品/5 组 preGroup）+ `buyGood` `SANDBOX_TOKEN` 分支。

### 2. 关键语义/逻辑（均经官方回放验证）
- `modified` 深合并；`deleted` 叶子 = 要删除的 key 列表。
- 单局 `current` 全生命周期：`createGame` → `chooseBand` →（node_01 自动教学队）→ `initRecruit` → `battleStart` → `battleFinish` → `settleGame`（`current=null`+结算）。
- 状态机 `0→1→2→3|6`；`3→nextDay→4→eventChoice→5→battleStart→2`；`6→settleGame→null`；`success=(power ≥ targetPowerValue)`。
- 公式（6/6 精确）：`battleFinish` `bag=prev+gain−cost`；`settleGame` score/reward/coin/token/tshop。
- 持久项：`base`/`inventory`/`tech`/`band`/`map.node/zone`/`quest`/`npc`/`dungeon`/`collect`/`game.modeId`/`summary`/`tshop`；表驱动 `sandbox_perm_table.json`（约 90 子表）。
- 老账号深补齐；`deleted` 语义、npc 深补齐、settle coin 目标、清杂消耗品等 B01–B05 迭代修复。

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
- 沙盒端点只做 `medal_sandbox_2_` 前缀评估 → 非 sandbox_2 奖章 0 变化；`syncOnLogin`（登录/`syncData`）走通用评估，老账号补齐 13 枚（`10000001` 实测 13 枚已补；`10000000` 下次登录补）。

### 4. 验证
- 离线回放 99 步：**0 BUG / 0 FAIL**（WARN=85 均为已分类近似：`shop.slots` 随机、`windDir`、`productionHarvest` 产量 72 vs 69、时间戳 ≤1s、`dexNav` 省略、私有 `sandboxPermMeta` 不下发）。
- 蚀刻章专项：**PASS 0 BUG/0 WARN**（seed 旧账号 0→13、default 1→13；事件 3/4/0/17 逐条 == 官方；终态 13 枚 == 官方；非 s2 0/0/0）。
- HTTP 冒烟（21:14:28 jar，uid=10000002，`--restore`）：79 步、21/21 路由、**BUG=0 WARN=5**、持久化 0 差异、medal 强制项 12/12、空 body×17 不 500、未知路由兜底 200。
- 采购平台冒烟：PASS=9 FAIL=0。回归：T86=124、T87=99、T88=80。

---

## 三·五、生息演算 V2「沙洲遗闻」接入 + V3「重启锚点」新抓包完善（12-17 18:2x–19:xx）

> 依据：2026-12-17 官服 2 个新抓包会话——`2612171523-1797492195`（15:23–18:01，229 条 V3 长局，含 `giveUpGame`）、`2612171803-1797501804`（18:03，38 条：V2 全流程 22 条 + V3 短局 16 条，含 `eatFood`×2、`giveUpGame`、`changeTopic` 双向）。
> 分析/回放/验证产物：`work/tmp/sandbox2/`（`BRIEF.md`、`sessions/`、`verify/official_replay*`、`verify/impl_replay*`、`verify/bugs.json`、`v2/report.md`、`v3/report.md`）；笔记 `work/notes/_S_sandbox2.md`、`_S_sandbox2_{v2,v3,verify}.md`。

### 1. 新增：V2「沙洲遗闻」（`sandbox_1` / `SANDBOX_V2`）——此前未实现，本轮从 0 接入

- 新文件：`game/sandbox/SandboxV2Engine.java`（`apply/freshState/stateOf/ensure/loadTutorial/loadTable`；响应构造 = canonical diff + `deleted` 树 + 跨模块 `dexNav`/`medal` 差分 + `summary`/`medal` 同步 + 按官方顺序的附加字段）、`game/sandbox/SandboxV2Ops.java`（10 端点业务 + 表/教学配置读取）、`data/sandbox/sandboxV2_fresh.json`（`changeTopic→sandbox_1` 的官方 fresh 状态）、`data/sandbox/sandboxV2_tutorial.json`（62KB 教学局配置：运行态模板/关卡布局/教学 NPC/音乐/敌袭/图鉴增量/35 项 guide 成就/事件与随机奖励/任务链，由官方回放提取）。
- `game/sandboxPerm.java`：新增 **10 个 `sandboxV2/*` 路由**（`createGame, guideLoad, battleStart, battleFinish, extract, nextDay, build, homeBuildSave, eventChoice, settleGame`，各一个 `@PostMapping`；`handle()` 按 `sandboxV2/` 前缀分派 `SandboxV2Engine`，其余走 `SandboxV3Engine`）→ 全控制器 **33 个显式路由** + `/**` 兜底（未抓到 V2 端点仍安全空 delta 200）。
- 行为（逐条对照官方 22 条 V2 请求实现）：
  - `createGame`：教学局建局（`tutorial.state` 模板 + 保留账号 `collect` + 音乐/派生成就 + `medal_sandbox_1_02` + `pushMessage` 5 条）；
  - `guideLoad`：17 键全量 + 35 项 guide 成就 + 后舍 NPC（`npc.node.null`，`instId=2*day-1`）；
  - `battleStart`：AP/饮料扣减、教学 NPC、`usedChar`、敌袭 `buff.rune.global`、`battleId/isEnemyRush/shiny*/lureInsect/extraRunes/pushMessage`；
  - `battleFinish`：资源采集/狩猎/驻扎地/敌袭结算、完成 `sandbox_1_36` 生成 `er_1`、相邻节点解锁、`dexNav` 新遇、`rewards/randomRewards/costItems/enemyRushCount`；
  - `extract`：饮料折算 + `item:{sandbox_1_stamina,Σ/60}`；
  - `nextDay`：day/AP/season/upgradeProgress/`report.daily`/敌袭推进/后舍重掷/任务推进；
  - `build`：扣材料 + `build.book/building/tactical` + `autoSquad=1` 全 8 队 `tools`；
  - `homeBuildSave`：type1 放置建筑；
  - `eventChoice`：AP 扣减/切 scene/固定奖励/结束推进（`achieve_3_14`）；
  - `settleGame`：回 fresh 空局（`isGuide=false`、8 空编队、`build.book={}`、保留 `collect` 6 音乐+`achieve_3_14`、`deleted` 全树清 run 数据、`summary` day=0）。
- `summary.SANDBOX_V2.sandbox_1={day,inChallenge,seasonType}` 每次由状态推导；蚀刻章 `medal_sandbox_1_02`（`Sbv2UpgradeBase`）由 V2 引擎维护（`val=[[1,2]]` 只增不减）。
- 验证：**官方 22 步回放逐值 0 差异**（顶层 key 顺序 + 附加字段（仅 `battleId` 随机 UUID）、delta 合并态、持久态、整份 userData 自洽、dexNav/medal 模块增量、**`deleted` 树逐值逐序**（5 处，含 settleGame 全树））；独立回放（verify2）deltaDiff/extras/模块 0 差异；`T90SandboxV2Test` **PASS=322 FAIL=0**（API 契约、10000002 形态账号健壮性、官方 22 步逐值、负向边界）。
- 近似/固定项（详见 `work/tmp/sandbox2/v2/report.md`）：`battleId` 随机；`randomRewards`/`eventChoice` 奖励由客户端加密 `data` 结算、官方 RNG 无法从请求还原 → 教学局按抓包固定（普通 gold×2、敌袭 gold×40+beef×2、`choice_gold_1_1` 59）；`extract` food 折算 60/份（无抓包样本）；`constructItems` 消耗近似；狩猎 `actionKill` 过滤（仅 1 例）。

### 2. V3「重启锚点」新抓包补齐/修正

- 新端点（`sandboxPerm.java` +2 路由；V3 共 21 个 `sandboxV3/*` + `changeTopic` + `pinTopic`）：
  - `sandboxV3/eatFood`：按食谱表消耗 `current.bag.material`、写 `current.troop.food[charInstId]={id,sub}`、推进 `achieve_3_28`；delta 与官方 S2 30/31 一致；
  - `sandboxV3/giveUpGame`：按 `current.state` 分支（state=1 → `current=null` + `summary.inCurrent=false`；state=2 → `current.state=6` 进待结算，随后 `settleGame` 清局，官方 `success:false/score:0/reward空/detail`）；S1 187 / S2 00-01 对齐。
- `changeTopic` **双向 + 用户口径（不把另一主题置 null、保留两份进度）**：
  - 服务端持久化始终保留 V2/V3 两份状态；
  - 切 `sandbox_1`：`modified.sandboxPerm={template:{SANDBOX_V2:{sandbox_1:<完整 V2 状态>}}, topic:"sandbox_1", loadTs, summary:{SANDBOX_V2:{sandbox_1:{day,inChallenge,seasonType}}}}`；V2 已有进度则原样恢复、仅 null/缺失时用 `freshState()`；**不下发** `SANDBOX_V3.sandbox_2=null`；
  - 切 `sandbox_2`：`modified.sandboxPerm={template:{SANDBOX_V3:{sandbox_2:<完整 V3 状态>}}, topic:"sandbox_2", loadTs, summary:{SANDBOX_V3:{sandbox_2:{baseLv,inCurrent}}}}`；**不下发** `SANDBOX_V2.sandbox_1=null`（V2 进度保留，切回 V2 可恢复）；
  - 与官方 S2 delta（另一主题置 null、切回时整份回传恢复 V3）的这处差异记为**已知有意偏差**（不算 BUG；验证按“目标主题/持久化保留/切回恢复”断言）。
- S1 229 步长局差异修复（按 verify2 根因清单，第一批）：`createGame`（`idx` 计数器/`weather` 按 node/初始 `bag.material`/`effect.rune`（base_fmf、talent_3_lv2、heat[ex]）/`initGainItem` 随 baseLv&科技/`shopSlotAdd`/`taskRefreshAdd`/`defend.otherIds` 全 zone/不把 node state 2 降级为 1）；`chooseBand`（去硬编码 gold15、`showBattleShop` 按 node≤7、`productAdd`、`band.level`）；`battleFinish`（`dailyReport` 绝对值/aesthCoin/dimensioncoin、band 解锁+`UnlockBand` push、`npcOutput` 驱动 dialog 删除/node 删 key、`dexNav` 部分、medal 触发）；`settleGame`（`reward.first` 6000/8000+首通资格、`reward.score`、`powerScore=50*min(power,target)`、enemy 逐怪计分、`scoreFactor`、0 值 reward、`base.score`、band_merchant、解锁下一 node+加 NPC/删当前 node NPC、quest 主线链、`mainline3_1` 去重）；`homeSave`（operation type2 建筑升级 `pdline_1→2/9→10`、`npcOutput` 主线解锁 node_11/z_2_3/difficulty_3,4/mainline2/music/story/成就、清空建筑删 key）；`homeUpgrade`（`mainline2_5→mainline2_avg`+QuestFinish、BaseRating/成就）；`homeShopBuy`（cookbook、ach2_12/13、unlockShopGoods）；`unlockTech`（`initial_2/5`→band lv2+push）；`changeDefend` 全部 17 步 deltaDiff=0；`eventChoice` 部分、`productionHarvest`（`harvestTs=floor(ts/1200)*1200` + 分段 rate 积分 + 10×窗口数；S1 4/4 精确、S2 差 1）、`getDailyRecruitList`/`battleStart` refreshPrice、`applyFinishStory`。
- `applyFinishStory`（`story.java` 集成）：`/story/finishStory` 对沙盒结局故事（`Obt/SandboxPerm/sandbox_2/sandbox_2_ending_*`；由 `story_table.trigger.key` 解析 `mainlineN_avg`）按官方 `144-11`/`154-01` 形状：更新 `npc.normal.sandbox_2_node_home`（下一主线 NPC `npc_mainN_M` / `src.mainlineN_M`）、重算 `quest.pending`（avg=1 + 追加 `mainlineN_M` + `basenpcline`/4a 刷新）、`pushMessage`（`sandboxV3QuestFinish` + `sandboxV3Track`）；响应走沙盒结局分支（top 无 `result`；modified 仅 `status.flags{storyId:1}` + `sandboxPerm`；`mission/openServerV3` 仅在 MissionHelper 确有变化时附）；入口/引导/其它故事保持原逻辑；V2 仅 `sandbox_1_entry`（无 sandbox delta）。
- `sandboxPermMeta` 私有节点不再经 `/account/syncData` 泄漏：`account.java` 出站副本剥离 `sandboxPermMeta`（DB 保留，`MedalHelper`（`bossKillsByDiff`）/引擎仍读）。
- 测试：`T86=124`（changeTopic 新口径断言）、`T87=99`（投影忽略 `V2.sandbox_1`）、`T88=80`、新增 `T91SandboxV3NewTest=33`（eatFood/giveUpGame/changeTopic/applyFinishStory）。

### 3. 验证（12-17 19:xx）

- **官方回放基线（verify2）**：S1 229 步官方 delta 回放：第 35 步 == `sync_..._054-04.json`（0 差异）；**S1 终态 == S2 起始态**（0 差异，跨会话闭合）；S2：step2 `changeTopic→sandbox_1` 的 `modified.sandboxPerm` == `fresh_sandbox_1_state.json`（0 差异）；step24 后 V2 == `v2_progress_after_step24.json`；step25 全量回传 V3 == 切前 V3 持久化态；终态 == `final_sandbox_2_after_s2.json`。S1 step228 为抓包错误（`401 invalid version`）→ 排除。
- **实现回放（第二版 19:25:48 jar / 同源 classes）**：V2 22 步 0 差异；V3 **S2 37/38 干净**（仅 step37 harvest 172 vs 173 差 1 近似，HTTP 时钟窗口下 38/38；step1 静默 medal 已消，旧为陈旧 modules 文件假象）；**S1 长局 219/229 干净，deltaDiff=0、stateDiff=0、selfDiff=0**（9 步 dirty 均为 battleFinish 跨模块 dexNav：7 步缺整包 capture-gap（请求无敌人 id）+ 2 步缺条目 step110/200；`sandboxPerm` 本体全程 0 差异；另 18 步为 homeEnter 等官方亦空 delta 的 no-op 步）。BUG 台账 64 条：**open 0 / resolved 49 / verified 3（036/055/056）/ accepted 12（approx/record）**。
- **单测**：T86=124/0、T87=99/0、T88=80/0、T89=404/0、T90=322/0、T91=33/0。
- **全量回归**：**134 类 / 2430 项断言 FAIL=0**（审计脚本 0 FAIL）。
- **HTTP 回放（verify2，10000002 备份→注入官方起始态→逐条 POST→syncData 持久化校验→还原）**：**S2 38/38 干净（去时钟）、S1 219/229 干净（去时钟）**，9 步 dirty 同上（均 battleFinish dexNav 跨模块）；每步持久化 == 客户端合并态（selfDiff=0）、**`sandboxPermMeta` 0 泄漏**、无 HTTP/日志错误/兜底；10000002 备份→还原 len=949441 原样。`finishStory`（S1 after-step157 注入 + `ending_2`）**PASS 20/20**：top `[items,pushMessage]`（无 result）、modified `[sandboxPerm,status]`、`status.flags` 恰 `{ending_2:1}`、`npc.normal.node_home`（instId=14 精确；`KNOWN_NPC_INST` 标定）、`quest.pending` 0 差异、push 两条 == 官方、持久化 hardDiffs=0。
- **部署**：第一版 jar 19:16:26（42,557,889 B；旧 jar 备份 `work/tmp/sandbox2/jar_before_1915.jar`）→ 19:16:31 重启、`Started` 19:16:34；第二版 jar **19:25:48**（42,559,280 B；v1 备份 `work/tmp/sandbox2/jar_v1_1916.jar`）→ 19:26:02 重启、`Started`；10029/6101/6001 正常。**用户主号（10000001）实机已试玩**：19:20 起 V3 多局（createGame/chooseBand/initRecruit/eatFood×2/battleStart/battleFinish/settleGame/unlockTech/productionHarvest/homeEnter/homeShopBuy/homeSave/homeUpgrade/nextDay/eventChoice/dailyRecruit/getDailyRecruitList/changeDefend 等）、19:20 `changeTopic→sandbox_1→sandbox_2` 双向（V2 fresh 生成、V3 进度保留、切回恢复）、19:22 **V2 全流程**（createGame→guideLoad→battleStart×4→battleFinish×4→extract→nextDay×2→build→homeBuildSave→eventChoice×2→settleGame）→ 全部 200、**0 ERROR / 0 兜底 / 0 返回错误**。

### 4. 已知限制（本轮）

- V2 仅抓到一个教学局流程（22 条）；**非教学局/未抓到的 V2 端点**（baseUpgrade/alchemy/cook/eatFood/racing/rift/challenge/shopBuy/setSquad/setSupply/removeSupply/discardAp/startMission/switchMode/unlockTech/load/settleDay 等）未实现，走 `/**` 兜底（200 空 delta，不 500/404）——需要进一步抓包再补；V2 事件/掉落等随机项教学局按抓包固定。
- V3 未抓到/未实现的商店类端点（`homeShopSell, shopBuy, shopBuyRecruit, shopRefresh, shopSell`）仍兜底。
- 近似/record：随机（windDir/shop slots/事件选择/掉落/天气）、时间戳 ±1s、`battleId` UUID、`instId` 计数器分配（部分样本 soft 差 1）、S2 harvest 差 1（跨会话 rate 历史缺失）、`medal.fts` 墙钟（离线对比）、`dexNav` 7+2 步（请求无敌人 id，需关卡敌人表）、干员 `troop.chars`/`detail.chars` 部分 capture-gap（4 名 charType=2、抓包无 characters 模块）、`sandboxPermMeta` 丢失时 idx/instId/harvest 回退近似。
- `changeTopic` 有意偏差（保留另一主题；官方 delta 置 null + 切回整份回传）；V2 进度跨主题保留（官方未证明切回 V2）。

---


## 三·六、生息演算 V3 售货部族（商店族）补齐（S3 新抓包 12-17 19:34）

> 依据：用户新抓包 `2612171934-1797507253`（19:34–19:57，91 HTTP / **62 条 sandboxPerm** + 1 起始 syncData；仅 V3，无 V2）。覆盖此前未抓到的 **5 个 V3 商店端点**：`shopSell`×21、`shopBuy`、`shopRefresh`、`shopBuyRecruit`、`homeShopSell`，以及现有端点新数据（`eventChoice` 商店开启/招募、`nextDay` 新事件、`chooseBand band_merchant`、`battleFinish` `itemSave`/`giveUp`、`getDailyRecruitList` 刷新价、`dailyRecruit` 新干员、`settleGame` 首通守卫）。
> 资料：`work/tmp/sandbox3/`（`sessions/`、`_detail.txt`、`new_endpoints.txt`、`shop_spec.md`、`v3/report.md`、`verify/`）；笔记 `work/notes/_S_sandbox3.md`、`_S_sandbox3_v3.md`、`_S_sandbox3_verify.md`。

### 1. 新增 5 个 V3 商店族端点（`sandboxPerm.java` 显式路由 33 → **38**：V3 26 + V2 10 + changeTopic + pinTopic）

| 端点 | 请求 | 官方语义 |
|---|---|---|
| `shopSell` | `{topicId,itemId,count}` | 扣 `current.bag.material[itemId]`（不足看 trap）；`gold += shopSellData[itemId].sellVal*count`（wheat 3、beef/poultry 15、venison 3、shell/crab/water 1）；`items:[{sandbox_2_gold,total}]`；不计 `achieve_3_27`（21/21 样本精确） |
| `shopBuy` | `{topicId,index,count}` | `index` = `shop.slots` 数组 **0-based**；扣 `nowPrice*count`（按 `shopGoodData.coinType` GOLD/DIMENSION_COIN）；`slot.stock -= count`；`bagAdd(itemId, good.count*count)`；`achieve_3_27 += 花费赤金`；`items` |
| `shopRefresh` | `{topicId}` | 扣 `shop.refreshPrice`（18）；`refreshPrice *= 2`（max 10000 → 36）；按 `shopDetailData[shopId].slotDataList`/`shopGoodPoolData` 重掷 slots（RNG）；`recruit={show:false,price:0}`；`achieve_3_27 += price`；整份 `current.shop` 下发 |
| `shopBuyRecruit` | `{topicId}` | `recruit.show` 需 true；扣 `recruit.price`（200）；`price = round(price*recruitPriceMultiply)`（200→400）；`troop.canRecruit += recruitBuyTime`（3→4，≤`maxRecruit`）；`achieve_3_27 += 200` |
| `homeShopSell` | `{topicId,itemId,count}` | `inventory.trap[itemId] -= count`；`inventory.coin.sandbox_2_basegold += baseShopSellData[itemId].sellVal*count`（pdline_7=80）；`items:[{sandbox_2_basegold,80}]` |

- `achieve_3_27`（"豪掷赤金"：在太阳谷售货部累计消耗 1000 粗制赤金）：`shopBuy`(GOLD 花费)/`shopRefresh`(refreshPrice)/`shopBuyRecruit`(recruit.price) 累加；`shopSell`/`homeShopSell` 不计（S3：0→5→23→223）。
- 错误/边界：越界/库存不足/货币不足/不可卖/show=false → `result=1` + 空 delta（不 500）。

### 2. S3 现有端点修复

- `eventChoice`：休整店招募开关 `show = recruitShow && (day<=2 || band.id=="band_merchant")`、`price=show?200:0`（S3 48 day3+merchant→true/200；S1 71 day3+farmer→false/0；day2 true）。
- `chooseBand`：`band_merchant` Lv1「初始携带 30 赤金」→ `effect.initGainItem.sandbox_2_gold=30` + `bag.coin.gold`（S3 30：0→30）。
- `battleFinish`：有 `saveData.itemSave` → `rebuildBag`（coin/material/trap 以 itemSave 为准并保留战前已有 key（含 0 值）；relic/recipe 战前∪itemSave；`aesthCoin` 重建后加入）；`giveUp` 样本对齐。
- `getDailyRecruitList`：`refresh=1` 先扣旧 `refreshPrice` 赤金（0 不扣），`refreshPrice += 10`（0→10→20，封顶 30，对应 `dayPassRecruitRefreshCount=[0,10,20,30]`）。
- `settleGame`：首通守卫 `nodeClearedBefore`（结算前 `map.node[nodeId].state==2`）：重打已通关节点不推 `Track3`/`QuestLineStart`、不重复首通/成就/music（S3 61 对、S1 78 仍推）。
- `createGame`：新科技 rune `explore_6 → talent_5_lv1`、`explore_8 → talent_2_lv1`；`idx` 消费/递增 `sandboxPermMeta.nextIdx`（S3 22/23/24；S1/S2 不回退）。
- `dailyRecruit`：新增 `char_4119_wanqin` 模板（charType=2、level80/E2、skin#2、uniequip_001+002、skills）— S3 55 全等。
- delta 整份/固定子树（Engine `fullMapPaths`/`forcePaths`）：`battleStart`/`eventChoice` 整份 `troop`+`shop`；`chooseBand` 整份 `effect`/`troop`/`shop`；`battleFinish` 整份 `bag`+`game`+`save`；`shopSell` coin 整份；`shopRefresh` 整份 shop；`production` 整份 `base.production`；`summary.baseLv` 强制；`dailyRecruit` 整份 `{slots,chars,currentRecruit}` 等。

### 3. 验证（S3 批次，jar 20:13:29）

- 官方 S3 回放基线（verify2）：62/62 delta 纯 Python 回放；逐步 state 变化 == lead `_detail.txt` 观测；终态 == `final_sandbox_2.json` 0 差异；**S3 起始 == S2 终态**（0 差异）；idx 跨会话连续 S1 7..20 → S2 21 → S3 22/23/24（注入态加续接种子 `sandboxPermMeta={"nextIdx":22}`）。
- 实现回放（v3 jar，verify2 独立复跑）：**S3 62/62 干净**（deltaDiff/stateDiff/selfDiff/top/extras 全 0；RNG/时钟单列）；5 端点 `shopSell` 21/21、`shopBuy`、`shopRefresh`、`shopBuyRecruit`、`homeShopSell` 全对齐。回放说明：`shopBuy {index}` 指向**随机商店槽位**，回放时把实现态 slots 对齐官方该步前 slots 后严格比较（`rngAlign`，record；真实客户端 index 与服务器 slots 同源，无此问题）。
- S1/S2 回归：S1 219/229、S2 37/38（engine）/38/38（HTTP）；旧 4 会话 99 步 0 回退；`T86=124、T87=99、T88=80、T90=322、T91=33、T92=22`。
- 全量回归：**134 类 / 2430 项断言 FAIL=0**（含 T92=22；审计 0 FAIL）。
- HTTP（verify2，10000002 备份/注入 S3/S1/S2→逐步 POST→syncData 校验→还原）：**S3 62/62 干净**、S1 219/229、S2 38/38；每步持久化==合并态（selfDiff=0）、`sandboxPermMeta` 0 泄漏、0 HTTP/日志错误/兜底；10000002 备份→还原原样；`finishStory` 维持 PASS 20/20。
- 部署：S3 版 jar **20:13:29**（42,566,224 B；v2 备份 `work/tmp/sandbox3/jar_v2_1925.jar`）→ 重启 20:13:32、`Started` 20:13:35；10029/6101/6001 正常。

### 4. 已知限制（S3 后）

- V3 商店族 5 端点已全部实现（显式路由 38）；未抓到的 V3 路径仍 `/**` 兜底。
- V2 仍仅教学局流程（22 步）；非教学局与未抓到的 V2 端点（baseUpgrade/alchemy/cook/eatFood/racing/rift/challenge/shopBuy/setSquad/setSupply/discardAp/startMission/switchMode/unlockTech/load/settleDay 等）走 `/**` 兜底（200 空 delta）——需再抓包补。
- 近似/RNG：`shop.slots` 随机池、`nextDay` 事件抽取（实现确定性轮换 vs 官方随机；事件选择/奖励逻辑不受影响）、`windDir`、`battleId`、`rookieCharList/subProfessionList/tempCharList`、时间戳 ±1s、`detail.duration`、S2 harvest ±1；`instId` 计数器（标定表）、`dexNav` 7+2 步 capture-gap、charType=2 干员（wanqin 模板已补）。
- `changeTopic` 有意偏差（保留另一主题不置 null）；`sandboxPermMeta` 仅服务端持久化（`/account/syncData` 出站剥离）。

---


## 四、新增：游戏内公告接入（announce / bulletin）

> 用户需求：「能不能把游戏内公告接入啊？」→ 后续补充：**把 CDN 内容塞进 `communityCDN.java`**、**公告 URL 用 `{server}:{port}`**。

### 1. 数据来源（官服）
- 公告中心：`ak-webview.hypergryph.com`（本机 hosts 指 127.0.0.1 → 绕过：公网 DNS/UDP 223.5.5.5 解析真实 IP `43.145.18.240` + `SSLSocket` 正确 SNI/Host）：
  `/gameBulletin`（SPA 壳）、`/api/game/bulletinList`（19 条 + `popup.defaultPopup`）、`/api/game/bulletin/{cid}`（`displayType` 1/2/5，content HTML/bannerImageUrl/jumpLink）。
- 公告元数据：`ak-conf.hypergryph.com/config/prod/announce_meta/{Android|IOS}/{announcement|preannouncement}.meta.json`（系统 DNS 可直连）。
- 官方 CDN：`web.hycdn.cn`、`ak.hycdn.cn`、`web-static.hg-cdn.com`（hosts 也指 127.0.0.1）→ **本地镜像**。

### 2. 实现
- **`announce/OfficialFetch.java`**（新，~71KB）：绕过 hosts 的抓取器 —— DNS：config `announce.hostIps` → 系统 DNS 非回环 → UDP DNS（223.5.5.5/114.114.114.114/119.29.29.29）→ 内置 fallback IP；`SSLSocket` + SNI + 严格证书/宽松回退；手写 HTTP/1.1（Content-Length/chunked/EOF、gzip 解压）；内存+磁盘缓存（`data/announce_cache/`，TTL 可配）；fallback 读取；`-Dannounce.disableUpstream=true`/config `announce.disableUpstream` 强制离线；全部纯逻辑 helper（供 T71/T89）。
- **`announce/GameBulletinController.java`**（重写）：只保留 `/gameBulletin`（官方 SPA 壳；live→缓存→fallback）、`/api/game/bulletinList`、`/api/game/bulletin/{cid}`、`/analytics/collect`；HTML/JSON 内部 CDN host 改写为 `/loongling/localark/`；非法/未知 cid → 与官方一致 `{"status":1500,"code":1500,"msg":"bulletin not exist"}`；不再做资源代理。
- **`asset/communityCDN.java`**（扩展）：保留 emoji/avatar/bg/cover/music；新增 `/loongling/localark/**` 本地 CDN（白名单前缀 `arknights/`、`announce/`、`hg_web_sdk/`、`hg_account_web_sdk/`、`webview/`、`web-static/`、`staging/`）：先读 `data/cdn/<path>`（本地镜像）→ 缺失且未禁用上游时 cache-through 回源写盘（文本解压明文、二进制原样、原子写）→ 返回；文本改写内部 host → `/loongling/localark/`（`https://`/`http://`/`//` 三态），二进制原样；正确 Content-Type + `Cache-Control`；路径穿越/双编码/反斜杠/NUL/内嵌 URL 拒绝（400/404）；`_manifest.json` 不暴露；日志 `[announce] cdn cache=hit|miss source=local|upstream`。
- **`config/prod.java`**：`/config/prod/announce_meta/{platform}/{announcement|preannouncement}.meta.json`（Android/IOS；Windows→Android；旧 Android 路径兼容）；`webUrl`/`preAnnounceUrl` → **`{publicBase}/loongling/localark/announce/...`**，`publicBase = resolveConfig.expand(announce.publicBase 或 "{server}:{port}")`（当前 = `http://10.169.155.108:10029`；**不写死 IP/端口**；保留 query，如 `?code={code}`）；回退：缓存→config `announce` 节点→fallback 快照。
- **`announce/AnnounceTomcatConfig.java`**（新）：Tomcat `relaxedPathChars/relaxedQueryChars="[],{}"`，并**直接遍历 `getAdditionalTomcatConnectors()`**（生产 `http.java` 的 HTTP 10029 是额外 connector，Boot connector customizer 不作用到它）→ 解决 `?code={code}` 字面量 400。
- **CDN 本地镜像**：`work/tools/_ann_mirror_cdn.py`（UDP DNS + `curl --resolve`，增量/`--force`/`--fonts`/`--fonts-small`/`--fallback-only`/`--dry-run`）→ `data/cdn/`（**194 文件/47.8MB** + `_manifest.json`：`announce/images` 66、`staging/announce/images` 37、公告/预告 HTML 46、`announce/assets/css` 4、`arknights/webview` 38（含 23 UI woff2 1.1MB）、`hg_web_sdk` 2、`webview/static/scripts/eventLog_4_2_0.js`）；未预镜像的 CJK 字体（~31MB）走 cache-through 首次回源落盘（离线系统字体兜底；`--fonts` 可全量预镜像）。
- **离线 fallback 快照**：`data/announce_fallback/`（`gameBulletin.html`、`bulletinList.json`、`bulletins/×19`、`meta_{Android,IOS}_{announcement,preannouncement}.json`，25 文件）。
- **字体**：verify 预检把 72 个字体全部 cache-through 落盘后，`data/cdn` 实际磁盘 = **244 文件/51.9MB**（194 镜像 + 50 回源字体/资源；`_manifest.json` 仍记 194 个镜像文件，回源文件不在 manifest）。
- **顺带修 2 个既有小 bug**（verify 回归暴露）：`app/api.java` `get_latest_game_info` 无 `platform` 时 NPE→500（改回落 android，与 `get_latest` 一致）；`prod.BAndroidVersion` 取 `version.android`（config 键为 `Android`）→ 200 空 body（改取 `Android`）。

### 3. 验证（10029 最终 jar 12:35:09）
- **公告中心/资源/元数据全链路（同刻官方对比，10029 最终 jar 12:35:09，12:39:07–12:39:50 全量）**：**PASS=138 / FAIL=0 / WARN=1**（WARN=`/announce/` 目录边界一次 upstream-failed，无害）；`/gameBulletin` == 官方改写后逐字节（3306B）+ 13 个站内引用全 200；72 字体、5 图、2 CSS 背景图、动态 chunk 233/717、`sdk.entry.js`、`eventLog_4_2_0.js` 全 200 且 sha/内容一致；`bulletinList` 19 项 / defaultPopup=4831 == 官方；**19 个 cid 详情逐条 == 官方改写后**（content 内 22 图全 200/sha）；不存在 cid 行为与官方一致（`{status:1500,code:1500,msg:"bulletin not exist"}`）；`announce_meta` 4 份 + Windows 映射 == 官方（URL 改写后；`webUrl`/`preAnnounceUrl` = `{server}:{port}/loongling/localark/announce/...` 且 GET 200）；46 公告/预告页 + 页面 CSS 2 + 图片 146 全 200；literal `?code={code}`（Android/IOS）**200**、`?code=T89TEST` 200；缓存命中（`cache=hit source=mem/local`）；安全穿越 36 例全拒；旧根路径 404；既有路由回归 19/19 PASS；无 5xx/挂起（最大 0.27s）。
- **fallback 模式**（`-Dannounce.disableUpstream=true`，独立 10032 预检 + T71 离线）：PASS=74/76，全部 fallback 快照/本地镜像 200、无上游请求、≤0.02s。
- **回归**：**131 类 / 2050 项 FAIL=0**（T71 重写 51 断言；T89 新增 401 断言：改写三态/外链不动/live 资产逐字节/`{code}` 保留/平台映射/安全/缓存 key/`{server}:{port}` 展开/disableUpstream；T86/T87/T88 未动）；impl 与 verify 各自独立复跑均绿。
- **BUG 台账**：B01–B06（生息演算）+ 公告相关见 `work/tmp/announce/verify/{report.md,bugs.json}`；公告接入零 BUG（仅 WARN/UNKNOWN）；顺带修 2 个既有小 bug（`get_latest_game_info` 无 platform 500、`/config/prod/b/Android/version` 空 body）。

### 4. UNKNOWN / 边界
- `commons.js` 里裸 `https://web.hycdn.cn`（`host:"https://web.hycdn.cn"`，角色素材 getter，公告页未用）未改写；`sdk.entry`/ETL 内 `web-api.hypergryph.com`、`event-log-api-*.hypergryph.com` 等外链不改写（走公网）。
- 二进制响应 Content-Type 可能带 `;charset=UTF-8`（既有 `server.servlet.encoding.force=true` 行为，body sha 一致）。
- `web-static.hg-cdn.com` 首请求可能慢（多 IP 轮询/回退 `web.hycdn.cn`）；字体/新资源首次访问需回源。
- 公告内容随时间变化：动态接口 live 抓取（TTL 内缓存）；新公告的图片/页面首次访问 cache-through 落盘；`data/announce_fallback` 与 `data/cdn` 需定期重跑 `_ann_mirror_cdn.py` 刷新（离线时才用到旧快照）。
- `?code={code}`：仅保证字面量与任意替换值 200；客户端实际是否替换 `{code}` 由客户端决定（官方同样为模板页）。
- 未做：CDN 内存缓存/断点续传；`Android.java` 两条旧 `/announce/Android/...` 精确路由保留（读 `data/static`，新链路不用）。

---

## 四·五、充值/支付：未确认订单轮询修复（12-17 13:01）

- **现象**：客户端每次轮询 `/pay/pollUnconfirmedOrders`（~20s）都抛
  `ArgumentException: Could not cast or convert from System.String to Torappu.UnconfirmedOrderInfo`，
  `Path 'orderList[0]'` → 收银台/购买流程异常（用户实机 12:42–13:00 反复失败）。
- **根因**：旧实现 `/pay/pollUnconfirmedOrders` 返回 `orderList: ["<orderId>", …]`（字符串数组）；
  客户端 `Torappu.PayPollUnconfirmedOrdersResponse.orderList = List<UnconfirmedOrderInfo>`，
  `UnconfirmedOrderInfo = { id: string, type: UnconfirmedOrderSourceType{ UNREDEEMED, PLATFORM } }`
  （IL2CPP `global-metadata.dat` v29 解析确认；`PayPollUnconfirmedOrdersResponse.orderList` / `UnconfirmedOrderInfo.id,type`）。
  误把 `/pay/getUnconfirmedOrderIdList` 的字符串列表 `orderIdList` 形状套到了 `orderList`。
- **修复**（`game/pay.java`）：
  1. 新增 `unconfirmedOrderInfos(secret)` → `[{"id":"<orderId>","type":"UNREDEEMED"}]`；`pollUnconfirmedOrders` 改用；
     `getUnconfirmedOrderIdList` 仍返回字符串 `orderIdList`（官方抓包契约）。
     `UNREDEEMED` = 已支付未领取/未发货 → 客户端 `UnconfirmedOrderConsumeSystem` 自动调 `/pay/confirmOrder` 领取。
  2. 顺带按官方 legacy 样本（`work/captures/legacy-ark/json/confirm_result.json`、`confirm_char.json`）对齐 `/pay/confirmOrder`：
     现金回包 `receiveItems.items[].id` 改字符串 `"4002"`；补 `modified.shop.CASH.info` 累计购买记录 `{id,count}`
     （GP 路径原有 `ShopPurchase.recordPurchase` 已更新 `shop.GP.*.info`）。
  3. 清理失败重试残留的 13 条已支付订单（`CS_6_r7` ×10、`CS_4_r7`、`GP_mCard_1` ×2 等），只保留最新 1 单 `GP_Once_438`（18 元）。
- **验证（12-17 13:01 部署后实机）**：
  - jar 13:01:27 → 13:01:35 重启；`POST /pay/pollUnconfirmedOrders` → `{"orderList":[{"id":"179748356218881451812","type":"UNREDEEMED"}]}`。
  - 13:01:47 客户端**自动** `/pay/confirmOrder`：发放 `GP_Once_438`（4×寻访凭证 + 60000 龙门币；`gachaTicket` 1→5、`gold` +60000、`shop.GP.oneTime.info` 追加 `GP_Once_438`）；订单表清空。
  - 随后两次 `CS_6_r7`（648 元档）：13:01:57、13:03:01 客户端自动 confirm 各发 185 源石（`android=ios` 471→656→841）；
    `shop.CASH.info = [{SS_char_010_chen@sale#10,1},{CS_6_r7,2}]`；`orders remain=0`。客户端轮询不再报错。
  - 回归：`_regress_all.py` **131 类 / 2050 项 FAIL=0**（compile exit 0）。
- **备注**：`首充双倍=false` 因 `config.json` 未开 `pay.cashDoubleCount`（设计开关，开启后按 `doubleCount` 发放）；
  `CS_6_r7` 单次 185 源石为 `data/shop` 表值；`/pay/order/v1/state`、`/user/pay/order/v2/create/app_product(/alipay|wechat)` 逻辑未动。
- **相关文件**：`game/pay.java`；工具 `work/tools/_dump_order_types.py`、`_dump_order_consume.py`、`_dump_order_methods2.py`（metadata 勘查）、
  `_DbOrdersList.java`、`_DbOrderClean.java`、`_DbPayState.java`（只读/清理）；官方样本 `work/captures/legacy-ark/json/confirm_*.json`。

---

## 四·六、支付：HGSDK v2 支付结果查询 `/pay/order/v2/check/{wechat,alipay}`（12-17 13:45）

- **现象**：Android/PC 微信支付流程里客户端/SDK 会 `POST /pay/order/v2/check/wechat`，此前无映射 → 404 → 兜底空增量；
  SDK 收不到结果 → 弹「支付结果提交失败 / 获取支付结果超时」；虽最终靠 `pollUnconfirmedOrders → confirmOrder`（~20–40s）仍到账，但体验差。
- **契约（APK smali HGSDK + PC `hgsdk.dll`）**：
  - `SDKConst$UrlInfo.orderCheck = "/pay/order/v2/check/{payment}"`（wechat / alipay / appstore），`remoteUrl=https://as.hypergryph.com`；
  - `PayAction.checkOrder`：**POST** `{"orderId":"<orderId>"}`；
  - 回包按 `Utils$ResponseData { status:int, msg:String, type:String, data:String }` 解析（`status`/`msg` 必需）；
  - `PayAction$4`：`status==0` → 调 `orderState`（`GET /pay/order/v1/state?orderId=`）；`status!=0` → `300101` → 弹「支付结果提交失败」，不重试；
  - `PayAction$2`（orderState）：`status=0` 成功、`100` 取消、`101/102` 继续重试（2s/5s，最多 10 次或 35s）、其它 `300103`。
  - 即 **check 只负责「订单可支付/已支付 → status 0」让 SDK 进 orderState；最终以 `/pay/order/v1/state` 的 status 为准**。
- **实现**（`game/pay.java`）：
  1. 新增 `checkOrderV2`：`POST /pay/order/v2/check/wechat|alipay|appstore`，读 body `orderId`（兼容 `body` 包裹 / query），
     回 `{status, msg, type:"A", data:""}`；订单存在 → `status:0`；未知订单 / 缺 orderId → `status:101`。
     - Android：`app_product/{alipay|wechat}` 已预置 `times=3` → orderState 立即 `status:0`；
     - PC/网页未付：orderState 每次推进 `times`，累计到 `requiredTimes` 后 `status:0` 成功。
  2. **已核销订单缓存 `CONFIRMED_ORDERS`（15 分钟）**：`confirmOrder` 现金/GP 成功分支 `DelTable` 后记录；
     `state`/`check` 对已核销订单回 `status:0（已支付已回调）` —— 防止 20s 轮询 `pollUnconfirmedOrders → confirmOrder`
     抢在 SDK `check → orderState` 前核销导致 SDK 重试 35s 后报超时。未知订单 `state` 仍 `101（订单不存在）`。
- **实测**（`work/tools/_pay_check_test.py`，测试账号 10000002，最便宜档 `CS_1_r7` 6 元 / store 6936）**17 PASS / 0 FAIL**：
  - 未支付 `check/wechat` → `{"status":0,"msg":"ok","type":"A","data":""}`；`state` → `status:101,msg:"未支付"`（times 0→1）；
  - `app_product → app_product/wechat`（times 0→3）→ `check/wechat`=0、`state`=`{status:0,msg:"已支付已回调"}`、`check/alipay`=0；
  - `confirmOrder` → `result:0, goodId:"CS_1_r7"`, `receiveItems.items:[{"id":"4002","count":1,"type":"DIAMOND"}]`,
    `androidDiamond/iosDiamond 471→472`、`shop.CASH.info` 含 `CS_1_r7`；
  - 核销后 `state`/`check` 仍 `status:0`；未知订单 / 空 body / 空 orderId → `status:101` 不 500；
  - 测试后 `DbRestoreUser` 还原 10000002、清空测试订单（orders total=0）。
- **部署 / 回归**：jar 13:45:07 → 13:45:15 重启；`_regress_all.py` **131 类 / 2050 项 FAIL=0**。
- **待实机复测**：Android 微信支付任意档（最便宜 `CS_1_r7` 6 元即可）→ 预期日志 `[pay] order/v2/check/wechat ... → status=0（times=3/3）` →
  `order/v1/state` → `confirmOrder`，不再 404、不再弹失败。
- **相关文件**：`game/pay.java`；`work/tools/_pay_check_test.py`、`_probe_hgsdk_pay*.py`、`_probe_hgsdk_codes.py`、
  `_DbBackupUser.java`、`_DbCleanTestOrders.java`；反编译 `work/captures/legacy-ark/ak_apk_smali/.../hgsdk/module/pay/*`。

---

## 五、仍然有的问题 / 已知近似

### 卫戍协议（V3_1_1 真实规则已接入，见 §二·五；以下为剩余 P1/近似）
1. **规则层 P1 未做**：羁绊层数/效果、策略指令链与多数经济钩子（仅 `coin_carry_over`/`give_coin_in_round`/`bandInitialFunds`）、装备/道具效果与消耗型装备、机变选项效果、驻守/召唤物/自选/补位/悬赏、协防 helper、Boss 配对/部位/奖杯、单人核心选组重建池；隐藏核心默认不解锁（r14 击败后结算；`hiddenUnlocked` 可强制）。
2. **真机待确认**：V3_1_1 真机 303↔f5 逐行、317 失败 code、328 nUpdatedBonds、f8 4 人分组、f11 血池、isSpecial COMB、f6/f13/f14 真值、331 全员/超时→kind2/3、376 技能效果。
3. **重连/持久化**：规则状态在内存（可 `snapshot()/fromJson` 序列化，未落 DB）；服重启/掉线恢复为 P1；`autochessBattle` 行已建/更新，`settleGame` 补 `playerDataDelta`。
4. **旧近似（V3_1 时代）已不再适用**：商店/资金/买人/布阵/装备/卖棋/刷冻升/漏怪扣血/回合推进/Boss 结算均为真实规则；战斗仍由客户端原生演算（311/313/371 上报为准，不移植上游 sim）。旧 `validate_pacing.py` 硬断言（空 store/f7/f11、恒 26 bonds 等）属占位口径，待更新。

### 生息演算
1. **V2 仅教学局流程**：官方 22 步回放逐值 0 差异；非教学局与未抓到的 V2 端点（baseUpgrade/alchemy/cook/eatFood/racing/rift/challenge/shopBuy/setSquad/setSupply/discardAp/startMission/switchMode/unlockTech/load/settleDay 等）保持 `/**` 兜底（200 空 delta，不 500/404）；需再抓包补。
2. **V3 长尾**：S1 219/229 干净、`sandboxPerm` 本体 0 差异（9 步 dirty 均 battleFinish 跨模块 dexNav：7 步缺整包 capture-gap + 2 步缺条目）；S2 37/38（仅 step37 harvest 差 1 近似；HTTP 38/38）；**S3 62/62 干净（engine+HTTP）**。
3. **`changeTopic` 有意偏差**：用户拍板保留另一主题、不置 null；官方为「置 null + 切回整份回传」；切回 V2 时保留此前 V2 进度（官方只证明空账号 fresh）。
4. **蚀刻章 UNKNOWN**（沿用）：V3 `06`（食谱基准 4）、`09`、`12/125`（`sandboxPermMeta.bossKillsByDiff` 暂无写入方 → 恒 0）、`01/02/04` 抓包未触发、`medalFinish` push 无样本；V2 仅 `medal_sandbox_1_02` 由引擎维护（其它 V2 奖章无样本）。
5. **近似项**：随机（`shop.slots` 商店/刷新随机池、`nextDay` 事件抽取（实现确定性轮换 vs 官方随机；事件选择/奖励逻辑不受影响）、windDir、`battleId`、`rookieCharList/subProfessionList/tempCharList`）、时间戳 ±1s、`detail.duration`、S2 harvest ±1、V2 教学随机奖励固定、`instId` 分配（标定表）、`dexNav` 部分 capture-gap、charType=2 干员（wanqin 模板已补；kichi/siege2/red 仍 capture-gap）、`sandboxPermMeta` 丢失时回退近似。
6. **`sandboxPermMeta` 私有节点**：仅服务端持久化（`nextIdx`/`nextNpcInst`/`bossKillsByDiff`）；`/account/syncData` 出站已剥离（官方无此顶层键）。
7. **未抓到/未验证**：V2 非教学局全部；V3 未抓到的路径仍 `/**` 兜底；真机逐项 UI 体验；错误响应兜底（商店错误 `result=1` 无官方样本，按安全失败）。
### 游戏内公告
1. 官方公告中心若改版/换 CDN 域名/换路径：`OfficialFetch` 白名单与 `communityCDN` 前缀需同步更新（当前 `web.hycdn.cn`/`ak.hycdn.cn`/`web-static.hg-cdn.com`/`ak-webview`/`ak-conf`）。
2. `data/cdn` 镜像只覆盖 2026-12-17 12:2x 时的公告内容 + 当时页面资源；后续新公告图片/页面首次访问走 cache-through（在线时自动落盘），离线 fallback 为 12:17 快照（旧公告内容）。
3. 外链（`pay.hypergryph.com`、`weibo.com`、`bbs.hycdn.cn`、`web-api.hypergryph.com` 等）不代理、保持原 URL，由客户端/系统浏览器按公网可达性处理（含外链跳转 SDK 可能依赖公网）。
4. 公告页 `?code={code}` 字面量可 200，但客户端是否替换占位符/问卷链接行为未在真机逐项点验（公告列表/详情/图片/公告页 200 已验）。
5. `web-static`/字体首次回源有网络依赖；未预镜像的 CJK 字体离线时用系统字体兜底（视觉略差，非阻塞）。

---

## 六、验证记录 & 部署

- `mvnw -o compile` exit 0；`_regress_all.py` → **131 类 / 2050 项 FAIL=0**（T71 51、T86 124、T87 99、T88 80、T89 401）。
- 卫戍（V3_1 旧基线；V3_1_1 见 §二·五）：`PacingVerify` 268/268、`validate_pacing` 237/237、`Op300` 自检；真机 2 人 funny 连续到 r10+。
- 生息演算：离线 99 步 0 BUG；medal 专项 0 BUG/0 WARN；HTTP 冒烟 BUG=0（21:14:28 jar）；采购平台 PASS=9；BUG 台账 6/6 verified（B01–B06）。
- 12-17 生息演算 V2+V3 新抓包：V2 官方 22 步逐值 0 差异；V3 旧 4 会话 99 步 0 回归；新抓包 **S2 37/38 干净（HTTP 38/38）、S1 219/229 干净（deltaDiff/stateDiff=0；9 dirty 均 battleFinish 跨模块 dexNav）**；**finishStory HTTP PASS 20/20**（instId=14、modified 仅 status+sandboxPerm）；HTTP 持久化==合并态、`sandboxPermMeta` 0 泄漏、10000002 原样还原；T86=124/T87=99/T88=80/T90=322/T91=33；全量回归 **134 类 / 2430 项 FAIL=0**；jar **19:25:48 第二版**部署（19:26:02 Started，10029/6101/6001），用户实机已试玩 V2 全流程（两局）+V3 多局（0 ERROR/0 兜底）；BUG 台账 64 条 open 0 / resolved 49 / verified 3 / accepted 12。详见 §三·五、`work/tmp/sandbox2/verify/FINAL_ACCEPTANCE.md`、`work/notes/_S_sandbox2*.md`。
- 12-17 生息演算 S3（V3 商店族，抓包 `2612171934-1797507253`）：官方 S3 回放 62/62 PASS（S3 起始==S2 终态、idx 22/23/24）；实现回放/HTTP **S3 62/62 干净**（剩余 RNG/±1s：shop.slots、nextDay 事件抽取、windDir、battleId、招募随机列表、时钟）；新增 `T92SandboxV3ShopTest=22/0`；全量回归 **134 类 / 2430 项 FAIL=0**；jar **20:13:29** 部署（20:13:35 Started；10029/6101/6001）；BUG 台账 79 条 **open 0 / resolved 49 / verified 15（含 S3 SBX3-001..012）/ accepted 15（approx/record）**。详见 §三·六、`work/tmp/sandbox3/`、`work/notes/_S_sandbox3*.md`。
- 游戏内公告：10031 正常 PASS=115 / 10032 fallback PASS=74（预检）；10033 生产同构 PASS=81；10029 最终 jar（12:35:09）全量 **PASS=138 FAIL=0 WARN=1**（12:39:07–12:39:50）+ quick 复验 PASS=138；安全/缓存/回归全 PASS；T71=51、T89=401。
- **部署**：
  - 生息演算最终版：21:14:28 jar（`hypergryph-v 0.5.3.0 Beta.jar`）→ 21:14:46 启动（pid 12636/40748）。
  - 公告版：用户 12:26:53 重建 `hypergryph-v0.6.6.0 Beta.jar` 并于 12:28 启动（实机验证公告正常）；lead 12:35:09 重建（合入 `AnnounceTomcatConfig` 12:31 修复 + 2 个既有小 bug 修复）→ **12:35:47 重启**（10029/6101/6001 监听，`Started in 1.627s`）。
- 账号：测试号 10000002 已 `--restore`；`10000001` 13 枚 sandbox 奖章已补齐；主账号未被测试流程写入。

## 七、相关文件

- 服务端：
  - 卫戍：`game/autochessBattle/*`、`game/autoChessPerm.java`、`game/reslock.java`
  - 生息演算：`game/sandboxPerm.java`、`game/sandbox/*`、`core/function/MedalHelper.java`、`game/templateShop.java`、`data/shop/templateShop.json`、`data/defaultSyncData.json`、`data/sandbox/*`
  - 支付：`game/pay.java`（未确认订单 `orderList` 形状 + confirmOrder 现金回包对齐）
  - 公告：`announce/OfficialFetch.java`、`announce/GameBulletinController.java`、`announce/AnnounceTomcatConfig.java`、`asset/communityCDN.java`、`config/prod.java`、`app/api.java`（小修）；数据：`data/cdn/**`（镜像 194 文件 + `_manifest.json`；cache-through 后磁盘 244 文件/51.9MB）、`data/announce_fallback/**`（25 文件）
- 笔记：卫戍 `work/notes/_S_ops*.md`、`_S_pacing.md`、`autochess-802-progress.md`；生息演算 `_S_sandbox.md`、`_S_sandbox_verify.md`、`_S_sandbox_acceptance.md`；公告 `_S_announce.md`、`_S_announce_verify.md`、`_S_announce_acceptance.md`
- 自检/回放：`work/tmp/pacing/*`；`work/tmp/sandbox/{spec,verify,impl,shop}/*`；`work/tmp/announce/{impl,verify}/*`；`work/tools/_sbx_*.py`、`_ann_verify_*.py`、`_ann_mirror_cdn.py`、`_probe_announce_*.py`、`_probe_font_sizes.py`、`DbSandboxInfo.java`、`DbMedalInfo.java`、`DbRestoreUser.java`
- 测试：`work/tools/arknights-tests/src/T71Test.java`（重写）、`T86SandboxTest.java`、`T87SandboxReplayTest.java`、`T88SandboxMedalTest.java`、`T89AnnounceTest.java`（新）、`T51Test.java`
- 抓包：`capture-kit/captures/2612161541-1797406906/` 等 4 会话（生息演算）、`2611171848-1794912497/`（卫戍 6101）、`2612101842-1796899341/` 等（公告）
