"""More site types: download blogs, Turkish series, pages built from embedded JSON, guest tokens, Algolia search, live TV, Halim theme, old PHP sites."""
import re,json,html,base64,hashlib,time
from urllib.parse import quote,parse_qs
def pack(js):
    """The classic eval(function(p,a,c,k,e,d)...) packer."""
    words=[]; 
    def enc(n):
        d="0123456789abcdefghijklmnopqrstuvwxyz"; s=""
        while True:
            s=d[n%36]+s; n//=36
            if n==0: return s
    def rep(m):
        w=m[0]
        if w not in words: words.append(w)
        return enc(words.index(w))
    p=re.sub(r"\b\w+\b",rep,js)
    return "eval(function(p,a,c,k,e,d){e=function(c){return c.toString(36)};if(!''.replace(/^/,String)){while(c--){d[c.toString(a)]=k[c]||c.toString(a)}k=[function(e){return d[e]}];e=function(){return'\\\\w+'};c=1};while(c--){if(k[c]){p=p.replace(new RegExp('\\\\b'+e(c)+'\\\\b','g'),k[c])}}return p}('"+p.replace("\\","\\\\").replace("'","\\'")+"',36,"+str(len(words))+",'"+"|".join(words)+"'.split('|'),0,{}))"
def install(G):
    CAT,BYID,BYSLUG,search,page,doc,E,PLAYJS,PNG,S=[G[k] for k in 'CAT BYID BYSLUG search page doc E PLAYJS PNG SITES'.split()]
    META=lambda c:f'<meta property="og:title" content="{E(c["title"])}"><meta property="og:image" content="/img/{c["slug"]}.jpg"><meta property="og:description" content="{E(c["plot"])}">'
    # ---- download blog (posts with quality buttons, a link page, then the file)
    def full(c): return f'Download {c["title"]} ({c["year"]}) '+(f'Season 1 Hindi WEB Series 480p | 720p | 1080p' if c['eps'] else 'Hindi Dubbed 480p [400MB] | 720p [1GB] | 1080p')
    pslug=lambda c:f'download-{c["slug"]}-{c["year"]}-hindi'
    byp={pslug(c):c for c in CAT}
    def bolly(h,host,p):
        nav='<header><nav class="main-nav"><ul><li><a href="/">Home</a></li><li><a href="/category/bollywood/">Bollywood</a></li><li><a href="/category/web-series/">Web Series</a></li><li><a href="/how-to-download/">How to download</a></li></ul></nav></header>'
        art=lambda c:f'<article class="post-cards entry"><div class="post-thumb"><a href="/{pslug(c)}/"><img class="attachment-post" src="/wp-content/uploads/{c["slug"]}.jpg" alt="{E(full(c))}"></a></div><h2 class="entry-title"><a href="/{pslug(c)}/">{E(full(c))}</a></h2><time>May 4, 2024</time></article>'
        m=re.match(r"/(?:category/([\w-]+)/)?(?:page/(\d+)/)?$",p)
        if m:
            q=h.q.get("s"); l=search(q) if q is not None else [c for c in CAT if not m[1] or (c['type']=="series")==(m[1]=="web-series")]; n=int(m[2] or 1)
            return h.out(doc("Bolly",nav+'<main>'+''.join(map(art,page(l,n)))+f'</main><div class="nav-links"><a class="page-numbers" href="/page/2/">2</a><a class="next page-numbers" href="/page/{n+1}/">Next</a></div>')) or 1
        c=byp.get(p.strip("/"))
        if c:
            btn=''.join(f'<h4 style="text-align:center"><strong>{c["title"]} {"Season 1 " if c["eps"] else ""}{q}</strong></h4><p style="text-align:center"><a class="maxbutton" href="http://links.bollyfile.test/archives/{c["id"]}{q}" target="_blank"><span>Download Links</span></a></p>' for q in("480p","720p","1080p"))
            return h.out(doc(full(c),nav+f'<main><h1 class="entry-title">{E(full(c))}</h1><div class="entry-content"><p><img src="/wp-content/uploads/{c["slug"]}.jpg"></p><p><strong>Name:</strong> {c["title"]}<br><strong>Release Year:</strong> {c["year"]}<br><strong>Genres:</strong> {", ".join(c["genres"])}</p><h3>Storyline</h3><p>{c["plot"]}</p>{btn}</div></main>',f'<meta property="og:title" content="{E(full(c))} - BollyBlog"><meta property="og:image" content="http://bolly.test/wp-content/uploads/{c["slug"]}.jpg">')) or 1
    def blinks(h,host,p):
        m=re.match(r"/archives/(\d{5})(\d+p)$",p)
        if m and m[1] in BYID:
            c=BYID[m[1]]; n=c['eps'] or 1
            return h.out(doc("Links",'<div class="entry-content">'+''.join((f'<h4>Episode {e}</h4>' if c['eps'] else '')+f'<p><a class="btn" href="http://dl.bollyfile.test/f/{c["id"]}/{e}/{m[2]}.mkv"><button>G-Direct [Instant]</button></a> <a href="https://t.me/bolly">Telegram</a></p>' for e in range(1,n+1))+'</div>')) or 1
    def bdl(h,host,p): return h.out(b"\x1aE\xdf\xa3"+b"\0"*200,"video/x-matroska") or 1
    # ---- Turkish series site: background pictures, seasons in blocks, base64 player, packed script
    T=["1. Sezon","2. Sezon"]
    def turk(h,host,p):
        nav='<div class="ustmenu"><a href="/">Anasayfa</a><a href="/diziler">Diziler</a><a href="/filmler">Filmler</a><form action="/arama"><input name="q"></form></div>'
        card=lambda c:f'<li class="icerik"><a href="/{"dizi" if c["eps"] else "film"}/{c["slug"]}"><span class="afis" style="background-image: url(\'/img/{c["slug"]}.jpg\');"></span><span class="ad">{c["title"]}</span><span class="yil">{c["year"]}</span></a></li>'
        m=re.match(r"/(diziler|filmler|arama)?(?:/sayfa/(\d+))?$",p)
        if m:
            l=search(h.q.get("q","")) if m[1]=="arama" else [c for c in CAT if not m[1] or bool(c['eps'])==(m[1]=="diziler")]; n=int(m[2] or 1); b="/"+(m[1] or "diziler")
            return h.out(doc("Dizi izle",nav+f'<ul class="liste">{"".join(map(card,page(l,n)))}</ul><div class="sayfalama"><a href="{b}/sayfa/2">2</a><a href="{b}/sayfa/3">3</a></div>',lang="tr")) or 1
        m=re.match(r"/(dizi|film)/([\w-]+)$",p)
        if m and m[2] in BYSLUG:
            c=BYSLUG[m[2]]; info=f'<h1>{c["title"]} izle</h1><img class="kapak" src="/img/{c["slug"]}.jpg"><p class="ozet">{c["plot"]}</p><div class="turler">'+''.join(f'<a href="/tur/{g.lower()}">{g}</a>' for g in c['genres'])+f'</div><span>Yapım: {c["year"]}</span>'
            if m[1]=="film": return h.out(doc(c['title']+" izle",nav+info+self_player(c,1),META(c),"tr")) or 1
            eps=lambda a,b:''.join(f'<a class="bolum" href="/izle/{c["id"]*100+e}"><b>{e-a+1}. Bölüm</b></a>' for e in range(a,b))
            return h.out(doc(c['title']+" izle",nav+info+f'<div class="sezon" id="sezon-1"><h3>1. Sezon</h3>{eps(1,4)}</div><div class="sezon" id="sezon-2"><h3>2. Sezon</h3>{eps(4,c["eps"]+1)}</div>',META(c),"tr")) or 1
        m=re.match(r"/izle/(\d+)$",p)
        if m and str(int(m[1])//100) in BYID: c=BYID[str(int(m[1])//100)]; return h.out(doc("Bölüm izle",nav+f'<h1>{c["title"]} {int(m[1])%100}. Bölüm izle</h1>'+self_player(c,int(m[1])%100),META(c),"tr")) or 1
    def self_player(c,e):
        b=base64.b64encode(f"http://oynat.turkvid.test/v/{c['id']}{e}".encode()).decode()
        return f'<div id="oynatici" data-hash="{b}"></div><script>setTimeout(function(){{var o=document.getElementById("oynatici"),f=document.createElement("iframe");f.src=atob(o.dataset.hash);f.width=300;f.height=200;o.appendChild(f)}},150)</script>'
    def turkvid(h,host,p):
        m=re.match(r"/v/(\d+)$",p)
        if m: return h.out(doc("v",'<div id="vplayer"></div>'+PLAYJS+'<script>'+pack(f'var opts={{sources:[{{file:"http://cdn.player1.test/open/{m[1]}/master.m3u8",type:"hls"}}],tracks:[{{file:"http://cdn.player1.test/open/{m[1]}.vtt",label:"Türkçe",kind:"captions"}}]}};P(opts.sources[0].file);')+'</script>')) or 1
    # ---- pages drawn in the browser from JSON inside the page (Next.js without server HTML)
    J=lambda c:dict(id=c['id'],title=c['title'],slug=c['slug'],poster_path=f"/img/{c['slug']}.jpg",release_date=f"{c['year']}-03-02",media_type="tv" if c['eps'] else "movie")
    def nd(route,props,body="<div id=__next></div>"): return doc("CsrFlix",body+f'<script id="__NEXT_DATA__" type="application/json">{json.dumps({"props":{"pageProps":props,"__N_SSP":True},"page":route,"query":{},"buildId":"k3Jx9QpL"})}</script><script src="/_next/static/app.js"></script>')
    CSR="""(function(){var d=JSON.parse(document.getElementById('__NEXT_DATA__').textContent),p=d.props.pageProps,r=document.getElementById('__next');
function card(x){return '<a class="mcard" href="/title/'+x.slug+'"><img src="'+x.poster_path+'"><h3>'+x.title+'</h3></a>'}
if(p.trending)r.innerHTML='<h2>Trending</h2><div class="grid">'+p.trending.map(card).join('')+'</div>';
else if(p.results)r.innerHTML='<div class="grid">'+p.results.map(card).join('')+'</div>';
else if(p.stream){r.innerHTML='<h1>'+p.title+'</h1><video></video>';var x=new XMLHttpRequest();x.open('GET',p.stream.playlist);x.send()}
else if(p.show)r.innerHTML='<h1>'+p.show.title+'</h1><p>'+p.show.overview+'</p>'+(p.show.episodes||[]).map(function(e){return '<a class="ep" href="/watch/'+p.show.slug+'?e='+e.number+'">'+e.name+'</a>'}).join('')+(p.show.episodes?'':'<a href="/watch/'+p.show.slug+'">Play</a>');})()"""
    def csr(h,host,p):
        if p=="/_next/static/app.js": return h.out(CSR,"application/javascript") or 1
        if p=="/": return h.out(nd("/",{"trending":[J(c) for c in page(CAT,1)]})) or 1
        if p=="/browse": n=int(h.q.get("page",1)); return h.out(nd("/browse",{"results":[J(c) for c in page(CAT,n)],"page":n,"totalPages":3})) or 1
        if p=="/search": return h.out(nd("/search",{"results":[J(c) for c in search(h.q.get("q",""))],"query":h.q.get("q","")})) or 1
        m=re.match(r"/title/([\w-]+)$",p)
        if m and m[1] in BYSLUG:
            c=BYSLUG[m[1]]; d=J(c); d.update(overview=c['plot'],genres=[{"id":i,"name":g} for i,g in enumerate(c['genres'])],vote_average=c['rating'])
            if c['eps']: d['episodes']=[dict(id=c['id']*100+e,number=e,season=1,name=f"Chapter {e}") for e in range(1,c['eps']+1)]
            return h.out(nd("/title/[slug]",{"show":d})) or 1
        m=re.match(r"/watch/([\w-]+)$",p)
        if m and m[1] in BYSLUG: c=BYSLUG[m[1]]; e=h.q.get("e","1"); return h.out(nd("/watch/[slug]",{"title":c['title'],"stream":{"playlist":f"http://cdn.player1.test/open/{c['id']}-{e}/master.m3u8","captions":[{"lang":"English","src":f"http://cdn.player1.test/open/{c['id']}-{e}.vtt"}]}})) or 1
    # ---- Inertia (Laravel + Vue): JSON in an attribute
    INERTIA="""(function(){var r=document.getElementById('app'),d=JSON.parse(r.getAttribute('data-page')),p=d.props;
function card(x){return '<div class="slider-tile"><a href="/en/titles/'+x.id+'-'+x.slug+'"><img src="http://cdn.inertia.test/images/'+x.images[0].filename+'" alt="'+x.name+'"></a></div>'}
if(p.sliders)r.innerHTML=p.sliders.map(function(s){return '<h2>'+s.label+'</h2><div>'+s.titles.map(card).join('')+'</div>'}).join('');
else if(p.titles)r.innerHTML=(p.titles.data||p.titles).map(card).join('');
else if(p.embedUrl){r.innerHTML='<iframe src="'+p.embedUrl+'" width=300 height=200></iframe>'}
else if(p.title)r.innerHTML='<h1>'+p.title.name+'</h1><p>'+p.title.plot+'</p>'+((p.loadedSeason||{}).episodes||[]).map(function(e){return '<a href="/en/watch/'+p.title.id+'?e='+e.id+'">'+e.number+'. '+e.name+'</a>'}).join('')+'<a href="/en/watch/'+p.title.id+'">Play</a>';})()"""
    def inertia(h,host,p):
        T=lambda c:dict(id=c['id'],slug=c['slug'],name=c['title'],type="tv" if c['eps'] else "movie",score=str(c['rating']),last_air_date=f"{c['year']}-01-01",images=[dict(imageable_id=c['id'],type="poster",filename=c['slug']+".jpg")])
        def view(comp,props):
            d={"component":comp,"props":dict(props,errors={},cdn_url="http://cdn.inertia.test"),"url":h.path,"version":"8a1f"}
            if h.headers.get("X-Inertia"): return h.out(d,extra={"X-Inertia":"true","Vary":"X-Inertia"}) or 1
            return h.out(doc("Inertia",f'<div id="app" data-page="{html.escape(json.dumps(d))}"></div><script src="/build/app.js"></script>')) or 1
        if p=="/build/app.js": return h.out(INERTIA,"application/javascript") or 1
        if p in("/","/en"): return view("Home",{"sliders":[{"name":"trending","label":"Trending now","titles":[T(c) for c in CAT[:20]]},{"name":"latest","label":"Recently added","titles":[T(c) for c in CAT[20:40]]}]})
        if p=="/en/archive": o=int(h.q.get("page",1)); return view("Archive",{"titles":{"data":[T(c) for c in page(CAT,o)],"current_page":o,"last_page":3}})
        if p=="/en/search": return view("Search",{"titles":[T(c) for c in search(h.q.get("q",""))]})
        m=re.match(r"/en/titles/(\d+)-",p)
        if m and m[1] in BYID:
            c=BYID[m[1]]; d=T(c); d.update(plot=c['plot'],genres=[{"id":i,"name":g} for i,g in enumerate(c['genres'])],release_date=f"{c['year']}-01-01",seasons_count=1 if c['eps'] else 0)
            return view("Titles/Title",{"title":d,"loadedSeason":{"id":c['id']+5,"number":1,"episodes":[dict(id=c['id']*100+e,number=e,name=f"Part {e}",plot="",duration=44) for e in range(1,c['eps']+1)]} if c['eps'] else None})
        m=re.match(r"/en/watch/(\d+)$",p)
        if m and m[1] in BYID: return view("Watch",{"embedUrl":f"http://inertia.test/en/iframe/{m[1]}"+(f"?episode_id={h.q['e']}" if h.q.get('e') else "")})
        m=re.match(r"/en/iframe/(\d+)$",p)
        if m: k=m[1]+("-"+h.q["episode_id"] if h.q.get("episode_id") else ""); return h.out(doc("i",f'<iframe src="http://vix.inertia.test/embed/{k}" width=280 height=180></iframe>')) or 1
    def vix(h,host,p):
        m=re.match(r"/embed/([\w-]+)$",p)
        if m: return h.out(doc("vix",f'<script>window.video={{id:"1",name:"x"}};window.masterPlaylist={{params:{{token:"t{m[1]}",expires:"99"}},url:"http://cdn.player1.test/open/{m[1]}/master.m3u8"}};window.canPlayFHD=true;</script>{PLAYJS}<script>P(masterPlaylist.url+"?token="+masterPlaylist.params.token+"&expires="+masterPlaylist.params.expires+"&h=1")</script>')) or 1
    # ---- app API with a guest token that dies after 40 seconds
    TOK={}
    def token(h,host,p):
        J=lambda c:dict(contentId=c['uuid'],name=c['title'],thumbnail=f"http://token.test/img/{c['slug']}.jpg",releaseYear=c['year'],contentType="SERIES" if c['eps'] else "MOVIE")
        if p=="/api/v2/auth/guest" and h.command=="POST":
            t="ey"+hashlib.sha1(str(time.time()).encode()).hexdigest()+".g"; TOK[t]=time.time(); return h.out({"status":"ok","data":{"accessToken":t,"expiresIn":40}}) or 1
        if p.startswith("/api/"):
            t=(h.headers.get("Authorization") or "").replace("Bearer ","")
            if time.time()-TOK.get(t,0)>40: return h.out({"status":"error","message":"token expired"},code=401) or 1
            if p=="/api/v2/catalog": o=int(h.q.get("offset",0)); return h.out({"status":"ok","data":{"items":[J(c) for c in CAT[o:o+20]],"total":60}}) or 1
            if p=="/api/v2/search": return h.out({"status":"ok","data":{"items":[J(c) for c in search(h.q.get("text",""))]}}) or 1
            m=re.match(r"/api/v2/content/(\w+)$",p)
            if m and m[1] in G['BYU']:
                c=G['BYU'][m[1]]; d=J(c); d.update(synopsis=c['plot'],genre=c['genres'],episodes=[dict(episodeId=c['uuid'][:20]+f"{e:04d}",episodeNo=e,title=f"Ep {e}") for e in range(1,c['eps']+1)]); return h.out({"status":"ok","data":d}) or 1
            m=re.match(r"/api/v2/playback/(\w+)$",p)
            if m: return h.out({"status":"ok","data":{"hlsUrl":f"http://cdn.player1.test/open/{m[1]}/master.m3u8","subs":[{"language":"English","uri":f"http://cdn.player1.test/open/{m[1]}.vtt"}]}}) or 1
            return
        return h.out(G['SPA'](TOKJS)) or 1
    TOKJS="""
let T=null;const app=()=>document.getElementById('app');
async function A(u){if(!T){const r=await fetch('/api/v2/auth/guest',{method:'POST',headers:{'content-type':'application/json'},body:JSON.stringify({device:'web'})}).then(r=>r.json());T=r.data.accessToken}return fetch('/api/v2/'+u,{headers:{Authorization:'Bearer '+T}}).then(r=>r.json())}
const C=l=>l.map(x=>`<a href="/details/${x.contentId}"><img src="${x.thumbnail}"><h4>${x.name}</h4></a>`).join('');
(async()=>{const p=location.pathname.split('/');
if(p[1]=='')app().innerHTML=C((await A('catalog?offset=0&limit=20')).data.items);
else if(p[1]=='search')app().innerHTML=C((await A('search?text='+encodeURIComponent(new URLSearchParams(location.search).get('q')))).data.items);
else if(p[1]=='details'){const d=(await A('content/'+p[2])).data;app().innerHTML='<h1>'+d.name+'</h1><p>'+d.synopsis+'</p>'+d.episodes.map(e=>`<a href="/play/${e.episodeId}">${e.title}</a>`).join('')}
else if(p[1]=='play'){const d=(await A('playback/'+p[2])).data;const x=new XMLHttpRequest();x.open('GET',d.hlsUrl);x.send()}})()
"""
    # ---- HTML site whose search box asks Algolia
    def algo(h,host,p):
        nav='<nav class="top"><a href="/">Home</a><a href="/movies">Movies</a><a href="/series">TV Series</a></nav>'
        card=lambda c:f'<div class="poster-card"><a href="/{"series" if c["eps"] else "movies"}/{c["slug"]}" class="poster-link"><img loading="lazy" srcset="/img/{c["slug"]}-300.jpg 300w, /img/{c["slug"]}-600.jpg 600w" alt=""><div class="poster-name">{c["title"]}</div></a></div>'
        m=re.match(r"/(movies|series)?$",p)
        if m:
            l=[c for c in CAT if not m[1] or bool(c['eps'])==(m[1]=="series")]; n=int(h.q.get("page",1))
            return h.out(doc("Algo",nav+''.join(map(card,page(l,n)))+f'<a rel="next" href="?page={n+1}">Next</a>')) or 1
        if p=="/find": return h.out(doc("Search",nav+'<input id=q><div id="hits"></div><script>const q=new URLSearchParams(location.search).get("q");fetch("http://k8abc-dsn.algolia.test/1/indexes/*/queries?x-algolia-application-id=K8ABC&x-algolia-api-key=5d1f0a77",{method:"POST",body:JSON.stringify({requests:[{indexName:"titles",params:"query="+encodeURIComponent(q)+"&hitsPerPage=24&page=0"}]})}).then(r=>r.json()).then(j=>{document.getElementById("hits").innerHTML=j.results[0].hits.map(x=>`<div class="hit"><a href="${x.url}"><img src="${x.image}">${x._highlightResult.name.value}</a></div>`).join("")})</script>')) or 1
        m=re.match(r"/(movies|series)/([\w-]+)$",p)
        if m and m[2] in BYSLUG:
            c=BYSLUG[m[2]]; ld={"@context":"https://schema.org","@type":"TVSeries" if c['eps'] else "Movie","name":c['title'],"datePublished":f"{c['year']}-05-05","genre":c['genres'],"description":c['plot'],"image":f"http://algo.test/img/{c['slug']}-600.jpg"}
            b=''.join(f'<div class="ep-row"><a href="/series/{c["slug"]}/s1e{e}">S1 E{e} - The Part</a></div>' for e in range(1,c['eps']+1)) if c['eps'] else f'<iframe data-lazy-src="http://player1.test/e/{c["slug"]}" src="http://player1.test/e/{c["slug"]}"></iframe>'
            return h.out(doc(c['title']+" | Algo",nav+f'<div class="hero"><h2 class="hero-title">{c["title"]}</h2></div>'+b,f'<script type="application/ld+json">{json.dumps(ld)}</script>')) or 1
        m=re.match(r"/series/([\w-]+)/s1e(\d+)$",p)
        if m and m[1] in BYSLUG: c=BYSLUG[m[1]]; return h.out(doc("ep",nav+f'<h2 class="hero-title">{c["title"]} S1E{m[2]}</h2><iframe src="http://player1.test/e/{c["slug"]}-1x{m[2]}"></iframe>')) or 1
    def algolia(h,host,p):
        if p!="/1/indexes/*/queries" or h.command!="POST": return
        if h.q.get("x-algolia-api-key")!="5d1f0a77": return h.out({"message":"Invalid key","status":403},code=403) or 1
        pr=parse_qs(json.loads(h.body)["requests"][0]["params"])
        l=search(pr.get("query",[""])[0])
        return h.out({"results":[{"hits":[{"objectID":str(c['id']),"name":c['title'],"url":f"/{'series' if c['eps'] else 'movies'}/{c['slug']}","image":f"http://algo.test/img/{c['slug']}-300.jpg","_highlightResult":{"name":{"value":c['title'].replace("Golden","<em>Golden</em>"),"matchLevel":"full"}}} for c in l],"nbHits":len(l),"page":0,"index":"titles"}]}) or 1
    # ---- live TV channels
    def live(h,host,p):
        nav='<ul class="menu"><li><a href="/">All channels</a></li><li><a href="/category/sports">Sports</a></li><li><a href="/category/news">News</a></li></ul>'
        ch=lambda c:f'<div class="channel"><a href="/watch/{c["slug"]}-live"><img src="/logos/{c["slug"]}.png" alt="{c["title"]} logo"><p>{c["title"]}</p></a></div>'
        m=re.match(r"/(?:category/(\w+))?$",p)
        if m: l=search(h.q['search']) if 'search' in h.q else [c for c in CAT if not m[1] or c['n']%2==(m[1]=="news")]; return h.out(doc("Live channels",nav+'<div class="channels">'+''.join(map(ch,page(l,int(h.q.get("page",1)))))+'</div><a href="?page=2">2</a>')) or 1
        m=re.match(r"/watch/([\w-]+)-live$",p)
        if m and m[1] in BYSLUG: c=BYSLUG[m[1]]; return h.out(doc(c['title']+" Live",nav+f'<h1>{c["title"]}</h1><p class="about">{c["plot"]}</p><div id="player"></div>'+PLAYJS+f'<script>var player=new Clappr.Player({{source:"http://cdn.player1.test/open/live{c["id"]}/master.m3u8",parentId:"#player"}});</script><script>P("http://cdn.player1.test/open/live{c["id"]}/master.m3u8")</script>',META(c)+'<script>var Clappr={Player:function(){}}</script>')) or 1
    # ---- WordPress "Halim" theme: ajax search, ajax player with a nonce that changes
    NON={}
    def halim(h,host,p):
        nav='<nav><ul class="nav"><li><a href="/">Home</a></li><li><a href="/phim-bo/">Series</a></li><li><a href="/phim-le/">Movies</a></li></ul></nav>'
        it=lambda c:f'<article class="col-md-3 thumb grid-item post-{c["id"]}"><div class="halim-item"><a class="halim-thumb" href="/xem/{c["slug"]}/" title="{c["title"]}"><figure><img class="lazyload blur-up img-responsive" data-sizes="auto" data-src="/wp-content/{c["slug"]}.jpg" src="data:image/gif;base64,R0lGOD" alt="{c["title"]}"></figure><span class="episode">HD</span><div class="halim-post-title-box"><div class="halim-post-title"><h2 class="entry-title">{c["title"]}</h2><p class="original_title">{c["title"]} ({c["year"]})</p></div></div></a></div></article>'
        m=re.match(r"/(phim-bo/|phim-le/)?(?:page/(\d+)/?)?$",p)
        if m and 's' not in h.q: l=[c for c in CAT if not m[1] or bool(c['eps'])==(m[1]=="phim-bo/")]; return h.out(doc("Halim",nav+''.join(map(it,page(l,int(m[2] or 1))))+f'<ul class="page-numbers"><li><a class="page-numbers" href="/{m[1] or ""}page/2">2</a></li></ul><form id="search-form"></form>',lang="vi")) or 1
        m=re.match(r"/xem/([\w-]+)/$",p)
        if m and m[1] in BYSLUG:
            c=BYSLUG[m[1]]; eps=''.join(f'<li class="halim-episode"><a href="/xem/{c["slug"]}-tap-{e}-sv1.html" title="{e}"><span class="halim-btn" data-post-id="{c["id"]}" data-server="1" data-episode="{e}">{e if c["eps"] else "Full"}</span></a></li>' for e in range(1,(c['eps'] or 1)+1))
            return h.out(doc(c['title'],nav+f'<h1 class="movie_name">{c["title"]}</h1><p class="released"><a href="/release/{c["year"]}/">{c["year"]}</a></p><p class="category">'+''.join(f'<a rel="category tag" href="/{g.lower()}/">{g}</a>' for g in c['genres'])+f'</p><article class="item-content"><p>{c["plot"]}</p></article><ul class="halim-list-eps">{eps}</ul>',META(c),"vi")) or 1
        m=re.match(r"/xem/([\w-]+)-tap-(\d+)-sv(\d)\.html$",p)
        if m and m[1] in BYSLUG:
            c=BYSLUG[m[1]]; n=hashlib.md5(str(time.time()).encode()).hexdigest()[:10]; NON[n]=time.time()
            return h.out(doc(c['title'],nav+f'<h1>{c["title"]} tap {m[2]}</h1><div id="ajax-player"></div><script>var halim_cfg={{"post_id":{c["id"]},"episode":{m[2]},"server":"{m[3]}","ajax_url":"http:\\/\\/halim.test\\/wp-admin\\/admin-ajax.php"}};var ajax_player={{"url":"http:\\/\\/halim.test\\/wp-admin\\/admin-ajax.php","nonce":"{n}"}};</script><script>setTimeout(function(){{var x=new XMLHttpRequest();x.open("POST",ajax_player.url);x.setRequestHeader("Content-Type","application/x-www-form-urlencoded; charset=UTF-8");x.setRequestHeader("X-Requested-With","XMLHttpRequest");x.onload=function(){{document.getElementById("ajax-player").innerHTML=x.responseText}};x.send("action=halim_ajax_player&nonce="+ajax_player.nonce+"&episode="+halim_cfg.episode+"&server="+halim_cfg.server+"&postid="+halim_cfg.post_id)}},200)</script>',META(c),"vi")) or 1
        if p=="/tim-kiem": return h.out(doc("Search",nav+'<ul id="ajax-results"></ul><script>var x=new XMLHttpRequest();x.open("POST","/wp-admin/admin-ajax.php");x.setRequestHeader("Content-Type","application/x-www-form-urlencoded; charset=UTF-8");x.onload=function(){document.getElementById("ajax-results").innerHTML=x.responseText};x.send("action=halimthemes_live_search&search="+encodeURIComponent(new URLSearchParams(location.search).get("k")))</script>',lang="vi")) or 1
        if p=="/wp-admin/admin-ajax.php":
            f=h.form
            if f.get("action")=="halimthemes_live_search": return h.out(''.join(f'<li class="exact_result"><a href="http://halim.test/xem/{c["slug"]}/" title="{c["title"]}"><div class="halim_list_item"><div class="image"><img src="/wp-content/{c["slug"]}.jpg" alt="{c["title"]}"></div><span class="label">{c["title"]}</span><span class="enName">{c["title"]} ({c["year"]})</span></div></a></li>' for c in search(f.get("search","")))) or 1
            if f.get("action")=="halim_ajax_player":
                if time.time()-NON.get(f.get("nonce"),0)>40: return h.out("-1",code=403) or 1
                return h.out(f'<div class="embed-responsive"><iframe class="embed-responsive-item" src="http://player1.test/e/{f["postid"]}-1x{f["episode"]}" allowfullscreen></iframe></div>') or 1
    # ---- old PHP site: tables, no classes, query addresses, file behind a redirect
    def old(h,host,p):
        top='<center><a href="index.php">Home</a> | <a href="list.php?cat=movie">Movies</a> | <a href="list.php?cat=series">Series</a> <form action="search.php"><input name="find"></form></center>'
        cell=lambda c:f'<td align="center" width="25%"><a href="view.php?id={c["id"]}"><img src="thumbs/{c["id"]}.jpg" border="0" width="120"><br>{c["title"]} ({c["year"]})</a></td>'
        def table(l): return '<table width="100%">'+''.join('<tr>'+''.join(map(cell,l[i:i+4]))+'</tr>' for i in range(0,len(l),4))+'</table>'
        b='<base href="http://oldphp.test/m/">'
        if p in("/","/m/","/m/index.php"): n=int(h.q.get("pg",1)); return h.out(doc("Old Movies",top+table(page(CAT,n))+'<p>Page: 1 <a href="index.php?pg=2">2</a> <a href="index.php?pg=3">3</a></p>',b)) or 1
        if p=="/m/list.php": l=[c for c in CAT if c['type']==h.q.get("cat")]; return h.out(doc("Old Movies",top+table(page(l,int(h.q.get("pg",1))))+f'<p>Page: 1 <a href="list.php?cat={h.q.get("cat")}&pg=2">2</a></p>',b)) or 1
        if p=="/m/search.php": return h.out(doc("Search",top+table(search(h.q.get("find",""))),b)) or 1
        if p=="/m/view.php" and h.q.get("id") in BYID:
            c=BYID[h.q["id"]]; e=h.q.get("ep")
            files=''.join(f'<li><a href="file.php?id={c["id"]}&ep={e or 1}&q={q}">{c["title"]} {q}p.mp4</a> (300 MB)</li>' for q in(360,720))
            eps=''.join(f'<a href="view.php?id={c["id"]}&ep={x}">Episode {x}</a><br>' for x in range(1,c['eps']+1)) if c['eps'] and not e else f'<ul>{files}</ul>'
            return h.out(doc(c['title']+" - Old Movies",top+f'<h2>{c["title"]}</h2><img src="thumbs/{c["id"]}.jpg"><p><b>Year:</b> {c["year"]}</p><p><b>Genre:</b> {", ".join(c["genres"])}</p><p><b>Description:</b> {c["plot"]}</p>'+eps,b)) or 1
        if p=="/m/file.php": return h.out("",code=302,extra={"Location":f"http://cdn.player1.test/open/{h.q['id']}_{h.q['ep']}_{h.q['q']}.mp4"}) or 1
    img=lambda h,a,p:h.out(PNG,"image/png") or 1
    S.update({"bolly.test":bolly,"links.bollyfile.test":blinks,"dl.bollyfile.test":bdl,"turk.test":turk,"oynat.turkvid.test":turkvid,"csr.test":csr,"inertia.test":inertia,"vix.inertia.test":vix,"cdn.inertia.test":img,"token.test":token,"algo.test":algo,"k8abc-dsn.algolia.test":algolia,"live.test":live,"halim.test":halim,"oldphp.test":old})
FLOWS={
 'bolly':['http://bolly.test/','http://bolly.test/category/web-series/','http://bolly.test/?s=golden','http://bolly.test/download-golden-river-1996-hindi/','http://links.bollyfile.test/archives/10238720p','http://bolly.test/download-silent-river-1995-hindi/','http://links.bollyfile.test/archives/10231720p','GET http://dl.bollyfile.test/f/10231/1/720p.mkv'],
 'turk':['http://turk.test/','http://turk.test/diziler/sayfa/2','http://turk.test/arama?q=golden','http://turk.test/dizi/golden-river','http://turk.test/izle/1023801','http://turk.test/film/silent-river'],
 'csr':['http://csr.test/','http://csr.test/browse?page=2','http://csr.test/search?q=golden','http://csr.test/title/golden-river','http://csr.test/watch/golden-river?e=1','http://csr.test/title/silent-river','http://csr.test/watch/silent-river'],
 'inertia':['http://inertia.test/','http://inertia.test/en/archive?page=2','http://inertia.test/en/search?q=golden','http://inertia.test/en/titles/10238-golden-river','http://inertia.test/en/watch/10238?e=1023801','http://inertia.test/en/titles/10231-silent-river','http://inertia.test/en/watch/10231'],
 'token':['http://token.test/','http://token.test/search?q=golden','http://token.test/details/@U1','http://token.test/play/@T1'],
 'algo':['http://algo.test/','http://algo.test/series','http://algo.test/find?q=golden','http://algo.test/series/golden-river','http://algo.test/series/golden-river/s1e1','http://algo.test/movies/silent-river'],
 'live':['http://live.test/','http://live.test/category/news','http://live.test/?search=golden','http://live.test/watch/silent-river-live'],
 'halim':['http://halim.test/','http://halim.test/phim-bo/','http://halim.test/tim-kiem?k=golden','http://halim.test/xem/golden-river/','http://halim.test/xem/golden-river-tap-1-sv1.html','http://halim.test/xem/silent-river/','http://halim.test/xem/silent-river-tap-1-sv1.html'],
 'oldphp':['http://oldphp.test/m/index.php','http://oldphp.test/m/list.php?cat=series','http://oldphp.test/m/search.php?find=golden','http://oldphp.test/m/view.php?id=10238','http://oldphp.test/m/view.php?id=10238&ep=1','http://oldphp.test/m/view.php?id=10231','GET http://oldphp.test/m/file.php?id=10231&ep=1&q=720'],
}
