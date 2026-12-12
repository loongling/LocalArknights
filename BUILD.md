# 从源码构建和检查运行目录

**构建不需要游戏数据、线上账号或 MySQL。** 运行服务是另外一步，需要单独准备配置、数据和数据库。源码包不是可直接游玩的整合包。

## 1. 编译和回归

使用完整的 **JDK 17**（应同时有 `java` 和 `javac`）。在包含 `pom.xml` 的目录执行：

Windows PowerShell：

```powershell
java -version
javac -version
.\mvnw.cmd -B -ntp clean verify
```

Linux 或 macOS：

```sh
sh ./mvnw -B -ntp clean verify
```

Wrapper 固定 Maven 3.9.9 并校验发行包 SHA-256。第一次运行需要访问 Maven Central。
已装好 Maven 3.9.9 也可用 `mvn -B -ntp clean verify`。只有 Wrapper 和依赖都已缓存后，才可加 `-o` 做离线构建。

- 通过标准：控制台显示 `BUILD SUCCESS`、测试数不为零，失败和错误均为零；用例报告在 `target/surefire-reports/`。
- 本版产物：`target/hypergryph-0.6.2.9-beta.jar`。使用重新构建的 JAR，不能用仓库内历史预编译 JAR 替代。不要运行 `.jar.original`。
- 使用 `--release 17` 编译，版本号来自 POM。归档时间固定用于重复构建，不能作为实际构建日期。
- Surefire 会将测试工作目录切到 `target/test-classes/isolated-runtime/`。里面的最小 `config.json` 是测试夹具，不是可运行的服务器配置。通过 IDE 直接跑测试时也应把工作目录设为这个目录。
- 测试使用合成数据、Spring MockMvc 和 H2 内存库，替换会监听端口的 Netty 组件，不进入生产 `main()`。测试并不代表已连接客户端、在 MySQL 8 验证或所有玩法都已实现。
- 兼容处理器会给某些未知请求返回 HTTP 200。检查响应头：`X-Arknights-Fallback: empty-delta` 或 `empty-object` 表明走了兜底，不能算对应功能可用。回归会额外检查真实 Spring 路由。故意触发的 404、500、写入失败可能留下 WARN/ERROR；以测试报告为准。

## 2. 单独准备运行环境

使用自己获准使用、版本匹配的 **`LocalArknights_rootlocation/` 运行目录副本**。请保留已有数据并先备份数据库，不要把仓库顶层旧 `config.json` 当成新版配置，也不要提交自己的配置、个人存档或日志。

1. 运行目录应包含自己的 `config.json` 及匹配的 `data/`，各功能还会按需读取其他文件。历史基线为 [服务端 dbe6db6](https://github.com/WEOpenWORLDS/Arknights_Server/tree/dbe6db602a3801500c554e02af34b15eb4df0bdf/LocalArknights_rootlocation)；[CN 配置表参照版本](https://github.com/Kengxxiao/ArknightsGameData/tree/9aeb1e8b025ba6719a299dd915161b92a989af3e/zh_CN/gamedata/excel) 仅用于比较，不是完整运行目录。两者均不随源码 ZIP 分发。
2. 仅在专用的本地测试实例上准备 MySQL 8、独立空库和受限账号，核对 `database`、`server` 与监听设置。首次运行可能建表、回写配置。不要对生产库运行，不要向公网开放数据库、控制台和服务端口。
3. 可选：用 Python 3.9+ 在源码根目录执行下列命令，将路径换成自己的运行目录：

```powershell
py -3 scripts/check_runtime.py D:\Arknights\LocalArknights_rootlocation
```

```sh
python3 scripts/check_runtime.py /path/to/LocalArknights_rootlocation
```

此工具只检查 `config.json` 是否存在，不读取其内容；按 [SHA-256 清单](scripts/runtime-files.sha256) 核对启动类引用的 36 个不同表文件，以及活动、寻访、任务、训练词条、关卡区域和活动商店的 6 个额外表，共 42 个文件。文本换行按 LF 统一。退出码 0 仅表示这些基准文件一致；1 表示差异，可能是版本不同，不自动下载、覆盖或修复。此检查不包括完整活动内容、全部卡池详情、配置值或数据库。

4. 把新 JAR 复制到自己的运行目录，**在运行目录里**执行：

```sh
java -Dfile.encoding=UTF-8 -jar hypergryph-0.6.2.9-beta.jar
```

## 3. 打包源码

需在已提交、干净的 Git 工作区使用 Python 3.9+。在源码根目录执行：

```sh
python3 scripts/source_bundle.py ../dist
```

Windows 对应 `py -3 scripts/source_bundle.py ..\dist`。默认拒绝覆盖同名 ZIP。脚本从 Git 树读取源文件，不复制未提交内容。包内 `SOURCE_MANIFEST.json` 记录 Git 树、版本、每个文件的 SHA-256 和排除项计数。脚本对 ZIP 逐项回读校验。

包含 Java 源码、测试和合成夹具、HTML 页面源码、构建脚本、说明与许可证。**不含**真实配置、运行数据、静态媒体与说明图片、旧 JAR、日志、原始路径清单 `api_paths_raw.txt`、Git 历史、依赖缓存或本次编译产物。原文档中的图片引用可在原仓库内查看。
