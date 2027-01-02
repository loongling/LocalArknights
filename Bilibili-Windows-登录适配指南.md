# Windows 下 B 服客户端适配指南

本指南面向下载 LocalArknights Release 的使用者，说明如何让 Windows 下的 B 服客户端读取本地账号存档。

适配会使用你最近一次从本地登录页登录的 UID。B 服客户端仍需要先完成自己的 B 站 SDK 登录。本地服务端不会向 B 站验票，也不会把 B 站账号和本地账号绑定。

## 准备 Release 和数据库

1. 下载并解压 LocalArknights Release，保留发行包的目录结构。服务端 JAR 需要和它使用的 `config.json`、`data` 目录相匹配。
2. 安装并启动 MySQL 8 或更新版本，创建项目使用的数据库和用户。
3. 编辑与准备启动的 JAR 对应的 `config.json`，填写数据库主机、端口、库名、用户名和密码。先确认 MySQL 服务运行，并且这些值可以连接数据库。

发行包中可能同时有根目录和 `LocalArknights_rootlocation` 目录。服务端按**当前工作目录**读取 `config.json` 和 `data`。如果从 `LocalArknights_rootlocation` 里的 JAR 启动，就检查这个目录里的配置；从发行包根目录启动，则检查根目录的配置。两份配置可能不同。

## 启动本地服务

在 PowerShell 中进入 JAR、配置和 `data` 所在目录，再启动该目录中的 JAR。下面以发行包根目录的 `hy.jar` 为例，实际文件名按 Release 内容替换：

```powershell
Set-Location 'D:\LocalArknights'
java -jar '.\hy.jar'
```

等待启动日志显示数据库版本检测成功和服务端启动完成。若看到“无法连接至 Mysql 数据库”，先核对当前工作目录和该目录下的 `config.json`，再检查 MySQL 服务与连接凭据。

## 让 Windows 下的 B 服客户端访问本地服务

Release 不会自动改写游戏客户端的服务器地址。使用前，你需要在自己的 Windows 部署环境中配置游戏 API 网络路由，使 B 服客户端的 U8 请求和游戏 API 请求到达本地服务端。至少检查 `as.hypergryph.com` 和 `ak-gs-b.hypergryph.com` 是否按你的本地部署方案指向服务端。

本地服务端的 HTTP 端口由 `config.json` 中的 `server.http` 决定，默认通常为 `10029`。路由的目标地址和端口要与服务端实际监听值一致。没有这项网络路由时，客户端不会进入本地 U8 适配流程。

## 登录并选择本地存档

1. 打开发行包中的 `login.html`，使用你希望加载的本地账号登录。
2. 登录成功后，页面会自动把该账号的 UID 选为 B 服客户端要读取的本地存档。进入用户中心可以查看 UID 和失效时间，也可以点击“重新选择本地存档”。
3. 启动 Windows 下的 B 服客户端，完成 B 站 SDK 登录。
4. 客户端进入本地 U8 后，本地服务端会用已选 UID 的本地凭据完成 U8 换票，后续 `/account/login` 和 `/account/syncData` 使用现有本地业务逻辑。

存档选择 15 分钟后失效。到期不会把已经登录的游戏踢下线；客户端之后如果重新进行 U8 换票，需要重新登录本地账号选择存档。当前服务端进程只有一个活动 UID，之后选择另一个本地账号会替换前一个选择。

## 检查结果和排错

- 用户中心显示“当前存档为本地 UID …”表示本地账号选择有效。
- 服务端日志出现 `BILI_LOCAL_AUTH 成功：使用本地 UID …` 表示 B 服 U8 请求已映射到该本地账号。
- 随后 `/account/login` 和 `/account/syncData` 应由本地服务端正常处理。
- U8 返回“请先登录本地账号”时，回到 `login.html` 登录并重新选择存档。
- 没有出现 U8 请求日志时，先检查客户端到本地服务端的 API 网络路由。
- 启动时报 MySQL 连接错误时，检查启动工作目录对应的 `config.json`，不要只修改另一份同名配置。

适配测试可在源码仓库根目录运行：

```powershell
mvn '-Dtest=BilibiliLocalAuthTest,U8ChannelCredentialTest' test
```
