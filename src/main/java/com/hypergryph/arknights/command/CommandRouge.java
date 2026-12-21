package com.hypergryph.arknights.command;

import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.function.Rlv2Helper;
import com.hypergryph.arknights.core.pojo.Account;
import com.hypergryph.arknights.game.rlv2;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Arrays;
import java.util.List;

/**
 * 控制台肉鸽 GM 指令：
 *   /rouge grantCoin <UID> <number>            给予源石锭（player.property.gold）
 *   /rouge grantHP <UID> <number>              给予目标生命（hp.current；超过上限时同步抬高 max）
 *   /rouge grantDef <UID> <number>             给予护盾/防御（player.property.shield）
 *   /rouge grantHope <UID> <number>            给予希望（population.max）
 *   /rouge grantItem <UID> <itemName> <number> 给予物品（收藏品/零件/招募券/通用资源）
 * 兼容 /rogue 与省略前导斜杠；大小写不敏感。
 */
public class CommandRouge extends CommandBase {
    private static final Logger LOGGER = LogManager.getLogger();

    public String getCommandName() {
        return "rouge";
    }

    public List<String> getCommandAliases() {
        return Arrays.asList("rogue");
    }

    public String getCommandUsage(ICommandSender sender) {
        return "grantCoin|grantHP|grantDef|grantHope <UID> <number> | grantItem <UID> <itemName> <number>";
    }

    public String getCommandDescription() {
        return "肉鸽 GM：给予货币/生命/防御/希望/物品";
    }

    public String getCommandExample() {
        return "/rouge grantCoin 10000003 100";
    }

    public String getCommandExampleUsage() {
        return "/rouge grantItem 10000003 rogue_5_relic_final_6 1";
    }

    public void processCommand(ICommandSender sender, String[] args) throws CommandException {
        try {
            if (args == null || args.length < 2) {
                LOGGER.info("用法: /rouge grantCoin|grantHP|grantDef|grantHope <UID> <number> | grantItem <UID> <itemName> <number>");
                return;
            }
            String sub = args[1] == null ? "" : args[1].toLowerCase();
            if (args.length < 4) {
                LOGGER.error("参数不足: /rouge {} <UID> <number>", args[1]);
                return;
            }
            long uid;
            try {
                uid = Long.parseLong(args[2]);
            } catch (NumberFormatException e) {
                LOGGER.error("UID 必须是数字: {}", args[2]);
                return;
            }
            List<Account> accounts = userDao.queryAccountByUid(uid);
            if (accounts == null || accounts.size() != 1) {
                LOGGER.error("未找到玩家: {}", uid);
                return;
            }
            JSONObject userData = JSONObject.parseObject(accounts.get(0).getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            String theme = cur.getJSONObject("game") == null ? null : cur.getJSONObject("game").getString("theme");
            if (theme == null || theme.isEmpty()) {
                LOGGER.error("UID={} 当前没有进行中的肉鸽", uid);
                return;
            }
            JSONObject player = cur.getJSONObject("player");
            JSONObject prop = player.getJSONObject("property");
            String result;
            if ("grantcoin".equals(sub)) {
                int n = parseInt(args[3], "number");
                prop.put("gold", Math.max(0, prop.getIntValue("gold") + n));
                result = "源石锭 " + (n >= 0 ? "+" : "") + n + " → " + prop.getIntValue("gold");
            } else if ("granthp".equals(sub)) {
                int n = parseInt(args[3], "number");
                JSONObject hp = prop.getJSONObject("hp");
                if (hp == null) {
                    hp = new JSONObject(true);
                    hp.put("current", 0);
                    hp.put("max", 0);
                    prop.put("hp", hp);
                }
                int curHp = Math.max(0, hp.getIntValue("current") + n);
                hp.put("current", curHp);
                if (hp.getIntValue("max") > 0 && curHp > hp.getIntValue("max")) {
                    hp.put("max", curHp);
                } else if (hp.getIntValue("max") <= 0) {
                    hp.put("max", curHp);
                }
                result = "目标生命 " + (n >= 0 ? "+" : "") + n + " → current=" + hp.getIntValue("current")
                        + ", max=" + hp.getIntValue("max");
            } else if ("grantdef".equals(sub)) {
                int n = parseInt(args[3], "number");
                prop.put("shield", Math.max(0, prop.getIntValue("shield") + n));
                result = "护盾/防御 " + (n >= 0 ? "+" : "") + n + " → " + prop.getIntValue("shield");
            } else if ("granthope".equals(sub)) {
                int n = parseInt(args[3], "number");
                JSONObject pop = prop.getJSONObject("population");
                if (pop == null) {
                    pop = new JSONObject(true);
                    pop.put("cost", 0);
                    pop.put("max", 0);
                    prop.put("population", pop);
                }
                pop.put("max", Math.max(0, pop.getIntValue("max") + n));
                result = "希望上限 " + (n >= 0 ? "+" : "") + n + " → max=" + pop.getIntValue("max")
                        + "（已用 cost=" + pop.getIntValue("cost") + "，可用="
                        + Math.max(0, pop.getIntValue("max") - pop.getIntValue("cost")) + "）";
            } else if ("grantitem".equals(sub)) {
                if (args.length < 5) {
                    LOGGER.error("用法: /rouge grantItem <UID> <itemName> <number>");
                    return;
                }
                String itemName = args[3];
                int n = parseInt(args[4], "number");
                result = rlv2.grantConsoleItem(userData, itemName, n);
            } else {
                LOGGER.error("未知子命令: {}；用法: /rouge grantCoin|grantHP|grantDef|grantHope <UID> <number> | grantItem <UID> <itemName> <number>", args[1]);
                return;
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(uid, cur);
            LOGGER.info("[rouge] UID={} theme={} {} → {}", uid, theme, sub, result);
        } catch (Exception e) {
            LOGGER.error("执行 rouge 命令失败", e);
        }
    }

    private static int parseInt(String s, String name) {
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            throw new IllegalArgumentException(name + " 必须是整数: " + s);
        }
    }
}
