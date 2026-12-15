# Update — v0.6.5.0Beta

## 一、总体结果

| 指标 | 数值 |
|---|---|
| 处理缺陷文档 | **12 份**（old5/01–09、old6/01–03） |
| 语义级审计条目 | 150 条（4 个独立审计员并行复核） |
| 审计 FAIL（原先声称已修但不正确） | **24 条 → 全部修复** |
| 物品类型路由覆盖 | **77 / 77**（此前 22 种被静默丢弃） |
| 账号级并发锁 | **225 处** `synchronized(userLock(uid))` |
| 离线回归 | **127 个测试类 / 1287 项断言，FAIL = 0** |
| 编译 | `mvnw -o compile` → exit 0 |
| 代码改动 | 54 个文件，+84483 / −20156 行（含锁包装缩进） |

---

## 二、按文档的修复清单

### old5/01–09（九份）

| 文档 | 核心内容 | 结果 |
|---|---|---|
| old5/01 | 公告页 10 秒超时 / SDK 配置接口 / `/gameBulletin` / `announce_meta` 空节点 NPE | ✅ |
| old5/02 | 剿灭教程卡死 / `campaignV2` 轮换实例缺失 / `tAllOpen` 无法清空 | ✅ |
| old5/03 | 上游 v0.6.3.1 的 5 处新 Bug（`char` 节点判空、额外任务 `>=2`、`refreshExMissions` 时机、元素伤害分离、`useItems` 同槽汇总） | ✅ |
| old5/04 | 中坚副产物 / 限定契约代币 / 归航自选 UP / 账号并发锁 | ✅（含文档写错已纠正，见第四节） |
| old5/05 | 基建并发安全 / 房间自愈 / B4 回收站 / 干员技能结算 | ✅ |
| old5/06 | 物品全类型发放路由 / 消耗品包开启 / 商店支付月卡仓库 | ✅ |
| old5/07 | 好友搜索 SQL 防 OOM / 社交名片 / 任务全链路 / 活动签到 / 特辑 | ✅ |
| old5/08 | 战斗理智掉落 / 博士升级上限 / 记录修复增量 / 卫戍教程空指针 | ✅ |
| old5/09 | 日常周常全领越权 / 宿舍空床位 / 幽灵气泡 / 安卓收银台 / 会客室线索 | ✅ |

### old6/01（全服深度体检 P0/P1）
- **A 类 16 项完成**（独占文件）：`GlobalExceptionHandler` 13 条 `/user/*` 精确白名单、`userDao` 助战搜索 `LIMIT 50`、18 类物品路由、`story/character/background/homeTheme/medal/storyreview/charRotation/building/users/retro` 的接口与判空、`defaultSyncData.json` 模板
- **B 类 10 项完成**：`tower` 12 锁、`account` 拆箱修正 + 04:00 业务日重置、`campaignV2` 周刷新改周一 04:00 + 扫荡代理校验、`quest` 判空 + 演习券按 `practiceTicketCost`、`charBuild` 3 新接口 + 16 锁 + 异格任务自愈、`gacha` 招募位条件解锁 + 5 锁、`shop` 6 锁、`social` 7 锁、自愈挂登录
- **补锁批次 75 个方法**：`mail/depot/useItem/gallery/businessCard/activity/rlv2/charRotation`，96/96 处 `setUserData` 全部在锁内

### old6/02（二次深度复查 1:1 对齐）
- PASS 22 / FAIL 2（文档与官服抓包冲突，按抓包保留）/ UNVERIFIED 3
- 自测 44/44 PASS（真实 excel + 存档 + config）

### old6/03（HTTP 200 早退补 `playerDataDelta`）
- 文档点名 5 处，全量扫描后**实修 11 处**（多补 `social.getNameCardWithStatus`×3、`setCardShowMedal`、`building` 401 分支×2、`reslock` 的 `bad` 变量分支）

---

## 三、关键协议对齐（均有官服证据）

| 项 | 结论 | 证据来源 |
|---|---|---|
| `dungeon.stages` 字段 | 只有 6 个键，**没有 `noCostCnt`**；首通保护用 `apProtectTimes` + `completeTimes` 推导 | 官服存档 421 关字段普查 |
| 战斗理智 | `battleStart` 除演习券外一律扣理智；`isApProtect=0`、`apFailReturn`=关卡表值 | `parsed/006_03,007_02,016_00` |
| `startTimes` | 每场 **+1**（不能重复自增） | 同关四次 battleStart = 2→3→4→5 |
| `inventory` 形态 | **整数计数**；`consumable`/`reslock` 是 `{itemId:{instId:{count,ts}}}` 槽位对象 | 官服存档全表普查 |
| 票券 | 全部是 `status` 标量（`gachaTicket/tenGachaTicket/classic*/recruitLicense/instantFinishTicket/practiceTicket`），inventory 里 0 条 7xxx/6xxx | 官服存档 |
| `building.furniture` | 对象形态 `{count, inUse}`，可叠加（不是裸整数 + max） | 官服存档 40 条 |
| **`building.rooms.RECYCLE`** | 节点 13 字段；`buff.apCost` 只有 `{all,self}` **两键**（不是 DORMITORY 的四键）；`capacity` = `recycleBaseCapacity + phases[lv-1].recycleCapacity`（Lv3=10）；`display={base:-100,buff:25}`；`totalPoint=172800` | 玩家存档样本 `bugs/friend_recycle_userdata_10000001.json` |
| 好友助战 | `assistList` 恒 6 条、每人 `assistCharList` 恒 3 项、干员 13 键、`assistSlotIndex` 0..2、`allowAskTs` 真实时间、`powerScore` 真实浮点 | 211 份 `getAssistList` 抓包 |
| 公开招募扩槽 | slot0/1=通关 0-2；slot2=人力办公室 Lv2；slot3=Lv3；**纯条件解锁不扣费** | `gamedata_const.normalRecruitLockedString` + 存档相关性验证 |
| 签到组 | `checkNeedChangeGroup.resolveActiveGroup(now)` → `signin100`（本月已过 13 天） | 实跑探测 |
| 活动/商店模板 | `activity.TYPE_ACT9D0.{act56side,act47sre}` + `tshop.shop_<actId>` | `activity_table.basicInfo` 的 type/endTime |

---

## 四、文档与官服冲突的处理（按官服为准）

| 文档要求 | 官服实测 | 处理 |
|---|---|---|
| 重复 4★ 额外 +1 黄票 | 6 例抓包均为 `LGG_SHD 30 + p_<charId> 1`，**无 HGG_SHD** | 不实现，代码注释写明证据 |
| 首通 `noCostCnt` | 存档 421 关无该字段 | 改用 `apProtectTimes`+`completeTimes` 推导 |
| 限定契约代币写 `user.inventory[lmtgsId]` | 实际是 `consumable[lmtgsId]["<slot>"]{ts,count}` | 代码正确，文档错 |
| `/gameBulletin` 返回「与官服一致 HTML」 | 官服是 3307B React SPA 壳，本地 1599B 自写页 | 功能成立，属描述夸大 |
| `status.lastDailyResetTs` | `Torappu.PlayerStatus` 无此字段 | 改用官方 `status.lastRefreshTs` |
| `recruit.slotCount` | 客户端 `PlayerRecruit.NormalModel` 无此字段 | 不写 |

**教训**：自造字段（`noCostCnt`、`reslock.origin`、`lastDailyResetTs`、`recruit.slotCount`）是上一版最大的坑来源，全部按官方字段普查清理。

---

## 五、新增/修复的关键机制

1. **物品路由统一入口** `ArknightsApplication.grantSpecialItem(user, modified, type, id, count)`：T=18..35 全部走它，`processArray` 两条链只做两行委托；未映射类型打 WARN 不再静默丢。
2. **账号级并发锁** 225 处：统一 `synchronized (userLock(uid))` + 锁内 `queryAccountBySecret` 重读，避免「读旧档 → 整份回写」覆盖。
3. **登录自愈链** `/account/syncData`：票券归位、`noCostCnt` 清理、签到组跨月切换、每日信用结算、ACT9D0/tshop 补齐、过期消耗品清理、保全赛季、记录修复区块、异格任务状态、自动房间/宿舍槽补齐。
4. **增量下发统一**：早退分支也带 `playerDataDelta{modified,deleted}`；`retro` 领奖走快照 diff + `updateCharNumMedals` + `MissionHelper.syncAndPutDelta`。
5. **Jackson 兼容**：`@RequestBody` 里嵌套值必须用 `getJSONArray`/`getJSONObject`（`instanceof` 恒 false）——已修 `choosePoolUp`、`reslock` 等，并加 `T84Test` 专门回归。

---

## 六、测试与回归

```
mvnw -o compile → exit 0
_regress_all.py → 127 个测试类 / 1287 项断言，FAIL = 0，审计异常脚本 = 0
```

新增回归：`T81`（名片 skin tmpl）、`T82`（`autoChessPerm.ensurePath`）、`T83`（无 `noCostCnt`）、`T84`（Jackson 形态 `choosePoolUp`）、`T85`（18 类物品路由 24 项）。

测试工具（在 git 之外，`work/tools/`）：`_regress_all.py`、`_build_tests.py`、`_probe_*.py`、`_scan_*.py`、`Db*.java`（DB 只读探针）。

---

## 七、已知遗留 / 待验证

### 行为 UNVERIFIED（缺抓包样本，实现按规则/表推断，保证不丢）
- `isApProtect=1` 的响应语义（只采到普通关 `isApProtect=0`）
- 助战信用「每槽 +20」、5★/6★ 高档黄票的「满潜 + 余信物」条件
- `buyRecruitSlot` 条件不满足时的响应形态（现 `result:1` + 官方文案 + 空增量）
- `changeSkinSpState` 是否同步 `status.secretarySkinSp`（现为超集实现）
- `upgradeSpecializedSkillUseItem` 的 delta 形状
- 异格任务 `charMission` 状态机（官方存档全 0，无 1/2 样本）
- 8 种兜底类型落 `inventory`（`AP_BASE/ET_STAGE/SO_CHAR_EXP/CRS_RUNE_COIN/PLOT_ITEM/RETURN_CREDIT/RETURN_PROGRESS/NEW_PROGRESS`）
- `MEDAL` 的 `val` 目标值、`ACTIVITY_ITEM` 中 8 个 tarot 卡牌落 `activity.default`

### 本轮补完（原先「已记录但未做」）
- **mail.removeAllReceivedMail**：加账号锁，删除后重算 pushFlags.hasGifts 并回写存档（原来只动 mail_instance 表，红点不更新）
- **模板时间快照问题**：新增 ArknightsApplication.newUserDataFromTemplate()，建号时按**当前时间**归一（签到组/剿灭期次/保全赛季/ACT9D0+tshop/记录修复区块），并改为**深拷贝**模板（原来直接引用 DefaultSyncData 会污染模板）

---

## 八、协作与事故记录

| 事故 | 原因 | 处理 |
|---|---|---|
| 编译挂 9 分钟 | 我（lead）在 `MissionHelper` 引用不存在的 `ArknightsApplication.activityTable` | 改为自加载 `activity_table.activityItems` 反查（169 组） |
| `ArknightsApplication.java` 带 BOM 编译失败 | 子 agent 用 PowerShell `Set-Content -Encoding utf8` 写大文件 | 全面改用 edit/write 工具；去掉 BOM |
| 回归假失败（`ClassNotFoundException`） | 多个 agent 同时 `mvnw compile` 重建 `target/classes` | 约定「全员停手后再跑回归」 |
| 无限递归 `StackOverflow` | 批量正则把 `withEmptyDelta` 自身的 `return` 也包了 | 恢复 helper 内部 `return`，改「方法体范围 + 变量名白名单」精准包裹（`T80Test` 抓到） |

---

## 九、变更文件（主要）

`ArknightsApplication`、`GlobalExceptionHandler`、`core/work/processArray`、`core/function/MissionHelper`、`core/dao/{userDao,orderIdDao}`、`core/monthlycard/MonthlyCard`、`core/shop/{GPGoodGrant,PeriodicShopReset}`、`game/{account,quest,gacha,shop,social,building,mail,retro,depot,useItem,gallery,activity,rlv2,charBuild,charRotation,campaignV2,tower,story,storyreview,character,background,homeTheme,medal,businessCard,reslock,pay,users,mission,autoChessPerm,app}`、`app/app`、`data/defaultSyncData.json`。


---

## 十、补充轮（2026-12-13 深夜 2）

| 项 | 内容 |
|---|---|
| **回收室按官方样本对齐** | 用 `bugs/friend_recycle_userdata_10000001.json` 修正：`buff.apCost` 由四键改**两键 `{all,self}`**、补 `capacity`（`recycleBaseCapacity + phase`，Lv3=10，原实现少一半）、`display={base:-100,buff:25}`（原来 buff=0）、13 字段齐全 |
| **`recycleCapacity` 公式修正** | 原只取 `phases[lv-1].recycleCapacity`（Lv3=5）→ 改 `base(5)+phase(5)=10`，与官方 `capacity:10` 一致 |
| **`mail.removeAllReceivedMail`** | 账号锁 + 重算 `hasGifts` 回写存档 + 增量下发 |
| **建号时间归一** | `newUserDataFromTemplate()`：深拷贝模板 + 按当前时间跑一遍签到组/剿灭/保全赛季/活动/记录修复自愈 |
| **测试更新** | `T13Test` 的 `capacity(Lv3)` 断言 5→10（附官方样本证据）；新增探针 `RecycleShapeCheck`（13 字段/两键 apCost/容量/display 全 PASS）、`NewUserTemplateCheck`（新号签到组=signin100、tGroup=group_tr_77、tAllOpen=null、instances=37、TYPE_ACT9D0=3 项，PASS） |

回归：`127 类 / 1287 项 FAIL=0`，`mvnw -o compile` exit 0。


---

## 十一、卫戍协议（autochess）自研协议进展（2026-12-15）

> 目标：**不依赖官方录制 replay bin**，服务端自行合成全部对局帧跑通一局卫戍协议。
> 详细证据见 work/notes/autochess-802-progress.md §34.196 与 _S_ops.md / _S_op300.md / _S_push.md / _S_8_11.md。

### 已攻克的帧（943/943 帧「严格解析 + 逐字节重建」100%）

| op | 官方类 | 帧数 | 解析/重建 |
|---|---|---|---|
| 306 | ACBattlePreparationStatusDn | 56 | 56/56 |
| 348 | ACBattleStepDn | 717 | 717/717 |
| 354 | ACScenePreparationStatusResp | 32 | 32/32 |
| 332 | ACBattleSpPreparationPickDn | 8 | 8/8 |
| 366 | ACBattleBroadcastDn | 93 | 93/93 |
| 364 | ACBattleChatDn | 37 | 37/37 |

新增 AutoChessBattleFrames.java：uild306/348/354/332/366/364 + selfCheck（parse↔build 互逆）。

### op300（对局初始化）：从「能解析」到「按官方初始态合成」

- **sceneDetail（1111B / funny 499B）完全解出** = AutoChessBattleSceneStatus（与 op302 同一套线格式）：
  11 + (2+4×14) + (2+15×6) + 2 + (2+4×233) + 14 = 1111
- staticPlayers 修正为「官方固定名册 + 玩家 DIY」；(OWN/BACK_UP/ASSIST/DIY/PRESET)、(潜力)、c(skillIndex)；
  annedBonds 与 RoomServer 同算法；annedUnits = band 全量 − squad 中该 band 棋子（normal 39/39 精确）
- 新增**六参 synth(..., selfIndex)**，op300For 按接收者自视角下发
- 逐段 diff：4str/seed+bans/enemyTypes 逐字节相同；sceneDetail 同长结构全等

### 302 尾部 1164B 全字段生成

字段 5 roundEnemies / 6 specialPreparation / 7 preparationStatus / 8 bossRoundDetail / 9-11 battleInfos /
12 lastBattleResult / 13 settleBattleResult（**是列表**）/ 14 globalBattleEffects 全部按新语法生成；
字段 8..11 的四套列表结构由 _S_8_11.md 定死。	ail302Hex 默认不再注入，
ich302 缺省 true。

### 战斗服接线（AutoChessBattleServer 731 → 1801 行）

- **302 kind 状态驱动**：kindsFor(round, spRound, shopChanged, settleEvent, bossRound) 纯函数；
  kind 2 触发 = isSpPrepare（normal {6,9} / funny {3,9}，**不是 shopLv 升级**）；SP 回合不吃 kind 5；
  kind 5 事件驱动；**r14 = 3,6,7**（旧 34567 错）
- 推送：306（自视角 prep）、348（r14 kind6→7 间 tick）、354（c2s 317 应答）、332（SP 队列）、364（c2s 363 广播）、366（3 种已定 code）
- E2E（EmbeddedChannel 真实 Handler）导出帧全部严格消费完

### 测试与回归

- T54（kind 状态机）/ T66（302 头部+尾部）/ T63（sceneDetail 初始态）/ T55（每人字节）按新事实更新
- **全量回归：127 类 / 1302 项 FAIL=0**；mvnw -o compile exit 0

### 剩余 UNKNOWN（下一步）

1. 302 字段 9/10/11 恒空（战斗期快照无数据源）
2. op300 固定 squad 名册来源 + Ctx 未接 802 diyChessIdentifiers
3. 商店购买 c2s 未实现 → store.goods 空
4. 366 部分 code 语义未定
5. **尚未实机跑一局**（无真实客户端/房间服；E2E 只到 Handler 层）


---

## 十二、真机报错修复：
eslock.inventory 被写成对象导致 syncData 反序列化崩溃（2026-12-15）

### 现象（客户端 Unity 日志）
`
JsonReaderException: Error reading integer. Unexpected token: StartObject.
Path 'reslock.inventory.30024'.
  at Torappu.PlayerDataRequestHandler.HandleResponse ... /account/syncData
`

### 根因
官方 
eslock 是 {inventory: {itemId: int}, consumable: {itemId: {instId:{count,ts}}}}：
inventory 一侧客户端按 Dictionary<string,int> 读，**只有 consumable 才是槽位对象**。

eslock.applyReslock 里 	argetIsIntForm = (toMap == srcRoot) && inventory.equals(srcKey) —— 
这个条件只在**解锁**方向（toMap=user.inventory）为真；**上锁**方向（toMap=reslock.inventory）把

eslock.inventory[itemId] 写成了 {0:{count:1,ts:-1}} 槽位对象 → 客户端整包 syncData 崩。

### 修复
1. 
eslock.applyReslock：	argetIsIntForm = inventory.equals(srcKey)（上锁/解锁两个方向都写整数）；
   origin（实例号还原表）只对 consumable 记录。
2. 新增 
eslock.normalizeInventoryLock(userData)：把历史残留对象按各实例 count 合计回整数（合计 0 删键），
   挂进 ccount.syncData 自愈（老存档登录即修）。
3. DB 修复：全库扫 
eslock.inventory，uid=10000000 残留 30024: {0:{count:0}} → 删除。
4. T80Test 更新：
eslock.inventory 整数断言 + 归一用例（旧对象→整数）。

### 真机路径复测（10029 端口，uid=10000000）
`
syncData                → reslock.inventory = {30024: 1}  （对象已自愈成整数）
unlockInventory         → reslock.inventory[30024]=0(int), inventory[30024]=1(int)
lockInventory           → reslock.inventory[30024]=1(int), inventory[30024]=0(int)
unlockInventory         → 0/1 恢复；syncData 200，无对象
`
回归：**127 类 / 1307 项 FAIL=0**。


---

## 十三、真机联调：卫戍协议战斗帧（302 f9/f10/f11 + f7 部署）（2026-12-15 晚）

### 客户端日志（Player.log）定位
修掉 
eslock.inventory 后客户端**进入卫戍战斗场景**，在 r1 state4 报错、StartBattle 失败：
`
Empty help battle data.   (AutoChessGameManager:_ResetPlayers / PrepareLevelForHelpBattle / HelpBattleRoundStatus:Reset)
Empty battle players.     (AutoChessDataCenter:ProcessBattleData)
|_GetPlayerAreaOffset| playerIndex not found : 1
|_ResetBattleInfo| failed, empty level data.   ← 致命
`
官服 302 每 state 实测：**f9（selfBattleInfos）仅 state4 非空、f10（helpBattleInfo）仅 state5、f11（bossBattleInfo）仅 state6**；
我们原来 f9/f10/f11 恒 0，且 f7 玩家块 charChess/positions 恒 0 → 客户端拿不到「battle players / level data」。

### 官服发送顺序（回放）
`
300 → 310×4 → 302 r1 state3 → 354×2 → 328×2 → 310… → 302 r1 state4
    → 310(nPl=4)+366 0x0012 ×2 → 302 r1 state5 → 310×5 → 302 r2 state3 → 306×2 → 310+366 0x0002 …
`
（state3 后跟 306；state4 后 310+366 0x0012；348 仅 r14 kind6→7 间；354 是 317 应答）

### 修复（AutoChessBattleServer 1720 → 2081 行）
- **f9**（kind4）：n×{playerIndex 1..n, enemyInfos}，enemyInfos 复用 
oundEnemiesOf(round)（与 f5 同源），instId 从 
ound*1000+100 递增
- **f10**（kind5）：1 条，players=min(2,n)（4 人房取 [1,4]）+ deployment + charBattleStatusList
- **f11**（kind6 且 r14+）：group=2, bossHp=3199980, enemyGroup（r14/r15 敌人展开）+ n×deployment
- **f7 部署**：(round>=2)||(kind>=4) 时每玩家写 2 个 charChess + 2 positions（instId 2011/2012…、pos (5<<16)|6/7、chessIdentifier 取 owned→pool 或 198）；f7/f10/f11 共用同一部署
- **f5 enemyType**：改用官方逐回合调度（r1=3,r2=3,r3=8,r4=8,r5=1,r6=9,r7=3,r8=1,r9=8,r10=9,r11=9,r12=1,r13=1,r14=1），旧 3+round/4 从 r3 起错

### 验证
alidate_pushbattle.py 73/73、PushBattleVerify 30/30、HandlerE2E 15/15、PushVerify 57/57、
回归 **127 类 / 1307 项 FAIL=0**；每帧尾部 5..14 正好消费完。

### 仍与官服不同（已记录）
f5 每回合敌组数官方 2~14 而我们是 2 组、enemyKey 池不同；f7 store.goods 仍空（购买 c2s 未实现）；
f10 escapedEnemies 恒空、help 配对固定 [1,n]；f11 enemyCount=12（官方 169）；部署固定 2 单位（官方 2→10）、cbs 全存活。
