package com.hypergryph.arknights.core.function;

import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;

public class resolveConfig {

    private static String cachedKey;
    private static String cachedServer;
    private static String cachedPort;

    private resolveConfig() {
    }

    public static String expand(String raw) {
        if (raw == null || raw.isEmpty() || raw.indexOf('{') < 0) {
            return raw;
        }
        return raw.replace("{server}", server()).replace("{port}", port());
    }

    public static void expandNetwork(JSONObject network) {
        if (network == null) {
            return;
        }
        for (String key : network.keySet()) {
            Object v = network.get(key);
            if (v instanceof String) {
                String s = (String) v;
                String e = expand(s);
                if (!e.equals(s)) {
                    network.put(key, e);
                }
            }
        }
    }

    public static JSONObject expandConfigs(JSONObject configs) {
        if (configs == null) {
            return null;
        }
        JSONObject copy = JSONObject.parseObject(configs.toJSONString());
        for (String ver : copy.keySet()) {
            JSONObject one = copy.getJSONObject(ver);
            if (one != null) {
                expandNetwork(one.getJSONObject("network"));
            }
        }
        return copy;
    }

    public static String server() {
        refresh();
        return cachedServer;
    }

    public static String port() {
        refresh();
        return cachedPort;
    }

    private static synchronized void refresh() {
        String url = null;
        String explicitPort = null;
        String httpPort = null;
        try {
            JSONObject server = ArknightsApplication.serverConfig.getJSONObject("server");
            if (server != null) {
                url = emptyToNull(server.getString("url"));
                explicitPort = emptyToNull(server.getString("port"));
                Object hp = server.get("http");
                if (hp != null && !String.valueOf(hp).trim().isEmpty()) {
                    httpPort = String.valueOf(hp).trim();
                }
            }
        } catch (Exception ignore) {
        }

        String key = String.valueOf(url) + "|" + String.valueOf(explicitPort)
                + "|" + String.valueOf(httpPort);
        if (key.equals(cachedKey) && cachedServer != null && cachedPort != null) {
            return;
        }

        // 端口：显式 server.port > url 里的端口 > server.http > 80/443
        String scheme = "http";
        String hostPart = "";
        String urlPort = "";
        if (url != null) {
            String rest = url.trim();
            int i = rest.indexOf("://");
            if (i > 0) {
                scheme = rest.substring(0, i);
                rest = rest.substring(i + 3);
            }
            int slash = rest.indexOf('/');
            if (slash >= 0) {
                rest = rest.substring(0, slash);
            }
            int colon = rest.lastIndexOf(':');
            hostPart = colon >= 0 ? rest.substring(0, colon) : rest;
            urlPort = colon >= 0 ? rest.substring(colon + 1) : "";
        }

        String port;
        if (explicitPort != null) {
            port = explicitPort;
        } else if (!urlPort.isEmpty()) {
            port = urlPort;
        } else if (httpPort != null) {
            port = httpPort;
        } else {
            port = "https".equalsIgnoreCase(scheme) ? "443" : "80";
        }

        // {server} = server.url 原样；url 没配则退化为 scheme://host[:port]
        String serverVal = url;
        if (serverVal == null) {
            serverVal = scheme + "://" + hostPart;
            if (!port.isEmpty()) {
                serverVal += ":" + port;
            }
        }

        cachedKey = key;
        cachedServer = serverVal;
        cachedPort = port;
    }

    private static String emptyToNull(String s) {
        return (s == null || s.trim().isEmpty()) ? null : s.trim();
    }
}
