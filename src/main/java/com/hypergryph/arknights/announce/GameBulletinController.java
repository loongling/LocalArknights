package com.hypergryph.arknights.announce;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 游戏内公告弹窗（安卓端 MiniWebview）。
 *
 * <p>问题：客户端在安卓端进入主界面后会用内嵌 WebView 打开 {@code {prean}/gameBulletin}，
 * 并等待网页通过 {@code window.__JSBridge__.postMessage({type:"ready"})} 通知就绪；
 * 之前服务端只把 {@code /gameBulletin} 放进 {@code GlobalExceptionHandler.TELEMETRY_PATHS}
 * 返回空 JSON {@code {}}，不是 HTML，页面脚本与 JSBridge 都不会加载，
 * 客户端等约 10 秒后弹「页面加载失败」。
 *
 * <p>这里返回一个自带离线兜底的 HTML 外壳：不依赖任何外部 CDN，
 * 加载后立即（并最多重试到 4.5 秒）向 JSBridge 发送 ready，并渲染可关闭的「暂时没有公告」面板。
 */
@RestController
public class GameBulletinController {

    /** 与官服一致的公告 WebView 外壳（离线可用，无外部副作用） */
    private static final String BULLETIN_HTML = buildHtml();

    @GetMapping(value = {"/gameBulletin", "/gameBulletin/"}, produces = "text/html;charset=UTF-8")
    public ResponseEntity<String> gameBulletin() {
        return ResponseEntity.ok()
                .contentType(MediaType.valueOf("text/html;charset=UTF-8"))
                .body(BULLETIN_HTML);
    }

    /** 公告列表：无公告时前端显示「暂时没有公告」并可关闭 */
    @GetMapping({"/api/game/bulletinList", "/api/game/bulletinList/"})
    public JSONObject bulletinList() {
        JSONObject data = new JSONObject(true);
        data.put("list", new JSONArray());
        JSONObject popup = new JSONObject(true);
        popup.put("popupList", new JSONArray());
        popup.put("defaultPopup", null);
        data.put("popup", popup);

        JSONObject out = new JSONObject(true);
        out.put("status", 0);
        out.put("code", 0);
        out.put("msg", "");
        out.put("data", data);
        return out;
    }

    /** 公告详情：不存在 */
    @GetMapping({"/api/game/bulletin/{cid}", "/api/game/bulletin/{cid}/"})
    public JSONObject bulletinDetail(@PathVariable("cid") String cid) {
        JSONObject out = new JSONObject(true);
        out.put("status", 0);
        out.put("code", 1);
        out.put("msg", "not found");
        out.put("data", null);
        return out;
    }

    /** 埋点上报：直接吞掉 */
    @RequestMapping(value = {"/analytics/collect", "/analytics/collect/"}, method = {
            org.springframework.web.bind.annotation.RequestMethod.POST,
            org.springframework.web.bind.annotation.RequestMethod.GET})
    public JSONObject analyticsCollect() {
        JSONObject out = new JSONObject(true);
        out.put("code", 0);
        out.put("status", 0);
        out.put("msg", "");
        return out;
    }

    private static String buildHtml() {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">");
        sb.append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,user-scalable=no\">");
        sb.append("<title>公告</title><style>");
        sb.append("html,body{margin:0;padding:0;background:#111;color:#ddd;");
        sb.append("font-family:-apple-system,'PingFang SC','Microsoft YaHei',sans-serif;}");
        sb.append("#wrap{position:fixed;inset:0;display:flex;align-items:center;justify-content:center;}");
        sb.append("#panel{width:86%;max-width:560px;background:#1c1c1e;border-radius:10px;padding:22px 18px;");
        sb.append("box-shadow:0 8px 28px rgba(0,0,0,.5);}");
        sb.append("#title{font-size:16px;font-weight:600;margin:0 0 10px;}");
        sb.append("#desc{font-size:13px;line-height:1.7;color:#9a9a9e;margin:0 0 16px;}");
        sb.append("#close{display:block;width:100%;padding:11px 0;border:0;border-radius:8px;");
        sb.append("background:#2c2c2e;color:#e6e6e6;font-size:14px;}");
        sb.append("</style></head><body><div id=\"wrap\"><div id=\"panel\">");
        sb.append("<p id=\"title\">公告</p><p id=\"desc\">暂时没有公告</p>");
        sb.append("<button id=\"close\">关闭</button></div></div>");
        // 核心：不依赖任何外部资源，加载后立即 ready，并重试到 4.5 秒
        sb.append("<script>(function(){var sent=false;");
        sb.append("function post(p){try{var b=window.__JSBridge__||window.HgGameJsBridge||window.HgGameJsBridgeAndroid;");
        sb.append("if(b&&b.postMessage){try{b.postMessage(JSON.stringify(p));}catch(e1){}");
        sb.append("try{b.postMessage(p);}catch(e2){}}}catch(e){}}");
        sb.append("function ready(){if(sent)return;sent=true;");
        sb.append("post({type:'ready',data:{}});post({type:'ready'});}");
        sb.append("window.addEventListener('load',ready);ready();");
        sb.append("var tries=0,t=setInterval(function(){ready();if(++tries>30){clearInterval(t);}},150);");
        sb.append("setTimeout(function(){clearInterval(t);ready();},4500);");
        sb.append("var btn=document.getElementById('close');if(btn){btn.onclick=function(){");
        sb.append("post({type:'close'});try{window.close();}catch(e){}};}");
        sb.append("})();</script></body></html>");
        return sb.toString();
    }
}
