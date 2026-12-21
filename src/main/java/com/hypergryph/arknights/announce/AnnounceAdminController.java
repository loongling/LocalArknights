package com.hypergryph.arknights.announce;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import javax.servlet.http.HttpServletRequest;
import java.util.Locale;

/**
 * 2026-12-21：本地公告管理（给本地服加公告用，不依赖官方上游）。
 *
 * <ul>
 *   <li>{@code GET /announce_admin}：可视化管理页（新增/编辑/置顶/弹窗/删除，保存即生效，无需重启）；</li>
 *   <li>{@code GET /api/announce/local/list}：读取 {@code data/announce_local/announcements.json}；</li>
 *   <li>{@code POST /api/announce/local/save}：新增/更新一条（cid 相同=更新）；</li>
 *   <li>{@code POST /api/announce/local/delete}：删除一条。</li>
 * </ul>
 *
 * <p>写接口权限：内网/本机访问直接放行；公网访问需带 {@code key}（{@code announce.adminKey}
 * 或 config {@code server.GMKey}）。数据文件也可以直接手动编辑（保存后下一次请求即生效）。
 */
@RestController
public class AnnounceAdminController {

    private static final MediaType TEXT_HTML = MediaType.valueOf("text/html;charset=UTF-8");

    private static boolean isPrivateAddr(String ip) {
        if (ip == null) {
            return false;
        }
        String s = ip.trim();
        if (s.startsWith("127.") || s.equals("0:0:0:0:0:0:0:1") || s.equals("::1") || s.startsWith("fe80:")) {
            return true;
        }
        if (s.startsWith("10.") || s.startsWith("192.168.")) {
            return true;
        }
        if (s.startsWith("172.")) {
            try {
                String[] p = s.split("\\.");
                int b = Integer.parseInt(p[1]);
                return b >= 16 && b <= 31;
            } catch (Exception ignore) {
            }
        }
        return false;
    }

    private static String expectedKey() {
        try {
            JSONObject cfg = ArknightsApplication.serverConfig;
            JSONObject ann = cfg == null ? null : cfg.getJSONObject("announce");
            if (ann != null) {
                String k = ann.getString("adminKey");
                if (k != null && !k.isEmpty()) {
                    return k;
                }
            }
            JSONObject srv = cfg == null ? null : cfg.getJSONObject("server");
            if (srv != null) {
                String k = srv.getString("GMKey");
                if (k != null && !k.isEmpty()) {
                    return k;
                }
            }
        } catch (Exception ignore) {
        }
        return null;
    }

    private static boolean authorized(HttpServletRequest request, JSONObject body) {
        String remote = request == null ? null : request.getRemoteAddr();
        if (isPrivateAddr(remote)) {
            return true;
        }
        String key = body == null ? null : body.getString("key");
        if (key == null && request != null) {
            key = request.getParameter("key");
        }
        String exp = expectedKey();
        return exp != null && exp.equals(key);
    }

    private static JSONObject emptyDelta() {
        JSONObject d = new JSONObject(true);
        d.put("modified", new JSONObject(true));
        d.put("deleted", new JSONObject(true));
        return d;
    }

    private static JSONObject resp(int result, String msg) {
        JSONObject o = new JSONObject(true);
        o.put("result", result);
        if (msg != null) {
            o.put("msg", msg);
        }
        return o;
    }

    @GetMapping(value = {"/announce_admin", "/announce_admin/"}, produces = "text/html;charset=UTF-8")
    public ResponseEntity<String> page() {
        return ResponseEntity.ok().contentType(TEXT_HTML).body(ADMIN_HTML);
    }

    /** 管理页读取：返回原始字段（含 content，便于编辑）。 */
    @GetMapping({"/api/announce/local/list", "/api/announce/local/list/"})
    public JSONObject list(HttpServletRequest request) {
        JSONObject out = resp(0, null);
        out.put("enabled", LocalAnnounce.enabled());
        out.put("includeFallback", LocalAnnounce.includeFallback());
        out.put("file", LocalAnnounce.localFilePath());
        out.put("privateAccess", isPrivateAddr(request == null ? null : request.getRemoteAddr()));
        JSONArray arr = LocalAnnounce.loadItems();
        JSONArray list = new JSONArray();
        for (int i = 0; i < arr.size(); i++) {
            list.add(arr.getJSONObject(i));
        }
        out.put("announcements", list);
        out.put("announcement", list);
        return out;
    }

    @PostMapping(value = {"/api/announce/local/save", "/api/announce/local/save/"},
            produces = {"application/json;charset=UTF-8"})
    public JSONObject save(@RequestBody(required = false) JSONObject body, HttpServletRequest request) {
        if (!authorized(request, body)) {
            return resp(1, "无权限：请填写管理密钥（config.json server.GMKey）");
        }
        JSONObject input = body == null ? null : body.getJSONObject("announcement");
        if (input == null) {
            input = body == null ? null : new JSONObject(true);
            if (body != null) {
                for (String k : body.keySet()) {
                    if (!"key".equals(k)) {
                        input.put(k, body.get(k));
                    }
                }
            }
        }
        if (input == null) {
            return resp(1, "缺少公告内容");
        }
        try {
            JSONObject saved = LocalAnnounce.addOrUpdate(input);
            JSONObject out = resp(0, "已保存（刷新游戏公告页即可看到）");
            out.put("announcement", saved);
            out.put("saved", saved);
            out.put("enabled", LocalAnnounce.enabled());
            out.put("announcements", LocalAnnounce.loadItems());
            out.put("playerDataDelta", emptyDelta());
            ArknightsApplication.LOGGER.info("[announce][local] 管理页保存公告 cid={} title={}",
                    saved.getString("cid"), saved.getString("title"));
            return out;
        } catch (IllegalArgumentException e) {
            return resp(1, e.getMessage());
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[announce][local] 管理页保存公告失败: {}", e.toString());
            return resp(1, "保存失败：" + e.getMessage());
        }
    }

    @PostMapping(value = {"/api/announce/local/delete", "/api/announce/local/delete/"},
            produces = {"application/json;charset=UTF-8"})
    public JSONObject delete(@RequestBody(required = false) JSONObject body, HttpServletRequest request) {
        if (!authorized(request, body)) {
            return resp(1, "无权限：请填写管理密钥（config.json server.GMKey）");
        }
        String cid = body == null ? null : body.getString("cid");
        if (cid == null || cid.trim().isEmpty()) {
            return resp(1, "缺少 cid");
        }
        try {
            boolean ok = LocalAnnounce.delete(cid.trim());
            JSONObject out = resp(ok ? 0 : 1, ok ? "已删除" : "不存在该公告");
            out.put("announcements", LocalAnnounce.loadItems());
            out.put("playerDataDelta", emptyDelta());
            return out;
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[announce][local] 管理页删除公告失败: {}", e.toString());
            return resp(1, "删除失败：" + e.getMessage());
        }
    }

    private static final String ADMIN_HTML = "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
            + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>本地公告管理 | LocalArknights</title>"
            + "<style>"
            + "body{margin:0;background:#f3f5f7;color:#222;font-family:-apple-system,'PingFang SC','Microsoft YaHei',sans-serif;}"
            + ".wrap{max-width:980px;margin:0 auto;padding:18px;}"
            + "h1{font-size:20px;margin:6px 0 4px;} .hint{color:#667;font-size:13px;line-height:1.7;margin-bottom:12px;}"
            + ".card{background:#fff;border-radius:10px;box-shadow:0 2px 10px rgba(0,0,0,.06);padding:16px;margin-bottom:14px;}"
            + "label{display:block;font-size:13px;color:#445;margin:10px 0 4px;} input[type=text],input[type=date],select,textarea{width:100%;box-sizing:border-box;padding:8px 10px;border:1px solid #d5dbe2;border-radius:6px;font-size:14px;background:#fff;color:#222;}"
            + "textarea{min-height:150px;font-family:Consolas,monospace;line-height:1.5;}"
            + ".row{display:flex;gap:12px;flex-wrap:wrap;} .row>div{flex:1;min-width:180px;}"
            + ".chk{display:flex;gap:18px;align-items:center;margin:10px 0;font-size:14px;} .chk label{margin:0;display:flex;gap:6px;align-items:center;font-size:14px;color:#222;}"
            + "button{border:0;border-radius:7px;padding:9px 16px;background:#2563eb;color:#fff;font-size:14px;cursor:pointer;}"
            + "button.gray{background:#64748b;} button.red{background:#dc2626;} button.small{padding:5px 10px;font-size:12px;}"
            + ".bar{display:flex;gap:10px;align-items:center;margin-top:12px;flex-wrap:wrap;}"
            + ".status{font-size:13px;color:#475569;} .ok{color:#15803d;} .err{color:#dc2626;}"
            + "table{width:100%;border-collapse:collapse;font-size:13px;} th,td{padding:8px 6px;border-bottom:1px solid #eef1f4;text-align:left;vertical-align:top;} th{color:#64748b;font-weight:600;}"
            + ".tag{display:inline-block;padding:1px 6px;border-radius:4px;background:#eef2ff;color:#3730a3;font-size:12px;margin-right:4px;}"
            + ".tag.y{background:#fef3c7;color:#92400e;}"
            + "</style></head><body><div class=\"wrap\">"
            + "<h1>本地公告管理</h1>"
            + "<div class=\"hint\">保存后写入 <code>data/announce_local/announcements.json</code>，<b>刷新游戏公告页即可看到</b>，无需重启服务。<br>"
            + "生效前提：<code>config.json</code> 的 <code>announce.localEnabled=true</code>（当前由服务器配置决定）；公告只在本服显示，不再请求鹰角官方公告。</div>"
            + "<div class=\"card\"><div class=\"row\"><div><label>标题（换行请直接回车，会显示为两行）</label><input id=\"title\" type=\"text\" placeholder=\"例如：本地服维护公告\"></div>"
            + "<div><label>显示日期</label><input id=\"displayTime\" type=\"date\"></div>"
            + "<div><label>分类</label><select id=\"category\"><option value=\"1\">1 - 活动</option><option value=\"2\">2 - 系统</option><option value=\"4\">4 - 其他</option></select></div></div>"
            + "<div class=\"row\"><div><label>分组（主界面公告栏）</label><select id=\"group\"><option value=\"SYSTEM\">SYSTEM - 系统</option><option value=\"ACTIVITY\">ACTIVITY - 活动</option></select></div>"
            + "<div><label>横幅图 URL（可选，/loongling/localark/... 或外链）</label><input id=\"bannerImageUrl\" type=\"text\" placeholder=\"/loongling/localark/announce/images/...\"></div></div>"
            + "<div class=\"chk\"><label><input id=\"sticky\" type=\"checkbox\"> 置顶</label><label><input id=\"popup\" type=\"checkbox\"> 作为公告弹窗</label>"
            + "<span class=\"status\">编辑中：<b id=\"editing\">新建公告</b></span></div>"
            + "<label>正文 HTML（支持 p / br / strong / img / a 等；图片可用 &lt;img src=\"/loongling/localark/announce/images/...\"&gt;）</label>"
            + "<textarea id=\"content\" placeholder=\"<p>公告正文……</p>\"></textarea>"
            + "<label>跳转链接（可选；正文型留空即可）</label><input id=\"jumpLink\" type=\"text\" placeholder=\"\">"
            + "<label>管理密钥（内网/本机访问可不填；公网访问需填 config.json 的 server.GMKey）</label><input id=\"key\" type=\"text\" placeholder=\"仅公网需要\" autocomplete=\"off\">"
            + "<div class=\"bar\"><button id=\"save\">保存公告</button><button id=\"reset\" class=\"gray\">清空/新建</button>"
            + "<span id=\"msg\" class=\"status\"></span></div></div>"
            + "<div class=\"card\"><div class=\"bar\" style=\"margin:0 0 10px\"><b>已有本地公告</b><span class=\"status\" id=\"meta\"></span>"
            + "<button id=\"reload\" class=\"gray small\">刷新列表</button></div><div id=\"list\">加载中…</div></div>"
            + "<script>"
            + "let items=[],editing=null,key='';"
            + "const $=id=>document.getElementById(id);"
            + "function esc(s){return String(s==null?'':s).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/\"/g,'&quot;');}"
            + "function showMsg(t,ok){const m=$('msg');m.textContent=t||'';m.className='status '+(ok?'ok':'err');}"
            + "async function api(path,body){const opt=body?{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)}:{};const r=await fetch(path,opt);return await r.json();}"
            + "function load(){api('/api/announce/local/list').then(d=>{items=d.announcements||[];$('meta').textContent='（'+items.length+' 条；'+(d.enabled?'本地模式已启用':'注意：localEnabled=false，暂未生效')+'）';render();}).catch(e=>{showMsg('加载失败：'+e,false);});}"
            + "function render(){if(!items.length){$('list').innerHTML='<div class=\"status\">还没有本地公告，填写上方表单保存第一条吧。</div>';return;}"
            + "let h='<table><tr><th>cid</th><th>标题</th><th>分类</th><th>日期</th><th>标记</th><th>操作</th></tr>';"
            + "items.forEach(it=>{h+='<tr><td>'+esc(it.cid)+'</td><td>'+esc(it.title).replace(/\\\\n/g,' / ')+'</td><td>'+esc(it.category)+'</td><td>'+esc(it.displayTime)+'</td>"
            + "<td>'+(it.sticky?'<span class=\"tag y\">置顶</span>':'')+(it.popup?'<span class=\"tag\">弹窗</span>':'')+'</td>"
            + "<td><button class=\"small gray\" onclick=\"edit(\\''+esc(it.cid)+'\\')\">编辑</button> <button class=\"small red\" onclick=\"del(\\''+esc(it.cid)+'\\')\">删除</button></td></tr>';});"
            + "$('list').innerHTML=h+'</table>';}"
            + "function edit(cid){const it=items.find(x=>x.cid===cid);if(!it)return;editing=cid;$('editing').textContent='编辑 '+cid;"
            + "$('title').value=(it.title||'').replace(/\\\\n/g,'\\n');$('displayTime').value=it.displayTime||'';$('category').value=String(it.category||1);$('group').value=it.group||'SYSTEM';"
            + "$('bannerImageUrl').value=it.bannerImageUrl||'';$('sticky').checked=!!it.sticky;$('popup').checked=!!it.popup;$('content').value=it.content||'';$('jumpLink').value=it.jumpLink||'';window.scrollTo(0,0);}"
            + "function reset(){editing=null;$('editing').textContent='新建公告';['title','content','jumpLink','bannerImageUrl'].forEach(k=>$(k).value='');$('sticky').checked=false;$('popup').checked=false;"
            + "const d=new Date();$('displayTime').value=d.getFullYear()+'-'+String(d.getMonth()+1).padStart(2,'0')+'-'+String(d.getDate()).padStart(2,'0');$('category').value='1';$('group').value='SYSTEM';showMsg('',true);}"
            + "async function save(){const body={key:$('key').value||key,title:$('title').value,displayTime:$('displayTime').value,category:parseInt($('category').value,10),group:$('group').value,"
            + "bannerImageUrl:$('bannerImageUrl').value,sticky:$('sticky').checked,popup:$('popup').checked,content:$('content').value,jumpLink:$('jumpLink').value};if(editing)body.cid=editing;"
            + "showMsg('保存中…',true);const d=await api('/api/announce/local/save',body);if(d.result===0){showMsg(d.msg||'已保存',true);if(d.announcement)editing=d.announcement.cid;$('editing').textContent='编辑 '+editing;await load();}else{showMsg(d.msg||'保存失败',false);}}"
            + "async function del(cid){if(!confirm('确定删除公告 '+cid+' ？'))return;const d=await api('/api/announce/local/delete',{key:$('key').value||key,cid:cid});if(d.result===0){showMsg('已删除',true);if(editing===cid)reset();await load();}else{showMsg(d.msg||'删除失败',false);}}"
            + "$('save').onclick=save;$('reset').onclick=reset;$('reload').onclick=load;reset();load();"
            + "</script></div></body></html>";
}
