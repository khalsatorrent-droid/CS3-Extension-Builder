"""Pages for testing the app itself: popups, tabs, downloads, playable video, broken answers."""
import os
MEDIA=os.environ.get("TEST_MEDIA","media")
TYPES={".m3u8":"application/vnd.apple.mpegurl",".ts":"video/mp2t",".mp4":"video/mp4",".mpd":"application/dash+xml",".m4s":"video/iso.segment",".vtt":"text/vtt"}
def install(G):
    doc,S=G['doc'],G['SITES']
    def media(h,host,p):
        name=p.strip("/").replace("..","")
        if name.startswith("403/"): return h.out("no",code=403) or 1
        disguised=name.startswith("plain/")
        f=os.path.join(MEDIA,name.replace("plain/",""))
        if disguised and not os.path.exists(f): f+=".m3u8"
        if not os.path.isfile(f): return
        data=open(f,"rb").read(); ct="application/octet-stream" if disguised else TYPES.get(os.path.splitext(f)[1],"application/octet-stream")
        r=h.headers.get("Range")
        if r and r.startswith("bytes="):
            a,b=(r[6:].split("-")+[""])[:2]; a=int(a or 0); b=min(int(b) if b else len(data)-1,len(data)-1)
            return h.out(data[a:b+1],ct,206,{"Content-Range":f"bytes {a}-{b}/{len(data)}","Accept-Ranges":"bytes"}) or 1
        return h.out(data,ct,200,{"Accept-Ranges":"bytes"}) or 1
    def lab(h,host,p):
        if p=="/": return h.out(doc("Lab",'<h1>Lab page</h1><p><a id="link" href="/second" style="font-size:40px">Second page link</a></p><p><button id="pop" style="font-size:40px" onclick="window.open(\'/popup\')">Popup</button></p><p><a style="font-size:40px" href="/file.zip" download>Download</a></p><p><input type="file" id="file" style="font-size:40px"></p>')) or 1
        if p=="/second": return h.out(doc("Second",'<h1>Second page</h1><p>needle needle needle</p>'+''.join(f'<p>line {i}</p>' for i in range(200)))) or 1
        if p=="/popup": return h.out(doc("Popup",'<h1>Popup page</h1><script>setTimeout(function(){},10)</script>')) or 1
        if p=="/selfclose": return h.out(doc("Bye",'<h1>Closing</h1><script>setTimeout(function(){window.close()},500)</script>')) or 1
        if p=="/popstorm": return h.out(doc("Storm",'<button id="b" style="font-size:60px" onclick="for(var i=0;i<12;i++)window.open(\'/popup?\'+i)">Storm</button><script>for(var i=0;i<12;i++)window.open("/popup?a"+i)</script>')) or 1
        if p=="/file.zip": return h.out(b"PK\3\4"+b"\0"*2000,"application/zip",200,{"Content-Disposition":'attachment; filename="test file.zip"'}) or 1
        if p=="/play": return h.out(doc("Play",'<h1>Player page</h1><video id="v" controls playsinline autoplay muted width="320" src="http://media.test/video.mp4"></video><button id="fs" style="font-size:60px" onclick="var v=document.getElementById(\'v\');(v.requestFullscreen||v.webkitRequestFullscreen).call(v)">Fullscreen</button><script>fetch("http://media.test/hls/master.m3u8").then(r=>r.text())</script>')) or 1
        if p=="/crashy": return h.out(doc("Crashy",'<h1>big</h1>')) or 1
        if p=="/dialogs": return h.out(doc("Dialogs",'<script>setTimeout(function(){alert("hello from page")},300)</script><h1>Dialogs</h1>')) or 1
        if p=="/busy": return h.out(doc("Busy",'<h1>Busy</h1><script>var n=0;setInterval(function(){for(var i=0;i<6;i++){fetch("/api/item?n="+(n++)+"&q=x").then(r=>r.json())}},50)</script>')) or 1
        if p=="/api/item": return h.out({"items":[{"id":i,"title":"Item %d"%i,"text":"lorem ipsum "*40} for i in range(20)]}) or 1
        if p=="/huge": return h.out({"items":[{"id":i,"title":"Item %d"%i,"text":"lorem ipsum "*100} for i in range(12000)]}) or 1
        if p=="/hugepage": return h.out(doc("Huge",'<h1>Huge</h1><script>fetch("/huge").then(r=>r.text()).then(t=>{document.title="got "+t.length})</script>')) or 1
        if p=="/redirect": return h.out("",code=302,extra={"Location":"/second"}) or 1
        if p=="/odd": return h.out(doc("Odd",'<style>a{display:block;font-size:34px;padding:12px}</style>'+''.join(f'<a id="{i}" href="{u}">{i}</a>' for i,u in [("market","market://details?id=x"),("tg","tg://resolve?domain=x"),("mail","mailto:a@b.test"),("intent","intent://x/y#Intent;scheme=foo;package=com.nobody;S.browser_fallback_url=http%3A%2F%2Flab.test%2Fsecond;end"),("data","data:text/html,<title>D</title>data"),("hash","#here"),("js","javascript:void(0)")])+'<a id="blob" href="#">blob</a><script>document.getElementById("blob").onclick=function(){location.href=URL.createObjectURL(new Blob(["x"],{type:"application/octet-stream"}))}</script>')) or 1
        if p=="/loop": return h.out("",code=302,extra={"Location":"/loop"}) or 1
        if p=="/auth":
            if h.headers.get("Authorization"): return h.out(doc("In","<h1>Logged in</h1>")) or 1
            return h.out("login",code=401,extra={"WWW-Authenticate":'Basic realm="lab"'}) or 1
    S.update({"media.test":media,"lab.test":lab})
