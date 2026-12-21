# 本地公告（LocalArknights）

这里的 `announcements.json` 是**本地公告**数据源；**保存后刷新游戏公告页即可看到，不用重启服务**。
当前是「**官方 + 本地合并**」模式：服务端仍按 TTL（`announce.ttl.list=60s` / `meta=300s`）**定期从鹰角官方拉取公告**（缓存/失败回退本地快照），
但**不会删除本地公告**；返回列表时把本地公告融合进官方列表（本地在前、同 cid 本地覆盖官方、官方原有条目保留）。
本地公告文件与官方缓存完全分开，拉取/刷新官方公告不会改这个文件。

## 两种加公告方式

### 1）管理页（推荐）
打开：`http://internal.furryproject.com:10029/announce_admin`

- 填标题、分类、日期、正文 HTML，勾选「置顶 / 弹窗」，点保存即可。
- 已有公告可「编辑 / 删除」。
- 内网/本机访问不需要密钥；公网访问需填 `config.json` 的 `server.GMKey`（或 `announce.adminKey`）。
- 触发弹窗：勾选「作为公告弹窗」（多条时按排序第一条生效）。

### 2）直接改文件
编辑 `data/announce_local/announcements.json`（支持 `{"version":1,"announcements":[...]}` 或直接数组）：

```json
{
  "version": 1,
  "announcements": [
    {
      "cid": "0001",
      "title": "本地服维护公告\n第二行",
      "category": 1,
      "displayTime": "2026-12-31",
      "updatedAt": 1797830000,
      "sticky": true,
      "popup": true,
      "group": "SYSTEM",
      "displayType": 1,
      "header": "",
      "content": "<p>正文 HTML，支持 p / br / strong / img / a</p>",
      "jumpLink": "",
      "bannerImageUrl": "/loongling/localark/announce/images/20190429/3ff4e01148f0abb084d9fb853cec9259.jpg"
    }
  ]
}
```

字段说明（除 `title` 外都可省略）：

| 字段 | 说明 |
|---|---|
| `cid` | 公告 id（字母/数字/下划线/连字符，1..32 位）；省略自动生成 `local1`、`local2`… |
| `title` | 标题；换行会显示为两行（文件里可写真实换行或 `\n`） |
| `category` | 1=活动，2=系统，4=其他 |
| `displayTime` | 列表/详情显示日期 `YYYY-MM-DD` |
| `updatedAt` | 排序时间戳（秒）；默认当前时间，越大越靠前 |
| `sticky` | `true` = 置顶 |
| `popup` | `true` = 作为公告弹窗（排序第一条 popup 生效） |
| `group` | 主界面公告栏分组：`SYSTEM` / `ACTIVITY`（默认按 category 推导） |
| `displayType` | 1=正文型（`content`），2=跳转型（`jumpLink`）；默认自动 |
| `header` | 正文上方小标题（可空） |
| `content` | 正文 HTML；图片可放 `data/cdn/announce/images/...` 并用 `/loongling/localark/announce/images/...` 引用 |
| `jumpLink` | 跳转链接（正文型留空） |
| `bannerImageUrl` | 横幅图 URL（`/loongling/localark/...` 或外链均可） |

## 生效范围

- 游戏内公告中心（`/gameBulletin` WebView）列表与详情：`/api/game/bulletinList`（官方 + 本地融合）、`/api/game/bulletin/{cid}`（本地 cid 优先，其它照常官方/缓存/fallback）
- 主界面公告栏/弹窗元数据：`/config/prod/announce_meta/.../announcement.meta.json`（本地条目排最前 + 官方条目保留；本地条目自动生成公告页 `/loongling/localark/announce/local/{cid}.html`）
- 相关配置：`config.json -> announce`
  - `localEnabled: true`：启用本地公告融合（本地公告叠加到官方列表；不删本地、不删官方）
  - `disableUpstream: false`：允许定期从官方拉取（`ttl` 控制刷新周期）；断网/拉取失败时自动用 `data/cdn/announce/fallback/` 本地快照作底，本地公告照样融合
  - `ttl`：`list=60s`（列表刷新）、`meta=300s`、`html=300s`、`detail=300s`
  - `localFile`：本地公告文件路径
  - `publicBase`：生成 `announce_meta.webUrl` 用（默认 `{server}:{port}`）
- 合并规则：
  - 列表：本地公告按 `sticky`→`updatedAt` 排序排在最前；官方列表后续保留；**同 cid 用本地覆盖官方**（不重复）；`popup` 本地有 `popup=true` 时取本地第一条，否则沿用官方 `defaultPopup`
  - 详情：cid 在本地 → 本地详情；否则官方/缓存/fallback（删掉本地同 cid 后自动恢复显示官方那条）
  - `announce_meta`：本地条目排最前 + 官方条目保留；`focusAnnounceId` 本地优先，无本地时沿用官方；`preannouncement` 完全沿用官方/fallback
- 旧的 `data/cdn/announce/fallback/*` 保留为官方离线快照（19 条官方公告）；上游不可用时作为底稿，仍与本地公告融合。