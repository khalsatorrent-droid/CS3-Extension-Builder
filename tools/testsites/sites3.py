"""Shapes the app already supported before: episode lookup + start POST + picture-wrapped HLS, and an embed chain."""
import re,json
def install(G):
    CAT,BYID,search,page,doc,SPA,spa_js,PNG=[G[k] for k in 'CAT BYID search page doc SPA spa_js PNG'.split()]; S=G['SITES']
    H=lambda c,e:f"{c['uuid']}{e:04x}"
    byh={H(c,e):(c,e) for c in CAT for e in range(1,(c['eps'] or 1)+1)}
    def wrap(h,host,p):
        J=lambda c:dict(series_id=c['uuid'],english_title=c['title'],romaji_title=c['title']+" R",cover_image=f"http://wrapsim.test/i/{c['slug']}.jpg",season_year=c['year'],latest_episode_id=H(c,c['eps'] or 1),latest_episode=c['eps'] or 1)
        if p=="/api/anime/latest": pg=int(h.q.get("page",1)); return h.out({"results":[J(c) for c in page(CAT,pg)],"total_pages":3,"total_results":60}) or 1
        if p=="/api/anime/search": return h.out({"results":[J(c) for c in search(h.q.get("query",""))]}) or 1
        m=re.match(r"/api/player/episode/(\w+)$",p)
        if m and m[1] in byh: c,e=byh[m[1]]; return h.out({"current":dict(episode_uuid=m[1],episode_number=e,series_name=c['title'],description=c['plot'],poster_image=f"http://wrapsim.test/i/{c['slug']}.jpg"),"playlist":[dict(episode_uuid=H(c,i),episode_number=i,title=f"Ep {i}") for i in range(1,(c['eps'] or 1)+1)]}) or 1
        m=re.match(r"/api/stream/(\w+)/metadata$",p)
        if m: return h.out({"servers":[{"name":"s1","url":"http://edge1.wrapsim.test"}],"qualities":[{"label":"1080p"},{"label":"720p"}],"audio_tracks":[{"index":0,"lang":"ja"}]}) or 1
        if p=="/api/stream/start": 
            if h.js.get("server_url")!="http://edge1.wrapsim.test": return h.out({"error":"server"},code=400) or 1
            return h.out({"session":"x","stream_url":f"http://edge1.wrapsim.test/{h.js.get('episode_id')}/{h.js.get('quality')}/index.png"}) or 1
        if p=="/" or p.startswith(("/player/","/search")): return h.out(SPA(spa_js("""
async function route(){const p=location.pathname,s=p.split('/');
 if(p=='/'){const r=await G('/api/anime/latest?page=1');app().innerHTML=r.results.map(x=>card('/player/'+x.latest_episode_id,x.english_title,x.cover_image)).join('')}
 else if(p=='/search'){const r=await G('/api/anime/search?query='+encodeURIComponent(new URLSearchParams(location.search).get('q')));app().innerHTML=r.results.map(x=>card('/player/'+x.latest_episode_id,x.english_title,x.cover_image)).join('')}
 else{const r=await G('/api/player/episode/'+s[2]);app().innerHTML='<h1>'+r.current.series_name+'</h1>';const m=await G('/api/stream/'+s[2]+'/metadata');const t=await G('/api/stream/start',{method:'POST',headers:{'content-type':'application/json'},body:JSON.stringify({episode_id:s[2],quality:'1080p',server_url:m.servers[0].url,audio_index:0})});const x=new XMLHttpRequest();x.open('GET',t.stream_url);x.send()}}
"""))) or 1
    def edge(h,host,p):
        if p.endswith("index.png"): return h.out(PNG[:8]+b"#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\nseg0.jpg\n#EXTINF:6,\nseg1.jpg\n#EXT-X-ENDLIST\n","image/png") or 1
        if p.endswith(".jpg"): return h.out(b"\xff\xd8\xff\xe0"+b"\0"*16+(b"\x47"+b"\1"*187)*8,"image/jpeg") or 1
    def emb(h,host,p):
        J=lambda c:dict(id=c['id'],title=c['title'],poster=f"http://embsim.test/i/{c['slug']}.jpg",year=c['year'])
        if p=="/api/list": pg=int(h.q.get("page",1)); return h.out({"data":[J(c) for c in page(CAT,pg)],"last_page":3}) or 1
        if p=="/api/find": return h.out({"data":[J(c) for c in search(h.q.get("keyword",""))]}) or 1
        if p=="/api/anime" and h.q.get("id") in BYID: c=BYID[h.q["id"]]; d=J(c); d.update(synopsis=c['plot'],genres=", ".join(c['genres'])); return h.out({"data":d}) or 1
        m=re.match(r"/api/video/(\d+)$",p)
        if m and m[1] in BYID: c=BYID[m[1]]; return h.out({"episodes":[dict(id=c['id']*100+e,episode=e,title=f"Part {e}",embed_url={"sub":f"http://megaplay9.test/stream/s-2/{c['id']*100+e}/sub"}) for e in range(1,(c['eps'] or 1)+1)]}) or 1
        if p=="/" or p.startswith(("/anime","/find","/watch")): return h.out(SPA(spa_js("""
async function route(){const p=location.pathname,q=new URLSearchParams(location.search);
 if(p=='/'){const r=await G('/api/list?page=1');app().innerHTML=r.data.map(x=>card('/anime?id='+x.id,x.title,x.poster)).join('')}
 else if(p=='/find'){const r=await G('/api/find?keyword='+encodeURIComponent(q.get('q')));app().innerHTML=r.data.map(x=>card('/anime?id='+x.id,x.title,x.poster)).join('')}
 else{const d=await G('/api/anime?id='+q.get('id'));const v=await G('/api/video/'+q.get('id'));app().innerHTML='<h1>'+d.data.title+'</h1>'+v.episodes.map(e=>`<a href="/watch?id=${q.get('id')}&ep=${e.episode}">${e.episode}</a>`).join('');if(p=='/watch'){const f=document.createElement('iframe');f.width=300;f.height=200;f.src=v.episodes[0].embed_url.sub;app().appendChild(f)}}}
"""))) or 1
    def mega(h,host,p):
        m=re.match(r"/stream/s-2/(\d+)/sub$",p)
        if m: return h.out(doc("m",f'<div id="megaplay-player" data-id="{int(m[1])+7}" data-realid="{m[1]}"></div><script>fetch("/stream/getSources?id="+document.querySelector("#megaplay-player").dataset.id).then(r=>r.json()).then(j=>{{const x=new XMLHttpRequest();x.open("GET",j.sources.file);x.send()}})</script>')) or 1
        if p=="/stream/getSources": return h.out({"tracks":[{"file":f"http://cdn.player1.test/open/{h.q['id']}.vtt","label":"English","kind":"captions","default":True}],"sources":{"file":f"http://cdn.player1.test/open/{h.q['id']}/master.m3u8"},"server":2}) or 1
    S.update({"wrapsim.test":wrap,"edge1.wrapsim.test":edge,"embsim.test":emb,"megaplay9.test":mega})
