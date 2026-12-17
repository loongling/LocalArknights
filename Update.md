# Update — v0.6.6.5 Beta

> 本版本主线：
> 1. **卫戍协议（autochess）战斗服协议全量对齐 + 对局流程打通**（见 §二）。
> 2. **生息演算（sandboxPerm / SANDBOX_V3「重启锚点」）修复：从 404/半成品 stub 到全流程可玩**（见 §三）；含 **蚀刻章（13 枚 `medal_sandbox_2_*`）接入 `MedalHelper`** 与 **21 个端点拆为独立 `@PostMapping`**。
> 3. **游戏内公告接入**（见 §四）：公告中心（`/gameBulletin` + `bulletinList`/`bulletin/{cid}`）、主界面公告/预告（`announce_meta`）接官服实时数据 + **CDN 内容本地化**（`data/cdn/` 194 文件/47.8MB，由 `communityCDN.java` 在 `/loongling/localark/**` 统一提供）+ 离线 fallback 快照。
>
> 真机：卫戍可连续打到 r10+；生息演算 21 个端点全部实现、官方 4 会话 99 步回放 0 BUG、HTTP 全链路冒烟 PASS；游戏内公告列表/详情/弹窗/图片/公告页均正常（010029 实机 + 同刻官方对比）。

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
| 游戏内公告 | **公告中心 + 公告元数据 + 公告页 全部接官服**（live + 缓存 + fallback）；**CDN 本地镜像 194 文件/47.8MB**（cache-through 后磁盘 244 文件/51.9MB）由 `communityCDN.java` 提供；10029 最终全链路 **PASS=138 / FAIL=0**（19 详情/46 页/146 图/72 字体/缓存/安全/回归）；公告接口零 BUG |
| 离线回归 | **131 类 / 2050 项断言 FAIL=0**（含 T71 51、T86 124、T87 99、T88 80、T89 401） |
| 编译/部署 | `mvnw -o compile` exit 0；最终 jar **12:35:09**（`hypergryph-v0.6.6.0 Beta.jar`）→ 12:35:47 重启（10029/6101/6001） |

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

### 卫戍协议（沿用）
1. **无法买干员**：商店 `store` 仍静态空表（coin=0、goods 空）；`315/321/319` 及 `341/371/367` 等只记日志，不写棋盘。
2. **开局不发资金**：未按官方初始金币/商店/商品表生成 `store`。
3. **倒计时**：已按阶段截止时间显示；战斗/联防/Boss 为近似上限；阶段可因“全员准备/战斗结束/联防结束”提前切换（设计如此）；SP 25s 为折中值。
4. 地图无干员/无法布阵；单方准备仍等满；观战/表情/装备/技能只记日志；服务端不模拟战斗、hpCost 只写 f12 不实际扣 hp；f5 细节近似；断线重连等未验证。

### 生息演算
1. **`沙洲遗闻`（sandbox_1 / SANDBOX_V2）未实现玩法**：只做 `/**` 兜底空 delta/`result`；本轮只修 **`重启锚点`（sandbox_2 / SANDBOX_V3）**。
2. **蚀刻章 UNKNOWN**：`06`（食谱基准 4）、`09`（待开发区建设基准）、`12/125`（待开发区 BOSS 击杀；`sandboxPermMeta.bossKillsByDiff` 暂无写入方 → 恒 0）、`01/02/04` 抓包未触发解锁（已单测）、`medalFinish` push 形状无抓包样本。
3. **近似项**：`shop.slots`/天气/风向随机；`productionHarvest` 产量公式近似（72 vs 官方 69）；时间戳 ±1s；`dexNav` 不下发；`medal` 仅 sandbox_2 13 枚接入；事件仅抓包 2 个；部分 band/科技开局效果仅覆盖抓包项。
4. **`sandboxPermMeta` 私有节点**：`{nextIdx}`（+预留 `bossKillsByDiff`），不下发；老账号无 meta 时首局 `game.idx` 可能从 1 重计。
5. **`changeTopic` 对已有进度**：保留进度（官方只证明空账号 `sandbox_2:null→fresh`）。
6. **采购平台购买**：官方无 `buyGood sandbox_2` 抓包；扣 `tshop.sandbox_2.coin`/记 `info`/发物品/`modified` 形状按 `ACTIVITY_ITEM`+tshop 类比；真机扣款购买与名片解锁表现待验。
7. **未抓到/未验证**：错误响应兜底；成就/音乐/任务推进条件部分常量；真机逐项 UI 体验；`sandboxV2` 全部。

### 游戏内公告
1. 官方公告中心若改版/换 CDN 域名/换路径：`OfficialFetch` 白名单与 `communityCDN` 前缀需同步更新（当前 `web.hycdn.cn`/`ak.hycdn.cn`/`web-static.hg-cdn.com`/`ak-webview`/`ak-conf`）。
2. `data/cdn` 镜像只覆盖 2026-12-17 12:2x 时的公告内容 + 当时页面资源；后续新公告图片/页面首次访问走 cache-through（在线时自动落盘），离线 fallback 为 12:17 快照（旧公告内容）。
3. 外链（`pay.hypergryph.com`、`weibo.com`、`bbs.hycdn.cn`、`web-api.hypergryph.com` 等）不代理、保持原 URL，由客户端/系统浏览器按公网可达性处理（含外链跳转 SDK 可能依赖公网）。
4. 公告页 `?code={code}` 字面量可 200，但客户端是否替换占位符/问卷链接行为未在真机逐项点验（公告列表/详情/图片/公告页 200 已验）。
5. `web-static`/字体首次回源有网络依赖；未预镜像的 CJK 字体离线时用系统字体兜底（视觉略差，非阻塞）。

---

## 六、验证记录 & 部署

- `mvnw -o compile` exit 0；`_regress_all.py` → **131 类 / 2050 项 FAIL=0**（T71 51、T86 124、T87 99、T88 80、T89 401）。
- 卫戍：`PacingVerify` 268/268、`validate_pacing` 237/237、`Op300` 自检；真机 2 人 funny 连续到 r10+。
- 生息演算：离线 99 步 0 BUG；medal 专项 0 BUG/0 WARN；HTTP 冒烟 BUG=0（21:14:28 jar）；采购平台 PASS=9；BUG 台账 6/6 verified（B01–B06）。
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
