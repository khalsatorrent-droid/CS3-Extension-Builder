"""Third batch: CSRF + session cookies, "load more" requests, grouped search answers, player addresses built by a script,
streams without a file ending, a separate watch page, Nuxt's flat data, and API objects with nested titles and pictures."""
import re,json,html,base64,hashlib,time
def install(G):
    CAT,BYID,BYSLUG,search,page,doc,E,PLAYJS,PNG,S,SPA=[G[k] for k in 'CAT BYID BYSLUG search page doc E PLAYJS PNG SITES SPA'.split()]
    info=lambda c:f'<h1>{c["title"]}</h1><img class="cover" src="/img/{c["slug"]}.jpg"><div class="synopsis">{c["plot"]}</div><div class="genres">'+''.join(f'<a href="/genre/{g.lower()}">{g}</a>' for g in c['genres'])+f'</div><span class="year">{c["year"]}</span>'
    nav='<nav><a href="/">Home</a><a href="/movies">Movies</a><a href="/tv-shows">TV Shows</a></nav>'
    def lists(h,p,card,more=lambda n:f'<ul class="pagination"><li><a href="?page={n+1}">{n+1}</a></li></ul>',extra=""):
        m=re.match(r"/(movies|tv-shows)?$",p)
        if not m: return None
        l=[c for c in CAT if not m[1] or bool(c['eps'])==(m[1]=="tv-shows")]; n=int(h.q.get("page",1))
        return h.out(doc("List",nav+'<div class="grid">'+''.join(map(card,page(l,n)))+'</div>'+more(n)+extra)) or 1
    # ---- Laravel: the search and the player are POSTs that need the page's token and its session cookie
    SES={}
    def lara(h,host,p):
        ck=re.search(r"lara_session=(\w+)",h.headers.get("Cookie") or ""); sid=ck[1] if ck and ck[1] in SES else None
        def out(body,**k):
            nonlocal sid
            if not sid: sid=hashlib.md5(str(time.time()).encode()).hexdigest(); SES[sid]=hashlib.sha1(sid.encode()).hexdigest()
            return h.out(body.replace("%TOKEN%",SES[sid]),extra={"Set-Cookie":f"lara_session={sid}; Path=/; HttpOnly"}) or 1
        meta='<meta name="csrf-token" content="%TOKEN%">'
        card=lambda c:f'<div class="film"><a href="/title/{c["slug"]}"><img src="/img/{c["slug"]}.jpg"></a><h3 class="film-title"><a href="/title/{c["slug"]}">{c["title"]}</a></h3></div>'
        if h.command=="POST":
            if not sid or (h.headers.get("X-CSRF-TOKEN") or h.form.get("_token"))!=SES[sid]: return h.out({"message":"CSRF token mismatch."},code=419) or 1
            if p=="/ajax/search": return h.out({"html":''.join(map(card,search(h.form.get("keyword",""))))}) or 1
            if p=="/ajax/player":
                k=h.form.get("episode_id") or ""; return h.out({"status":True,"player":f"http://player1.test/e/{k}"}) or 1
        m=re.match(r"/(movies|tv-shows)?$",p)
        if m:
            l=[c for c in CAT if not m[1] or bool(c['eps'])==(m[1]=="tv-shows")]; n=int(h.q.get("page",1))
            return out(doc("Lara",nav+'<div class="grid">'+''.join(map(card,page(l,n)))+f'</div><ul class="pagination"><li><a href="?page={n+1}">{n+1}</a></li></ul>',meta))
        if p=="/find": return out(doc("Search",nav+'<div id="r"></div><script>var q=new URLSearchParams(location.search).get("kw"),x=new XMLHttpRequest();x.open("POST","/ajax/search");x.setRequestHeader("X-CSRF-TOKEN",document.querySelector("meta[name=csrf-token]").content);x.setRequestHeader("X-Requested-With","XMLHttpRequest");x.setRequestHeader("Content-Type","application/x-www-form-urlencoded; charset=UTF-8");x.onload=function(){document.getElementById("r").innerHTML=JSON.parse(x.responseText).html};x.send("keyword="+encodeURIComponent(q))</script>',meta))
        m=re.match(r"/title/([\w-]+)$",p)
        if m and m[1] in BYSLUG: c=BYSLUG[m[1]]; return out(doc(c['title'],nav+info(c)+''.join(f'<a class="ep-item" href="/watch/{c["slug"]}/episode-{e}">Episode {e}</a>' for e in range(1,c['eps']+1))+('' if c['eps'] else pl(c['slug'])),meta))
        m=re.match(r"/watch/([\w-]+)/episode-(\d+)$",p)
        if m and m[1] in BYSLUG: return out(doc("watch",nav+f'<h1>{BYSLUG[m[1]]["title"]}</h1>'+pl(f"{m[1]}-1x{m[2]}"),meta))
    pl=lambda k:f'<div id="player" data-episode-id="{k}"></div><script>setTimeout(function(){{var d=document.getElementById("player"),x=new XMLHttpRequest();x.open("POST","/ajax/player");x.setRequestHeader("X-Requested-With","XMLHttpRequest");x.setRequestHeader("X-CSRF-TOKEN",document.querySelector("meta[name=csrf-token]").content);x.setRequestHeader("Content-Type","application/x-www-form-urlencoded; charset=UTF-8");x.onload=function(){{var f=document.createElement("iframe");f.src=JSON.parse(x.responseText).player;d.appendChild(f)}};x.send("episode_id="+d.dataset.episodeId)}},200)</script>'
    # ---- lists that go on with a request for more, answered with a piece of HTML
    def more(h,host,p):
        card=lambda c:f'<div class="tile"><a class="tile-link" href="/{"series" if c["eps"] else "film"}/{c["id"]}/{c["slug"]}"><img data-src="/img/{c["slug"]}.jpg" src="/loading.gif"><span class="tile-name">{c["title"]}</span></a></div>'
        if p=="/ajax/more" and h.command=="POST":
            l=[c for c in CAT if h.form.get("type") in(None,"","all") or bool(c['eps'])==(h.form["type"]=="series")]; return h.out(''.join(map(card,page(l,int(h.form.get("page",1)))))) or 1
        m=re.match(r"/(film|series)?$",p)
        if m and 'search' not in h.q:
            t=m[1] or "all"; l=[c for c in CAT if t=="all" or bool(c['eps'])==(t=="series")]
            return h.out(doc("More",'<div class="topmenu"><a href="/film">Films</a><a href="/series">Series</a></div><div id="tiles">'+''.join(map(card,l[:20]))+f'</div><button id="more" onclick="load()">Show more</button><script>var pg=1;function load(){{pg++;var x=new XMLHttpRequest();x.open("POST","/ajax/more");x.setRequestHeader("Content-Type","application/x-www-form-urlencoded");x.onload=function(){{document.getElementById("tiles").insertAdjacentHTML("beforeend",x.responseText)}};x.send("page="+pg+"&type={t}")}};setTimeout(load,300)</script>')) or 1
        if m: return h.out(doc("Search",'<div id="tiles">'+''.join(map(card,search(h.q["search"])))+'</div>')) or 1
        m=re.match(r"/(film|series)/(\d+)/[\w-]+(?:/s(\d+)e(\d+))?$",p)
        if m and m[2] in BYID:
            c=BYID[m[2]]
            if m[4] or not c['eps']: return h.out(doc(c['title'],info(c)+f'<video controls><source src="/v/{c["id"]}{("-"+m[4]) if m[4] else ""}.mp4" type="video/mp4"></video>'+PLAYJS+f'<script>P("/v/{c["id"]}{("-"+m[4]) if m[4] else ""}.mp4")</script>')) or 1
            return h.out(doc(c['title'],info(c)+'<table class="eps">'+''.join(f'<tr><td>{e}</td><td><a href="/series/{c["id"]}/{c["slug"]}/s1e{e}">The Part {e}</a></td></tr>' for e in range(1,c['eps']+1))+'</table>')) or 1
        if p.startswith("/v/"): return h.out(b"\0\0\0\x18ftypmp42"+b"\0"*200,"video/mp4") or 1
    # ---- API whose answers are grouped by type
    def grouped(h,host,p):
        J=lambda c:dict(tmdbId=c['id'],title=c['title'],posterUrl=f"http://grouped.test/img/{c['slug']}.jpg",year=c['year'])
        if p=="/api/home": return h.out({"ok":True,"movies":[J(c) for c in CAT if not c['eps']][:20],"shows":[dict(J(c),seasonsCount=1) for c in CAT if c['eps']][:20]}) or 1
        if p=="/api/browse": n=int(h.q.get("page",1)); l=[c for c in CAT if bool(c['eps'])==(h.q.get("kind")=="show")]; return h.out({"ok":True,"items":[J(c) for c in page(l,n)],"pages":2}) or 1
        if p=="/api/search": r=search(h.q.get("q","")); return h.out({"ok":True,"movies":[J(c) for c in r if not c['eps']],"shows":[J(c) for c in r if c['eps']]}) or 1
        m=re.match(r"/api/(movie|show)/(\d+)$",p)
        if m and m[2] in BYID:
            c=BYID[m[2]]; d=J(c); d.update(overview=c['plot'],genres=c['genres'])
            if c['eps']: d['seasons']=[{"seasonNumber":1,"episodes":[dict(episodeId=c['id']*100+e,episodeNumber=e,title=f"Ep {e}") for e in range(1,c['eps']+1)]}]
            return h.out({"ok":True,"result":d}) or 1
        m=re.match(r"/api/sources/(movie|episode)/(\d+)$",p)
        if m: return h.out({"ok":True,"sources":[{"quality":"1080p","url":f"http://cdn.player1.test/open/{m[2]}/master.m3u8"}],"subtitles":[{"lang":"English","url":f"http://cdn.player1.test/open/{m[2]}.vtt"}]}) or 1
        if not p.startswith("/api"): return h.out(SPA("""
const G=u=>fetch(u).then(r=>r.json()),app=()=>document.getElementById('app'),C=(l,k)=>l.map(x=>`<a href="/${k}/${x.tmdbId}"><img src="${x.posterUrl}"><b>${x.title}</b></a>`).join('');
(async()=>{const s=location.pathname.split('/'),q=new URLSearchParams(location.search);
if(s[1]=='')  {const r=await G('/api/home');app().innerHTML=C(r.movies,'movie')+C(r.shows,'show')}
else if(s[1]=='browse'){const r=await G('/api/browse?kind='+q.get('kind')+'&page='+(q.get('page')||1));app().innerHTML=C(r.items,q.get('kind'))}
else if(s[1]=='search'){const r=await G('/api/search?q='+encodeURIComponent(q.get('q')));app().innerHTML=C(r.movies,'movie')+C(r.shows,'show')}
else if(s[1]=='movie'||s[1]=='show'){const r=(await G('/api/'+s[1]+'/'+s[2])).result;app().innerHTML='<h1>'+r.title+'</h1><p>'+r.overview+'</p>'+((r.seasons||[])[0]?.episodes||[]).map(e=>`<a href="/play/episode/${e.episodeId}">${e.title}</a>`).join('')}
else if(s[1]=='play'){const r=await G('/api/sources/'+s[2]+'/'+s[3]);const x=new XMLHttpRequest();x.open('GET',r.sources[0].url);x.send()}})()
""")) or 1
    # ---- server buttons with codes only; a script turns them into addresses
    code=lambda k:"k"+hashlib.md5(k.encode()).hexdigest()[:11]; CODE={}
    for c in CAT:
        for e in range(0,(c['eps'] or 0)+1): k=c['slug']+(f"-1x{e}" if e else ""); CODE[code(k)]=k
    def built(h,host,p):
        card=lambda c:f'<article class="bx"><a href="/{c["slug"]}/" title="{c["title"]}"><div class="lim"><img src="/img/{c["slug"]}.jpg"></div><div class="tt">{c["title"]}</div></a></article>'
        if 's' in h.q: return h.out(doc("s",nav+'<div class="listupd">'+''.join(map(card,search(h.q['s'])))+'</div>')) or 1
        r=lists(h,p,card)
        if r: return r
        srv=lambda k:f'<div id="pembed"></div><ul class="servers"><li class="srv" data-type="vid" data-code="{code(k)}">HD-1</li><li class="srv" data-type="alt" data-code="{code(k)}">HD-2</li></ul><script>function go(el){{var u=el.dataset.type=="vid"?"http://vidfast9.test/embed-"+el.dataset.code+".html":"http://altplay9.test/v/"+el.dataset.code;document.getElementById("pembed").innerHTML="<iframe src=\'"+u+"\' width=300></iframe>"}};setTimeout(function(){{go(document.querySelectorAll(".srv")[0])}},100);setTimeout(function(){{go(document.querySelectorAll(".srv")[1])}},500)</script>'
        m=re.match(r"/([\w-]+?)(?:-episode-(\d+))?/$",p)
        if m and m[1] in BYSLUG:
            c=BYSLUG[m[1]]
            if m[2]: return h.out(doc("ep",nav+f'<h1>{c["title"]} Episode {m[2]}</h1>'+srv(f"{c['slug']}-1x{m[2]}"))) or 1
            return h.out(doc(c['title'],nav+info(c)+('<div class="eplister"><ul>'+''.join(f'<li><a href="/{c["slug"]}-episode-{e}/"><div class="epl-num">{e}</div><div class="epl-title">{c["title"]} Episode {e}</div></a></li>' for e in range(c['eps'],0,-1))+'</ul></div>' if c['eps'] else srv(c['slug'])))) or 1
    def vf(h,host,p):
        m=re.search(r"(k[0-9a-f]{11})",p)
        if m and m[1] in CODE: k=CODE[m[1]]; return h.out(doc("v",f'<script>jwplayer("v").setup({{sources:[{{file:"http://cdn.player1.test/open/{host[:3]}-{k}/master.m3u8"}}]}})</script>{PLAYJS}<script>P("http://cdn.player1.test/open/{host[:3]}-{k}/master.m3u8")</script>','<script>function jwplayer(){return {setup:function(){}}}</script>')) or 1
    # ---- the stream address has no file ending, and the title page has no player but a "Watch" button
    def twostep(h,host,p):
        card=lambda c:f'<div class="movie-item"><a href="/info/{c["slug"]}"><img src="/img/{c["slug"]}.jpg" alt="{c["title"]}"></a><div class="movie-item__title">{c["title"]}</div></div>'
        if p=="/search": return h.out(doc("s",nav+''.join(map(card,search(h.q.get("query","")))))) or 1
        r=lists(h,p,card)
        if r: return r
        m=re.match(r"/info/([\w-]+)$",p)
        if m and m[1] in BYSLUG:
            c=BYSLUG[m[1]]; b=''.join(f'<a class="btn-ep" href="/watch/{c["slug"]}/{e}">{e}</a>' for e in range(1,c['eps']+1)) if c['eps'] else f'<a class="btn-watch" href="/watch/{c["slug"]}">Watch</a>'
            return h.out(doc(c['title'],nav+info(c)+f'<div class="actions">{b}</div>')) or 1
        m=re.match(r"/watch/([\w-]+?)(?:/(\d+))?$",p)
        if m and m[1] in BYSLUG:
            k=m[1]+(f"-{m[2]}" if m[2] else ""); return h.out(doc("watch",nav+f'<h1>{BYSLUG[m[1]]["title"]}</h1><div id="p"></div><script>window.playerConfig={{"title":"x","autoplay":true,"file":"\\/stream\\/{k}?sig=abc","image":"\\/img\\/x.jpg"}};</script><script>var x=new XMLHttpRequest();x.open("GET",playerConfig.file);x.send()</script>')) or 1
        if p.startswith("/stream/") and h.q.get("sig")=="abc": return h.out(G['MASTER'].replace("360/","/hls/360/").replace("1080/","/hls/1080/"),"application/octet-stream") or 1
        if p.startswith("/hls/"): return h.out(G['MEDIA'],"application/octet-stream") or 1
    # ---- Nuxt 3
    def flat(v):
        out=[]
        def add(x):
            i=len(out); out.append(None)
            if isinstance(x,dict): out[i]={k:add(y) for k,y in x.items()}
            elif isinstance(x,list): out[i]=[add(y) for y in x]
            else: out[i]=x
            return i
        out.append(["ShallowReactive",1]); add(v); return out
    NX="""(function(){var a=JSON.parse(document.getElementById('__NUXT_DATA__').textContent);function R(i){var e=a[i];if(Array.isArray(e))return typeof e[0]=='string'?R(e[1]):e.map(R);if(e&&typeof e=='object'){var o={};for(var k in e)o[k]=R(e[k]);return o}return e}
var d=Object.values(R(0).data)[0],r=document.getElementById('__nuxt');
if(d.items)r.innerHTML='<div class="list">'+d.items.map(function(x){return '<a class="nx-card" href="/m/'+x.id+'"><img src="'+x.cover.url+'"><p class="nx-title">'+x.title.en+'</p></a>'}).join('')+'</div>';
else if(d.playUrl){r.innerHTML='<h1>play</h1>';var x=new XMLHttpRequest();x.open('GET',d.playUrl);x.send()}
else r.innerHTML='<h1>'+d.title.en+'</h1><p>'+d.synopsis+'</p>'+(d.episodeList||[]).map(function(e){return '<a href="/p/'+e.vid+'">'+e.no+'</a>'}).join('')+'<a href="/p/'+d.id+'">Play</a>'})()"""
    def nuxt(h,host,p):
        J=lambda c:dict(id=c['id'],title={"en":c['title'],"original":c['title']+" (O)"},cover={"url":f"http://nuxt.test/img/{c['slug']}.jpg","w":300},year=c['year'])
        def view(key,d): return h.out(doc("Nuxt",f'<div id="__nuxt"></div><script type="application/json" id="__NUXT_DATA__" data-ssr="true">{json.dumps(flat({"data":{key:d},"state":{},"once":[],"_errors":{},"serverRendered":True,"path":p}))}</script><script src="/_nuxt/entry.js"></script>')) or 1
        if p=="/_nuxt/entry.js": return h.out(NX,"application/javascript") or 1
        if p=="/": return view("home",{"items":[J(c) for c in page(CAT,1)]})
        if p=="/all": n=int(h.q.get("page",1)); return view("all-%d"%n,{"items":[J(c) for c in page(CAT,n)],"page":n,"totalPages":3})
        if p=="/search": return view("s",{"items":[J(c) for c in search(h.q.get("q",""))]})
        m=re.match(r"/m/(\d+)$",p)
        if m and m[1] in BYID: c=BYID[m[1]]; d=J(c); d.update(synopsis=c['plot'],genres=c['genres'],episodeList=[dict(vid=c['id']*100+e,no=e,name=f"Part {e}") for e in range(1,c['eps']+1)]); return view("m"+m[1],d)
        m=re.match(r"/p/(\d+)$",p)
        if m: return view("p"+m[1],{"playUrl":f"http://cdn.player1.test/open/{m[1]}/master.m3u8","subtitle":[]})
    S.update({"lara.test":lara,"more.test":more,"grouped.test":grouped,"built.test":built,"vidfast9.test":vf,"altplay9.test":vf,"twostep.test":twostep,"nuxt.test":nuxt})
FLOWS={
 'lara':['http://lara.test/','http://lara.test/movies','http://lara.test/find?kw=golden','http://lara.test/title/golden-river','http://lara.test/watch/golden-river/episode-1','http://lara.test/title/silent-river'],
 'more':['http://more.test/','http://more.test/series','http://more.test/?search=golden','http://more.test/series/10238/golden-river','http://more.test/series/10238/golden-river/s1e1','http://more.test/film/10231/silent-river'],
 'grouped':['http://grouped.test/','http://grouped.test/browse?kind=movie&page=1','http://grouped.test/search?q=golden','http://grouped.test/show/10238','http://grouped.test/play/episode/1023801','http://grouped.test/movie/10231','http://grouped.test/play/movie/10231'],
 'built':['http://built.test/','http://built.test/tv-shows?page=1','http://built.test/?s=golden','http://built.test/golden-river/','http://built.test/golden-river-episode-1/','http://built.test/silent-river/'],
 'twostep':['http://twostep.test/','http://twostep.test/movies','http://twostep.test/search?query=golden','http://twostep.test/info/golden-river','http://twostep.test/watch/golden-river/1','http://twostep.test/info/silent-river','http://twostep.test/watch/silent-river'],
 'nuxt':['http://nuxt.test/','http://nuxt.test/all?page=2','http://nuxt.test/search?q=golden','http://nuxt.test/m/10238','http://nuxt.test/p/1023801','http://nuxt.test/m/10231','http://nuxt.test/p/10231'],
}
