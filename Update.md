# v0.6.3.1 Beta fixed
# 修复
1. 修复了组件解锁逻辑问题，练习/失败的战斗不再计入组件解锁逻辑(此更改不受战斗debug影响)
---
# v0.6.3.1 Beta

本版补上寻访保底的配置化，以及活动商店的前置组校验。

## 新增与改动

1. **寻访保底接入 `config.json`**

   ```json
   {
   "gacha": { "doubleUpCnt1": 150, "doubleUpCnt2": 300, "singleUpCnt": 150, "force6StarPercent": null }
   }
   ```

   - `singleUpCnt`：单 UP 池定向阈值（默认 150）
   - `doubleUpCnt1` / `doubleUpCnt2`：双 UP 与中坚双 UP 的两次定向阈值（默认 150 / 300）
   - 双 UP 语义与官服一致：**150 抽定向第一名、300 抽定向第二名（两次目标不同）**，
     且**只作用于随后抽到的六星**——不额外送抽、不改变抽数，只决定这次六星是谁
   - 四个键都带缺省值，配置缺失或非法时回退到 150 / 150 / 300

2. **`force6StarPercent`：固定六星率**
   - 设了值（0 < 值 ≤ 100，单位百分比）时，单抽的六星权重直接取该值，**不受基础权重与 50 抽软保底影响**
   - `null`、`≤ 0`、`> 100` 均视为未设置，走原有的「2% 基础 + 第 51 抽起每抽 +2 个百分点」
   - 只改六星一项，五星/四星/三星仍由 `compressTo10000` 按原比例缩放

3. **活动商店前置组校验**（`/templateShop/buyGood`）
   - 依据 `data/shop/templateShop.json` 的
     `templateShop.<shopId>.shopGroup.<groupId>.preGroup`
   - 购买前若该商品所在组有 `preGroup`，则**前置组必须已售罄**（组内每件非进度商品都买满 `availCount`），否则拒绝
   - `availCount < 0`（无限量）视为永远未售罄；前置组 id 不存在或组内无商品同样拒绝（保守策略）
   - `PROGRESS` 类型商品不参与售罄判定
   - 购买次数取自存档 `user.tshop.<shopId>.info[]` 的 `{id, count}`

## 已知边界

- 前置组只校验**一层**，不做递归；`sandbox_1` 的 `store_1 → store_2 → store_3 → store_4` 链靠逐级购买自然推进。
  若数据被配成环（A 前置 B、B 前置 A），表现为两边都买不了，不会死循环或崩溃
- 前置组校验依赖存档里的 `info` 数组；旧存档没有该数组时按「购买 0 次」处理，即前置组视为未售罄

---

# v0.6.3.0 Beta

本版把「模组解锁任务」从“只能补满”改成**按真实战斗数据推进**，并修正了 v0.6.2.7 里几处口径。

## 新增

1. **模组任务录制器** `core/function/checkBattleEquipUlk.java`
   - 在 `/quest/battleFinish` 解密战斗数据后调用，按 `uniequip_table.missionList` 的模板推进
     `user.equipment.missions.<missionId>.value`（不超过 `target`）
   - 已覆盖全部 22 种模板：

     | 模板族 | 数据源 |
     |---|---|
     | `EquipmentDamageTotal` / `BattleCharDamage` | `extraBattleInfo.OUTPUT_DAMAGE_TOTAL,<id>`（无该键时回退 `charList[6]` 1~3 槽）|
     | `EquipmentCharKilled` / `BattleCharKilled` / `CharKilledStage` | `extraBattleInfo.KILL_COUNT,<id>` |
     | `EquipmentSkillCast` / `Battle` / **`Stage`** | `skillTrigStats`，按 **charId+skillId** 分别计数 |
     | `EquipmentDeployTotal` / `DeployStage` | `charStats` 的 `SPAWN` / `extraBattleInfo.SPAWN,` |
     | `EquipmentEventTotal` / `BattleMore` / `StageMore` / `StageKill` | `extraBattleInfo` 的 `DEATHDETAIL,<charId>,<enemyTag或enemyId>`、`SIMPLE,*,fall_down` |
     | `EquipmentElementBurst` | `charList[inst][5]`（`CharAdvancedStats.outputEpBreakCnt`）的第 `elemType-1` 槽；缺失时回退 `OUTOUT_EP_BREAK_CNT,<id>` |
     | `EquipmentSquadNum` / `SquadPro` / `SquadProEx` / `SquadPos` / `SquadNoAnyDead` | `idList`（排除 `token_`）+ `charStats.DEAD` + `character_table` 的 `profession`/`position` |

   - **解析不出的模板一律不推进**（返回 0）
   - 累计型模板（元素破条、部署次数、伤害总量）按**实际次数**推进，不再是“达标 +1”

2. **模组任务增量下发**（与官服一致）
   - 官服 `/quest/battleFinish` 的 `playerDataDelta.modified.equipment.missions` 只带**变化的那几条**，
     实测连续三场为 `3/5 → 4/5 → 5/5`
   - 本版同样只下发变化项：`{"equipment":{"missions":{"<id>":{"value":N,"target":M}}}}`，
     不再推整个 `equipment` 节点（986 条约 40KB）

3. **默认存档补齐 986 条模组任务占位**
   - `data/defaultSyncData.json` 的 `equipment.missions` 由空改为 986 条 `{"value": 0, "target": N}`，
     `target` 按模板解析（`paramList[0]` 是 `char_` 前缀时取 `paramList[1]`，否则取 `paramList[0]`）
   - 老账号由 `/account/syncData` 的 `charBuild.repairEquipMissions` 补齐，**只建占位、不覆盖已有进度**

## 修正

4. **`repairEquipMissions` 不再把任务标满**：原先写 `value = target`（等价于全部完成），
   与“按真实战绩推进”冲突，改为只写 `value = 0` 占位
5. **`EquipmentSkillCastStage` 参数顺序**：真实参数是 `[星级, 关卡, skillId, 次数, charId]`，
   原先按 `[次数, charId]` 解析会把关卡 id 当成干员、把星级当成次数，导致任务永远算错
6. **元素破条槽序**：`charList[5]` 是 `CharAdvancedStats.outputEpBreakCnt`（长 5），
   索引为 `elemType - 1`（0=SANITY 神经、1=WATER 侵蚀、2=FIRE 灼燃、3=DARK 凋亡、4=ANGER），
   与 `Torappu.Battle.ElementType` 枚举一致；实测 `main_04-02` 一场中
   裂响 `[5]=[0,4,0,0,0]`（侵蚀→槽 1）、`char_1042_phatm2` `[5]=[1,0,0,0,0]`（神经→槽 0）
7. **元素破条与元素伤害是两条独立记录**：那一场两人 `[6][5]`（ELEMENT 伤害）都是 0，
   所以不能用 `[6][5]` 反推断破条次数，代码里也没有混用

## 已知边界

- 模组任务进度**不可回溯补发**：`equipment.missions` 在旧存档里没有历史记录，
  战斗明细也从未落库，只能从本版上线后新打的战斗开始累计

---

# v0.6.2.7 Beta

## 新增/修复

1. 理智补给（`/user/useItem`、`/user/useItems`）：理智恢复值改为以 `item_table.apSupplies[itemId].ap` 为准
   （表里没有才回退 itemId 里的数字）；限时药剂（`hasTs`）按 `consumable.<id>.<inst>.ts` 判过期
   （该字段是**绝对到期时间**，发放时写 `now + 14 天`，不是入库时间）；批量使用前先对每一项做只读预校验，
   任一项无效则整批不扣
2. 记录修复（`/retro/getRetroTrailReward`）：原先**完全不校验进度**，任何 `retroId`+`rewardId` 都能直接领奖。现按 `retro_table` 核算：只统计「表里有定义 + 属该 retro 的 zone + 非纯剧情 + 在 `stageValidInfo` 开放期内」的关卡；普通关 `state≥2` 按实际星数计 2/3，突袭（`FOUR_STAR`）需 `state=3` 且其 `unlockCondition` 指向的普通关也 3 星才额外 +1；累计星数需达到 `trailRewardList.starCount` 才发奖。另校验复刻区块 `startTime` 已到、奖励配置不缺失不重复
3. 剿灭作战：`/campaignV2/getExMissionReward` 原先是个空壳（直接返回 `result:0` + 空 `items`，从不发奖），现按 `campaign_table.campaignMissions` 实现——门槛取 `param[0]`（常规规模），判定依据是「当前开放且非小规模」委托里的**单图最大歼灭数**（不跨图累加），领取后写 `missions.<id>=1` 并把 `breakFeeAdd` 计入 `campaignTotalFee`（周上限），与直接发玉分开记账；`/getBreakReward` 增加账号级锁并在锁内重读存档（避免并发把同一档奖励发两次），且只有**该图全部档位都领取后**才推进 `CompleteBreakReward`
4. 训练室与专精（`/building/upgradeSpecialization`）：原先只校验技能、材料与满专精，**不校验训练室等级** —— 1 级训练室也能开 3 级专精。现按 `building_data.trainingData.phases` 取「房间等级 → `specSkillLvlLimit`」上限，目标专精等级（当前+1）不得超过它。同时训练会话开始绑定`targetLevel` 与开训时的 `evolvePhase`，结算时若干员形态已变则放弃结算、保留进度，不会把专精加到错误形态上
   另外三处一起修了：换教官前先按**旧教官**速度结算这段时间（原来直接改 `lastUpdateTime`，进度被吞）；`processPoint` 不再 `round` 抹成 0（保留不足 1 点的进度）；教官心情（`building.chars[].ap`）耗尽时剩余时段**不再套用教官加速**，退回基础 1.0
5. 模组解锁与升级（`/charBuild/unlockEquipment` / `upgradeEquipment` / `setEquipment`）：`unlockEquipment` 原先只校验「槽存在 + 未解锁」，**完全不看解锁条件** —— 1 级、0 信赖的干员也能解锁高级模组。现按 `uniequip_table.equipDict` 校验归属（`charId`）、精英阶段（`unlockEvolvePhase`，形如 `"PHASE_2"`，复用 `ArknightsApplication.getCharPhase`）、等级（`unlockLevel`）、信赖（`unlockFavors`，是按模组等级分的对象，解锁取 `"1"` 档）。另外 `consumeEquipCost` 原来对 `itemCost` 里同一 id 的多条**逐条校验逐条扣**（各要 30、你有 50 → 两条都过、扣成负数），改为先合并求和再统一核对扣除；`upgradeEquipment` 原有的「必须已解锁 + `targetLevel == 当前+1`」防跳级保持不变
   另外补上了**发放侧按批次保存**：`processArray` 的 T==5 原来只要已有该 id 就合并进那个槽位并保留旧 `ts`，导致新到的一批跟着旧批次提前过期。现按 `ts` 找同批次槽位合并，找不到就新开一个槽位（键在该 itemId 桶内取空闲值，避免与已有批次撞键覆盖）
   顺带把 `/charBuild/boostPotential` 补上了校验（它原来**完全不校验**）：按 `retro_table.retroTrailList.<retroId>.fullPotentialItemId → relatedChar` 限定「活动潜能只能用于指定干员」（35 条活动潜能全部核对一致），扣减前校验持有数量（指定干员信物 1 件 / 通用信物 4 件，原来缺物品会把背包扣成负数），并要求 `targetRank == 当前 + 1`（原来可以从 0 直接跳到 6）

## 仍有的问题

1. 模组任务进度：`/charBuild/unlockEquipment` 目前校验归属/精英/等级/信赖，但**不校验模组任务**（`uniequip_table.missionList` 986 条）。原因是我们 `defaultSyncData` 里没有 `uniequip` 节点，没有可读的进度位置；需要官服存档里 `uniequip` 的真实结构才能补
2. 训练室「教官位留空时不再把学员挪到教官位」未改：`charInstIdList` 的索引映射与上游完全一致（`[0]=trainer, [1]=trainee`），没有抓包确认顺序前不敢交换
3. 记录修复的发放侧：家具包「只补缺少的数量」与「活动潜能只作用于指定干员」未特化，仍走 `processArray.handleUserDataChange` 的通用发放
4. 理智补给「批次到期时间不同则分开保存」未实现：发放侧所有理智药共用一个槽位，按 ts 戳区分批次需要改发放逻辑

---

# v0.6.2.6 Beta

## 修复（第四阶段 bug 单，按摘要 01~09 顺序）

1. 主线第 11 章起通关后不解锁后续关卡（卡在 11-16）：补齐官服「标准环境通关=剧情环境通关、磨难通关=标准三星+剧情通关」规则；第 11 章及以后按 `stage_table.unlockCondition` 通用解锁（PASS=state≥2、COMPLETE=state=3，级联到稳定）；不在手写链里的剧情关（如 `st_11-03`）不再被忽略；登录自愈补标/补解锁老存档
2. 主页特辑页添加时装保存后不显示：新增 `/gallery/saveDiyMagazineV2`、`saveDiyMagazineV1`、`changeMagazineSquad`，把版面真正写入 `gallery.leafMap` / `gallery.magazineSquad`（原先三个接口 404 被兜底成空增量，存档从未写入）
3. 资质凭证区第一阶段换完不解锁第二阶段：按 `LowGoodList.groupsInfo.lggThreshold` 推进 `shop.LS.curGroupId`，购买后即时解锁，打开商店时自愈卡住的老存档
4. 基建一键收取信赖没反应：按 04:00/16:00 刷新点生成信赖气泡（进驻上限 100 / 中枢副手上限 500 / 楼层副手上限 125）；实现 `/building/gainAllIntimacy`，重写单个收取（副手优先→进驻，上限 25570，同步 `troop.chars` + `troop.charGroup`）
5. 双 UP「标准选调/中坚选调」累计次数不涨：新增 `gacha.double[poolId]`（`showCnt` / `hitCharState` / `hitCharId`），每次抽卡后累加并记录命中的第 1/2 名 UP 6★；老存档按已抽次数回填（抽卡前 + 登录各自愈一次）
6. 中坚寻访凭证抽卡报 `5771 gacha_tkt_state_error`：凭证记在 `status.classicGachaTicket`（单抽）/ `status.classicTenGachaTicket`（十连），原先 `checkId` 只认 4003/7003/7004，凭证落到 `consumable` 里查不到。已补类型识别并从 `status` 读/扣；单抽 `useTkt=6`（中坚单抽）与 `useTkt=3`（限定免费单抽）不再误扣合成玉
7. 中坚寻访卡池详情 500 / 抽到占位池干员：补全缺失的 `CLASSIC_DOUBLE_80_0_1`、`SINGLE_80_0_3`、`DOUBLE_80_0_4` 三个卡池 JSON（从官服 `getPoolDetail` 实拉，UP 与 `gacha_table.dynMeta` 逐字吻合）
8. 商店显示「剩余 -1252 分钟 / 0 分钟」：官服静态商店表把多期轮换与往期活动商品的时间窗口都写在里面，下发时原样全给。新增 ilterActiveShopGoods，在 loadShopFile 里按当前时间过滤未开售（goodStartTime > now）与已下架（goodEndTime > 0 && now >= goodEndTime）商品，无时间字段的常驻商品不受影响。实测 HighGoodList 57→55、ClassicGoodList 41→39，与官服一致
9. 签到时间改用 status.lastCheckInTs（老存档缺失时初始化为 0）：/account/syncStatus 与 /user/checkIn 统一读改该字段，避免用每次登录都刷新的 lastOnlineTs 判定跨日
10. 贸易站交完订单显示「空闲中 / 设施停工」：`/building/deliveryOrder` 交付后只改 `lastUpdateTime`，`deliveryBatchOrder` 还主动 `remove("completeWorkTime")`，都没重算下一单。改为交付后立即 `advanceTrading` 重算 `state` / `completeWorkTime` / `next`
11. 基建右上角「可收取信赖」红点卡死：新抽干员缺少 `bubble.private`，客户端把缺失值读成 0（空气泡约定是 -1）误判成有待确认；新增 `ensureAllCharBubbles` 在 `advanceBuildingTime` 自动补齐所有干员的 `bubble.normal/assist/private` 与 `privateRooms`，并实现 `/building/confirmPrivateDormIntimacy`
12. 空基建会把当天的信赖刷新点先吃掉（随后放入干员当天不再冒气泡）：`refreshFavorBubbles` 改为**只有真的生成了气泡**才写刷新时间戳
13. 制造站切换配方后不刷新完成时间：`/building/changeManufactureSolution` 只更新了 `buff.speed`，进度仍沿用旧配方。改为重置 `saveTime` / `processPoint` 并立即 `advanceManufacture` 重算 `completeWorkTime`
14. 形艺特辑「领取创刊号」点了弹回、套组收藏领不到奖：`/gallery/getFirstRewards` 与 `/gallery/getCollectionRewards` 原先 404 被兜底成空增量，响应没有 `rewards`、`firstRewards` 没置 1、`leafMap`/`stickerMap` 也没解锁。现已实现：按 `magazineLeafData.constData.sysUnlockRewards` 展开 `ITEM_PACK` 发放初始特辑页与贴纸并置 `firstRewards=1`（幂等）；套组奖励按 `collectionSets.<setId>.missionList.<missionId>` 校验持有数（HOME_THEME / HOME_BACKGROUND / PLAYER_AVATAR / CHAR_SKIN / NAME_CARD_SKIN）后发放并记 `collectionRewards.<missionId>=1`。同时把 `gallery.stickerMap` 的历史 `{"ts":…}` 格式自愈成官服用的裸整型秒
15. 基建跳序清理房间报「神经同步异常」：`cleanCostIndex` 原先把全布局同 `cleanCostId` 的槽位按编号排序后取 `indexOf`，玩家跳着清理时取到更靠后的材料阶梯（第 2 个电梯井被判成第 4 个），材料对不上就返回失败。改为按「玩家 `roomSlots` 里已存在的同 `cleanCostId` 槽位数」计算阶梯下标，并在校验材料前先 `advanceBuildingTime` 结算自然恢复的无人机

## 仍有的问题

1. 双 UP 池 150/300 抽「下次 6★ 必出 UP」目前只记录进度、**未强制改出货结果**（计数与命中状态已正确，保底强制逻辑待补）
2. 中坚池副产物仍是黄票/普通信物：应发 `CLASSIC_SHD`（`classic_normal_ticket`，6★=100/5★=25/4★=5/3★=1）、`class_p_` 中坚信物，并把 `dexNav` 累加到 `classicCount` 而非 `count`
3. `/shop/decomposeClassicPotentialItem` 仍按 `p_` 读取，应读 `class_p_` 且数量按 `classicPotentialMaterialConverter`（1/8/80/200）
4. 限定池未发 `LMTGSID` 寻访数据契约代币；`RETURN_*` 归航池未接 `choosePoolUp` / `backflow` 自选 UP
5. `/user/exchangeDiamondShard` 与抽卡之间缺少账号级并发锁（兑换后立刻十连可能读到旧余额）
6. 基建 `/building/cleanRoomSlot`、`/building/buildRoom` 仍未加账号级并发锁；清理自动生成的房间（`AUTO_ROOM`）没有同步写 `building.rooms`，`repairRoomData` 也跳过 `ELEVATOR`/`CORRIDOR`
7. `ArknightsApplication.checkCheckInItemType` 未映射 `MAGAZINE_LEAF`(17) / `STICKER`(15)，`processArray` 也没有对应写入分支 —— 只影响邮件/活动发放这类物品，`/gallery/getFirstRewards` 自己发放不受影响

---

# v0.6.2.5 Beta

## 修复（v0.6.2.5 补丁）
1. `/account/syncData` 报 `Optional long parameter 'uid' is present...`：`@PostMapping` 被插在工具方法上导致 `SyncData` 失去注解，已归位（同一问题在 `/mission/**` 兜底上也有，一并修好）
2. 抽卡 50 抽软保底失效：保底水位写进了二次解析出来的临时对象，`setUserData` 存的是另一个对象，水位永远不增长
3. 双 UP 卡池 UP 概率少一半：`upCharInfo.percent` 是「每名干员」占比，原代码只累加一次（双 UP 算成 25%、三 UP 算成 16.7%，应为 50%）
4. 芯片搜索关（PR-*）不掉芯片：`handleDropReward` 的 `dropType` 传了字面量 `0`，而 `switch` 只有 2/3/4 分支，直接落空
5. 回收站 `buff.apCost` 类型错误（整数 `0` → 对象 `{all,self}`），会让客户端反序列化报错；`display.buff` 按官服两份样本补为 25
6. 回收站两个交互接口参数名与官服不一致，导致请求被当成「没有房间」：`boostRecycleRoom` 应为 `roomSlotId` + `costItemList`，`settleRecycleRoom` 应为 `roomSlotIdList`（数组，支持一次领取多个槽）并返回顶层 `rewards`

## 仍有的问题
1. 少量基建接口（排班改名、加工站分解、信赖一键领取、私人宿舍信赖、DIY 预设、缩略图、查看他人留言板）仍走空增量兜底
2. 「开采协力」订单的交付/产出数值在 `building_data.json` 中未定义，当前使用占位值（可用 `config.json` 的 `building.tradingOrders.O_DIAMOND` 覆盖）
3. `/gacha/choosePoolUp`（限定池自选 UP）目前只返回成功、**不记录选择** —— 玩家选了不生效；缺官服抓包契约，需一次真实操作才能对齐
4. 引导任务 `guide_19`「在代理指挥中接管 1 场战斗」没有对应触发点，该任务无法完成；`BattleStart` 只带 `isReplay`（代理指挥），没有「接管」标记，同样缺契约

# v0.6.2.4 Beta

## 新增功能
1. 新增基建「排班预设」：可保存/编辑/删除每个房间的排班，并一键套用（`addPresetQueue` / `editPresetQueue` / `deletePresetQueue` / `useOnePresetQueue`）
2. 新增「一键换班」：所有房间批量套用自己的排班预设（`batchChangeWorkChar`）
3. 新增「一键休息」：工作干员与宿舍干员自动互换（`batchRestChar`）
4. 新增复刻（Retro）模块：区块解锁（消耗情报凭证）与「足迹」奖励领取（`/retro/unlockRetroBlock`、`/retro/getRetroTrailReward`）
5. 复刻情报凭证按官服规则周补给：每周一 04:00 刷新 1 次补充机会，持有上限 Lv.<60 为 2、Lv.≥60 为 3；登录时若有缺口自动领取（Lv.<60 每次 2 个、Lv.≥60 每次 3 个），补充机会不累计
6. 新增 CG 插画画廊：选关页左上角「本章回顾 / 剧情插画」可正常打开，支持收藏与取消收藏（`/cg/getCgCollection`、`addCgCollection`、`removeCgCollection`）
7. 新增活动任务领奖接口：SideStory / 支线故事集支持单条领取、全部领取与阶段组奖励（`/activity/confirmActivityMission*`）
8. 新增支付订单轮询接口 `/pay/pollUnconfirmedOrders`，消除支付页反复 404 重试
9. 贸易站新增订单策略切换与删除订单（`changeStrategy` / `deleteOrder`）：「龙门商法」产龙门币、「开采协力」产合成玉
10. 新增社交名片接口 `/social/getNameCardWithStatus` 与 `/social/setCardShowMedal`，支持查看他人名片与设置展示蚀刻章

## 修复
1. 任务界面「全部领取」点击无反应：主线页同时展示主线与支线任务，服务端只扫了主线桶，导致可领的是支线时返回空奖励
2. 活动任务无法领取：3777 条活动任务与 133 个活动任务组未建索引；活动代币改为正确入账到活动商店（原先误入普通背包）
3. 选关页点击「剧情插画回顾」报 404 后被踢回登录界面：补齐全局异常处理的游戏接口白名单，并支持 `/actNNside/*` 这类动态活动路由
4. 好友搜索输入数字 ID（如 `10000001`）或「昵称#编号」提示「未搜索到玩家」：原来只按昵称模糊匹配，现支持 UID、昵称#编号、单独编号与双输入框，并改为内存排序避免大表 `Out of sort memory`
5. 博士升级后理智上限缩水（如 Lv.2 变成 `235/84`）：旧版上限表未含官服两次全等级扩容（累计 +75），正确值应为 Lv.1 = 157、Lv.2 = 159、Lv.120 = 210，并会自动校准已受损存档
6. 碎石恢复理智按当前上限浮动且无上限拦截：改为对齐官服固定恢复 135 点，理智超过 999 时禁止碎石
7. 首通源石与首次三星源石未解耦：首次 2 星通关就白拿源石，而首次 2 星后补打 3 星反而拿不到
8. 每日签到会清空玩家的全部蚀刻章
9. 访问好友可无限刷信用点：补上每日 10 位不同好友、同日重复不重复给的上限（合计 300）
10. 好友线索投递断链：寄出的线索从未真正送达对方会客室
11. 好友申请相关：已发出申请后仍显示「可添加」、发送方自己亮起申请红点、接收方不实时亮红点
12. 12 类官方物品缺少类型映射（中坚信物、剿灭代理卡、时装券、满潜信物、家具、时装、表情、名片皮肤等），奖励发放后等于没发
13. 任务组「领一条就标整组完成」，导致阶段大奖无法领取，并产生消不掉的「1」幽灵红点
14. 基建干员技能多处失效：回收站转化效率、办公室联络速度、制造站生产力与仓库容量、贸易站订单上限、心情消耗速率、发电站无人机恢复、控制中枢全局加成
15. 制造站更换配方会冲掉干员生产力加成与仓库容量
16. 贸易站切换订单策略后仍产出赤金订单：订单类型现在跟随房间策略
17. 战斗结算：单场高经验只能升 1 级；119→120 级时溢出理智被截断；时间戳用 int 会在 2038 年溢出
18. 剿灭代理扫荡按 0 击杀结算，导致扫荡拿不到任何奖励
19. 技能专精可越级提升且不校验材料；升变阿米娅的专精不走模板数据
20. 悖论模拟：失败进度不落库、首通合成玉不下发、已解锁密录被新战斗冲掉
21. 月卡与周期商店重置按 UTC 切日，改为统一北京时间 04:00
22. 基建日志与错误提示存在大量乱码字符

## 优化
1. 任务领取相关接口统一补齐 `activity` / `medal` / `skin` / `building` 增量，不必重登才能看到变化
2. 32 处接口接入实时任务增量（操作后立即重算并下发 `mission` / `openServerV3`）
3. 任务模板覆盖补齐至 45/46，并新增 5 个此前缺失的状态判定模板
4. 好友名片/搜索结果统一走完整的档案组装（助战干员详情、名片样式、势力展示、合法生日、蚀刻章对象结构），并在助战列表补齐「星标好友助战」
5. 复刻情报凭证的上限与发放量改为读取 `retro_table.json` 的 `retroCoinMaxOfLevels` / `retroCoinPerWeek`，不再写死

# v0.6.1.6 Beta

## 修复
1. 新增卫戍协议版本自动更新机制
2. 修复finishStoryStage遗留的StageType未分类的问题
3. 为SyncData更新activity和卫戍协议版本
4. 注册retro准备开始修复

# v0.6.1.5

## 更新
1. 修复了YJ新增的罗德岛动态频道

# 优化
1. 以后config.json中支持使用{server}:{port}配置 server -> server.url port -> server.http

# v0.6.1.0 Beta

## 更新
1. 完善了卫戍协议房间服务
2. 更新到了2.8.01

## 仍有的问题
1. 战斗服依赖回放
2. 无法发送表情
3. 无法选择助战/自定义队伍

# v0.6.0.5 Beta

## 更新
1. 新增Netty作为卫戍协议TCP服务
2. 完善了卫戍协议房间服务的部分内容

## 仍有的问题
1. 无法进入战斗服
2. 无法发送表情
3. 无法邀请/接受邀请
4. 到期房间不会自动解散
5. 他人加入不显示
6. 创建房间时有极小概率直接加入他人的房间

## 本次更新仍然不保证能玩

# v0.6.0.0 Beta

## 修复的BUG
1. 修复了[issue#14](https://github.com/loongling/LocalArknights/issues/14)的问题
2. 修复了[issue#15](https://github.com/loongling/LocalArknights/issues/15)的问题
3. 修复了[issue#16](https://github.com/loongling/LocalArknights/issues/16)的问题
4. 修复了[issue#17](https://github.com/loongling/LocalArknights/issues/17)的问题
5. 更新了部分数据
6. 修复rlv2的地图生成逻辑(未实测)
7. 修复missionHelper等中的逻辑问题

# v0.5.9.5 Beta

## 更新
1. 通过逆向工程获取了肉鸽节点TYPE的值
2. 将rogue_6(黑流树海)的生成逻辑打包为R6MapGen融入rogueMapGen.java
3. 优化了黑流树海结局判断

## 本次更新仍然不保证能玩

# v0.5.8.0 Beta

## 修复的BUG
1. 修复了更多rlv2的接口(比我预想的多得多)

# v0.5.6.0 Beta

## 修复的BUG
1. 修复了stage.json中错误拼写的sub_02-05

## 更新
1. 开始修复rlv2
2. 修复了SSS能玩了起码

## 仍有的问题
1. 周/日任务不会重置
2. 部分情况下物资获取数量有问题
3. 使用干员招募券是不提示 角色获取的问题

# v0.5.5.3 Beta

## 更新
1. 开始修复 保全派驻(SSS)(Tower) 的接口 目前 训练关卡可玩(靠为了抓这个数据我TM打了30多次3-8(为了解锁阿米娅的组件来解锁SSS)已经红温了)

# v0.5.5.1 Beta

## 修复的BUG
1. 修复了openServerV3的逻辑问题

# v0.5.5.0 Beta

## 修复的BUG
1. 修复了YJ新增的openServerV3相关接口
2. 修复了剿灭作战的内容应该可以玩了
3. 修复了mission的周/天任务

## 更新
1. 更新到了2.7.91

# v0.5.3.5 Beta

## 修复的BUG
1. 修复了会客室干员不产线索的问题
2. 修复了通关main_01-05不解锁剿灭作战的问题

## 更新
1. 修复了campaignV2的一些数据(剿灭作战) camp_01 能玩了

# v0.5.3.0

## 修复的BUG
1. 修复了会客室不生产线索的问题
2. 修复了会客室线索版的问题
3. 修复了加工站的问题
4. 修复了人力办公室的问题
5. 修复了好友拜访的问题
6. 修复了信用商店的问题
7. 修复了AP药无有效期的问题
8. 暂时禁用BattleId to UUID功能(仿官服)
9. 修复活动室无法放人的问题
10. 修复了宿舍不恢复AP的问题

## 更新
1. 新增visitDao用来记录visitors

## 仍有的问题
1. 会客室干员不生产线索
2. 回收室没法用(我还没解锁没数据)

# V0.5.0.0

## 修复的BUG
1. 基建干员不消耗AP
2. 无法设置副手
3. 无法设置组件
4. 阿米娅的精英化
5. 修复了processArray.java中的逻辑问题

## 更新
1. 修复了邮件系统
2. 修复了好友系统
3. 修复了名片
4. 修复了主界面无法切换
5. 修复了useItem类
6. 修复了月卡问题

# v0.4.5.5

## 修复的BUG
1. 修复了YoStar Android的端口现在可以玩了
2. 修复了Header里没有secret的问题

# v0.4.5.0 Alpha

## 修复的BUG
1. 修复了公开寻访的问题
2. 修复了移动端无法游玩的问题

# v0.4.4.0 Alpha

## 修复的BUG
1. 修复了强制新手教程不触发的问题

## 更新
1. 修复了基础的基建系统
2. 修复了基础任务系统

# V0.4.3.2 Alpha

## 修复的BUG
1. 修复了下载一直出错的问题

# 更新时间: 2026.10.22 17:23:52

## 修复的BUG
1. 修复了商店不显示礼包的问题
2. 修复了商店无法购买RMB礼包产品的问题
3. 修复了角色无法升级的问题
4. 修复了通过main_00-02不解锁公开寻访的问题
5. 修复了获取新角色不会添加至dexNav的问题
6. 修复了卡池无法通过限定抽卡券抽卡的问题
7. 修复了卡池无法通过抽卡券抽卡的问题
8. 修复了卡池十连无法通过混合抽卡券与合成玉抽卡的问题
9. 修复了默认用户文件中的错误
10. 修复了无法精英化的问题
11. 修复了stage.json中的部分问题

## 更新
1. 修复了/activity/getOpenServerCheckInReward
2. 新增了/building/sync(尚未完成)
3. 新建了统一账户检查checkAccount.java
4. 新增检查用户是否能签到
5. 新增检查用户是否断签


## 任然有的问题
1. 无法购买周/月礼包
2. 无法购买月卡
3. 公开寻访无法完成
4. 无法确定stage.json中是否还有其他问题

# 更新时间: 2026.10.20 22:00:00

## 修复的BUG
1. 修复了/activity/getChainLogInReward

## 更新
1. 更新了卡池数据(从YJ官方获取的)
2. 更新了部分excel中的数据

# 更新时间: 2026.10.19 12:00:00

## 修复的BUG
1. 修复了userData中阿米娅错误的charInstId
2. 修复了CheckIn的显示错误

# 更新时间: 2026.10.18 18:57:40

## 修复的BUG
1. 修复了签到系统

## 更新
1. 新增部分国际服配置与API
2. 新增checkInGroupId是否更改的判断
3. 新增canCheckIn判断

# 更新时间: 2026.10.15 17:34:15

## 修复的BUG
1. 修复了战斗系统
2. 修复了商店系统(源石充值，为了修复充值了12给YJ)

# 更新时间: 2026.10.05 20:10:14

## 修复的BUG
1. 解决了抽卡问题
2. 升级了部分组件以防止Github每周给我发邮件
3. 修复了因为fastjson更新后导致的decryptUtil无法解密BattleData的问题
4. 新增batch_event,ipv6接口
5. 将下载逻辑改为307

## 新增指令
1. addD指令(增加源石)
2. createAC(创建账户)
