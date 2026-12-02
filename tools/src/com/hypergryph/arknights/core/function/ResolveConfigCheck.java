package com.hypergryph.arknights.core.function;

import com.alibaba.fastjson.JSONObject;

/** 离线校验 {server}/{port} 展开：直接读 LocalArknights_rootlocation/config.json。 */
public final class ResolveConfigCheck {

    public static void main(String[] a) {
        System.out.println("server = " + resolveConfig.server());
        System.out.println("port   = " + resolveConfig.port());

        String[] samples = {
                "{server}:{port}",
                "http://{server}:{port}",
                "{server}:{port}/config/prod/official/{0}/version",
                "https://ak-webview.hypergryph.com",
                "http://127.0.0.1:10029",
                "{server}",
        };
        for (String s : samples) {
            System.out.println("  " + s + "  ->  " + resolveConfig.expand(s));
        }

        JSONObject net = new JSONObject(true);
        net.put("gs", "{server}:{port}");
        net.put("hv", "{server}:{port}/config/prod/official/{0}/version");
        net.put("prean", "https://ak-webview.hypergryph.com");
        JSONObject configs = new JSONObject(true);
        JSONObject v = new JSONObject(true);
        v.put("network", net);
        configs.put("V080", v);
        JSONObject out = resolveConfig.expandConfigs(configs);
        System.out.println("expandConfigs = " + out.toJSONString());
        System.out.println("原对象是否被改动 = " + configs.toJSONString());

        // 真实 subServerEmojis：验证表情 URL 的展开
        JSONObject em = com.hypergryph.arknights.ArknightsApplication.serverConfig
                .getJSONObject("subServerEmojis");
        if (em != null) {
            System.out.println("subServerEmojis 条数 = " + em.size());
            int n = 0;
            for (String k : em.keySet()) {
                System.out.println("  " + k + " -> " + resolveConfig.expand(em.getString(k)));
                if (++n >= 3) {
                    break;
                }
            }
        } else {
            System.out.println("config 里没有 subServerEmojis");
        }
    }
}
