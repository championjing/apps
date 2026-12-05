#!/usr/bin/env python3
"""SPA / 加密 ATS 渲染采集器（P2 扩展）。

对无法用纯 HTTP 直接取数的招聘站（Moka 加密接口、自研 SPA），
用无登录态只读 Playwright 渲染页面并提取岗位详情，输出与 collect.py
相同 schema 的记录到 data/export/render_jobs.json。

依赖：playwright（python），使用系统 Chrome（channel="chrome"）。
用法：
    python3 src/collect_render.py --sources deepseek kimi
    python3 src/collect_render.py            # 全部已配置渲染源
"""

from __future__ import annotations

import argparse
import asyncio
import json
import re
import sys
from datetime import datetime, timedelta, timezone
from pathlib import Path

try:
    from playwright.async_api import async_playwright
except ImportError:
    sys.exit("缺少 playwright：pip install playwright（使用系统 Chrome 无需下载内核）")

sys.path.insert(0, str(Path(__file__).resolve().parent))
import collect as C  # noqa: E402

ROOT = C.ROOT
EXPORT = C.EXPORT
NOW = C.NOW
TODAY = C.TODAY

RENDER_SOURCES = [
    {
        "key": "deepseek", "company": "DeepSeek", "tier": "ai_startup",
        "adapter": "moka",
        "url": "https://app.mokahr.com/social-recruitment/high-flyer/140576",
    },
    {
        "key": "kimi", "company": "月之暗面 Kimi", "tier": "ai_startup",
        "adapter": "moka",
        "url": "https://app.mokahr.com/social-recruitment/moonshot/148506",
    },
    {
        "key": "alibaba", "company": "阿里巴巴", "tier": "bigtech",
        "adapter": "alibaba",
        "url": "https://talent.alibaba.com/off-campus/position-list",
    },
    {
        "key": "stepfun", "company": "阶跃星辰", "tier": "ai_startup",
        "adapter": "moka",
        "url": "https://app.mokahr.com/social-recruitment/step/94904",
    },
    {
        "key": "megvii", "company": "旷视", "tier": "ai_startup",
        "adapter": "moka",
        "url": "https://app.mokahr.com/social-recruitment/megviihr/38641",
    },
    {
        "key": "antgroup", "company": "蚂蚁集团", "tier": "bigtech",
        "adapter": "antgroup",
        "url": "https://talent.antgroup.com/off-campus",
    },
]

CARD_JS = """() => {
  const out=[];
  document.querySelectorAll('[class*="job-"]').forEach(e=>{
    const t=e.innerText.trim();
    if(!t) return;
    if(e.querySelector('[class*="job-"]')) return;
    const r=e.getBoundingClientRect(); if(r.width===0) return;
    out.push({text:t.slice(0,120), category:t.includes('个职位')});
  });
  return out;
}"""


def parse_moka(body: str, url: str, company: str, tier: str, fetched_at: str) -> dict | None:
    lines = [ln.strip() for ln in body.split("\n") if ln.strip()]

    def field(label: str) -> str:
        for i, ln in enumerate(lines):
            if ln == label:
                for j in range(i + 1, min(i + 5, len(lines))):
                    v = lines[j].strip()
                    if v and v != label:
                        return "" if v == "-" else v
        return ""

    nav = ("招聘职位", "工作在", "校园招聘", "了解更多", "登录", "首页",
           "职位列表", "职位详情", "分享", "申请职位", "职位信息")
    title = field("职位名称") or field("职位")
    dept = field("所属部门")
    exp_raw = field("工作经验")
    edu = field("学历要求")
    category = field("职位类别")

    if not title:
        for i, ln in enumerate(lines):
            if ln == "分享" and i > 0:
                cand = lines[i - 1]
                if cand and all(w not in cand for w in nav):
                    title = cand
                    break
    if not title:
        for ln in lines:
            if ln and all(w not in ln for w in nav) and "/" not in ln and "|" not in ln:
                title = ln
                break

    city = ""
    for ln in lines:
        if "|" in ln and any(w in ln for w in ("全职", "兼职", "实习", "合同")):
            parts = [p.strip() for p in ln.split("|")]
            category = "|".join(p for p in parts[:-1] if p) or category
            city = parts[-1]
            break

    date = ""
    m = re.search(r"(?:发布于|发布日期)\s*(\d{4}-\d{2}-\d{2})", body)
    if m:
        date = m.group(1)

    jd = ""
    s = body.find("职位描述")
    if s >= 0:
        tail = body[s + len("职位描述"):]
        e = tail.find("职位信息")
        jd = tail[:e] if e >= 0 else tail
    if not jd:
        for marker in ("职位详情", "职位介绍"):
            idx = body.find(marker)
            if idx >= 0:
                jd = body[idx + len(marker):]
                break
    jd = C.clean_text(jd)
    jd = re.split(r"\n?(分享|申请职位|职位列表|返回|京ICP|京公网)", jd)[0].strip()
    jd = re.sub(r"\n?职位信息[\s\S]*$", "", jd).strip()

    if not title and not jd:
        return None
    uuid = ""
    mm = re.search(r"#/job/([0-9a-fA-F-]+)", url)
    if mm:
        uuid = mm.group(1)
    jid = uuid or C.hashlib.md5((company + title + city).encode()).hexdigest()[:16]
    return {
        "source": "moka",
        "source_job_id": jid,
        "url": url,
        "detail_domain": "app.mokahr.com",
        "title_raw": title,
        "company": company, "company_tier": tier,
        "city": city, "country": "中国",
        "salary_raw": "", "salary_min_k": None, "salary_max_k": None,
        "salary_months": None,
        "experience_raw": exp_raw,
        "experience_min_years": C.extract_experience(exp_raw or jd),
        "education": edu or C.extract_education(jd),
        "department": dept or category, "team": "",
        "jd_raw": jd, "jd_text": jd,
        "jd_completeness": "full" if jd else "none",
        "posted_at": date, "updated_at": date,
        "fetched_at": fetched_at,
    }


def parse_alibaba(body: str, keyword: str, fetched_at: str,
                  company: str = "阿里巴巴", source: str = "alibaba",
                  base: str = "https://talent.alibaba.com"):
    try:
        data = json.loads(body)
    except Exception:
        return []
    content = data.get("content")
    if isinstance(content, dict):
        datas = content.get("datas") or []
    elif isinstance(content, list):
        datas = content
    else:
        datas = []
    recs = []
    for p in datas:
        name = (p.get("name") or "").strip()
        duty = C.clean_text(p.get("description"))
        req = C.clean_text(p.get("requirement"))
        jd = duty if not req else f"{duty}\n\n【任职要求】\n{req}"
        locs = p.get("workLocations") or []
        cats = p.get("categories") or []
        pub = p.get("publishTime")
        pos_url = p.get("positionUrl") or ""
        if pos_url.startswith("/") and base:
            pos_url = base + pos_url
        recs.append({
            "source": source,
            "source_job_id": str(p.get("id") or ""),
            "url": pos_url or base,
            "detail_domain": base.split("//")[-1].split("/")[0] if base else "",
            "title_raw": C.clean_text(name),
            "company": company, "company_tier": "bigtech" if company in ("阿里巴巴", "蚂蚁集团") else "ai_startup",
            "city": "/".join(str(x) for x in locs if x), "country": "中国",
            "salary_raw": "", "salary_min_k": None, "salary_max_k": None,
            "salary_months": None,
            "experience_raw": C.clean_text(p.get("experience")),
            "experience_min_years": C.extract_experience(C.clean_text(p.get("experience"))),
            "education": C.clean_text(p.get("degree")),
            "department": C.clean_text(p.get("department") or (cats[0] if cats else "")),
            "team": "/".join(str(x) for x in cats if x),
            "jd_raw": jd, "jd_text": jd,
            "jd_completeness": "full" if req else "responsibility_only",
            "posted_at": C.parse_ts(pub) if pub else "",
            "updated_at": C.parse_ts(p.get("modifyTime")) if p.get("modifyTime") else "",
            "fetched_at": fetched_at,
        })
    return recs


async def collect_alibaba(pg, site, keywords):
    from urllib.parse import quote
    bodies = []

    async def on_resp(r):
        if "/position/search" in r.url:
            try:
                bodies.append(await r.text())
            except Exception:
                pass

    pg.on("response", on_resp)
    for kw in keywords:
        url = f"{site['url']}?search={quote(kw)}"
        try:
            await pg.goto(url, wait_until="networkidle", timeout=35000)
            await pg.wait_for_timeout(3000)
        except Exception:
            pass
    recs = []
    seen = set()
    for body in bodies:
        for r in parse_alibaba(body, "", NOW):
            if r["source_job_id"] in seen:
                continue
            seen.add(r["source_job_id"])
            recs.append(r)
    return recs


async def collect_antgroup(pg, site, keywords):
    from urllib.parse import quote
    bodies = []

    async def on_resp(r):
        if "/social/position/search" in r.url:
            try:
                bodies.append(await r.text())
            except Exception:
                pass

    pg.on("response", on_resp)
    for kw in keywords:
        url = f"{site['url']}?search={quote(kw)}"
        try:
            await pg.goto(url, wait_until="networkidle", timeout=35000)
            await pg.wait_for_timeout(3000)
        except Exception:
            pass
    recs = []
    seen = set()
    for body in bodies:
        for r in parse_alibaba(body, "", NOW, company=site["company"], source=site["key"],
                               base="https://talent.antgroup.com"):
            if r["source_job_id"] in seen:
                continue
            seen.add(r["source_job_id"])
            recs.append(r)
    return recs


async def _visible_job_cards(pg):
    return await pg.evaluate(CARD_JS)


async def _click_job_card(pg, idx: int) -> bool:
    loc = pg.locator('[class*="job-"]')
    cnt = await loc.count()
    k = 0
    for j in range(cnt):
        el = loc.nth(j)
        try:
            txt = (await el.inner_text()).strip()
        except Exception:
            continue
        if not txt or "个职位" in txt:
            continue
        if await el.locator('[class*="job-"]').count() > 0:
            continue
        try:
            box = await el.bounding_box()
        except Exception:
            box = None
        if not box:
            continue
        if k == idx:
            await el.scroll_into_view_if_needed(timeout=5000)
            await el.click(force=True, timeout=6000)
            return True
        k += 1
    return False


async def _scrape_current_list(pg, site, recs, limit=None):
    cards = await _visible_job_cards(pg)
    job_cards = [c for c in cards if not c["category"]]
    n = len(job_cards) if limit is None else min(limit, len(job_cards))
    got = 0
    for i in range(n):
        try:
            if not await _click_job_card(pg, i):
                continue
            await pg.wait_for_timeout(2200)
            body = await pg.evaluate("()=>document.body.innerText")
            rec = parse_moka(body, pg.url, site["company"], site["tier"], NOW)
            if rec:
                recs.append(rec)
                got += 1
            await pg.go_back()
            await pg.wait_for_timeout(1600)
        except Exception as exc:  # noqa: BLE001
            print(f"    card {i} err: {str(exc)[:70]}")
            try:
                await pg.go_back()
                await pg.wait_for_timeout(1200)
            except Exception:
                pass
    return got


async def collect_moka(pg, site, limit=None):
    recs = []
    await pg.goto(site["url"], wait_until="domcontentloaded", timeout=45000)
    await pg.wait_for_timeout(4500)
    cards = await _visible_job_cards(pg)
    has_categories = any(c["category"] for c in cards)
    if has_categories:
        cats = [c for c in cards if c["category"]]
        print(f"  分类页: {len(cats)} 个分类")
        for ci in range(len(cats)):
            try:
                loc = pg.locator('[class*="job-"]')
                cnt = await loc.count()
                target = None
                k = 0
                for j in range(cnt):
                    el = loc.nth(j)
                    txt = (await el.inner_text()).strip()
                    if "个职位" not in txt:
                        continue
                    if await el.locator('[class*="job-"]').count() > 0:
                        continue
                    if k == ci:
                        target = el
                        break
                    k += 1
                if target is None:
                    continue
                await target.scroll_into_view_if_needed(timeout=4000)
                await target.click(force=True, timeout=6000)
                await pg.wait_for_timeout(2500)
                got = await _scrape_current_list(pg, site, recs, limit)
                print(f"    分类 {ci+1}/{len(cats)}: +{got}")
                await pg.go_back()
                await pg.wait_for_timeout(1800)
            except Exception as exc:  # noqa: BLE001
                print(f"    分类 {ci} err: {str(exc)[:70]}")
                try:
                    await pg.goto(site["url"], wait_until="domcontentloaded", timeout=30000)
                    await pg.wait_for_timeout(2500)
                except Exception:
                    pass
    else:
        got = await _scrape_current_list(pg, site, recs, limit)
        print(f"  列表: +{got}")
    return recs


async def run(sources, limit=None):
    all_recs = []
    async with async_playwright() as p:
        browser = await p.chromium.launch(channel="chrome", headless=True)
        for site in sources:
            print(f"[{site['company']}] {site['url']}")
            try:
                ctx = await browser.new_context(
                    user_agent=C.UA_ATSX, locale="zh-CN",
                    viewport={"width": 1440, "height": 900})
                pg = await ctx.new_page()
                if site["adapter"] == "moka":
                    recs = await collect_moka(pg, site, limit)
                elif site["adapter"] == "alibaba":
                    kw_cfg = C.load_yaml("keywords.yml")
                    recs = await collect_alibaba(pg, site, kw_cfg["search"]["keywords"])
                elif site["adapter"] == "antgroup":
                    kw_cfg = C.load_yaml("keywords.yml")
                    recs = await collect_antgroup(pg, site, kw_cfg["search"]["keywords"])
                else:
                    recs = []
                print(f"  -> {len(recs)} 岗位")
                all_recs.extend(recs)
                await ctx.close()
            except Exception as exc:  # noqa: BLE001
                print(f"  源失败: {str(exc)[:100]}")
        await browser.close()
    return all_recs


def tag_and_finalize(recs):
    kw_cfg = C.load_yaml("keywords.yml")
    skills_cfg = C.load_yaml("skills.yml")
    ctx = C.make_tagger(kw_cfg, skills_cfg)
    out = []
    for r in recs:
        r.setdefault("fetch_keyword", "")
        C.tag(r, ctx)
        r["search_keywords"] = ["(render)"]
        r["content_hash"] = C.hashlib.sha256(
            (r["source"] + "|" + r["source_job_id"] + "|" + r["jd_text"]).encode()
        ).hexdigest()[:16]
        r["raw_path"] = f"data/raw/{TODAY}/{r['source']}/"
        out.append(r)
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--sources", nargs="*", default=None)
    ap.add_argument("--limit", type=int, default=None)
    args = ap.parse_args()
    sources = RENDER_SOURCES
    if args.sources:
        sources = [s for s in RENDER_SOURCES if s["key"] in args.sources]
    recs = asyncio.run(run(sources, args.limit))
    recs = tag_and_finalize(recs)
    EXPORT.mkdir(parents=True, exist_ok=True)
    path = EXPORT / "render_jobs.json"
    merged = {}
    if path.exists():
        try:
            for r in json.loads(path.read_text(encoding="utf-8")):
                merged[(r.get("source"), r.get("source_job_id"))] = r
        except Exception:
            pass
    for r in recs:
        merged[(r.get("source"), r.get("source_job_id"))] = r
    all_rows = list(merged.values())
    path.write_text(json.dumps(all_rows, ensure_ascii=False, indent=1), encoding="utf-8")
    print(f"\n渲染采集 本次 {len(recs)} 条, 累计 {len(all_rows)} 条 -> {path}")
    for s in sources:
        n = sum(1 for r in recs if r["company"] == s["company"])
        t = sum(1 for r in recs if r["company"] == s["company"] and r["is_target"])
        print(f"  {s['company']}: {n} 条, 目标 {t}")


if __name__ == "__main__":
    main()
