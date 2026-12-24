"""Simulated streaming sites. Every site has a known catalogue, so generated extensions can be scored against it."""
import json, os, re, html, sys, hashlib, base64
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlsplit, parse_qs, unquote_plus, unquote

W1=["Silent","Golden","Broken","Hidden","Crimson","Frozen","Lost","Electric","Midnight","Burning"]
W2=["River","Empire","Garden","Signal","Harbor","Mirror"]
CAT=[]
for i in range(60):
    t=f"{W1[i%10]} {W2[(i//10)]}"
    series = i%3==1
    CAT.append(dict(n=i, id=10231+i*7, uuid=hashlib.md5(t.encode()).hexdigest()[:24], title=t, slug=t.lower().replace(' ','-'), year=1995+i%28,
        type="series" if series else "movie", plot=f"{t} follows a small crew who must find the {W2[(i+3)%6].lower()} before the winter storm closes the only road home.",
        genres=[["Action","Drama"],["Comedy","Romance"],["Thriller","Mystery"]][i%3], eps=(4+i%5) if series else 0, rating=round(5+(i%45)/10,1)))
BYSLUG={c['slug']:c for c in CAT}; BYID={str(c['id']):c for c in CAT}; BYU={c['uuid']:c for c in CAT}
def search(q): q=q.lower().strip(); return [c for c in CAT if q in c['title'].lower()]
PER=20
def page(l,p,per=PER): return l[(p-1)*per:p*per]
MASTER="#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360\n360/index.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=2800000,RESOLUTION=1280x720\n720/index.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080\n1080/index.m3u8\n"
MEDIA="#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6.0,\nseg0.ts\n#EXTINF:6.0,\nseg1.ts\n#EXT-X-ENDLIST\n"
E=html.escape
def doc(title, body, head="", lang="en"): return f'<!DOCTYPE html><html lang="{lang}"><head><meta charset="utf-8"><title>{E(title)}</title>{head}</head><body>{body}</body></html>'
PLAYJS="<script>function P(u){var x=new XMLHttpRequest();x.open('GET',u);x.onload=function(){};x.send();}</script>"

class H(BaseHTTPRequestHandler):
    protocol_version="HTTP/1.1"
    def log_message(self,*a): pass
    def out(self, body, ct="text/html; charset=utf-8", code=200, extra=None):
        if isinstance(body,(dict,list)): body=json.dumps(body); ct="application/json" if ct.startswith("text/html") else ct
        b=body.encode() if isinstance(body,str) else body
        self.send_response(code); 
        if ct: self.send_header("Content-Type",ct)
        self.send_header("Content-Length",str(len(b))); 
        o=self.headers.get("Origin")
        self.send_header("Access-Control-Allow-Origin", o or "*"); self.send_header("Access-Control-Allow-Headers","*, content-type, x-api-key, authorization, x-requested-with"); self.send_header("Access-Control-Allow-Methods","GET,POST,OPTIONS")
        for k,v in (extra or {}).items(): self.send_header(k,v)
        self.end_headers()
        if self.command!="HEAD": self.wfile.write(b)
    def do_OPTIONS(self): self.out("", code=200)
    def do_HEAD(self): self.do_GET()
    def do_POST(self):
        n=int(self.headers.get("Content-Length") or 0); self.body=self.rfile.read(n).decode("utf-8","replace"); self.route()
    def do_GET(self): self.body=""; self.route()
    def route(self):
        host=(self.headers.get("Host") or "").split(":")[0]; u=urlsplit(self.path); self.q={k:v[0] for k,v in parse_qs(u.query,keep_blank_values=True).items()}
        self.form={k:v[0] for k,v in parse_qs(self.body,keep_blank_values=True).items()} if self.body and not self.body.lstrip().startswith("{") else {}
        try: self.js=json.loads(self.body) if self.body.lstrip().startswith("{") else {}
        except Exception: self.js={}
        p=unquote(u.path)
        fn=SITES.get(host) or SITES.get(host.split('.',1)[-1])
        try:
            if p.endswith((".jpg",".png",".webp")) and not p.startswith("/wrapped"): return self.out(PNG,"image/png")
            if p=="/favicon.ico": return self.out(PNG,"image/png")
            if not fn: return self.out("no such host "+host,code=404)
            r=fn(self,host,p)
            if r is None: self.out(doc("404","<h1>Not found</h1>"),code=404)
        except BrokenPipeError: pass
        except Exception as ex:
            import traceback; traceback.print_exc(); self.out(str(ex),code=500)
PNG=base64.b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==")

# ---- CDN + embed player (shared): stream needs the embed site's Referer
def cdn(h,host,p):
    ref=h.headers.get("Referer") or ""
    if "player1.test" not in ref and "wpmovies" not in ref and not p.startswith("/open"): 
        return h.out("forbidden",code=403) or 1
    if p.endswith("master.m3u8"): return h.out(MASTER,"application/vnd.apple.mpegurl") or 1
    if p.endswith(".m3u8"): return h.out(MEDIA,"application/vnd.apple.mpegurl") or 1
    if p.endswith(".ts"): return h.out(b"\x47"+b"\0"*187,"video/mp2t") or 1
    if p.endswith(".mp4"): return h.out(b"\0\0\0\x18ftypmp42"+b"\0"*200,"video/mp4") or 1
    if p.endswith(".vtt"): return h.out("WEBVTT\n\n00:01.000 --> 00:02.000\nHi\n","text/vtt") or 1
def embed(h,host,p):
    m=re.match(r"/e/([\w-]+)$",p)
    if not m: return
    k=m[1]
    return h.out(doc("player",f'<div id=v></div><script>var player={{sources:[{{file:"http://cdn.player1.test/hls/{k}/master.m3u8",label:"Auto"}}],tracks:[{{file:"http://cdn.player1.test/sub/{k}.vtt",label:"English",kind:"captions"}}]}};</script>{PLAYJS}<script>setTimeout(function(){{P(player.sources[0].file)}},200)</script>')) or 1

# ---- 1. classic WordPress-type HTML site
def wp(h,host,p):
    B="http://wpmovies.test"
    nav='<nav class="menu"><a href="/">Home</a><a href="/genre/action/">Action</a><a href="/genre/comedy/">Comedy</a><a href="/series/">TV Series</a><a href="/contact/">Contact</a></nav>'
    def card(c): 
        k="series" if c['type']=="series" else "movie"
        return f'<article class="item {k}s" id="post-{c["id"]}"><div class="poster"><a href="{B}/{k}/{c["slug"]}/"><img class="lazy" src="data:image/gif;base64,R0lGOD" data-src="{B}/wp-content/uploads/{c["slug"]}.jpg" alt="{E(c["title"])}"></a><div class="rating">{c["rating"]}</div></div><div class="data"><h3><a href="{B}/{k}/{c["slug"]}/">{E(c["title"])}</a></h3><span>{c["year"]}</span></div></article>'
    def listing(title,l,pg,base):
        nxt=f'<div class="pagination"><a href="{B}{base}page/{pg+1}/">Next</a></div>'
        return h.out(doc(title,nav+f'<form action="/"><input name="s"></form><div class="items">'+''.join(card(c) for c in page(l,pg))+'</div>'+nxt)) or 1
    m=re.match(r"^(/|/genre/(\w+)/|/series/)(?:page/(\d+)/)?$",p)
    if m:
        if p=="/" and "s" in h.q: return listing("Search",search(h.q["s"]),1,"/")
        l=CAT if m[1]=="/" else [c for c in CAT if c['type']=="series"] if m[1]=="/series/" else [c for c in CAT if (m[2] or '').title() in c['genres']]
        return listing("WP Movies",l,int(m[3] or 1),m[1])
    m=re.match(r"^/(movie|series)/([\w-]+)/$",p)
    if m and m[2] in BYSLUG:
        c=BYSLUG[m[2]]
        head=f'<meta property="og:title" content="{E(c["title"])} ({c["year"]}) - WP Movies"><meta property="og:image" content="{B}/wp-content/uploads/{c["slug"]}.jpg"><meta property="og:description" content="{E(c["plot"])}">'
        info=f'<div class="sheader"><div class="poster"><img src="{B}/wp-content/uploads/{c["slug"]}.jpg"></div><h1>{E(c["title"])}</h1><span class="date">Jan. 01, {c["year"]}</span><div class="sgeneros">'+''.join(f'<a rel="tag" href="/genre/{g.lower()}/">{g}</a>' for g in c['genres'])+f'</div></div><div class="description"><p>{E(c["plot"])}</p></div>'
        rel='<div class="related">'+''.join(card(x) for x in CAT[30:36])+'</div>'
        if c['type']=="series":
            eps=''.join(f'<div class="se-c"><div class="se-q">Season {s}</div><ul class="episodios">'+''.join(f'<li><div class="numerando">{s} - {e}</div><div class="episodiotitle"><a href="{B}/episode/{c["slug"]}-{s}x{e}/">Chapter {e}</a></div></li>' for e in range(1,c['eps']+1))+'</ul></div>' for s in (1,2))
            return h.out(doc(c['title'],nav+info+eps+rel,head)) or 1
        return h.out(doc(c['title'],nav+info+f'<div class="player"><iframe src="http://player1.test/e/{c["slug"]}" allowfullscreen></iframe></div>'+rel,head)) or 1
    m=re.match(r"^/episode/([\w-]+)-(\d+)x(\d+)/$",p)
    if m and m[1] in BYSLUG: return h.out(doc("ep",nav+f'<h1>{BYSLUG[m[1]]["title"]} {m[2]}x{m[3]}</h1><div class="player"><iframe data-src="http://player1.test/e/{m[1]}-{m[2]}x{m[3]}" src="http://player1.test/e/{m[1]}-{m[2]}x{m[3]}"></iframe></div>')) or 1

# ---- 2. DooPlay theme (admin-ajax player, nonce search)
def doo(h,host,p):
    B="http://dooplay.test"
    def card(c):
        k="tvshows" if c['type']=="series" else "movies"
        return f'<article id="post-{c["id"]}" class="item {k}"><div class="poster"><img src="{B}/img/{c["slug"]}.jpg" alt="{E(c["title"])}"><a href="{B}/{k}/{c["slug"]}/"><div class="see"></div></a></div><div class="data"><h3><a href="{B}/{k}/{c["slug"]}/">{E(c["title"])}</a></h3></div></article>'
    m=re.match(r"^/(?:(movies|tvshows)/)?(?:page/(\d+)/)?$",p)
    if m:
        if "s" in h.q: return h.out(doc("s",'<div class="search-page">'+''.join(f'<div class="result-item"><article><div class="image"><div class="thumbnail animation-2"><a href="{B}/{"tvshows" if c["type"]=="series" else "movies"}/{c["slug"]}/"><img src="{B}/img/{c["slug"]}-150x150.jpg" alt="{c["title"]}"></a></div></div><div class="details"><div class="title"><a href="{B}/{"tvshows" if c["type"]=="series" else "movies"}/{c["slug"]}/">{c["title"]}</a></div><div class="meta"><span class="year">{c["year"]}</span></div><div class="contenido"><p>{c["plot"]}</p></div></div></article></div>' for c in search(h.q["s"]))+'</div>')) or 1
        l=CAT if not m[1] else [c for c in CAT if (c['type']=="series")==(m[1]=="tvshows")]
        return h.out(doc("Doo",f'<header><ul id="main_header"><li><a href="{B}/movies/">Movies</a></li><li><a href="{B}/tvshows/">TV Shows</a></li></ul></header><div class="content"><div class="items normal">'+''.join(card(c) for c in page(l,int(m[2] or 1)))+f'</div><div class="pagination"><a href="{B}{"/"+m[1] if m[1] else ""}/page/2/">2</a></div></div><script src="/wp-content/themes/dooplay/a.js"></script>')) or 1
    m=re.match(r"^/(movies|tvshows|episodes)/([\w-]+)/$",p)
    if m:
        slug=re.sub(r"-\d+x\d+$","",m[2]); c=BYSLUG.get(slug)
        if not c: return
        pid=c['id'] if m[1]!="episodes" else 900000+c['id']*10+int(m[2][-1])
        player=f'<div id="playeroptions"><ul id="playeroptionsul"><li id="player-option-1" class="dooplay_player_option" data-type="{"tv" if m[1]=="episodes" else "movie"}" data-post="{pid}" data-nume="1"><span class="title">Server A</span></li><li id="player-option-2" class="dooplay_player_option" data-type="movie" data-post="{pid}" data-nume="trailer"><span class="title">Trailer</span></li></ul></div>'
        body=f'<div class="sheader"><div class="poster"><img src="{B}/img/{c["slug"]}.jpg"></div><div class="data"><h1>{c["title"]}</h1><div class="extra"><span class="date">{c["year"]}</span></div><div class="sgeneros">'+''.join(f'<a href="{B}/genre/{g.lower()}/" rel="tag">{g}</a>' for g in c["genres"])+f'</div></div></div><div id="info"><div class="wp-content"><p>{c["plot"]}</p></div></div>'
        if m[1]=="tvshows": body+='<div id="episodes"><div class="se-c"><div class="se-q"><span class="se-t">1</span></div><ul class="episodios">'+''.join(f'<li><div class="imagen"><img src="{B}/img/e{e}.jpg"></div><div class="numerando">1 - {e}</div><div class="episodiotitle"><a href="{B}/episodes/{c["slug"]}-1x{e}/">Episode {e}</a><span class="date">Jan. 0{e%9+1}, 2020</span></div></li>' for e in range(1,c['eps']+1))+'</ul></div></div>'
        else: body+=player+"<script>setTimeout(function(){var x=new XMLHttpRequest();x.open('POST','/wp-admin/admin-ajax.php');x.setRequestHeader('X-Requested-With','XMLHttpRequest');x.setRequestHeader('Content-Type','application/x-www-form-urlencoded; charset=UTF-8');x.onload=function(){var r=JSON.parse(x.responseText);var f=document.createElement('iframe');f.src=r.embed_url;document.body.appendChild(f)};x.send('action=doo_player_ajax&post="+str(pid)+"&nume=1&type=movie')},100)</script>"
        return h.out(doc(c['title'],body,f'<meta property="og:title" content="{c["title"]}"><meta property="og:image" content="{B}/img/{c["slug"]}.jpg">')) or 1
    if p=="/wp-admin/admin-ajax.php" and h.form.get("action")=="doo_player_ajax":
        pid=int(h.form["post"]); c=BYID.get(str(pid)) or BYID.get(str((pid-900000)//10))
        if not c: return
        return h.out(json.dumps({"embed_url":f"http://player1.test/e/{c['slug']}"+("" if pid<900000 else f"-1x{pid%10}"),"type":"iframe"}),"application/json") or 1

SPA=lambda js:doc("App",'<div id="app"></div>',"<script>"+js+"</script>")
# common SPA router: pages /, /search?q=, /title/<id>, /watch/<id>[/<ep>]
def spa_js(cfg): return """
const G=(u,o)=>fetch(u,o).then(r=>r.json()); const app=()=>document.getElementById('app');
const card=(href,t,img)=>`<a class="card" href="${href}"><img src="${img}"><div class="name">${t}</div></a>`;
"""+cfg+"\nwindow.addEventListener('DOMContentLoaded',()=>route());"

# ---- 3. same-site REST API, GET stream
def spa3(h,host,p):
    J=lambda c:dict(id=c['id'],title=c['title'],slug=c['slug'],poster=f"/img/{c['slug']}.jpg",release_year=c['year'],type=c['type'],rating=c['rating'])
    if p=="/api/movies": 
        pg=int(h.q.get("page",1)); return h.out({"success":True,"data":{"items":[J(c) for c in page(CAT,pg)],"pagination":{"page":pg,"total_pages":3,"total":60}}}) or 1
    if p=="/api/search": return h.out({"success":True,"data":{"items":[J(c) for c in search(h.q.get("q",""))]}}) or 1
    m=re.match(r"/api/movies/(\d+)$",p)
    if m and m[1] in BYID:
        c=BYID[m[1]]; d=J(c); d.update(description=c['plot'],genres=c['genres'],backdrop=f"/img/{c['slug']}-bg.jpg",episodes=[dict(id=c['id']*100+e,episode_number=e,title=f"Part {e}",still=f"/img/e{e}.jpg") for e in range(1,c['eps']+1)])
        return h.out({"success":True,"data":d}) or 1
    m=re.match(r"/api/stream/(\d+)$",p)
    if m: return h.out({"success":True,"data":{"url":f"http://cdn.player1.test/open/{m[1]}/master.m3u8","subtitles":[{"lang":"English","url":f"http://cdn.player1.test/open/{m[1]}.vtt"}]}}) or 1
    if p=="/" or p.startswith(("/title/","/watch/","/search")): return h.out(SPA(spa_js("""
async function route(){const p=location.pathname;
 if(p=='/'){const r=await G('/api/movies?page=1');app().innerHTML=r.data.items.map(x=>card('/title/'+x.id,x.title,x.poster)).join('');await G('/api/movies?page=2');}
 else if(p=='/search'){const r=await G('/api/search?q='+encodeURIComponent(new URLSearchParams(location.search).get('q')));app().innerHTML=r.data.items.map(x=>card('/title/'+x.id,x.title,x.poster)).join('')}
 else if(p.startsWith('/title/')){const r=await G('/api/movies/'+p.split('/')[2]);const d=r.data;app().innerHTML='<h1>'+d.title+'</h1><p>'+d.description+'</p>'+(d.episodes.length?d.episodes.map(e=>`<a class=ep href="/watch/${e.id}">${e.episode_number}</a>`).join(''):`<a class=ep href="/watch/${d.id}">Play</a>`)}
 else if(p.startsWith('/watch/')){const r=await G('/api/stream/'+p.split('/')[2]);const x=new XMLHttpRequest();x.open('GET',r.data.url);x.send();app().innerHTML='<video></video>'}}
"""))) or 1

# ---- 4. API on a different domain, uuid ids, x-api-key, POST search
def front4(h,host,p):
    if p=="/" or p.startswith(("/show/","/play/","/find")): return h.out(SPA(spa_js("""
const A='http://api.crossback.test/v1',H={headers:{'x-api-key':'pub_9f8e7d6c5b'}};
async function route(){const p=location.pathname;
 if(p=='/'){const r=await G(A+'/catalog/latest?limit=20&offset=0',H);app().innerHTML=r.results.map(x=>card('/show/'+x._id,x.name,x.coverImage)).join('');await G(A+'/catalog/latest?limit=20&offset=20',H);}
 else if(p=='/find'){const r=await G(A+'/search',{method:'POST',headers:{'Content-Type':'application/json','x-api-key':'pub_9f8e7d6c5b'},body:JSON.stringify({term:new URLSearchParams(location.search).get('term'),limit:30})});app().innerHTML=r.results.map(x=>card('/show/'+x._id,x.name,x.coverImage)).join('')}
 else if(p.startsWith('/show/')){const d=await G(A+'/title/'+p.split('/')[2],H);app().innerHTML='<h1>'+d.name+'</h1>'+d.seasons.map(s=>s.episodes.map(e=>`<a class=ep href="/play/${e._id}">${e.number}</a>`).join('')).join('')+(d.seasons.length?'':`<a class=ep href="/play/${d._id}">Play</a>`)}
 else if(p.startsWith('/play/')){const r=await G(A+'/playback/'+p.split('/')[2],H);const x=new XMLHttpRequest();x.open('GET',r.sources[0].file);x.send();app().innerHTML='<video></video>'}}
"""))) or 1
def api4(h,host,p):
    if h.headers.get("x-api-key")!="pub_9f8e7d6c5b": return h.out({"error":"key"},code=401) or 1
    J=lambda c:dict(_id=c['uuid'],name=c['title'],coverImage=f"http://crossapi.test/img/{c['slug']}.jpg",year=c['year'],kind=c['type'])
    if p=="/v1/catalog/latest": o=int(h.q.get("offset",0)); return h.out({"results":[J(c) for c in CAT[o:o+20]],"total":60}) or 1
    if p=="/v1/search": return h.out({"results":[J(c) for c in search(h.js.get("term",""))]}) or 1
    m=re.match(r"/v1/title/(\w+)$",p)
    if m and m[1] in BYU:
        c=BYU[m[1]]; d=J(c); d.update(synopsis=c['plot'],genres=[{"id":i,"name":g} for i,g in enumerate(c['genres'])],seasons=[dict(season_number=s,episodes=[dict(_id=f"{c['uuid'][:20]}{s}{e:02d}",number=e,name=f"Chapter {e}") for e in range(1,c['eps']+1)]) for s in (1,2)] if c['eps'] else [])
        return h.out(d) or 1
    m=re.match(r"/v1/playback/(\w+)$",p)
    if m: return h.out({"sources":[{"file":f"http://cdn.player1.test/open/{m[1]}/master.m3u8","label":"1080p"}],"captions":[{"label":"English","file":f"http://cdn.player1.test/open/{m[1]}.vtt"}]}) or 1

# ---- 5. TMDB catalogue + embed servers
def tmdb(h,host,p):
    if h.q.get("api_key")!="abcd1234": return h.out({"status_message":"Invalid API key"},code=401) or 1
    def J(c,mt=True):
        tv=c['type']=="series"; d=dict(id=c['id'],overview=c['plot'],poster_path=f"/{c['slug']}.jpg",backdrop_path=f"/{c['slug']}-b.jpg",vote_average=c['rating'],genre_ids=[18])
        if tv: d.update(name=c['title'],original_name=c['title'],first_air_date=f"{c['year']}-02-03")
        else: d.update(title=c['title'],original_title=c['title'],release_date=f"{c['year']}-02-03")
        if mt: d['media_type']="tv" if tv else "movie"
        return d
    mv=[c for c in CAT if c['type']=="movie"]; tv=[c for c in CAT if c['type']=="series"]; pg=int(h.q.get("page",1))
    R=lambda l,mt=False:h.out({"page":pg,"results":[J(c,mt) for c in page(l,pg)],"total_pages":(len(l)+19)//20,"total_results":len(l)}) or 1
    if p=="/3/trending/all/week": return R(CAT,True)
    if p in("/3/movie/popular","/3/discover/movie"): return R(mv)
    if p in("/3/tv/popular","/3/discover/tv"): return R(tv)
    if p=="/3/search/multi": return R(search(h.q.get("query","")),True)
    m=re.match(r"/3/(movie|tv)/(\d+)$",p)
    if m and m[2] in BYID:
        c=BYID[m[2]]; d=J(c,False); d.update(genres=[{"id":1,"name":g} for g in c['genres']],imdb_id=f"tt{c['id']:07d}",runtime=101)
        if c['type']=="series": d.update(number_of_seasons=2,seasons=[{"season_number":s,"episode_count":c['eps'],"name":f"Season {s}"} for s in (1,2)])
        return h.out(d) or 1
    m=re.match(r"/3/tv/(\d+)/season/(\d+)$",p)
    if m and m[1] in BYID:
        c=BYID[m[1]]; return h.out({"season_number":int(m[2]),"episodes":[dict(id=c['id']*1000+e,name=f"Chapter {e}",episode_number=e,season_number=int(m[2]),overview="x",still_path=f"/e{e}.jpg",air_date="2020-01-01") for e in range(1,c['eps']+1)]}) or 1
def site5(h,host,p):
    if p=="/" or p.startswith(("/movie/","/tv/","/watch/","/search")): return h.out(SPA(spa_js("""
const A='http://tmdbapi.test/3',K='api_key=abcd1234&language=en-US',I='http://image.tmdb.org/t/p/w500';
const C=x=>{const t=x.media_type||(x.name?'tv':'movie');return card('/'+t+'/'+x.id,x.title||x.name,I+x.poster_path)};
async function route(){const p=location.pathname,s=p.split('/');
 if(p=='/'){const r=await G(A+'/trending/all/week?'+K);app().innerHTML=r.results.map(C).join('');for(const k of ['movie','tv']){const q=await G(A+'/'+k+'/popular?'+K+'&page=1');app().innerHTML+=q.results.map(C).join('')}}
 else if(p=='/search'){const r=await G(A+'/search/multi?'+K+'&query='+encodeURIComponent(new URLSearchParams(location.search).get('q'))+'&page=1');app().innerHTML=r.results.map(C).join('')}
 else if(s[1]=='movie'){const d=await G(A+'/movie/'+s[2]+'?'+K+'&append_to_response=credits');app().innerHTML='<h1>'+d.title+'</h1><a class=ep href="/watch/movie/'+s[2]+'">Play</a>'}
 else if(s[1]=='tv'){const d=await G(A+'/tv/'+s[2]+'?'+K);const e=await G(A+'/tv/'+s[2]+'/season/1?'+K);app().innerHTML='<h1>'+d.name+'</h1>'+e.episodes.map(x=>`<a class=ep href="/watch/tv/${s[2]}/1/${x.episode_number}">${x.name}</a>`).join('')}
 else if(s[1]=='watch'){const f=document.createElement('iframe');f.src='http://vidplayer9.test/embed/'+s.slice(2).join('/');app().appendChild(f)}}
"""))) or 1
def vid9(h,host,p):
    m=re.match(r"/embed/(movie|tv)/(\d+)(?:/(\d+)/(\d+))?$",p)
    if m: return h.out(doc("p",f'<script>const cfg={{"file":"http://cdn.player1.test/open/{"-".join(x for x in m.groups() if x)}/master.m3u8"}};{""}</script>{PLAYJS}<script>P(cfg.file)</script>')) or 1

# ---- 6. tube site: relative links, path paging, quality mp4s
def tube(h,host,p):
    def card(c): return f'<div class="thumb thumb_rel item  "><a href="/videos/{c["id"]}/{c["slug"]}/" title="{E(c["title"])}"><div class="img-holder"><img class="lazy-load" src="/static/blank.png" data-original="//img.tubesim.test/{c["id"]}.jpg" alt="{E(c["title"])}"><div class="time">1{c["n"]%10}:20</div></div><div class="title">{E(c["title"])}</div></a></div>'
    nav='<header><nav class="nav"><a href="/latest-updates/">Latest</a><a href="/top-rated/">Top Rated</a><a href="/most-popular/">Most Viewed</a><a href="/login/">Login</a></nav></header>'
    m=re.match(r"^/(latest-updates|top-rated|most-popular)/(?:(\d+)/)?$",p)
    if p=="/" or m:
        l=CAT if p=="/" or m[1]=="latest-updates" else CAT[::-1]; pg=int((m and m[2]) or 1); b="latest-updates" if p=="/" else m[1]
        return h.out(doc("Tube",nav+'<div class="thumbs">'+''.join(card(c) for c in page(l,pg))+f'</div><ul class="pagination"><li><a href="/{b}/{pg+1}/">{pg+1}</a></li></ul>')) or 1
    m=re.match(r"^/search/([^/]+)/$",p)
    if m: return h.out(doc("s",nav+'<div class="thumbs">'+''.join(card(c) for c in search(m[1].replace('-',' ')))+'</div>')) or 1
    m=re.match(r"^/videos/(\d+)/[\w-]+/$",p)
    if m and m[1] in BYID:
        c=BYID[m[1]]; return h.out(doc(c['title'],nav+f'<h1>{c["title"]}</h1><video id="player" controls><source src="http://cdn.player1.test/open/{c["id"]}_360p.mp4" type="video/mp4" title="360p"><source src="http://cdn.player1.test/open/{c["id"]}_720p.mp4" type="video/mp4" title="720p"></video><div class="info"><div class="desc">{c["plot"]}</div></div><div class="thumbs">'+''.join(card(x) for x in CAT[:6])+'</div>'+PLAYJS+f"<script>P('http://cdn.player1.test/open/{c['id']}_720p.mp4')</script>",f'<meta property="og:title" content="{c["title"]}"><meta property="og:image" content="http://img.tubesim.test/{c["id"]}.jpg"><meta property="og:description" content="{c["plot"]}">')) or 1

# ---- 7. anime site: ajax fragments (html inside json)
def zoro(h,host,p):
    def card(c): return f'<div class="flw-item"><div class="film-poster"><img class="film-poster-img lazyload" data-src="/img/{c["slug"]}.jpg" alt="{c["title"]}"><a class="film-poster-ahref" href="/watch/{c["slug"]}-{c["id"]}"></a></div><div class="film-detail"><h3 class="film-name"><a href="/{c["slug"]}-{c["id"]}" title="{c["title"]}">{c["title"]}</a></h3></div></div>'
    nav='<div id="header_menu"><a href="/most-popular">Most Popular</a><a href="/movie">Movies</a></div>'
    if p in("/","/most-popular","/movie"): pg=int(h.q.get("page",1)); return h.out(doc("AnimeSim",nav+'<div class="film_list-wrap">'+''.join(card(c) for c in page(CAT,pg))+f'</div><ul class="pagination"><li><a href="{p if p!="/" else "/most-popular"}?page=2">2</a></li></ul>')) or 1
    if p=="/search": return h.out(doc("s",nav+'<div class="film_list-wrap">'+''.join(card(c) for c in search(h.q.get("keyword","")))+'</div>')) or 1
    m=re.match(r"^/(watch/)?[\w-]+-(\d+)$",p)
    if m and m[2] in BYID:
        c=BYID[m[2]]; js="<script>"+f"""
fetch('/ajax/v2/episode/list/{c["id"]}',{{headers:{{'X-Requested-With':'XMLHttpRequest'}}}}).then(r=>r.json()).then(r=>{{document.getElementById('episodes-content').innerHTML=r.html;const e=document.querySelector('.ep-item').dataset.id;return fetch('/ajax/v2/episode/servers?episodeId='+e,{{headers:{{'X-Requested-With':'XMLHttpRequest'}}}})}}).then(r=>r.json()).then(r=>{{document.getElementById('servers-content').innerHTML=r.html;const s=document.querySelector('.server-item').dataset.id;return fetch('/ajax/v2/episode/sources?id='+s,{{headers:{{'X-Requested-With':'XMLHttpRequest'}}}})}}).then(r=>r.json()).then(r=>{{const f=document.createElement('iframe');f.src=r.link;document.body.appendChild(f)}})"""+"</script>" if m[1] else ""
        return h.out(doc(c['title'],nav+f'<div id="ani_detail"><div class="film-poster"><img class="film-poster-img" src="/img/{c["slug"]}.jpg"></div><h2 class="film-name dynamic-name">{c["title"]}</h2><div class="film-description m-hide"><div class="text">{c["plot"]}</div></div><div class="item item-list"><span class="item-head">Genres:</span>'+''.join(f'<a href="/genre/{g.lower()}">{g}</a>' for g in c['genres'])+f'</div><a class="btn btn-play" href="/watch/{c["slug"]}-{c["id"]}">Watch now</a></div><div id="episodes-content"></div><div id="servers-content"></div>'+js,f'<meta property="og:title" content="{c["title"]}">')) or 1
    m=re.match(r"^/ajax/v2/episode/list/(\d+)$",p)
    if m: c=BYID[m[1]]; n=c['eps'] or 1; return h.out({"status":True,"html":'<div class="ss-list">'+''.join(f'<a title="Ch {e}" class="ssl-item ep-item" data-number="{e}" data-id="{c["id"]*100+e}" href="/watch/{c["slug"]}-{c["id"]}?ep={c["id"]*100+e}"><div class="ep-name">Ch {e}</div></a>' for e in range(1,n+1))+'</div>',"totalItems":n}) or 1
    if p=="/ajax/v2/episode/servers": e=h.q["episodeId"]; return h.out({"status":True,"html":f'<div class="servers-sub"><div class="item server-item" data-type="sub" data-id="{e}1" data-server-id="4"><a>HD-1</a></div></div>'}) or 1
    if p=="/ajax/v2/episode/sources": return h.out({"type":"iframe","link":f"http://player1.test/e/{h.q['id']}","server":4,"sources":[],"tracks":[]}) or 1

# ---- 8. short-drama API: POST everything, stream urls inside the episode list
def drama(h,host,p):
    J=lambda c:dict(bookId=str(c['id']),bookName=c['title'],coverUrl=f"http://dramashort.test/img/{c['slug']}.webp",introduction=c['plot'],chapterCount=c['eps'] or 6,tags=c['genres'])
    if p=="/h5-api/book/list": pg=int(h.js.get("pageNo",1)); return h.out({"code":0,"msg":"ok","data":{"records":[J(c) for c in page(CAT,pg)],"total":60,"pages":3,"current":pg}}) or 1
    if p=="/h5-api/book/search": return h.out({"code":0,"data":{"records":[J(c) for c in search(h.js.get("keyword",""))]}}) or 1
    if p=="/h5-api/book/detail": 
        c=BYID.get(str(h.js.get("bookId"))); 
        if not c: return h.out({"code":404}) or 1
        d=J(c); d['chapterList']=[dict(chapterId=str(c['id']*1000+e),chapterIndex=e,chapterName=f"EP {e}",videoUrl=f"http://cdn.player1.test/open/{c['id']}_{e}.mp4") for e in range(1,(c['eps'] or 6)+1)]
        return h.out({"code":0,"data":d}) or 1
    if p=="/" or p.startswith(("/drama/","/search")): return h.out(SPA(spa_js("""
const PO=(u,b)=>G(u,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(b)});
async function route(){const p=location.pathname;
 if(p=='/'){const r=await PO('/h5-api/book/list',{pageNo:1,pageSize:20,typeId:0});app().innerHTML=r.data.records.map(x=>card('/drama/'+x.bookId,x.bookName,x.coverUrl)).join('');await PO('/h5-api/book/list',{pageNo:2,pageSize:20,typeId:0})}
 else if(p=='/search'){const r=await PO('/h5-api/book/search',{keyword:new URLSearchParams(location.search).get('q'),pageNo:1,pageSize:20});app().innerHTML=r.data.records.map(x=>card('/drama/'+x.bookId,x.bookName,x.coverUrl)).join('')}
 else{const r=await PO('/h5-api/book/detail',{bookId:p.split('/')[2]});app().innerHTML='<h1>'+r.data.bookName+'</h1><video src="'+r.data.chapterList[0].videoUrl+'"></video>'}}
"""))) or 1

# ---- 9. Next.js style: data in __NEXT_DATA__, slug links, server buttons
def nxt(h,host,p):
    def card(c): return f'<a class="relative group block" href="/{"series" if c["type"]=="series" else "movie"}/{c["slug"]}"><img alt="{c["title"]}" loading="lazy" srcset="/_next/image?url=%2Fp%2F{c["slug"]}.jpg&amp;w=384&amp;q=75 1x, /_next/image?url=%2Fp%2F{c["slug"]}.jpg&amp;w=640&amp;q=75 2x" src="/_next/image?url=%2Fp%2F{c["slug"]}.jpg&amp;w=640&amp;q=75"><p class="mt-2 text-sm">{c["title"]}</p></a>'
    nd=lambda o:f'<script id="__NEXT_DATA__" type="application/json">{json.dumps({"props":{"pageProps":o},"page":"/","buildId":"abc"})}</script><script src="/_next/static/chunks/main.js"></script>'
    if p.startswith("/_next/static"): return h.out("//js","application/javascript") or 1
    if p.startswith("/_next/image"): return h.out(PNG,"image/png") or 1
    m=re.match(r"^/(movies|series)?$",p)
    if m: 
        pg=int(h.q.get("page",1)); l=CAT if not m[1] else [c for c in CAT if (c['type']=="series")==(m[1]=="series")]
        return h.out(doc("Next",'<nav><a href="/movies">Movies</a><a href="/series">Series</a></nav><div class="grid grid-cols-2">'+''.join(card(c) for c in page(l,pg))+f'</div><a href="/movies?page=2">2</a>'+nd({"n":1}))) or 1
    if p=="/search": return h.out(doc("s",'<div class="grid grid-cols-2">'+''.join(card(c) for c in search(h.q.get("query","")))+'</div>'+nd({}))) or 1
    m=re.match(r"^/(movie|series)/([\w-]+)$",p)
    if m and m[2] in BYSLUG:
        c=BYSLUG[m[2]]; ep=h.q.get("ep"); k=c['slug']+(f"-1x{ep}" if ep else "")
        eps='<div class="flex flex-wrap">'+''.join(f'<a class="rounded-md px-3" href="/series/{c["slug"]}?ep={e}">Episode {e}</a>' for e in range(1,c['eps']+1))+'</div>' if c['eps'] else ''
        btn='' if c['eps'] and not ep else f'<div class="servers"><button class="server-btn" data-link="http://player1.test/e/{k}">Server 1</button><button class="server-btn" data-link="http://player1.test/e/{k}">Server 2</button></div><script>setTimeout(function(){{var f=document.createElement("iframe");f.src=document.querySelector(".server-btn").dataset.link;document.body.appendChild(f)}},100)</script>'
        return h.out(doc(c['title'],f'<h1 class="text-3xl">{c["title"]}</h1><p class="overview text-gray">{c["plot"]}</p>'+''.join(f'<a href="/genre/{g.lower()}">{g}</a>' for g in c['genres'])+eps+btn+nd({"movie":{"title":c['title']}}),f'<meta property="og:title" content="{c["title"]}"/><meta property="og:image" content="/p/{c["slug"]}.jpg"/>')) or 1

SITES={"wpmovies.test":wp,"player1.test":embed,"cdn.player1.test":cdn,"dooplay.test":doo,"spaapi.test":spa3,"crossapi.test":front4,"api.crossback.test":api4,"tmdbapi.test":tmdb,"image.tmdb.org":lambda h,a,p:h.out(PNG,"image/png") or 1,"flixtmdb.test":site5,"vidplayer9.test":vid9,"tubesim.test":tube,"img.tubesim.test":lambda h,a,p:h.out(PNG,"image/png") or 1,"animesim.test":zoro,"dramashort.test":drama,"nextsim.test":nxt}
import sites2, sites3, sites4, sites5, sites6; sites2.install(globals()); sites3.install(globals()); sites4.install(globals()); sites5.install(globals()); sites6.install(globals())
if __name__=="__main__":
    port=int(sys.argv[1]) if len(sys.argv)>1 else 80
    if os.environ.get("TEST_CERT"):  # the same sites over https, with a certificate nobody trusts
        import ssl,threading
        try:
            t=ThreadingHTTPServer(("0.0.0.0",443),H); t.daemon_threads=True
            x=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER); x.load_cert_chain(os.environ["TEST_CERT"]); t.socket=x.wrap_socket(t.socket,server_side=True)
            threading.Thread(target=t.serve_forever,daemon=True).start()
        except OSError as e: print("no https:",e)
    s=ThreadingHTTPServer(("0.0.0.0",port),H); s.daemon_threads=True; print("sites on",port); s.serve_forever()
