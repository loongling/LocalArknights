# B 服 Windows 登录适配指南

本指南说明如何让明日方舟 B 服 Windows 客户端通过本地账号进入本地服务端，并读取当前选择的本地 UID 存档。

这项适配不会向 B 站服务器验票，也不会把 B 站账号绑定到本地账号。客户端自己的 B 站 SDK 登录完成后，U8 适配会使用你最近在本地登录页登录的账号。

## 前置条件

- 本地服务端和 MySQL 已按[操作指南](./HowToSetUp.md)部署。
- 运行环境使用 Java 17 或更新版本。
- 本地数据库中已有要加载的账号和存档。
- 客户端的 U8、游戏登录和游戏 API 请求已由你的部署环境路由到本地服务端。本仓库不包含这部分客户端网络路由设置。

## 配置和启动

启动时，服务端会从当前工作目录读取 `config.json`、`data` 和 `logs`。请编辑与启动工作目录对应的配置文件，并确认数据库主机、端口、库名、用户名和密码可以连接 MySQL。

如果从仓库根目录启动 JAR，配置文件应为仓库根目录的 `config.json`。如果从 `LocalArknights_rootlocation` 启动随发布目录放置的 JAR，则应检查该目录内的 `config.json`。两个目录中的配置内容可能不同。

在配置文件所在的目录启动服务端。例如从仓库根目录启动构建产物：

```powershell
mvn package
java -jar ".\target\hypergryph-v0.6.6.0 Beta.jar"
```

启动日志应显示数据库版本检测成功和服务端启动完成。若出现“无法连接至 Mysql 数据库”，先检查 MySQL 服务状态及当前工作目录所用配置中的数据库连接信息。

## 选择要加载的存档

打开本地 `login.html`，登录你希望在游戏中使用的本地账号。登录成功后，服务端会自动选择该账号的 UID 作为 B 服客户端的本地存档，选择有效 15 分钟。用户中心会显示 UID 和失效时间，也可以点击“重新选择本地存档”。退出本地账号会撤销当前选择。

服务端进程当前只保存一个活动 UID。再次登录另一个本地账号会替换此前的选择。

然后启动 B 服 Windows 客户端并完成 B 站 SDK 登录。U8 适配会用当前已选本地账号的凭据进入现有本地 `/account/login` 和 `/account/syncData` 流程。存档中的昵称、等级和角色由本地数据库决定。

## 检查日志

- `BILI_LOCAL_AUTH 成功：使用本地 UID ...` 表示 U8 适配选中了相应本地账号。
- `/account/login` 和 `/account/syncData` 应由本地服务端返回成功。
- `BILI_LOCAL_AUTH 拒绝：没有有效的本地账号` 表示尚未从本地登录页选择账号，或选择已过期。重新登录本地账号即可。

如果客户端请求格式错误，检查客户端版本及 U8 请求中的 `platform`、`channelId`、`subChannel` 和双层 JSON `extension`。B 服客户端的登录字段不会决定本地 UID。

## 运行适配测试

在仓库根目录运行：

```powershell
mvn '-Dtest=BilibiliLocalAuthTest,U8ChannelCredentialTest' test
```

测试覆盖 B 服 U8 请求解析、本地账号选择、未登录和过期错误、授权撤销、原有本地凭据换票分支及敏感凭据日志脱敏。
