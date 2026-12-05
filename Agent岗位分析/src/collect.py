#!/usr/bin/env python3
"""Agent / AI 应用开发岗位采集器（P1）。

零第三方依赖：仅用 Python 标准库 + PyYAML（读取 config/*.yml）。
数据源：腾讯 careers.tencent.com 公开 Query 接口、字节飞书招聘 ATSX 公开接口。
产物：原始响应快照、SQLite、CSV、JSON、run_report.json。

用法：
    python3 src/collect.py
    python3 src/collect.py --max-pages 2      # 快速回归
"""

from __future__ import annotations

import argparse
import csv
import hashlib
import json
import random
import re
import sqlite3
import sys
import time
import urllib.parse
import urllib.request
from datetime import datetime, timedelta, timezone
from pathlib import Path

try:
    import yaml
except ImportError:
    sys.exit("缺少 PyYAML：请在本项目虚拟环境内安装，或改用 config/*.json")

ROOT = Path(__file__).resolve().parent.parent
CONFIG = ROOT / "config"
DATA = ROOT / "data"
EXPORT = DATA / "export"
TODAY = datetime.now().strftime("%Y-%m-%d")
RAW = DATA / "raw" / TODAY
NOW = datetime.now(timezone(timedelta(hours=8))).isoformat(timespec="seconds")

UA_GENERIC = "AgentJobResearch/1.0 (local market study; no personal data)"
UA_ATSX = (
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
)

TENCENT_API = "https://careers.tencent.com/tencentcareer/api/post/Query"
ATSX_API = "https://jobs.bytedance.com/api/v1/search/job/posts"
ATSX_REFERER = "https://jobs.bytedance.com/experienced/position"
MEITUAN_API = "https://zhaopin.meituan.com/api/official/job/getJobList"
XHS_API = "https://job.xiaohongshu.com/websiterecruit/position/pageQueryPosition"
DIDI_API = "https://talent.didiglobal.com/recruit-portal-service/api/job/front/list"
BAIDU_API = "https://talent.baidu.com/httservice/getPostListNew"
NETEASE_API = "https://hr.163.com/api/hr163/position/queryPage"
JD_API = "https://zhaopin.jd.com/web/job/job_list"
BEISEN_API = "https://iflytek.zhiye.com/api/Jobad/GetJobAdPageList"
BEISEN_PORTAL = "1b6b9434-9706-4b1d-b6ba-e3fac99831f0"
XIAOMI_API = "https://hr.xiaomi.com/website/api/agent/searchJobPage"
WORKDAY_WHITELIST = "tencent.wd1.myworkdayjobs.com"

FIELDS = [
    "source", "source_job_id", "url", "detail_domain", "title_raw", "company",
    "company_tier", "city", "country", "salary_raw", "salary_min_k",
    "salary_max_k", "salary_months", "experience_raw", "experience_min_years",
    "education", "department", "team", "jd_raw", "jd_text", "jd_completeness",
    "posted_at", "updated_at", "fetched_at", "skills", "job_family",
    "is_target", "match_score", "count_scope", "content_hash", "raw_path",
    "search_keywords",
]


def load_yaml(name: str) -> dict:
    with (CONFIG / name).open(encoding="utf-8") as f:
        return yaml.safe_load(f)


def clean_text(value) -> str:
    if not value:
        return ""
    text = re.sub(r"<[^>]+>", " ", str(value))
    text = text.replace("&nbsp;", " ").replace("&amp;", "&")
    text = re.sub(r"[ \t\r]+", " ", text)
    text = re.sub(r"\n{3,}", "\n\n", text)
    return text.strip()


def slug(text: str) -> str:
    safe = re.sub(r"[^A-Za-z0-9_-]", "", text)
    return (safe[:12] or "kw") + "_" + hashlib.md5(text.encode()).hexdigest()[:6]


def request_json(url: str, *, method="GET", body=None, headers=None, retries=2):
    payload = None
    if body is not None:
        payload = json.dumps(body, ensure_ascii=False).encode("utf-8")
    hdr = {"Accept": "application/json", "User-Agent": UA_GENERIC}
    if body is not None:
        hdr["Content-Type"] = "application/json"
    if headers:
        hdr.update(headers)
    last = None
    for attempt in range(retries + 1):
        try:
            req = urllib.request.Request(url, data=payload, method=method, headers=hdr)
            with urllib.request.urlopen(req, timeout=25) as resp:
                raw = resp.read()
            return json.loads(raw.decode("utf-8", "replace")), raw
        except Exception as exc:  # noqa: BLE001
            last = exc
            if attempt < retries:
                time.sleep(1.2 * (attempt + 1))
    raise RuntimeError(f"请求失败 {url}: {last}")


def request_form(url: str, form: dict, *, headers=None, retries=2):
    payload = urllib.parse.urlencode(form).encode("utf-8")
    hdr = {"Accept": "application/json", "User-Agent": UA_GENERIC,
           "Content-Type": "application/x-www-form-urlencoded"}
    if headers:
        hdr.update(headers)
    last = None
    for attempt in range(retries + 1):
        try:
            req = urllib.request.Request(url, data=payload, method="POST", headers=hdr)
            with urllib.request.urlopen(req, timeout=25) as resp:
                raw = resp.read()
            return json.loads(raw.decode("utf-8", "replace")), raw
        except Exception as exc:  # noqa: BLE001
            last = exc
            if attempt < retries:
                time.sleep(1.2 * (attempt + 1))
    raise RuntimeError(f"请求失败 {url}: {last}")


def save_raw(source: str, name: str, raw: bytes) -> str:
    folder = RAW / source
    folder.mkdir(parents=True, exist_ok=True)
    path = folder / name
    path.write_bytes(raw)
    return str(path.relative_to(ROOT))


def parse_cn_date(value) -> str:
    if not value:
        return ""
    m = re.search(r"(\d{4})年(\d{1,2})月(\d{1,2})日", str(value))
    if m:
        return f"{int(m.group(1)):04d}-{int(m.group(2)):02d}-{int(m.group(3)):02d}"
    return str(value)[:10]


def parse_ts(value) -> str:
    if not value:
        return ""
    try:
        num = float(value)
        if num > 1e11:
            num /= 1000.0
        return datetime.fromtimestamp(num, timezone(timedelta(hours=8))).date().isoformat()
    except (ValueError, OSError, OverflowError):
        return str(value)[:10]


def extract_experience(text: str):
    m = re.search(r"(\d+)\s*[-~至]\s*(\d+)\s*年", text)
    if m:
        return float(m.group(1))
    m = re.search(r"(\d+)\s*年以上", text)
    if m:
        return float(m.group(1))
    return None


def extract_education(text: str) -> str:
    for word in ("博士", "硕士", "本科", "大专", "学历不限"):
        if word in text:
            return word
    return ""


def nested_name(value) -> str:
    if isinstance(value, dict):
        return str(value.get("name") or value.get("i18n_name") or "")
    if isinstance(value, list):
        return "/".join(nested_name(v) for v in value if nested_name(v))
    return clean_text(value)


def fetch_tencent(keyword: str, cfg: dict, interval: float, source_cfg: dict | None = None):
    max_pages = cfg["search"]["max_pages"]
    page_size = cfg["search"]["page_size_tencent"]
    posts, total, pages, truncated = [], None, 0, False
    for page in range(1, max_pages + 1):
        params = urllib.parse.urlencode({
            "timestamp": str(int(time.time() * 1000)),
            "keyword": keyword, "pageIndex": str(page),
            "pageSize": str(page_size), "language": "zh-cn",
        })
        data, raw = request_json(TENCENT_API + "?" + params)
        save_raw("tencent", f"{slug(keyword)}_p{page}.json", raw)
        batch = ((data.get("Data") or {}).get("Posts") or [])
        if page == 1:
            total = int((data.get("Data") or {}).get("Count") or 0)
        posts.extend(batch)
        pages = page
        if len(batch) < page_size:
            break
        time.sleep(interval + random.uniform(0, 0.15))
    else:
        truncated = True
    return {
        "source": "tencent", "keyword": keyword, "interface_total": total,
        "fetched": len(posts), "pages": pages, "truncated": truncated,
        "posts": posts,
    }


def fetch_atsx(keyword: str, cfg: dict, interval: float, source_cfg: dict):
    """飞书招聘 ATSX。source_cfg 可覆盖 api / referer，用于字节、MiniMax 等租户。"""
    max_pages = cfg["search"]["max_pages"]
    page_size = cfg["search"]["page_size_atsx"]
    api = source_cfg.get("api") or ATSX_API
    referer = source_cfg.get("referer") or ATSX_REFERER
    src = source_cfg.get("adapter_source") or "atsx"
    posts, total, pages, truncated = [], None, 0, False
    headers = {"User-Agent": UA_ATSX, "Referer": referer}
    for page in range(1, max_pages + 1):
        body = {"keyword": keyword, "limit": page_size,
                "offset": (page - 1) * page_size}
        data, raw = request_json(api, method="POST", body=body, headers=headers)
        save_raw(src, f"{slug(keyword)}_p{page}.json", raw)
        payload = data.get("data") or {}
        batch = payload.get("job_post_list") or []
        if page == 1:
            total = int(payload.get("count") or 0)
        posts.extend(batch)
        pages = page
        if len(batch) < page_size:
            break
        time.sleep(interval + random.uniform(0, 0.15))
    else:
        truncated = True
    return {
        "source": src, "keyword": keyword, "interface_total": total,
        "fetched": len(posts), "pages": pages, "truncated": truncated,
        "posts": posts,
    }


def fetch_meituan(keyword: str, cfg: dict, interval: float, source_cfg: dict):
    max_pages = cfg["search"]["max_pages"]
    page_size = cfg["search"]["page_size_atsx"]
    headers = {"User-Agent": UA_ATSX, "Referer": "https://zhaopin.meituan.com/web/social"}
    posts, total, pages, truncated = [], None, 0, False
    for page in range(1, max_pages + 1):
        body = {
            "page": {"pageNo": page, "pageSize": page_size},
            "jobShareType": "1", "keywords": keyword,
            "cityList": [], "department": [], "jfJgList": [],
            "jobType": [{"code": "3", "subCode": []}],
            "typeCode": [], "specialCode": [],
        }
        data, raw = request_json(MEITUAN_API, method="POST", body=body, headers=headers)
        save_raw("meituan", f"{slug(keyword)}_p{page}.json", raw)
        payload = data.get("data") or {}
        batch = payload.get("list") or []
        if page == 1:
            total = int((payload.get("page") or {}).get("totalCount") or 0)
        posts.extend(batch)
        pages = page
        if len(batch) < page_size:
            break
        time.sleep(interval + random.uniform(0, 0.15))
    else:
        truncated = True
    return {"source": "meituan", "keyword": keyword, "interface_total": total,
            "fetched": len(posts), "pages": pages, "truncated": truncated,
            "posts": posts}


def fetch_xiaohongshu(keyword: str, cfg: dict, interval: float, source_cfg: dict):
    max_pages = cfg["search"]["max_pages"]
    page_size = cfg["search"]["page_size_atsx"]
    headers = {"User-Agent": UA_ATSX, "Referer": "https://job.xiaohongshu.com/social/position"}
    posts, total, pages, truncated = [], None, 0, False
    for page in range(1, max_pages + 1):
        body = {"positionName": keyword, "pageNum": page,
                "pageSize": page_size, "recruitType": "social"}
        data, raw = request_json(XHS_API, method="POST", body=body, headers=headers)
        save_raw("xiaohongshu", f"{slug(keyword)}_p{page}.json", raw)
        payload = data.get("data") or {}
        batch = payload.get("list") or []
        if page == 1:
            total = int(payload.get("total") or 0)
        posts.extend(batch)
        pages = page
        if len(batch) < page_size:
            break
        time.sleep(interval + random.uniform(0, 0.15))
    else:
        truncated = True
    return {"source": "xiaohongshu", "keyword": keyword, "interface_total": total,
            "fetched": len(posts), "pages": pages, "truncated": truncated,
            "posts": posts}


def fetch_didi(keyword: str, cfg: dict, interval: float, source_cfg: dict):
    max_pages = cfg["search"]["max_pages"]
    page_size = cfg["search"]["page_size_atsx"]
    headers = {"User-Agent": UA_ATSX, "Referer": "https://talent.didiglobal.com/social/list/1"}
    posts, total, pages, truncated = [], None, 0, False
    for page in range(1, max_pages + 1):
        params = urllib.parse.urlencode({
            "jobName": keyword, "page": page, "size": page_size})
        data, raw = request_json(DIDI_API + "?" + params, headers=headers)
        save_raw("didi", f"{slug(keyword)}_p{page}.json", raw)
        payload = data.get("data") or {}
        batch = payload.get("items") or []
        if page == 1:
            total = int(payload.get("total") or 0)
        posts.extend(batch)
        pages = page
        if len(batch) < page_size:
            break
        time.sleep(interval + random.uniform(0, 0.15))
    else:
        truncated = True
    return {"source": "didi", "keyword": keyword, "interface_total": total,
            "fetched": len(posts), "pages": pages, "truncated": truncated,
            "posts": posts}


def fetch_baidu(keyword: str, cfg: dict, interval: float, source_cfg: dict | None = None):
    max_pages = cfg["search"]["max_pages"]
    page_size = 20
    headers = {"User-Agent": UA_ATSX, "Referer": "https://talent.baidu.com/"}
    posts, total, pages, truncated = [], None, 0, False
    for page in range(1, max_pages + 1):
        form = {"recruitType": "SOCIAL", "pageSize": page_size, "keyWord": keyword,
                "curPage": page, "projectType": "", "functionType": "",
                "cityType": "", "socialType": ""}
        data, raw = request_form(BAIDU_API, form, headers=headers)
        save_raw("baidu", f"{slug(keyword)}_p{page}.json", raw)
        payload = data.get("data") or {}
        batch = payload.get("list") or []
        if page == 1:
            total = int(payload.get("total") or 0)
        posts.extend(batch)
        pages = page
        if len(batch) < page_size:
            break
        time.sleep(interval + random.uniform(0, 0.15))
    else:
        truncated = True
    return {"source": "baidu", "keyword": keyword, "interface_total": total,
            "fetched": len(posts), "pages": pages, "truncated": truncated,
            "posts": posts}


def normalize_baidu(post: dict, fetched_at: str, source_cfg: dict | None = None):
    duty = clean_text(post.get("workContent"))
    req = clean_text(post.get("serviceCondition"))
    jd = duty if not req else f"{duty}\n\n【任职要求】\n{req}"
    pid = str(post.get("postId") or post.get("jobId") or "")
    return {
        "source": "baidu", "source_job_id": pid,
        "url": "https://talent.baidu.com/jobs/social-list",
        "detail_domain": "talent.baidu.com",
        "title_raw": clean_text(post.get("name")),
        "company": "百度", "company_tier": "bigtech",
        "city": clean_text(post.get("workPlace")), "country": "中国",
        "salary_raw": "", "salary_min_k": None, "salary_max_k": None,
        "salary_months": None,
        "experience_raw": clean_text(post.get("workYears")),
        "experience_min_years": extract_experience(clean_text(post.get("workYears")) + " " + jd),
        "education": clean_text(post.get("education")) or extract_education(req),
        "department": clean_text(post.get("bgShortName")),
        "team": clean_text(post.get("orgName")),
        "jd_raw": jd, "jd_text": jd,
        "jd_completeness": "full" if req else "responsibility_only",
        "posted_at": str(post.get("publishDate") or "")[:10],
        "updated_at": str(post.get("updateDate") or "")[:10],
        "fetched_at": fetched_at,
    }


def fetch_netease(keyword: str, cfg: dict, interval: float, source_cfg: dict | None = None):
    max_pages = cfg["search"]["max_pages"]
    page_size = 10
    headers = {"User-Agent": UA_ATSX, "Referer": "https://hr.163.com/job-list.html"}
    posts, total, pages, truncated = [], None, 0, False
    for page in range(1, max_pages + 1):
        body = {"currentPage": page, "pageSize": page_size, "keyword": keyword}
        data, raw = request_json(NETEASE_API, method="POST", body=body, headers=headers)
        save_raw("netease", f"{slug(keyword)}_p{page}.json", raw)
        payload = data.get("data") or {}
        batch = payload.get("list") or []
        if page == 1:
            total = int(payload.get("total") or 0)
        posts.extend(batch)
        pages = page
        if len(batch) < page_size:
            break
        time.sleep(interval + random.uniform(0, 0.15))
    else:
        truncated = True
    return {"source": "netease", "keyword": keyword, "interface_total": total,
            "fetched": len(posts), "pages": pages, "truncated": truncated,
            "posts": posts}


def normalize_netease(post: dict, fetched_at: str, source_cfg: dict | None = None):
    duty = clean_text(post.get("description"))
    req = clean_text(post.get("requirement"))
    jd = duty if not req else f"{duty}\n\n【任职要求】\n{req}"
    cities = post.get("workPlaceNameList") or []
    return {
        "source": "netease", "source_job_id": str(post.get("id") or ""),
        "url": "https://hr.163.com/job-list.html",
        "detail_domain": "hr.163.com",
        "title_raw": clean_text(post.get("name")),
        "company": "网易", "company_tier": "bigtech",
        "city": "/".join([str(c) for c in cities if c]), "country": "中国",
        "salary_raw": "", "salary_min_k": None, "salary_max_k": None,
        "salary_months": None,
        "experience_raw": clean_text(post.get("reqWorkYearsName")),
        "experience_min_years": extract_experience(clean_text(post.get("reqWorkYearsName"))),
        "education": clean_text(post.get("reqEducationName")),
        "department": clean_text(post.get("firstDepName") or post.get("firstPostTypeName")),
        "team": clean_text(post.get("firstPostTypeName")),
        "jd_raw": jd, "jd_text": jd,
        "jd_completeness": "full" if req else "responsibility_only",
        "posted_at": "", "updated_at": parse_ts(post.get("updateTime")),
        "fetched_at": fetched_at,
    }


def fetch_jd(keyword: str, cfg: dict, interval: float, source_cfg: dict | None = None):
    max_pages = cfg["search"]["max_pages"]
    page_size = 20
    headers = {"User-Agent": UA_ATSX, "Referer": "https://zhaopin.jd.com/web/job/job_info_list/3"}
    posts, pages, truncated = [], 0, False
    for page in range(1, max_pages + 1):
        form = {"page": page, "pageSize": page_size, "jobSearch": keyword,
                "workCityJson": "[]", "jobTypeJson": "[]", "depTypeJson": "[]"}
        data, raw = request_form(JD_API, form, headers=headers)
        save_raw("jd", f"{slug(keyword)}_p{page}.json", raw)
        batch = data if isinstance(data, list) else (data.get("data") or [])
        posts.extend(batch)
        pages = page
        if len(batch) < page_size:
            break
        time.sleep(interval + random.uniform(0, 0.15))
    else:
        truncated = True
    return {"source": "jd", "keyword": keyword, "interface_total": None,
            "fetched": len(posts), "pages": pages, "truncated": truncated,
            "posts": posts}


def normalize_jd(post: dict, fetched_at: str, source_cfg: dict | None = None):
    duty = clean_text(post.get("workContent"))
    req = clean_text(post.get("qualification"))
    jd = duty if not req else f"{duty}\n\n【任职要求】\n{req}"
    return {
        "source": "jd", "source_job_id": str(post.get("positionId") or post.get("id") or ""),
        "url": "https://zhaopin.jd.com/web/job/job_info_list/3",
        "detail_domain": "zhaopin.jd.com",
        "title_raw": clean_text(post.get("positionNameOpen") or post.get("positionName")),
        "company": "京东", "company_tier": "bigtech",
        "city": clean_text(post.get("workCity")), "country": "中国",
        "salary_raw": "", "salary_min_k": None, "salary_max_k": None,
        "salary_months": None,
        "experience_raw": "",
        "experience_min_years": extract_experience(req),
        "education": extract_education(req),
        "department": clean_text(post.get("positionDeptName")),
        "team": clean_text(post.get("jobType")),
        "jd_raw": jd, "jd_text": jd,
        "jd_completeness": "full" if req else "responsibility_only",
        "posted_at": str(post.get("formatPublishTime") or "")[:10],
        "updated_at": str(post.get("formatPublishTime") or "")[:10],
        "fetched_at": fetched_at,
    }


def fetch_beisen(keyword: str, cfg: dict, interval: float, source_cfg: dict | None = None):
    max_pages = cfg["search"]["max_pages"]
    page_size = 20
    headers = {"User-Agent": UA_ATSX, "Referer": "https://iflytek.zhiye.com/social/jobs"}
    posts, total, pages, truncated = [], None, 0, False
    for page in range(1, max_pages + 1):
        body = {"PageIndex": page - 1, "PageSize": page_size, "Category": ["1"],
                "KeyWords": keyword, "SpecialType": 0, "PortalId": BEISEN_PORTAL}
        data, raw = request_json(BEISEN_API, method="POST", body=body, headers=headers)
        save_raw("beisen", f"{slug(keyword)}_p{page}.json", raw)
        batch = data.get("Data") or []
        if page == 1:
            total = int(data.get("Count") or 0)
        posts.extend(batch)
        pages = page
        if len(batch) < page_size:
            break
        time.sleep(interval + random.uniform(0, 0.15))
    else:
        truncated = True
    return {"source": "beisen", "keyword": keyword, "interface_total": total,
            "fetched": len(posts), "pages": pages, "truncated": truncated,
            "posts": posts}


def normalize_beisen(post: dict, fetched_at: str, source_cfg: dict | None = None):
    duty = clean_text(post.get("Duty"))
    req = clean_text(post.get("Require"))
    jd = duty if not req else f"{duty}\n\n【任职要求】\n{req}"
    locs = post.get("LocNames") or []
    change = str(post.get("ChangeDate") or "")
    posted = change[:10] if change[:4].isdigit() and change[:4] != "0001" else ""
    return {
        "source": "beisen", "source_job_id": str(post.get("JobAdId") or post.get("Id") or ""),
        "url": "https://iflytek.zhiye.com/social/jobs",
        "detail_domain": "iflytek.zhiye.com",
        "title_raw": clean_text(post.get("JobAdName")),
        "company": "科大讯飞", "company_tier": "ai_startup",
        "city": "/".join([str(x) for x in locs if x]), "country": "中国",
        "salary_raw": clean_text(post.get("Salary")),
        "salary_min_k": None, "salary_max_k": None, "salary_months": None,
        "experience_raw": clean_text(post.get("YearsOfWorking")),
        "experience_min_years": extract_experience(req),
        "education": clean_text(post.get("Degree")),
        "department": clean_text(post.get("Category") or post.get("Org")),
        "team": "",
        "jd_raw": jd, "jd_text": jd,
        "jd_completeness": "full" if req else "responsibility_only",
        "posted_at": posted, "updated_at": posted,
        "fetched_at": fetched_at,
    }


def fetch_xiaomi(keyword: str, cfg: dict, interval: float, source_cfg: dict | None = None):
    max_pages = cfg["search"]["max_pages"]
    page_size = 10
    headers = {"User-Agent": UA_ATSX, "Referer": "https://hr.xiaomi.com/job/list"}
    posts, total, pages, truncated = [], None, 0, False
    for page in range(1, max_pages + 1):
        params = urllib.parse.urlencode({
            "keyword": keyword, "cityZhNames": "", "pageSize": page_size, "pageNum": page})
        data, raw = request_json(XIAOMI_API + "?" + params, headers=headers)
        save_raw("xiaomi", f"{slug(keyword)}_p{page}.json", raw)
        payload = data.get("data") or {}
        batch = payload.get("list") or []
        if page == 1:
            total = int(payload.get("total") or 0)
        posts.extend(batch)
        pages = page
        if len(batch) < page_size:
            break
        time.sleep(interval + random.uniform(0, 0.15))
    else:
        truncated = True
    return {"source": "xiaomi", "keyword": keyword, "interface_total": total,
            "fetched": len(posts), "pages": pages, "truncated": truncated,
            "posts": posts}


def normalize_xiaomi(post: dict, fetched_at: str, source_cfg: dict | None = None):
    duty = clean_text(post.get("description"))
    req = clean_text(post.get("requirement"))
    jd = duty if not req else f"{duty}\n\n【任职要求】\n{req}"
    cities = post.get("cityZhNames") or []
    return {
        "source": "xiaomi", "source_job_id": str(post.get("id") or post.get("jobPostId") or ""),
        "url": post.get("url") or "https://hr.xiaomi.com/job/list",
        "detail_domain": "hr.xiaomi.com",
        "title_raw": clean_text(post.get("title")),
        "company": "小米", "company_tier": "bigtech",
        "city": "/".join([str(c) for c in cities if c]), "country": "中国",
        "salary_raw": "", "salary_min_k": None, "salary_max_k": None,
        "salary_months": None,
        "experience_raw": "",
        "experience_min_years": extract_experience(req),
        "education": extract_education(req),
        "department": clean_text(post.get("levelOneDeptName")),
        "team": clean_text(post.get("type")),
        "jd_raw": jd, "jd_text": jd,
        "jd_completeness": "full" if req else "responsibility_only",
        "posted_at": str(post.get("publishTime") or "")[:10],
        "updated_at": str(post.get("publishTime") or "")[:10],
        "fetched_at": fetched_at,
    }


def normalize_tencent(post: dict, fetched_at: str, source_cfg: dict | None = None) -> dict:
    jd = clean_text(post.get("Responsibility"))
    url = str(post.get("PostURL") or "")
    domain = urllib.parse.urlparse(url).netloc
    exp_raw = clean_text(post.get("RequireWorkYearsName"))
    return {
        "source": "tencent",
        "source_job_id": str(post.get("PostId") or post.get("RecruitPostId") or ""),
        "url": url, "detail_domain": domain,
        "title_raw": clean_text(post.get("RecruitPostName")),
        "company": "腾讯", "company_tier": "bigtech",
        "city": clean_text(post.get("LocationName")),
        "country": clean_text(post.get("CountryName")),
        "salary_raw": "", "salary_min_k": None, "salary_max_k": None,
        "salary_months": None,
        "experience_raw": exp_raw,
        "experience_min_years": extract_experience(exp_raw + " " + jd),
        "education": extract_education(jd),
        "department": clean_text(post.get("BGName")),
        "team": clean_text(post.get("ProductName")) or clean_text(post.get("CategoryName")),
        "jd_raw": jd, "jd_text": jd, "jd_completeness": "responsibility_only",
        "posted_at": "", "updated_at": parse_cn_date(post.get("LastUpdateTime")),
        "fetched_at": fetched_at,
    }


def normalize_atsx(post: dict, fetched_at: str, source_cfg: dict | None = None):
    source_cfg = source_cfg or {}
    company = source_cfg.get("name") or "字节跳动"
    tier = source_cfg.get("tier") or "bigtech"
    src = source_cfg.get("adapter_source") or "atsx"
    referer = source_cfg.get("referer") or ATSX_REFERER
    desc = clean_text(post.get("description"))
    req = clean_text(post.get("requirement"))
    jd = desc if not req else f"{desc}\n\n【任职要求】\n{req}"
    exp_raw = ""
    m = re.search(r"(\d+\s*[-~至]\s*\d+\s*年|\d+\s*年以上)[^，。；\n]{0,12}(经验|工作)", req)
    if m:
        exp_raw = m.group(0)
    recruit = post.get("recruit_type")
    parent = (recruit or {}).get("parent") if isinstance(recruit, dict) else None
    team = nested_name(parent) or nested_name(recruit)
    return {
        "source": src,
        "source_job_id": str(post.get("id") or post.get("code") or ""),
        "url": f"{referer.rsplit('/', 1)[0]}/position/{post.get('id', '')}/detail",
        "detail_domain": urllib.parse.urlparse(referer).netloc,
        "title_raw": clean_text(post.get("title")),
        "company": company, "company_tier": tier,
        "city": nested_name(post.get("city_info")) or nested_name(post.get("city_list")),
        "country": "中国",
        "salary_raw": "", "salary_min_k": None, "salary_max_k": None,
        "salary_months": None,
        "experience_raw": exp_raw,
        "experience_min_years": extract_experience(exp_raw + " " + req),
        "education": extract_education(req),
        "department": nested_name(post.get("job_category")),
        "team": team,
        "jd_raw": jd, "jd_text": jd,
        "jd_completeness": "full" if req else "responsibility_only",
        "posted_at": parse_ts(post.get("publish_time")),
        "updated_at": parse_ts(post.get("publish_time")),
        "fetched_at": fetched_at,
    }


def normalize_meituan(post: dict, fetched_at: str, source_cfg: dict | None = None):
    duty = clean_text(post.get("jobDuty"))
    desc = clean_text(post.get("desc"))
    jd = duty or desc
    cities = [c.get("name") for c in (post.get("cityList") or []) if c.get("name")]
    depts = [d.get("name") for d in (post.get("department") or []) if d.get("name")]
    jid = str(post.get("jobUnionId") or "")
    return {
        "source": "meituan", "source_job_id": jid,
        "url": f"https://zhaopin.meituan.com/web/position/detail?jobUnionId={jid}",
        "detail_domain": "zhaopin.meituan.com",
        "title_raw": clean_text(post.get("name")),
        "company": "美团", "company_tier": "bigtech",
        "city": "/".join(cities), "country": "中国",
        "salary_raw": "", "salary_min_k": None, "salary_max_k": None,
        "salary_months": None,
        "experience_raw": clean_text(post.get("workYear")),
        "experience_min_years": extract_experience(clean_text(post.get("workYear")) + " " + jd),
        "education": extract_education(jd),
        "department": "/".join(depts),
        "team": clean_text(post.get("jobFamilyGroup")) or clean_text(post.get("jobFamily")),
        "jd_raw": jd, "jd_text": jd,
        "jd_completeness": "full" if jd else "none",
        "posted_at": "", "updated_at": "",
        "fetched_at": fetched_at,
    }


def normalize_xiaohongshu(post: dict, fetched_at: str, source_cfg: dict | None = None):
    duty = clean_text(post.get("duty"))
    req = clean_text(post.get("qualification") or post.get("requirement"))
    jd = duty if not req else f"{duty}\n\n【任职要求】\n{req}"
    pid = str(post.get("positionId") or "")
    return {
        "source": "xiaohongshu", "source_job_id": pid,
        "url": "https://job.xiaohongshu.com/social/position",
        "detail_domain": "job.xiaohongshu.com",
        "title_raw": clean_text(post.get("positionName")),
        "company": "小红书", "company_tier": "bigtech",
        "city": clean_text(post.get("workplace")), "country": "中国",
        "salary_raw": "", "salary_min_k": None, "salary_max_k": None,
        "salary_months": None,
        "experience_raw": "",
        "experience_min_years": extract_experience(jd),
        "education": extract_education(jd),
        "department": clean_text(post.get("jobCategory") or post.get("department")),
        "team": "",
        "jd_raw": jd, "jd_text": jd,
        "jd_completeness": "full" if req else "responsibility_only",
        "posted_at": str(post.get("publishTime") or "")[:10],
        "updated_at": str(post.get("publishTime") or "")[:10],
        "fetched_at": fetched_at,
    }


def normalize_didi(post: dict, fetched_at: str, source_cfg: dict | None = None):
    duty = clean_text(post.get("jobDuty"))
    qual = clean_text(post.get("jobQualification"))
    jd = duty if not qual else f"{duty}\n\n【任职要求】\n{qual}"
    jid = str(post.get("jdId") or "")
    return {
        "source": "didi", "source_job_id": jid,
        "url": "https://talent.didiglobal.com/social/list/1",
        "detail_domain": "talent.didiglobal.com",
        "title_raw": clean_text(post.get("jobName")),
        "company": "滴滴", "company_tier": "bigtech",
        "city": clean_text(post.get("workArea")), "country": "中国",
        "salary_raw": "", "salary_min_k": None, "salary_max_k": None,
        "salary_months": None,
        "experience_raw": "",
        "experience_min_years": extract_experience(jd),
        "education": extract_education(jd),
        "department": clean_text(post.get("deptName")),
        "team": clean_text(post.get("jobTypeName")),
        "jd_raw": jd, "jd_text": jd,
        "jd_completeness": "full" if qual else "responsibility_only",
        "posted_at": str(post.get("createTime") or "")[:10],
        "updated_at": str(post.get("refreshTime") or "")[:10],
        "fetched_at": fetched_at,
    }


def build_matcher(term: str, match_cfg: dict) -> re.Pattern:
    maxlen = int(match_cfg.get("ascii_boundary_max_len", 5))
    ascii_regex = match_cfg.get("ascii_regex", r"^[A-Za-z0-9 +#.]+$")
    if len(term) <= maxlen and re.fullmatch(ascii_regex, term):
        return re.compile(r"(?<![A-Za-z0-9])" + re.escape(term) + r"(?![A-Za-z0-9])", re.I)
    return re.compile(re.escape(term), re.I)


def make_tagger(kw_cfg: dict, skills_cfg: dict):
    core = [(c["term"], float(c.get("weight", 3)),
             build_matcher(c["term"], skills_cfg["matching"])) for c in kw_cfg["core"]]
    expansion = [(t, build_matcher(t, skills_cfg["matching"]))
                 for t in kw_cfg["expansion"]]
    groups = {}
    for group, terms in skills_cfg["groups"].items():
        groups[group] = [(t, build_matcher(t, skills_cfg["matching"])) for t in terms]
    all_skills = [(t, pat, group) for group, items in groups.items() for t, pat in items]
    rules = kw_cfg["family_rules"]
    domestic_countries = set(kw_cfg["domestic_countries"])
    domestic_cities = set(kw_cfg["domestic_cities"])
    return {
        "core": core, "expansion": expansion, "skills": all_skills,
        "rules": rules, "countries": domestic_countries,
        "cities": {norm_city(c) for c in domestic_cities},
    }


def norm_city(value: str) -> str:
    return re.sub(r"市$", "", (value or "").strip())


def city_matches(city_str: str, city_set: set) -> bool:
    if not city_str:
        return True
    parts = re.split(r"[/，,、;；\s]+", city_str)
    return any(norm_city(p) in city_set for p in parts if p)


def has_any(text: str, terms) -> bool:
    return any(t in text for t in terms)


def tag(record: dict, ctx: dict) -> dict:
    title = record["title_raw"]
    jd = record["jd_text"]
    full = title + "\n" + jd
    rules = ctx["rules"]

    core_hits = [term for term, _, pat in ctx["core"] if pat.search(title)]
    score = sum(w for term, w, _ in ctx["core"] if term in core_hits)
    score += sum(0.4 for _, pat in ctx["expansion"] if pat.search(jd))

    if has_any(title, rules["model_algo"]):
        family = "model_algo"
    elif has_any(title, rules["ai_product"]):
        family = "ai_product"
    elif has_any(title, rules["ai_platform"]):
        family = "ai_platform"
    elif has_any(title + " " + jd[:400], rules["agent_app"]):
        family = "agent_app"
    elif has_any(title + " " + jd[:400], rules["llm_app"]):
        family = "llm_app"
    else:
        family = "other"

    domestic = (record["country"] in ctx["countries"]) and city_matches(
        record["city"], ctx["cities"])
    is_target = bool(
        domestic and core_hits and family in {"agent_app", "llm_app", "ai_platform"}
        and score >= 2
    )
    skills = sorted({term for term, pat, _ in ctx["skills"] if pat.search(full)})

    record["skills"] = skills
    record["job_family"] = family
    record["is_target"] = is_target
    record["match_score"] = round(score, 2)
    record["count_scope"] = (
        "target_job" if is_target else ("title_filtered" if core_hits else "search_hit")
    )
    return record


def finalize(record: dict, keywords: list[str]) -> dict:
    record["search_keywords"] = keywords
    record["content_hash"] = hashlib.sha256(
        (record["source"] + "|" + record["source_job_id"] + "|" + record["jd_text"]).encode()
    ).hexdigest()[:16]
    record["raw_path"] = f"data/raw/{TODAY}/{record['source']}/"
    return record


def write_sqlite(rows: list[dict]):
    path = DATA / "jobs.db"
    if path.exists():
        path.unlink()
    con = sqlite3.connect(path)
    cols = ", ".join(f'"{c}" TEXT' for c in FIELDS)
    con.execute(f"CREATE TABLE jobs ({cols})")
    con.execute("CREATE INDEX idx_jobs_source ON jobs(source, source_job_id)")
    con.execute("CREATE INDEX idx_jobs_target ON jobs(is_target, job_family)")
    placeholders = ", ".join("?" for _ in FIELDS)
    con.executemany(
        f"INSERT INTO jobs VALUES ({placeholders})",
        [tuple(serialize(row.get(c)) for c in FIELDS) for row in rows],
    )
    con.commit()
    con.close()
    return path


def serialize(value):
    if isinstance(value, (list, dict)):
        return json.dumps(value, ensure_ascii=False)
    if value is None:
        return ""
    if isinstance(value, bool):
        return "1" if value else "0"
    return value


def write_csv(rows: list[dict]):
    path = EXPORT / "jobs.csv"
    with path.open("w", encoding="utf-8-sig", newline="") as f:
        w = csv.DictWriter(f, fieldnames=FIELDS, extrasaction="ignore")
        w.writeheader()
        for row in rows:
            w.writerow({c: serialize(row.get(c)) for c in FIELDS})
    return path


def write_json(rows: list[dict]):
    path = EXPORT / "jobs.json"
    with path.open("w", encoding="utf-8") as f:
        json.dump(rows, f, ensure_ascii=False, separators=(",", ":"))
    return path


FETCHERS = {
    "tencent": fetch_tencent,
    "atsx": fetch_atsx,
    "meituan": fetch_meituan,
    "xiaohongshu": fetch_xiaohongshu,
    "didi": fetch_didi,
    "baidu": fetch_baidu,
    "netease": fetch_netease,
    "jd": fetch_jd,
    "beisen": fetch_beisen,
    "xiaomi": fetch_xiaomi,
}

NORMALIZERS = {
    "tencent": normalize_tencent,
    "atsx": normalize_atsx,
    "meituan": normalize_meituan,
    "xiaohongshu": normalize_xiaohongshu,
    "didi": normalize_didi,
    "baidu": normalize_baidu,
    "netease": normalize_netease,
    "jd": normalize_jd,
    "beisen": normalize_beisen,
    "xiaomi": normalize_xiaomi,
}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--max-pages", type=int, default=None)
    args = ap.parse_args()

    for folder in (EXPORT, RAW):
        folder.mkdir(parents=True, exist_ok=True)

    companies = load_yaml("companies.yml")
    kw_cfg = load_yaml("keywords.yml")
    skills_cfg = load_yaml("skills.yml")
    if args.max_pages:
        kw_cfg["search"]["max_pages"] = args.max_pages

    search_cfg = kw_cfg["search"]
    keywords = search_cfg["keywords"]
    interval = float(search_cfg.get("request_interval_sec", 0.35))
    ctx = make_tagger(kw_cfg, skills_cfg)

    adapted = [s for s in companies["sources"] if s.get("status") == "adapted"]
    registered = [s for s in companies["sources"] if s.get("status") != "adapted"]
    print(f"已适配数据源: {[s['name'] for s in adapted]}")
    print(f"仅登记待接入: {len(registered)} 家")

    merged: dict[tuple[str, str], dict] = {}
    runs = []
    for source in adapted:
        adapter = source["adapter"]
        fetcher = FETCHERS.get(adapter)
        normalizer = NORMALIZERS.get(adapter)
        if not fetcher or not normalizer:
            print(f"  跳过 {source['name']}: 未知适配器 {adapter}")
            continue
        for keyword in keywords:
            result = fetcher(keyword, kw_cfg, interval, source)
            for post in result["posts"]:
                rec = normalizer(post, NOW, source)
                key = (rec["source"], rec["source_job_id"])
                if key in merged:
                    if keyword not in merged[key]["search_keywords"]:
                        merged[key]["search_keywords"].append(keyword)
                    continue
                rec["search_keywords"] = [keyword]
                merged[key] = tag(rec, ctx)
            runs.append({k: v for k, v in result.items() if k != "posts"})
            delta = (result["interface_total"] or 0) - result["fetched"]
            print(f"  [{source['name']}/{keyword}] 接口总数={result['interface_total']} "
                  f"抓取={result['fetched']} 页={result['pages']} "
                  f"差额={delta} 截断={result['truncated']}")
            time.sleep(interval + random.uniform(0, 0.15))

    rows = [finalize(r, r["search_keywords"]) for r in merged.values()]

    render_path = EXPORT / "render_jobs.json"
    if render_path.exists():
        try:
            extra = json.loads(render_path.read_text(encoding="utf-8"))
            keys = {(r["source"], r["source_job_id"]) for r in rows}
            added = 0
            for r in extra:
                k = (r.get("source"), r.get("source_job_id"))
                if k in keys:
                    continue
                keys.add(k)
                rows.append(r)
                added += 1
            if added:
                print(f"合并渲染源记录 {added} 条")
        except Exception as exc:  # noqa: BLE001
            print(f"渲染源合并失败: {exc}")

    rows.sort(key=lambda r: (r["source"], r["company"], r["title_raw"]))

    targets = [r for r in rows if r["is_target"]]
    title_hits = [r for r in rows if r["count_scope"] != "search_hit"]
    workday = [r for r in rows if WORKDAY_WHITELIST in r["detail_domain"]]
    field_coverage = {
        c: round(sum(1 for r in rows if r.get(c) not in (None, "", [], {})) / len(rows) * 100, 1)
        for c in ("title_raw", "jd_text", "city", "country", "department",
                  "experience_raw", "education", "salary_raw", "posted_at")
    }
    report = {
        "generated_at": NOW,
        "config": {"max_pages": search_cfg["max_pages"],
                   "keywords": keywords,
                   "heat_only": search_cfg["heat_only"],
                   "scope": companies["meta"]["scope"]},
        "sources": {
            "adapted": [{"name": s["name"], "adapter": s["adapter"]} for s in adapted],
            "registered_only": [s["name"] for s in registered],
        },
        "runs": runs,
        "summary": {
            "unique_jobs": len(rows),
            "title_filtered_jobs": len(title_hits),
            "target_jobs": len(targets),
            "companies_covered": sorted({r["company"] for r in rows}),
            "cities": len({r["city"] for r in rows if r["city"]}),
            "workday_redirect_jobs": len(workday),
            "salary_field_coverage_pct": field_coverage["salary_raw"],
            "family_counts": count_by(rows, "job_family"),
            "jd_completeness": count_by(rows, "jd_completeness"),
        },
        "field_coverage_pct": field_coverage,
        "notes": [
            "接口 interface_total 为关键词全文检索命中数，不等于岗位数。",
            "每个关键词最多抓取 max_pages 页，truncated=true 表示该词仍有未采集结果。",
            "腾讯 Data.Count 仅取第 1 页；第 2 页起为 0。",
            "腾讯 tencent.wd1.myworkdayjobs.com 为自有 Workday 租户，已纳入域名白名单。",
            "官方接口无薪资字段，薪资需人工子样本单独补充。",
        ],
    }
    (EXPORT / "run_report.json").write_text(
        json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")

    db = write_sqlite(rows)
    csv_path = write_csv(rows)
    json_path = write_json(rows)
    print(f"\n去重岗位 {len(rows)} 条 | 标题过滤 {len(title_hits)} 条 | 目标岗位 {len(targets)} 条")
    print(f"Workday 分流 {len(workday)} 条 | 薪资覆盖率 {field_coverage['salary_raw']}%")
    print(f"产物: {db}\n       {csv_path}\n       {json_path}\n       {EXPORT / 'run_report.json'}\n       {RAW}")


def count_by(rows, key):
    out = {}
    for r in rows:
        out[r[key]] = out.get(r[key], 0) + 1
    return dict(sorted(out.items(), key=lambda x: -x[1]))


if __name__ == "__main__":
    main()
