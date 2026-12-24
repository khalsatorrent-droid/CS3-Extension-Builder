"""More simulated sites: harder shapes seen in the wild."""
import json,re,base64,html
from urllib.parse import quote
E=html.escape
def install(G):
    CAT,BYSLUG,BYID,search,page,doc,SPA,spa_js,PLAYJS,PNG=[G[k] for k in 'CAT BYSLUG BYID search page doc SPA spa_js PLAYJS PNG'.split()]
    S=G['SITES']
    # ---- 10. API home with rows, genre lists, seasons on their own request, playback by number, embed answer, poster paths only
    def rows(h,host,p):
        J=lambda c:dict(id=c['id'],title=c['title'],poster=f"/{c['slug']}.jpg",year=str(c['year']),type="tv" if c['type']=="series" else "movie")
        if p=="/api/v2/home": return h.out({"status":"ok","sections":[{"title":"Trending Now","slug":"trending","items":[J(c) for c in CAT[:20]]},{"title":"New Series","slug":"new","items":[J(c) for c in CAT if c['type']=="series"][:15]}]}) or 1
        if p=="/api/v2/titles":
            l=[c for c in CAT if h.q.get("genre","").title() in c['genres']] if h.q.get("genre") else CAT; pg=int(h.q.get("page",1)); return h.out({"items":[J(c) for c in page(l,pg)],"total_pages":(len(l)+19)//20,"page":pg}) or 1
        if p=="/api/v2/search": return h.out({"items":[J(c) for c in search(h.q.get("q",""))]}) or 1
        m=re.match(r"/api/v2/title/(\d+)$",p)
        if m and m[1] in BYID: c=BYID[m[1]]; d=J(c); d.update(overview=c['plot'],genres=c['genres'],season_count=2 if c['eps'] else 0,imdb="tt00%d"%c['id'],similar=[J(x) for x in CAT[30:42]]); return h.out({"title_data":d}) or 1
        m=re.match(r"/api/v2/title/(\d+)/season/(\d+)$",p)
        if m and m[1] in BYID and 1<=int(m[2])<=2: c=BYID[m[1]]; return h.out({"season":int(m[2]),"episodes":[dict(episode=e,name=f"Chapter {e}",still=f"/s{e}.jpg") for e in range(1,c['eps']+1)]}) or 1
        m=re.match(r"/api/v2/watch/(\d+)(?:/(\d+)/(\d+))?$",p)
        if m: k="-".join(x for x in m.groups() if x); return h.out({"servers":[{"name":"Alpha","embed":f"http://player1.test/e/{k}"},{"name":"Beta","embed":f"http://packed.test/v/{k}"}]}) or 1
        if p=="/" or p.startswith(("/t/","/w/","/s","/g/")): return h.out(SPA(spa_js("""
const I='http://imgs.rowsapi.test/w300';const C=x=>card('/t/'+x.id,x.title,I+x.poster);
async function route(){const p=location.pathname,s=p.split('/');
 if(p=='/'){const r=await G('/api/v2/home');app().innerHTML=r.sections.map(q=>'<h2>'+q.title+'</h2>'+q.items.map(C).join('')).join('')}
 else if(p=='/s'){const r=await G('/api/v2/search?q='+encodeURIComponent(new URLSearchParams(location.search).get('q')));app().innerHTML=r.items.map(C).join('')}
 else if(s[1]=='g'){const r=await G('/api/v2/titles?genre='+s[2]+'&page=1');app().innerHTML=r.items.map(C).join('')}
 else if(s[1]=='t'){const d=(await G('/api/v2/title/'+s[2])).title_data;app().innerHTML='<h1>'+d.title+'</h1>';if(d.season_count){const e=await G('/api/v2/title/'+s[2]+'/season/1');app().innerHTML+=e.episodes.map(x=>`<a href="/w/${s[2]}/1/${x.episode}">${x.name}</a>`).join('')}}
 else if(s[1]=='w'){const r=await G('/api/v2/watch/'+s.slice(2).join('/'));const f=document.createElement('iframe');f.src=r.servers[0].embed;f.width=300;f.height=200;app().appendChild(f)}}
"""))) or 1
    # ---- packed embed player (Dean Edwards packer), relative stream address and a base64 one
    def pack(js):
        words=sorted(set(re.findall(r"\b\w+\b",js)),key=lambda w:-js.count(w)); enc=lambda n:(enc(n//62) if n>=62 else '')+"0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"[n%62]
        m={w:enc(i) for i,w in enumerate(words)}; b=re.sub(r"\b\w+\b",lambda x:m[x[0]],js).replace("\\","\\\\").replace("'","\\'")
        return "eval(function(p,a,c,k,e,d){e=function(c){return(c<a?'':e(parseInt(c/a)))+((c=c%a)>35?String.fromCharCode(c+29):c.toString(36))};if(!''.replace(/^/,String)){while(c--){d[e(c)]=k[c]||e(c)}k=[function(e){return d[e]}];e=function(){return'\\\\w+'};c=1};while(c--){if(k[c]){p=p.replace(new RegExp('\\\\b'+e(c)+'\\\\b','g'),k[c])}}return p}('%s',62,%d,'%s'.split('|'),0,{}))"%(b,len(words),"|".join(words))
    def packed(h,host,p):
        m=re.match(r"/v/([\w-]+)$",p)
        if m: return h.out(doc("v","<div id=vplayer></div><script>"+pack('jwplayer("vplayer").setup({sources:[{file:"http://cdn.player1.test/open/%s/master.m3u8"}],tracks:[{file:"/subs/%s_en.vtt",label:"English",kind:"captions"}]});'%(m[1],m[1]))+"</script>")) or 1
        if p.startswith("/subs/"): return h.out("WEBVTT\n","text/vtt") or 1
    # ---- 11. GraphQL: one address for everything
    def gql(h,host,p):
        J=lambda c:dict(__typename="Media",id=f"TWVkaWE6{c['id']}",name=c['title'],coverUrl=f"http://graphsim.test/i/{c['slug']}.webp",releaseDate=f"{c['year']}-05-01",kind=c['type'].upper())
        if p=="/graphql":
            v=h.js.get("variables",{}); op=h.js.get("operationName")
            if op=="Browse": pg=int(v.get("page",1)); return h.out({"data":{"browse":{"nodes":[J(c) for c in page(CAT,pg)],"pageInfo":{"hasNextPage":pg<3}}}}) or 1
            if op=="Search": return h.out({"data":{"search":{"nodes":[J(c) for c in search(v.get("query",""))]}}}) or 1
            if op=="Media": 
                c=BYID.get(str(v.get("id","")).replace("TWVkaWE6","")); 
                if not c: return h.out({"errors":[1]}) or 1
                d=J(c); d.update(description=c['plot'],genres=[{"name":g} for g in c['genres']],episodes={"nodes":[dict(id=f"RXA6{c['id']}x{e}",number=e,name=f"Chapter {e}") for e in range(1,c['eps']+1)]}); return h.out({"data":{"media":d}}) or 1
            if op=="Playback": k=str(v.get("id")); return h.out({"data":{"playback":{"hls":f"http://cdn.player1.test/open/{k}/master.m3u8","subtitles":[{"language":"en","url":f"http://cdn.player1.test/open/{k}.vtt"}]}}}) or 1
        if p=="/" or p.startswith(("/m/","/play/","/search")): return h.out(SPA(spa_js("""
const Q=(o,q,v)=>G('/graphql',{method:'POST',headers:{'content-type':'application/json'},body:JSON.stringify({operationName:o,query:q,variables:v})}).then(r=>r.data);
async function route(){const p=location.pathname,s=p.split('/');
 if(p=='/'){const r=await Q('Browse','query Browse($page:Int){browse(page:$page){nodes{id name coverUrl}pageInfo{hasNextPage}}}',{page:1});app().innerHTML=r.browse.nodes.map(x=>card('/m/'+x.id,x.name,x.coverUrl)).join('')}
 else if(p=='/search'){const r=await Q('Search','query Search($query:String!){search(query:$query){nodes{id name coverUrl}}}',{query:new URLSearchParams(location.search).get('q')});app().innerHTML=r.search.nodes.map(x=>card('/m/'+x.id,x.name,x.coverUrl)).join('')}
 else if(s[1]=='m'){const r=await Q('Media','query Media($id:ID!){media(id:$id){id name description episodes{nodes{id number}}}}',{id:s[2]});app().innerHTML='<h1>'+r.media.name+'</h1>'+r.media.episodes.nodes.map(e=>`<a href="/play/${e.id}">${e.number}</a>`).join('')}
 else{const r=await Q('Playback','query Playback($id:ID!){playback(id:$id){hls}}',{id:s[2]});const x=new XMLHttpRequest();x.open('GET',r.playback.hls);x.send()}}
"""))) or 1
    # ---- 12. DLE engine: POST search, .html pages, base64 servers, seasons on their own pages
    def dle(h,host,p):
        B="http://dlesim.test"; u=lambda c:f"{B}/{'serials' if c['type']=='series' else 'films'}/{c['id']}-{c['slug']}.html"
        def card(c): return f'<div class="short clearfix"><a class="short-img img-box" href="{u(c)}"><img data-src="/uploads/posts/{c["slug"]}.jpg" src="/templates/img/loading.gif" alt="{E(c["title"])}"><span class="short-label">HD</span></a><div class="short-text"><a class="short-title" href="{u(c)}">{E(c["title"])} ({c["year"]})</a><div class="short-meta">{", ".join(c["genres"])}</div></div></div>'
        nav=f'<div class="hmenu"><a href="{B}/films/">Films</a><a href="{B}/serials/">Serials</a><a href="{B}/films/action/">Action</a><a href="/index.php?do=feedback">Contact</a></div><form method="post" action="/"><input name="do" value="search" type="hidden"><input name="subaction" value="search" type="hidden"><input name="story"></form>'
        if h.form.get("do")=="search": return h.out(doc("Search",nav+'<div id="dle-content">'+''.join(card(c) for c in search(h.form.get("story","")))+'</div>')) or 1
        m=re.match(r"^/(?:(films|serials)/(action/)?)?(?:page/(\d+)/)?$",p)
        if m:
            l=CAT if not m[1] else [c for c in CAT if (c['type']=="series")==(m[1]=="serials") and (not m[2] or "Action" in c['genres'])]; pg=int(m[3] or 1); base="/"+(m[1]+"/" if m[1] else "")+(m[2] or "")
            return h.out(doc("DLE",nav+'<div id="dle-content">'+''.join(card(c) for c in page(l,pg))+f'<div class="navigation"><span>{pg}</span><a href="{B}{base}page/{pg+1}/">{pg+1}</a></div></div>')) or 1
        m=re.match(r"^/(films|serials)/(\d+)-[\w-]+?(?:/season-(\d+))?\.html$",p)
        if m and m[2] in BYID:
            c=BYID[m[2]]; head=f'<meta property="og:title" content="{c["title"]} ({c["year"]}) watch online"><meta property="og:image" content="{B}/uploads/posts/{c["slug"]}.jpg">'
            info=f'<h1>{c["title"]}</h1><div class="fposter"><img src="/uploads/posts/{c["slug"]}.jpg"></div><ul class="flist"><li><span>Year:</span> {c["year"]}</li><li><span>Genre:</span> '+', '.join(f'<a href="{B}/xfsearch/genre/{g.lower()}/">{g}</a>' for g in c['genres'])+f'</li></ul><div class="fdesc full-text">{c["plot"]}</div>'
            if c['type']=="series" and not m[3]: return h.out(doc("x",nav+info+'<div class="seasons">'+''.join(f'<a href="{B}/serials/{c["id"]}-{c["slug"]}/season-{s}.html">Season {s}</a>' for s in (1,2))+'</div>',head)) or 1
            if m[3]: return h.out(doc("x",nav+info+'<div class="eps">'+''.join(f'<a class="ep-link" href="{B}/watch/{c["id"]}-s{m[3]}e{e}.html">Episode {e}</a>' for e in range(1,c['eps']+1))+'</div>',head)) or 1
            return h.out(doc("x",nav+info+players(str(c['id'])),head)) or 1
        m=re.match(r"^/watch/(\d+)-s(\d+)e(\d+)\.html$",p)
        if m: return h.out(doc("w",nav+f'<h1>{BYID[m[1]]["title"]} S{m[2]}E{m[3]}</h1>'+players(f"{m[1]}-{m[2]}-{m[3]}"))) or 1
    def players(k):
        b=lambda s:base64.b64encode(s.encode()).decode()
        return f'<ul class="tabs"><li class="srv" data-link="{b("http://packed.test/v/"+k)}">Server A</li><li class="srv" data-link="{b("http://player1.test/e/"+k)}">Server B</li><li class="srv" data-link="{b("https://www.youtube.com/embed/xyz")}">Trailer</li></ul><div id="pl"></div><script>setTimeout(function(){{var f=document.createElement("iframe");f.width=300;f.height=200;f.src=atob(document.querySelector(".srv").dataset.link);document.getElementById("pl").appendChild(f)}},100)</script>'
    # ---- 13. FlixHQ type: plain HTML fragments, seasons -> episodes -> servers -> sources
    def hq(h,host,p):
        def card(c): k="tv" if c['type']=="series" else "movie"; return f'<div class="flw-item"><div class="film-poster"><div class="pick film-poster-quality">HD</div><img data-src="http://flixhqs.test/i/{c["slug"]}.jpg" class="film-poster-img lazyload"><a href="/{k}/watch-{c["slug"]}-{c["id"]}" class="film-poster-ahref flw-item-tip" title="{c["title"]}"><i class="fas fa-play"></i></a></div><div class="film-detail film-detail-fix"><h2 class="film-name"><a href="/{k}/watch-{c["slug"]}-{c["id"]}" title="{c["title"]}">{c["title"]}</a></h2><div class="fd-infor"><span class="fdi-item">{c["year"]}</span></div></div></div>'
        nav='<div id="header_menu"><ul class="nav header_menu-list"><li class="nav-item"><a href="/movie" title="Movies">Movies</a></li><li class="nav-item"><a href="/tv-show" title="TV Shows">TV Shows</a></li><li><a href="/genre/action">Action</a></li></ul></div>'
        pg=int(h.q.get("page",1))
        if p in("/","/movie","/tv-show","/genre/action"):
            l=CAT if p=="/" else [c for c in CAT if (c['type']=="series")==(p=="/tv-show")] if p!="/genre/action" else [c for c in CAT if "Action" in c['genres']]
            return h.out(doc("HQ",nav+'<div class="film_list-wrap">'+''.join(card(c) for c in page(l,pg))+'</div>'+(f'<nav><ul class="pagination"><li class="page-item active"><a class="page-link">{pg}</a></li><li class="page-item"><a title="Page {pg+1}" class="page-link" href="{p}?page={pg+1}">{pg+1}</a></li></ul></nav>' if p!="/" else ''))) or 1
        m=re.match(r"^/search/([\w-]+)$",p)
        if m: return h.out(doc("s",nav+'<div class="film_list-wrap">'+''.join(card(c) for c in search(m[1].replace('-',' ')))+'</div>')) or 1
        m=re.match(r"^/(movie|tv)/watch-[\w-]+-(\d+)$",p)
        if m and m[2] in BYID:
            c=BYID[m[2]]; js="""<script>const F=u=>fetch(u,{headers:{'X-Requested-With':'XMLHttpRequest'}});const T=u=>F(u).then(r=>r.text());const D=h=>{const d=document.createElement('div');d.innerHTML=h;document.body.appendChild(d);return d};
(async()=>{const id=document.querySelector('.detail_page-watch').dataset.id,ty=document.querySelector('.detail_page-watch').dataset.type;let s;
if(ty=='2'){const a=D(await T('/ajax/v2/tv/seasons/'+id));const b=D(await T('/ajax/v2/season/episodes/'+a.querySelector('.ss-item').dataset.id));s=D(await T('/ajax/v2/episode/servers/'+b.querySelector('.eps-item').dataset.id))}else s=D(await T('/ajax/movie/episodes/'+id));
const r=await F('/ajax/get_link/'+s.querySelector('.link-item').dataset.linkid).then(r=>r.json());const f=document.createElement('iframe');f.width=300;f.height=200;f.src=r.link;document.body.appendChild(f)})()</script>"""
            return h.out(doc(c['title'],nav+f'<div class="detail_page-watch" data-id="{c["id"]}" data-type="{2 if c["eps"] else 1}"><div class="film-poster"><img class="film-poster-img" src="/i/{c["slug"]}.jpg"></div><h2 class="heading-name"><a href="{p}">{c["title"]}</a></h2><div class="description">{c["plot"]}</div><div class="elements"><div class="row-line"><span class="type"><strong>Released: </strong></span> {c["year"]}-01-02</div><div class="row-line"><span class="type"><strong>Genre: </strong></span>'+', '.join(f'<a href="/genre/{g.lower()}">{g}</a>' for g in c['genres'])+'</div></div></div>'+js,f'<meta property="og:title" content="Watch {c["title"]} {c["year"]} Full HD on Flixhqs"><meta property="og:image" content="http://flixhqs.test/i/{c["slug"]}.jpg">')) or 1
        m=re.match(r"^/ajax/v2/tv/seasons/(\d+)$",p)
        if m: return h.out('<div class="dropdown-menu">'+''.join(f'<a data-id="{m[1]}{s}" id="ss-{m[1]}{s}" class="dropdown-item ss-item" href="javascript:;">Season {s}</a>' for s in (1,2))+'</div>') or 1
        m=re.match(r"^/ajax/v2/season/episodes/(\d+)(\d)$",p)
        if m: return h.out('<ul class="nav">'+''.join(f'<li class="nav-item"><a id="episode-{m[1]}{m[2]}{e:02d}" data-id="{m[1]}{m[2]}{e:02d}" class="nav-link eps-item" href="javascript:;" title="Eps {e}: Chapter {e}"><strong>Eps {e}:</strong> Chapter {e}</a></li>' for e in range(1,BYID[m[1]]['eps']+1))+'</ul>') or 1
        m=re.match(r"^/ajax/(?:v2/episode/servers|movie/episodes)/(\d+)$",p)
        if m: return h.out('<ul class="nav">'+''.join(f'<li class="nav-item"><a data-linkid="{m[1]}{i}" id="watch-{m[1]}{i}" class="nav-link btn btn-block link-item" href="javascript:;" title="Server {n}"><span>{n}</span></a></li>' for i,n in ((1,"UpCloud"),(2,"Vidcloud")))+'</ul>') or 1
        m=re.match(r"^/ajax/get_link/(\d+)(\d)$",p)
        if m: return h.out({"type":"iframe","link":f"http://{'player1.test/e' if m[2]=='1' else 'packed.test/v'}/{m[1]}","sources":[],"tracks":[],"title":""}) or 1
    img=lambda h,a,p:h.out(PNG,"image/png") or 1
    S.update({"rowsapi.test":rows,"imgs.rowsapi.test":img,"packed.test":packed,"graphsim.test":gql,"dlesim.test":dle,"flixhqs.test":hq})
