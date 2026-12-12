# ArknightsServer

> **0.6.2.9-beta** · [编译、回归、运行目录检查和源码打包](./BUILD.md) · [更新记录](./Update.md)
> 下方为原项目说明和兼容性记录，不代表本次已做客户端实测。源码包不包含运行数据和旧 JAR。

这是一个明日方舟本地服务端,对应的客户端是CN 2.8.01 Windows|CN 2.8.01 Android|Global 37.7.41 Android,该服务端理论上支持多人游戏.本仓库不提供将数据代理到本地的方法,请自行解决 

# 本仓库使用AGPL v3.0 开源协议
Discord服务器:https://discord.gg/9MCwVqfJuH
## 集成战略不保证能正常游玩(这几天打肉鸽快打疯了,还是不能完善头痛,想整终末地结果被困死在SRSA了)
## 集成战略的得分曲线不保证与官方一致(误差大概在2.91%,不排除极端情况下的巨大误差请谅解)
## 集成战略地图生成逻辑不保证与官服完全一致
 ![卫戍协议房间服务实拍](./images/autochess_room.png)
## 支持客户端
|   设备  | 是否支持  |
|:-------:|:---:|
|  CN Windows | Support 支持|
|    CN Android   | Support 支持|
|    CN IOS   | Not Planned 未计划|
|    Global Android   | Support 支持|
|    Global Windows   | Not Support 暂不支持|
|    Global IOS   | Not Planned 未计划|

## 兼容版本
|   版本  | 是否支持  |
|:-------:|:---:|
|  CN 2.7.61 | Support 支持|
|  CN 2.7.81 | Support 支持|
|  CN 2.7.91 | Support 支持|

## 如何在外部修改密码和注册？
原网页源码在 `LocalArknights_rootlocation/login.html`。

# 更新日志
请阅读[更新日志](./Update.md)

# 2.4.61老版本用户注意！
若您是从2.4.61版本的服务端迁移至2.8.01请注意，因新版用户数据文件与旧版有较大的差别，所以所有数据库中的用户数据需要清空！

## 如何部署本服务端?
请阅读[操作指南](./HowToSetUp.md)

## 配置文件
### 可更改
```
"server"： {
"url": //服务器BaseURL
"http": //服务启动端口
"enableServer": //是否允许玩家进入
"GMKey": //管理员密钥
},
"timer": //设置虚假时间
"pay": {
"cashDoubleCount": //源石充值是否翻倍
"time": //客户端询问次数(询问多少次后直接提示支付成功)
},
"database":{
"host": //MySQL主机地址
"port": //MySQL端口
"dbname": //数据库名
"user"://用户名
"password"://密码
},
"yostar": {
"mailer": {
"enable": //是否启用国际版邮件发送
"account": "example@qq.com", //你的邮箱
"password": "", //密码/授权码
"smtp": "smtp.qq.com", //smtp服务器
"smtp_port": 465 //smtp服务器端口
}
}
"battle":{
"dropRate":1, //掉落倍数
"debug": //是否启动调试模式(战斗无论是否成功都是三星)
},
"campaign": {
"permanent": ["camp_01", "camp_02", "camp_03"], //剿灭作战永久开放关卡
"rotate": "camp_r_34", //当前开放的轮换关卡
"rGroup": "group_r_34", //GroupId
"tGroup": "group_tr_75",
 "tAllOpen": "group_tr_all_12"
},
"basement": {
"produceSpeed": 1000 //基建生产速率
},
"building": {
"tradingOrderBaseSeconds": 3600 // 贸易站获取订单时间
},
"rogue": {
"choiceChanceSuccess": 0.5 //肉鸽选项成功概率
"ignoreShopBossKill": false,
"enableAllChar": false, // 启用肉鸽全角色
"freeVehicle": true, //载具免费(不消耗)
"grantVehicle":{ //开局给予载具
"rogue_6": "rogue_6_scrap_M_08" // "肉鸽id": "载具id"
}
}
```

## 怎么启动/解决中文乱码问题
请使用java17以上(JDK25以下)的java版本在CMD或Powershell中运行,MySQL(8.0以上)请自行准备,不要忘记改config.json中的设置

1、首先运行 `chcp 65001`  
2、按 [构建说明](./BUILD.md) 把新 JAR 放进已配置的运行目录后，从该目录运行：
```bash
chcp 65001
java -Dfile.encoding=UTF-8 -jar hypergryph-0.6.2.9-beta.jar
```

## 已知问题

1. 肉鸽玩法  
2. stage.json不完善  
3. 可能有更多问题

## 如何注册？

请仅在隔离的本机环境测试，不要将本服务部署到公网。推荐通过 [本地注册页](./LocalArknights_rootlocation/register.html) 自行设置独立的测试密码，不要复用其他账号的密码。页面中的本机地址、端口要与实际配置一致；如已开启短信验证，请按要求完成验证。

旧版手机号注册入口仍使用固定初始密码，存在安全风险。本次未修改注册、短信验证或已有账户，不建议使用该入口；已使用的测试账号请先更换密码。

注册成功但没有自动登录时，请使用新账号登录。首次点击“开始唤醒”加载到 100% 后若返回主界面，可再次点击“开始唤醒”。

## 进度
|   目标功能  | 进度  | 完成情况 | 备注 |
|:-------:|:---:|:----:|:---:|
|    战斗   | 已完成 | 已完成 | 可能有问题 |
|  基建   | 修复中 | 未完成  | 还有问题但可用 |
|   剿灭作战  | OK | OK  | 可能有问题 |
|  生息演算   | 未开始 | 未开始  | 缺数据 |
|  肉鸽   | 修复中 | 不保证能玩  | 抓数据中 |
|  卫戍协议   | 抓数据 | 能开房了  | 缺数据 |
|  危机合约   | 未开始 | 未开始  | 缺数据 |

## 找朋友借了4个号，结果有2个纯新号(你们知道当实名认证窗口弹出来时的绝望吗)
