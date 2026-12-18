import json, pathlib, sys, xml.etree.ElementTree as ET
from html.parser import HTMLParser
from urllib.parse import urlsplit, unquote

root = pathlib.Path(sys.argv[1]).resolve()
base = "https://adblockpro.ccmra.top/"

class Page(HTMLParser):
    def __init__(self):
        super().__init__()
        self.refs, self.ids, self.alts, self.meta = [], set(), {}, {}
        self.h1, self.canonical, self.lang = 0, None, None
        self.ld, self.ld_active = [], False
    def handle_starttag(self, tag, attrs):
        a = dict(attrs)
        if tag == "html": self.lang = a.get("lang")
        if tag == "h1": self.h1 += 1
        if "id" in a: self.ids.add(a["id"])
        if tag == "link" and a.get("rel") == "canonical": self.canonical = a["href"]
        if tag == "link" and a.get("rel") == "alternate": self.alts[a["hreflang"]] = a["href"]
        if tag == "meta": self.meta[a.get("name", a.get("property"))] = a.get("content")
        if tag == "script" and a.get("type") == "application/ld+json": self.ld_active = True
        for key in ("href", "src"):
            if key in a: self.refs.append(a[key])
        if tag == "img": assert "alt" in a
    def handle_endtag(self, tag):
        if tag == "script": self.ld_active = False
    def handle_data(self, data):
        if self.ld_active: self.ld.append(data)

for filename, lang, canonical in [("index.html", "zh-CN", base), ("en/index.html", "en", base+"en/")]:
    f = root / filename
    p = Page()
    p.feed(f.read_text(encoding="utf-8"))
    assert p.h1 == 1 and p.lang == lang and p.canonical == canonical
    assert p.alts == {"zh-CN": base, "en": base+"en/", "x-default": base}
    assert p.meta["description"] and p.meta["og:url"] == canonical
    assert p.meta["og:image"] == base+"assets/social-preview.png"
    assert json.loads("".join(p.ld))["@type"] == "SoftwareApplication"
    for ref in p.refs:
        u = urlsplit(ref)
        if u.scheme or u.netloc: continue
        target = (f.parent / unquote(u.path)).resolve() if u.path else f
        assert target.is_relative_to(root), ref
        if target.is_dir(): target /= "index.html"
        assert target.is_file(), (filename, ref)
        if u.fragment and target == f: assert u.fragment in p.ids, ref
    assert "https://github.com/Ccmra404/AdBlock-Pro/releases/latest" in p.refs

for sub_path, sub_canon in [("support/index.html", base + "support/"), ("vote/index.html", base + "vote/")]:
    sub_file = root / sub_path
    sp = Page()
    sp.feed(sub_file.read_text(encoding="utf-8"))
    assert sp.h1 == 1 and sp.lang == "zh-CN" and sp.canonical == sub_canon
    assert sp.meta.get("description")
    for ref in sp.refs:
        u = urlsplit(ref)
        if u.scheme or u.netloc: continue
        target = (sub_file.parent / unquote(u.path)).resolve() if u.path else sub_file
        assert target.is_relative_to(root), ref
        if target.is_dir(): target /= "index.html"
        assert target.is_file(), (sub_path, ref)

ns = {"s": "http://www.sitemaps.org/schemas/sitemap/0.9"}
assert {x.text for x in ET.parse(root/"sitemap.xml").findall("s:url/s:loc", ns)} == {base, base+"en/"}
assert (root/"assets/social-preview.png").stat().st_size > 1000
expected = {"index.html","en/index.html","support/index.html","vote/index.html","404.html","sitemap.xml",".nojekyll","CNAME","googleaed750363f94e8f2.html","assets/style.css","assets/main.js","assets/vote.js","assets/logo.svg","assets/social-preview.svg","assets/social-preview.png","assets/support/alipay.jpg","assets/support/wechat.png"} | {"assets/screenshots/"+x for x in ["overview.png","rules-dark.png","app-filter-tproxy.png","dns-policy.png"]}
assert {str(x.relative_to(root)) for x in root.rglob("*") if x.is_file()} == expected
print("Pages asset allowlist, local links, bilingual SEO and sitemap OK")
