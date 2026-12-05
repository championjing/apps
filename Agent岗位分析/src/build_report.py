#!/usr/bin/env python3
"""生成自包含 HTML 分析看板。

读取 data/export/jobs.json 与 run_report.json，产出 reports/index.html。
数据内嵌页面，本地双击即可打开，无需服务器、无外部 CDN 依赖。

用法：python3 src/build_report.py
"""

from __future__ import annotations

import json
import re
from collections import Counter
from datetime import datetime, timezone, timedelta
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
EXPORT = ROOT / "data" / "export"
OUT = ROOT / "reports" / "index.html"
NOW = datetime.now(timezone(timedelta(hours=8))).strftime("%Y-%m-%d %H:%M")

FAMILY_LABELS = {
    "agent_app": "Agent 应用开发",
    "llm_app": "LLM 应用开发",
    "ai_platform": "AI 平台 / 工具链",
    "ai_product": "AI 产品（单列）",
    "model_algo": "算法 / 研究（排除）",
    "other": "其他",
}
SOURCE_LABELS = {"tencent": "腾讯", "atsx": "字节跳动"}
JDC_LABELS = {"full": "完整 JD（职责+要求）", "responsibility_only": "仅职责摘要"}


def load(name):
    return json.loads((EXPORT / name).read_text(encoding="utf-8"))


def pct(n, total):
    return round(n / total * 100, 1) if total else 0.0


def top(counter, n=15):
    return [{"name": k, "count": v} for k, v in counter.most_common(n)]


def exp_bucket(row):
    v = row.get("experience_min_years")
    if v in (None, ""):
        return "未标注"
    v = float(v)
    if v < 1:
        return "应届 / 1 年内"
    if v < 3:
        return "1–2 年"
    if v < 6:
        return "3–5 年"
    if v < 10:
        return "6–9 年"
    return "10 年以上"


def main():
    rows = load("jobs.json")
    report = load("run_report.json")
    targets = [r for r in rows if r["is_target"]]
    total = len(rows)
    n_target = len(targets)

    skill_counter = Counter()
    skill_by_jdc = {"full": Counter(), "responsibility_only": Counter()}
    skill_by_family = {}
    for r in targets:
        skills = r.get("skills") or []
        skill_counter.update(skills)
        jdc = r.get("jd_completeness") or "responsibility_only"
        if jdc in skill_by_jdc:
            skill_by_jdc[jdc].update(skills)
        fam = r.get("job_family") or "other"
        skill_by_family.setdefault(fam, Counter()).update(skills)

    family_all = Counter(r["job_family"] for r in rows)
    family_target = Counter(r["job_family"] for r in targets)
    city_target = Counter(r["city"] for r in targets if r["city"])
    company_target = Counter(r["company"] for r in targets)
    exp_target = Counter(exp_bucket(r) for r in targets)
    source_all = Counter(r["source"] for r in rows)
    edu_target = Counter(r["education"] or "未标注" for r in targets)

    runs = report["runs"]
    l1 = sum(int(x["interface_total"] or 0) for x in runs)
    l2 = report["summary"]["title_filtered_jobs"]
    l3 = n_target

    jobs = []
    for r in targets:
        jd = r.get("jd_text") or ""
        jobs.append({
            "t": r["title_raw"], "c": r["company"], "city": r["city"] or "未标注",
            "fam": r["job_family"], "exp": r["experience_raw"] or "未标注",
            "edu": r["education"] or "未标注", "src": r["source"],
            "score": r["match_score"], "skills": r.get("skills") or [],
            "jdc": r["jd_completeness"], "posted": r.get("posted_at") or "",
            "jd": jd[:1000] + ("…（已截断，完整原文见数据库 / 原始链接）" if len(jd) > 1000 else ""),
            "url": r["url"],
        })
    jobs.sort(key=lambda x: (-x["score"], x["c"], x["t"]))
    jobs_cap = 1500
    jobs_truncated = len(jobs) > jobs_cap
    jobs = jobs[:jobs_cap]

    salary_refs = [
        {"source": "BOSS 直聘 Q3 报告（转引）", "scope": "智能体应用开发工程师平均月薪", "value": "3.2 万元"},
        {"source": "脉脉高聘智库（转引）", "scope": "2026 年 1–7 月新发 AI 岗位平均月薪", "value": "6.316 万元"},
        {"source": "亨德森《中国 AI 大模型人才报告 2026》", "scope": "AI 应用开发工程师 P50 / P75 / P90 年薪", "value": "45 / 60 / 80 万元"},
        {"source": "职坐标（转引）", "scope": "按经验分层月薪", "value": "初级 15–25K；中级 25–45K；高级 45–80K"},
    ]

    payload = {
        "meta": {
            "generated_at": NOW, "scope": report["config"]["scope"],
            "keywords": report["config"]["keywords"],
            "heat_only": report["config"]["heat_only"],
            "max_pages": report["config"]["max_pages"],
            "db_path": "data/jobs.db", "csv_path": "data/export/jobs.csv",
        },
        "kpi": {
            "unique": total, "title_filtered": l2, "target": n_target,
            "companies": len({r["company"] for r in rows}),
            "cities": len({r["city"] for r in rows if r["city"]}),
            "skills": len(skill_counter),
            "workday": report["summary"]["workday_redirect_jobs"],
            "salary_pct": report["summary"]["salary_field_coverage_pct"],
        },
        "funnel": {"l1": l1, "l2": l2, "l3": n_target},
        "runs": runs,
        "skills": [{"name": k, "count": v, "pct": pct(v, n_target)}
                   for k, v in skill_counter.most_common(30)],
        "skills_by_jdc": {
            key: [{"name": k, "count": v, "pct": pct(v, max(1, sum(1 for r in targets if r["jd_completeness"] == key)))}
                  for k, v in c.most_common(14)]
            for key, c in skill_by_jdc.items()
        },
        "skills_by_family": {
            fam: [{"name": k, "count": v, "pct": pct(v, family_target.get(fam, 0))}
                  for k, v in c.most_common(10)]
            for fam, c in sorted(skill_by_family.items(), key=lambda x: -family_target.get(x[0], 0))
        },
        "families": [{"key": k, "label": FAMILY_LABELS.get(k, k),
                      "all": family_all.get(k, 0), "target": family_target.get(k, 0)}
                     for k in sorted(family_all, key=lambda k: -family_all[k])],
        "cities": top(city_target, 15),
        "companies": top(company_target, 15),
        "experience": [{"name": k, "count": v} for k, v in exp_target.most_common()],
        "education": [{"name": k, "count": v} for k, v in edu_target.most_common()],
        "sources": [{"name": SOURCE_LABELS.get(k, k), "count": v} for k, v in source_all.items()],
        "jobs": jobs,
        "jobs_truncated": jobs_truncated,
        "jobs_cap": jobs_cap,
        "salary_refs": salary_refs,
        "quality": {
            "field_coverage": report["field_coverage_pct"],
            "adapted": report["sources"]["adapted"],
            "registered_only": report["sources"]["registered_only"],
            "notes": report["notes"],
            "truncated_runs": sum(1 for x in runs if x["truncated"]),
            "runs_total": len(runs),
        },
    }

    data_json = json.dumps(payload, ensure_ascii=False, separators=(",", ":"))
    data_json = data_json.replace("</", "<\\/").replace("<!--", "<\\!--")

    html = TEMPLATE.replace("__PAYLOAD__", data_json).replace("__TITLE__", "Agent / AI 应用开发岗位分析看板")
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(html, encoding="utf-8")
    print(f"已生成 {OUT}  ({OUT.stat().st_size / 1024:.0f} KB)")
    print(f"岗位 {total} 条 | 目标 {n_target} 条 | 清单内嵌 {len(jobs)} 条 | 技能 {len(skill_counter)} 个")


TEMPLATE = r"""<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>__TITLE__</title>
<style>
:root{--bg:#fff;--fg:#1c1c1a;--muted:#6b6b66;--line:#e6e5e0;--soft:#f7f7f4;--blue:#185FA5;--blue-soft:#E6F1FB;--teal:#0F6E56;--teal-soft:#E1F5EE;--amber:#BA7517;--amber-soft:#FAEEDA;--red:#A32D2D;}
*{box-sizing:border-box}
body{margin:0;background:var(--bg);color:var(--fg);font:14px/1.6 system-ui,-apple-system,"PingFang SC","Microsoft YaHei",sans-serif}
.wrap{max-width:1120px;margin:0 auto;padding:0 24px 72px}
header{padding:40px 0 24px;border-bottom:1px solid var(--line)}
h1{margin:0 0 8px;font-size:26px;font-weight:600;letter-spacing:-.3px}
.sub{color:var(--muted);font-size:13px}
nav{position:sticky;top:0;background:var(--bg);border-bottom:1px solid var(--line);z-index:5;display:flex;gap:22px;overflow-x:auto;padding:12px 0;font-size:13px}
nav a{color:var(--muted);text-decoration:none;white-space:nowrap}
nav a:hover{color:var(--blue)}
section{padding-top:38px}
h2{font-size:18px;font-weight:600;margin:0 0 6px}
h3{font-size:14px;font-weight:600;margin:26px 0 12px}
.desc{color:var(--muted);font-size:13px;margin:0 0 20px}
.kpis{display:grid;grid-template-columns:repeat(auto-fit,minmax(160px,1fr));gap:12px}
.kpi{border:1px solid var(--line);border-radius:10px;padding:16px 18px;background:var(--soft)}
.kpi .n{font-size:26px;font-weight:600;line-height:1.2}
.kpi .l{font-size:12px;color:var(--muted);margin-top:4px}
.funnel{display:grid;grid-template-columns:repeat(3,1fr);gap:12px;margin-top:16px}
.funnel .step{border:1px solid var(--line);border-radius:10px;padding:16px}
.funnel .lv{font-size:12px;color:var(--blue);font-weight:600}
.funnel .n{font-size:24px;font-weight:600;margin:6px 0}
.funnel .d{font-size:12px;color:var(--muted)}
.note{background:var(--amber-soft);border:1px solid #f0dcb4;border-radius:8px;padding:12px 14px;font-size:13px;color:#633806;margin:16px 0}
.grid2{display:grid;grid-template-columns:1fr 1fr;gap:24px}
.card{border:1px solid var(--line);border-radius:10px;padding:18px}
.bars{display:flex;flex-direction:column;gap:9px}
.bar-row{display:grid;grid-template-columns:150px 1fr 54px;align-items:center;gap:10px;font-size:12px}
.bar-row .name{overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.track{height:9px;background:var(--soft);border-radius:5px;overflow:hidden}
.track span{display:block;height:100%;background:var(--blue);border-radius:5px}
.track.teal span{background:var(--teal)}
.track.amber span{background:var(--amber)}
.bar-row .v{text-align:right;color:var(--muted);font-variant-numeric:tabular-nums}
table{width:100%;border-collapse:collapse;font-size:13px}
th,td{text-align:left;padding:9px 10px;border-bottom:1px solid var(--line);vertical-align:top}
th{font-weight:600;color:var(--muted);font-size:12px;background:var(--soft)}
tbody tr:nth-child(even){background:#fbfbf9}
td.num{text-align:right;font-variant-numeric:tabular-nums}
.tag{display:inline-block;border:1px solid var(--line);border-radius:5px;padding:1px 6px;margin:2px 3px 2px 0;font-size:11px;color:var(--muted);background:#fff}
.tag.f{background:var(--blue-soft);border-color:#c9dff5;color:#0C447C}
.pill{display:inline-block;border-radius:5px;padding:2px 8px;font-size:11px;font-weight:600}
.pill.agent_app{background:var(--teal-soft);color:var(--teal)}
.pill.llm_app{background:var(--blue-soft);color:var(--blue)}
.pill.ai_platform{background:var(--amber-soft);color:var(--amber)}
.pill.ai_product,.pill.model_algo,.pill.other{background:var(--soft);color:var(--muted)}
.controls{display:flex;flex-wrap:wrap;gap:10px;margin:14px 0}
.controls input,.controls select{border:1px solid var(--line);border-radius:7px;padding:8px 10px;font:inherit;font-size:13px;background:#fff;color:var(--fg)}
.controls input{min-width:260px;flex:1}
.count{font-size:12px;color:var(--muted);margin:10px 0}
.job-title{font-weight:600;color:var(--fg);cursor:pointer}
.job-title:hover{color:var(--blue)}
.jd{display:none;padding:12px 14px;background:var(--soft);border-radius:8px;white-space:pre-wrap;font-size:12px;line-height:1.7;max-height:320px;overflow:auto;margin:8px 0}
.jd.open{display:block}
.jd-meta{font-size:11px;color:var(--muted);margin-bottom:6px}
a.ext{color:var(--blue);text-decoration:none}
a.ext:hover{text-decoration:underline}
.pager{display:flex;gap:10px;align-items:center;justify-content:center;margin:18px 0;font-size:13px}
.pager button{border:1px solid var(--line);background:#fff;border-radius:7px;padding:7px 14px;font:inherit;cursor:pointer}
.pager button:disabled{opacity:.4;cursor:default}
.foot{margin-top:48px;padding-top:20px;border-top:1px solid var(--line);font-size:12px;color:var(--muted)}
.small{font-size:12px;color:var(--muted)}
code{background:var(--soft);border-radius:4px;padding:1px 5px;font-size:12px}
@media(max-width:760px){.grid2{grid-template-columns:1fr}.funnel{grid-template-columns:1fr}.bar-row{grid-template-columns:110px 1fr 48px}.wrap{padding:0 14px 48px}}
</style>
</head>
<body>
<div class="wrap">
<header>
<h1>Agent / AI 应用开发岗位分析看板</h1>
<div class="sub" id="subtitle"></div>
</header>
<nav>
<a href="#overview">概览</a><a href="#skills">技能要求</a><a href="#dist">分布</a><a href="#jobs">岗位清单</a><a href="#salary">薪资</a><a href="#quality">数据质量</a>
</nav>

<section id="overview">
<h2>概览</h2>
<p class="desc" id="scopeDesc"></p>
<div class="kpis" id="kpis"></div>
<h3>招聘数量三层口径</h3>
<div class="funnel" id="funnel"></div>
<div class="note" id="funnelNote"></div>
<h3>关键词检索明细</h3>
<div class="card" style="overflow-x:auto"><table id="runsTable"></table></div>
<p class="small" style="margin-top:10px">接口「总数」为关键词全文检索命中数，同一岗位可被多个关键词命中，因此各行相加会重复；每个关键词最多采集 <span id="maxPages"></span> 页。</p>
</section>

<section id="skills">
<h2>技能要求</h2>
<p class="desc" id="skillDesc"></p>
<div class="grid2">
<div class="card"><h3 style="margin-top:0">目标岗位技能词频 Top 30</h3><div class="bars" id="skillBars"></div></div>
<div class="card"><h3 style="margin-top:0">岗位族分布（全部 / 目标）</h3><div class="bars" id="familyBars"></div></div>
</div>
<h3>按 JD 完整度分层（腾讯仅职责，字节含职责 + 任职要求）</h3>
<div class="grid2">
<div class="card"><h3 style="margin-top:0;color:var(--amber)">仅职责摘要 · 腾讯</h3><div class="bars" id="jdcShort"></div></div>
<div class="card"><h3 style="margin-top:0;color:var(--teal)">完整 JD · 字节</h3><div class="bars" id="jdcFull"></div></div>
</div>
<h3>各岗位族的高频技能</h3>
<div class="grid2" id="familySkills"></div>
</section>

<section id="dist">
<h2>分布</h2>
<p class="desc">以下均基于目标岗位集（L3 口径）。</p>
<div class="grid2">
<div class="card"><h3 style="margin-top:0">城市 Top 15</h3><div class="bars" id="cityBars"></div></div>
<div class="card"><h3 style="margin-top:0">公司</h3><div class="bars" id="companyBars"></div></div>
<div class="card"><h3 style="margin-top:0">经验门槛</h3><div class="bars" id="expBars"></div></div>
<div class="card"><h3 style="margin-top:0">学历标注</h3><div class="bars" id="eduBars"></div></div>
</div>
</section>

<section id="jobs">
<h2>岗位清单</h2>
<p class="desc">点击岗位名展开 JD 摘要；完整原文见 <code>data/jobs.db</code> 或原始链接。</p>
<div class="controls">
<input type="search" id="q" placeholder="搜索岗位名 / 公司 / 技能 / JD">
<select id="fFam"><option value="">全部岗位族</option></select>
<select id="fCompany"><option value="">全部公司</option></select>
<select id="fCity"><option value="">全部城市</option></select>
<select id="fSrc"><option value="">全部来源</option></select>
<select id="fSort"><option value="score">按匹配度</option><option value="company">按公司</option><option value="city">按城市</option><option value="skills">按技能数</option></select>
</div>
<div class="count" id="jobCount"></div>
<div class="card" style="overflow-x:auto"><table id="jobTable"></table></div>
<div class="pager"><button id="prev">上一页</button><span id="pageInfo"></span><button id="next">下一页</button></div>
</section>

<section id="salary">
<h2>薪资水平</h2>
<div class="note"><strong>官方源薪资字段可得率 0%。</strong>腾讯与字节的公开接口都不返回薪资，因此本页无法给出基于官方岗位库的分位数。薪资需通过 <code>data/p0/salary_sample_template.csv</code> 人工子样本单独统计，且必须与岗位数分开表述。</div>
<h3>公开研报口径对照（仅作交叉校验，不作为结论）</h3>
<div class="card"><table id="salaryTable"></table></div>
<p class="small" style="margin-top:12px">口径差异来自样本构成、统计时点、是否含股票与奖金。建议：固定关键词与城市手工记录 100–200 条，单独出分位表，标注样本量与来源偏差；分组样本少于 30 条时不发布该组中位数。</p>
</section>

<section id="quality">
<h2>数据质量与合规</h2>
<div class="grid2">
<div class="card"><h3 style="margin-top:0">字段覆盖率</h3><div class="bars" id="coverageBars"></div></div>
<div class="card"><h3 style="margin-top:0">数据源状态</h3><div id="sourceStatus"></div></div>
</div>
<h3>采集口径说明</h3>
<div class="card"><ul id="notes" style="margin:0;padding-left:20px"></ul></div>
<h3>合规边界</h3>
<div class="card small">仅采集企业公开发布的职位信息；不含招聘者姓名、联系方式、简历数据。未绕过登录墙、验证码、动态签名；第三方招聘平台不接入自动化抓取。原始响应快照保留 90 天，数据仅用于本地研究，不二次分发。</div>
</section>

<div class="foot" id="foot"></div>
</div>

<script type="application/json" id="payload">__PAYLOAD__</script>
<script>
const D = JSON.parse(document.getElementById('payload').textContent);
const $ = id => document.getElementById(id);
const esc = s => { const d=document.createElement('div'); d.textContent = s==null?'':String(s); return d.innerHTML; };
const FAM = Object.fromEntries(D.families.map(x=>[x.key,x.label]));
const SRC = {tencent:'腾讯',atsx:'字节跳动'};
const PAGE = 40;
let page = 0, filtered = D.jobs.slice();

$('subtitle').textContent = `生成时间 ${D.meta.generated_at} · 范围 ${D.meta.scope} · 关键词 ${D.meta.keywords.join(' / ')}（其中 ${D.meta.heat_only.join('、')} 仅作热度指标）`;
$('scopeDesc').textContent = `本轮已接入 ${D.quality.adapted.length} 个官方数据源，登记待接入 ${D.quality.registered_only.length} 家。原始快照、结构化库、CSV/JSON 导出均已落盘。`;
$('maxPages').textContent = D.meta.max_pages;

const kpis = [
 ['去重岗位总数', D.kpi.unique, '跨关键词、跨源去重后'],
 ['目标岗位数', D.kpi.target, 'L3 口径，纳入分析'],
 ['标题过滤数', D.kpi.title_filtered, 'L2 口径'],
 ['覆盖公司', D.kpi.companies, '已接入数据源'],
 ['覆盖城市', D.kpi.cities, '全部岗位'],
 ['技能标签数', D.kpi.skills, '目标岗位命中'],
 ['Workday 分流', D.kpi.workday, '腾讯自有投递系统'],
 ['薪资字段覆盖', D.kpi.salary_pct + '%', '官方源不可得'],
];
$('kpis').innerHTML = kpis.map(x=>`<div class="kpi"><div class="n">${x[1]}</div><div class="l">${x[0]} · ${esc(x[2])}</div></div>`).join('');

$('funnel').innerHTML = [
 ['L1 检索命中数', D.funnel.l1, '各关键词接口自报总数之和，跨词重叠未去重，仅作热度'],
 ['L2 标题过滤数', D.funnel.l2, '标题命中核心词，剔除明显非目标'],
 ['L3 目标岗位数', D.funnel.l3, '再按岗位族与国内城市过滤、跨源去重，对外统一使用'],
].map((x,i)=>`<div class="step"><div class="lv">${x[0]}</div><div class="n">${x[1].toLocaleString()}</div><div class="d">${esc(x[2])}</div></div>`).join('');
$('funnelNote').innerHTML = `<strong>口径提醒：</strong>L1 里同一岗位会被多个关键词重复命中，L1 到 L2 的落差主要来自全文检索噪声（例如字节 <code>AI应用</code> 命中 2554 条，绝大多数只是 JD 里出现了这个词）。招聘数量请以 L3 为准。`;

$('runsTable').innerHTML = '<thead><tr><th>数据源</th><th>关键词</th><th class="num">接口总数</th><th class="num">实抓</th><th class="num">页数</th><th class="num">差额</th><th>截断</th></tr></thead><tbody>' +
 D.runs.map(r=>`<tr><td>${esc(SRC[r.source]||r.source)}</td><td>${esc(r.keyword)}</td><td class="num">${(r.interface_total||0).toLocaleString()}</td><td class="num">${r.fetched}</td><td class="num">${r.pages}</td><td class="num">${(r.interface_total||0)-r.fetched}</td><td>${r.truncated?'<span style="color:var(--amber)">是</span>':'否'}</td></tr>`).join('') + '</tbody>';

function bars(el, items, opts={}){
 const max = Math.max(1,...items.map(x=>x.count!=null?x.count:x.value));
 const tone = opts.tone||'';
 el.innerHTML = items.map(x=>{
   const v = x.count!=null?x.count:x.value;
   const label = x.pct!=null?`${x.pct}%`:`${v}`;
   return `<div class="bar-row"><div class="name" title="${esc(x.name)}">${esc(x.name)}</div><div class="track ${tone}"><span style="width:${(v/max*100).toFixed(1)}%"></span></div><div class="v">${esc(label)}</div></div>`;
 }).join('') || '<p class="small">暂无数据</p>';
}
$('skillDesc').textContent = `基于 ${D.kpi.target} 条目标岗位统计，短词使用词边界正则（避免 ES / Go / API 误匹配）。占比 = 命中该词的岗位数 / 目标岗位数。`;
bars($('skillBars'), D.skills);
$('familyBars').innerHTML = D.families.map(x=>{
 const max=Math.max(1,...D.families.map(y=>y.all));
 return `<div class="bar-row"><div class="name">${esc(x.label)}</div><div class="track"><span style="width:${(x.all/max*100).toFixed(1)}%"></span></div><div class="v">${x.all} / ${x.target}</div></div>`;
}).join('');
bars($('jdcShort'), D.skills_by_jdc.responsibility_only, {tone:'amber'});
bars($('jdcFull'), D.skills_by_jdc.full, {tone:'teal'});
$('familySkills').innerHTML = Object.entries(D.skills_by_family).filter(([k,v])=>['agent_app','llm_app','ai_platform'].includes(k) && v.length).slice(0,4).map(([k,v])=>{
 const mx = Math.max(1,...v.map(y=>y.count));
 return `<div class="card"><h3 style="margin-top:0">${esc(FAM[k]||k)}</h3><div class="bars">${v.map(x=>`<div class="bar-row"><div class="name">${esc(x.name)}</div><div class="track"><span style="width:${(x.count/mx*100).toFixed(1)}%"></span></div><div class="v">${x.pct}%</div></div>`).join('')}</div></div>`;
}).join('');

bars($('cityBars'), D.cities);
bars($('companyBars'), D.companies, {tone:'teal'});
bars($('expBars'), D.experience, {tone:'amber'});
bars($('eduBars'), D.education);

$('salaryTable').innerHTML = '<thead><tr><th>来源</th><th>口径</th><th>数值</th></tr></thead><tbody>' + D.salary_refs.map(x=>`<tr><td>${esc(x.source)}</td><td>${esc(x.scope)}</td><td>${esc(x.value)}</td></tr>`).join('') + '</tbody>';

const cov = Object.entries(D.quality.field_coverage).map(([k,v])=>({name:k,count:v,pct:v}));
$('coverageBars').innerHTML = cov.map(x=>`<div class="bar-row"><div class="name">${esc(x.name)}</div><div class="track ${x.count===0?'amber':''}"><span style="width:${Math.max(0,x.count)}%"></span></div><div class="v">${x.count}%</div></div>`).join('');
$('sourceStatus').innerHTML = `<p><strong>已接入 ${D.quality.adapted.length} 个：</strong>${D.quality.adapted.map(x=>esc(x.name)+'（'+esc(x.adapter)+'）').join('、')}</p><p class="small"><strong>登记待接入 ${D.quality.registered_only.length} 家：</strong>${D.quality.registered_only.map(esc).join('、')}</p><p class="small">截断关键词组 ${D.quality.truncated_runs} / ${D.quality.runs_total}；这些组仍有未采集结果，L3 数量是样本内统计，不是全站普查。</p>`;
$('notes').innerHTML = D.quality.notes.map(x=>`<li>${esc(x)}</li>`).join('');
$('foot').textContent = `数据文件：${D.meta.db_path} · ${D.meta.csv_path} · data/export/jobs.json · data/export/run_report.json。本页为自包含静态文件，数据已内嵌，可离线查看。`;

function fillSelect(el, values, labelOf){
 values.forEach(v=>{const o=document.createElement('option');o.value=v;o.textContent=labelOf?labelOf(v):v;el.appendChild(o);});
}
fillSelect($('fFam'), [...new Set(D.jobs.map(j=>j.fam))], v=>FAM[v]||v);
fillSelect($('fCompany'), [...new Set(D.jobs.map(j=>j.c))].sort());
fillSelect($('fCity'), [...new Set(D.jobs.map(j=>j.city))].sort());
fillSelect($('fSrc'), [...new Set(D.jobs.map(j=>j.src))], v=>SRC[v]||v);

function apply(){
 const q=$('q').value.trim().toLowerCase();
 const fam=$('fFam').value, com=$('fCompany').value, city=$('fCity').value, src=$('fSrc').value;
 filtered = D.jobs.filter(j=>{
   if(fam && j.fam!==fam) return false;
   if(com && j.c!==com) return false;
   if(city && j.city!==city) return false;
   if(src && j.src!==src) return false;
   if(q){ const hay=[j.t,j.c,j.city,j.jd,(j.skills||[]).join(' ')].join(' ').toLowerCase(); if(!hay.includes(q)) return false; }
   return true;
 });
 const sort=$('fSort').value;
 const cmp={score:(a,b)=>b.score-a.score,company:(a,b)=>a.c.localeCompare(b.c)||a.t.localeCompare(b.t),city:(a,b)=>a.city.localeCompare(b.city),skills:(a,b)=>(b.skills||[]).length-(a.skills||[]).length}[sort];
 filtered.sort(cmp);
 page=0; render();
}
function render(){
 const start=page*PAGE, slice=filtered.slice(start,start+PAGE);
 $('jobCount').textContent = `共 ${filtered.length} 条目标岗位${D.jobs_truncated?`（清单内嵌前 ${D.jobs_cap} 条，其余见数据库）`:''}，当前显示 ${start+1}–${Math.min(start+PAGE,filtered.length)} 条`;
 $('jobTable').innerHTML = '<thead><tr><th style="min-width:280px">岗位</th><th>公司</th><th>城市</th><th>岗位族</th><th>经验</th><th class="num">匹配分</th><th>技能标签</th><th>来源</th></tr></thead><tbody>' +
 slice.map((j,i)=>`<tr>
   <td><div class="job-title" data-i="${start+i}">${esc(j.t)}</div><div class="jd" id="jd-${start+i}"><div class="jd-meta">${esc(SRC[j.src]||j.src)} · ${esc(j.city)} · ${esc(j.exp)} · ${j.jdc==='full'?'完整 JD':'仅职责摘要'} · ${esc(j.posted||'发布日期未标注')} · <a class="ext" href="${esc(j.url)}" target="_blank" rel="noopener">打开原始链接</a></div>${esc(j.jd)}</div></td>
   <td>${esc(j.c)}</td><td>${esc(j.city)}</td>
   <td><span class="pill ${esc(j.fam)}">${esc(FAM[j.fam]||j.fam)}</span></td>
   <td>${esc(j.exp)}</td><td class="num">${j.score}</td>
   <td>${(j.skills||[]).slice(0,6).map(s=>`<span class="tag f">${esc(s)}</span>`).join('')}${(j.skills||[]).length>6?`<span class="tag">+${j.skills.length-6}</span>`:''}</td>
   <td>${esc(SRC[j.src]||j.src)}</td></tr>`).join('') + '</tbody>';
 document.querySelectorAll('.job-title').forEach(el=>el.addEventListener('click',()=>{
   const box=$('jd-'+el.dataset.i); if(box) box.classList.toggle('open');
 }));
 $('pageInfo').textContent = `${page+1} / ${Math.max(1,Math.ceil(filtered.length/PAGE))}`;
 $('prev').disabled = page===0;
 $('next').disabled = start+PAGE>=filtered.length;
}
['q','fFam','fCompany','fCity','fSrc','fSort'].forEach(id=>$(id).addEventListener('input',apply));
$('prev').addEventListener('click',()=>{if(page>0){page--;render();}});
$('next').addEventListener('click',()=>{if((page+1)*PAGE<filtered.length){page++;render();}});
render();
</script>
</body>
</html>
"""


if __name__ == "__main__":
    main()
