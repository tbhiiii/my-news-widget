#!/usr/bin/env python3
"""Fetch Malaysian Chinese/English news and Bursa Malaysia stocks, then build docs/news.json."""

from __future__ import annotations

import difflib
import hashlib
import html
import json
import math
import re
import time
import xml.etree.ElementTree as ET
from dataclasses import dataclass, field
from datetime import datetime, timedelta, timezone
from email.utils import parsedate_to_datetime
from pathlib import Path
from typing import Any
from urllib.parse import urljoin

import feedparser
import requests
import yfinance as yf
from bs4 import BeautifulSoup
from deep_translator import GoogleTranslator

try:
    from zoneinfo import ZoneInfo

    MY_TZ = ZoneInfo("Asia/Kuala_Lumpur")
except Exception:
    MY_TZ = timezone(timedelta(hours=8))

ROOT_DIR = Path(__file__).resolve().parent.parent
OUTPUT_PATH = ROOT_DIR / "docs" / "news.json"
RECENT_POOL_PATH = ROOT_DIR / "docs" / "recent_pool.json"

HEADERS = {
    "User-Agent": (
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
        "AppleWebKit/537.36 (KHTML, like Gecko) "
        "Chrome/124.0.0.0 Safari/537.36"
    ),
    "Accept-Language": "zh-CN,zh;q=0.9,en;q=0.8",
}

DEFAULT_SUMMARY_FALLBACK = "点击下方「查看原文」阅读完整报道。"
CORE_CATEGORIES = ["政治", "财经", "股票", "社会"]

CATEGORY_KEYWORDS: dict[str, list[str]] = {
    "股票": [
        "马股", "隆综指", "富时隆综指", "klci", "fbm", "股市", "股价",
        "大马交易所", "bursa", "派息", "股息", "蓝筹", "ipo", "上市",
        "业绩", "净利", "盈利", "目标价", "券商", "投行", "maybank",
        "马银行", "大众银行", "国能", "联昌", "银行股", "手套股",
        "科技股", "种植股", "散户", "外资", "市值", "股价", "涨停", "跌势",
    ],
    "财经": [
        "经济", "令吉", "马币", "汇率", "国行", "国家银行", "opr",
        "隔夜政策利率", "通胀", "通膨", "cpi", "gdp", "财政", "预算案",
        "税务", "sst", "电子发票", "津贴", "补贴", "汽油", "ron95",
        "投资", "贸易", "出口", "进口", "关税", "银行", "贷款",
        "公积金", "epf", "kwsp", "企业", "地产", "房价", "油价", "金价",
        "失业率", "零售", "制造业", "半导体", "数据中心", "tng", "电子钱包", "手续费",
    ],
    "政治": [
        "首相", "安华", "内阁", "国会", "部长", "副首相", "行动党",
        "巫统", "公正党", "伊党", "伊斯兰党", "土团党", "马华", "民政党",
        "希盟", "国阵", "国盟", "团结政府", "州选", "大选", "补选",
        "议员", "政党", "执政", "反对党", "元首", "苏丹", "反贪会",
        "macc", "纳吉", "敦马", "马哈迪", "陆兆福", "扎希", "砂拉越",
        "沙巴", "外交部", "法案", "政策", "政府", "内政部", "高庭",
    ],
    "社会": [
        "警方", "车祸", "死亡", "受伤", "火灾", "水灾", "水患",
        "诈骗", "老千", "骗局", "骗案", "绑架", "谋杀", "抢劫",
        "法庭", "控状", "判刑", "监禁", "交通", "大道", "学校",
        "教育", "医院", "卫生部", "流感", "登革热", "骨痛热症",
        "天气", "气象局", "暴雨", "民众", "市民", "社区", "意外",
        "失踪", "救援", "消拯局", "物价", "投诉", "逮捕", "传召",
    ],
}

MALAYSIA_STOCKS = [
    {"symbol": "^KLSE", "name": "富时隆综指", "short_name": "隆综指", "unit": "PTS"},
    {"symbol": "1155.KL", "name": "马银行 Maybank", "short_name": "Maybank", "unit": "RM"},
    {"symbol": "1295.KL", "name": "大众银行 Public Bank", "short_name": "大众银行", "unit": "RM"},
    {"symbol": "5347.KL", "name": "国家能源 Tenaga", "short_name": "国能", "unit": "RM"},
    {"symbol": "1023.KL", "name": "联昌集团 CIMB", "short_name": "CIMB", "unit": "RM"},
    {"symbol": "MYR=X", "name": "美元兑令吉", "short_name": "USD/MYR", "unit": "FX"},
    {"symbol": "SGDMYR=X", "name": "新元兑令吉", "short_name": "SGD/MYR", "unit": "FX"},
]


@dataclass
class RawArticle:
    """Normalized article record collected from a Malaysian news source."""

    title: str
    summary: str
    url: str
    source: str
    lang: str
    published_dt: datetime
    category_hint: str | None = None
    is_aggregator: bool = False
    image_url: str = ""
    cluster_count: int = 1
    category: str = field(default="综合")

    @property
    def id(self) -> str:
        return hashlib.sha1(self.url.encode("utf-8")).hexdigest()[:12]


def clean_text(text: str | None) -> str:
    """Strip HTML tags, raw URLs, decode entities, and normalize whitespace."""
    if not text:
        return ""
    unescaped = html.unescape(text)
    stripped = BeautifulSoup(unescaped, "html.parser").get_text(" ", strip=True)
    stripped = re.sub(r"https?://\S+", "", stripped)
    cleaned = re.sub(r"\s+", " ", stripped).strip()
    cleaned = re.sub(r"^(视频|独家|即时|滚动)\s*[|｜]\s*", "", cleaned)
    cleaned = re.sub(r"\s*\|\s*$", "", cleaned).strip()
    return cleaned


def truncate_summary(text: str, limit: int = 220) -> str:
    """Trim summary cleanly to a readable length."""
    text = clean_text(text)
    if len(text) <= limit:
        return text
    return text[: limit - 1].rstrip("，。；、 ") + "…"


def is_chinese_text(text: str, min_cjk: int = 4) -> bool:
    """Check whether text contains meaningful Chinese content."""
    if not text:
        return False
    cjk_chars = re.findall(r"[\u4e00-\u9fff]", text)
    if len(cjk_chars) < min_cjk:
        return False
    alpha_or_cjk = re.findall(r"[A-Za-z\u4e00-\u9fff]", text)
    if not alpha_or_cjk:
        return False
    return (len(cjk_chars) / len(alpha_or_cjk)) >= 0.30


def parse_datetime_my(raw_dt: str | None, struct_time: Any = None, fallback: datetime | None = None) -> datetime:
    """Parse RSS/sitemap date values into Asia/Kuala_Lumpur timezone."""
    if struct_time is not None:
        try:
            dt = datetime(*struct_time[:6], tzinfo=timezone.utc)
            return dt.astimezone(MY_TZ)
        except Exception:
            pass
    if raw_dt:
        text = raw_dt.strip()
        try:
            dt = datetime.fromisoformat(text.replace("Z", "+00:00"))
            if dt.tzinfo is None:
                dt = dt.replace(tzinfo=MY_TZ)
            return dt.astimezone(MY_TZ)
        except Exception:
            pass
        try:
            dt = parsedate_to_datetime(text)
            if dt.tzinfo is None:
                dt = dt.replace(tzinfo=MY_TZ)
            return dt.astimezone(MY_TZ)
        except Exception:
            pass
    return fallback or datetime.now(MY_TZ)


def translate_to_zh_cn(text: str) -> str:
    """Translate English text to Simplified Chinese using multi-tier free fallbacks."""
    cleaned = clean_text(text)
    if not cleaned:
        return ""
    if is_chinese_text(cleaned, min_cjk=4):
        return cleaned

    # Tier 1: direct Google Translate gtx endpoint (fast & resilient)
    try:
        resp = requests.get(
            "https://translate.googleapis.com/translate_a/single",
            params={
                "client": "gtx",
                "sl": "auto",
                "tl": "zh-CN",
                "dt": "t",
                "q": cleaned[:600],
            },
            headers=HEADERS,
            timeout=8,
        )
        if resp.status_code == 200:
            data = resp.json()
            if isinstance(data, list) and data and isinstance(data[0], list):
                joined = "".join(seg[0] for seg in data[0] if isinstance(seg, list) and seg and seg[0])
                joined = clean_text(joined)
                if is_chinese_text(joined, min_cjk=3):
                    return joined
    except Exception:
        pass

    # Tier 2: deep-translator GoogleTranslator
    try:
        translated = GoogleTranslator(source="auto", target="zh-CN").translate(cleaned[:600])
        translated = clean_text(translated)
        if is_chinese_text(translated, min_cjk=3):
            return translated
    except Exception:
        pass

    # Tier 3: MyMemory free translation endpoint
    try:
        resp = requests.get(
            "https://api.mymemory.translated.net/get",
            params={"q": cleaned[:450], "langpair": "en|zh-CN"},
            headers=HEADERS,
            timeout=8,
        )
        if resp.status_code == 200:
            data = resp.json()
            translated = clean_text(data.get("responseData", {}).get("translatedText", ""))
            if is_chinese_text(translated, min_cjk=3):
                return translated
    except Exception:
        pass

    return ""


def clean_image_url(raw_url: str | None, base_url: str = "") -> str:
    """Normalize and filter valid HTTPS article image URLs."""
    if not raw_url:
        return ""
    u = raw_url.strip()
    if base_url and u.startswith("/"):
        u = urljoin(base_url, u)
    if u.startswith("http://"):
        u = "https://" + u[len("http://"):]
    if not u.startswith("https://"):
        return ""
    blocked = ("gstatic.com", "googleusercontent.com", "google.com/images", "data:", "1x1", "pixel")
    if any(b in u.lower() for b in blocked):
        return ""
    return u


def strip_source_suffix(title: str) -> str:
    """Remove trailing publisher suffix from Google News titles."""
    return re.sub(r"\s+[-–—|]\s+(The Star|The Edge.*|Bernama|BERNAMA|Sin Chew.*|东方.*|中国报.*|e南洋.*)$", "", title, flags=re.I).strip()


def fetch_rss_source(
    url: str,
    source_name: str,
    lang: str,
    limit: int = 12,
    category_hint: str | None = None,
    is_aggregator: bool = False,
) -> tuple[list[RawArticle], str]:
    """Fetch articles from an RSS/Atom endpoint."""
    now_my = datetime.now(MY_TZ)
    try:
        resp = requests.get(url, headers=HEADERS, timeout=12)
        if resp.status_code != 200:
            return [], f"HTTP {resp.status_code}"
        feed = feedparser.parse(resp.content)
        articles: list[RawArticle] = []
        for entry in feed.entries[: limit * 2]:
            title = clean_text(entry.get("title", ""))
            if is_aggregator:
                title = strip_source_suffix(title)
            link = (entry.get("link") or "").strip()
            if link.startswith("http://www.bernama.com/"):
                link = "https://" + link[len("http://"):]
            if not title or not link.startswith("http"):
                continue
            raw_summary = entry.get("summary") or entry.get("description") or ""
            summary = clean_text(raw_summary)
            # Google News RSS puts repeated title + source in description HTML; discard if redundant
            if is_aggregator and (not summary or title[:18] in summary):
                summary = ""

            img_url = ""
            for mc in entry.get("media_content") or []:
                if isinstance(mc, dict) and mc.get("url"):
                    img_url = clean_image_url(mc["url"])
                    if img_url:
                        break
            if not img_url:
                for mt in entry.get("media_thumbnail") or []:
                    if isinstance(mt, dict) and mt.get("url"):
                        img_url = clean_image_url(mt["url"])
                        if img_url:
                            break
            if not img_url:
                for enc in entry.get("enclosures") or []:
                    if isinstance(enc, dict) and str(enc.get("type", "")).startswith("image/") and enc.get("href"):
                        img_url = clean_image_url(enc["href"])
                        if img_url:
                            break
            if not img_url and raw_summary and "<img" in raw_summary.lower():
                img_tag = BeautifulSoup(raw_summary, "html.parser").find("img", src=True)
                if img_tag:
                    img_url = clean_image_url(img_tag["src"])

            dt = parse_datetime_my(
                entry.get("published") or entry.get("updated"),
                entry.get("published_parsed") or entry.get("updated_parsed"),
                fallback=now_my,
            )
            articles.append(
                RawArticle(
                    title=title,
                    summary=summary,
                    url=link,
                    source=source_name,
                    lang=lang,
                    published_dt=dt,
                    category_hint=category_hint,
                    is_aggregator=is_aggregator,
                    image_url=img_url,
                )
            )
            if len(articles) >= limit:
                break
        return articles, f"ok ({len(articles)})"
    except Exception as exc:
        return [], f"error: {type(exc).__name__}"


def fetch_oriental_daily(limit: int = 20) -> tuple[list[RawArticle], str]:
    """Fetch recent Chinese articles from Oriental Daily's official Google News Sitemap."""
    url = "https://www.orientaldaily.com.my/sitemap.xml"
    now_my = datetime.now(MY_TZ)
    allowed_sections = ("/news/nation/", "/news/business/", "/news/society/", "/news/politics/", "/news/international/")
    section_map = {
        "/news/nation/": "政治",
        "/news/politics/": "政治",
        "/news/business/": "财经",
        "/news/society/": "社会",
    }
    try:
        resp = requests.get(url, headers=HEADERS, timeout=14)
        if resp.status_code != 200:
            return [], f"HTTP {resp.status_code}"
        root = ET.fromstring(resp.content)
        ns = {
            "s": "http://www.sitemaps.org/schemas/sitemap/0.9",
            "n": "http://www.google.com/schemas/sitemap-news/0.9",
        }
        collected: list[RawArticle] = []
        for u in root.findall("s:url", ns):
            loc = (u.findtext("s:loc", "", ns) or "").strip()
            title = clean_text(u.findtext(".//n:title", "", ns))
            pub = (u.findtext(".//n:publication_date", "", ns) or "").strip()
            if not loc or not title or not any(sec in loc for sec in allowed_sections):
                continue
            hint = next((cat for seg, cat in section_map.items() if seg in loc), None)
            dt = parse_datetime_my(pub, fallback=now_my)
            collected.append(
                RawArticle(
                    title=title,
                    summary="",
                    url=loc,
                    source="东方日报",
                    lang="zh",
                    published_dt=dt,
                    category_hint=hint,
                )
            )
        collected.sort(key=lambda a: a.published_dt, reverse=True)
        articles = collected[:limit]
        return articles, f"ok ({len(articles)})"
    except Exception as exc:
        return [], f"error: {type(exc).__name__}"


def fetch_sinchew(limit: int = 20) -> tuple[list[RawArticle], str]:
    """Fetch recent Chinese articles from Sin Chew Daily homepage HTML."""
    base_url = "https://www.sinchew.com.my/"
    now_my = datetime.now(MY_TZ)
    try:
        resp = requests.get(base_url, headers=HEADERS, timeout=12)
        if resp.status_code != 200:
            return [], f"HTTP {resp.status_code}"
        soup = BeautifulSoup(resp.text, "html.parser")
        seen_urls: set[str] = set()
        articles: list[RawArticle] = []
        for a in soup.find_all("a", href=True):
            href = urljoin(base_url, a["href"].strip())
            if "/news/" not in href or not re.search(r"/news/\d{8}/", href):
                continue
            if any(skip in href for skip in ("/advertorial/", "/entertainment/", "/sports/", "/lifestyle/")):
                continue
            title = clean_text(a.get_text(" ", strip=True))
            if len(title) < 10 or not is_chinese_text(title, min_cjk=5):
                continue
            if href in seen_urls:
                continue
            seen_urls.add(href)
            hint = None
            if "/finance/" in href or "/business/" in href:
                hint = "财经"
            elif "/nation/" in href:
                hint = "社会"
            articles.append(
                RawArticle(
                    title=title,
                    summary="",
                    url=href,
                    source="星洲网",
                    lang="zh",
                    published_dt=now_my,
                    category_hint=hint,
                )
            )
            if len(articles) >= limit:
                break
        return articles, f"ok ({len(articles)})"
    except Exception as exc:
        return [], f"error: {type(exc).__name__}"


def fetch_chinapress(limit: int = 18) -> tuple[list[RawArticle], str]:
    """Fetch recent Chinese articles from China Press homepage HTML."""
    base_url = "https://www.chinapress.com.my/"
    now_my = datetime.now(MY_TZ)
    try:
        resp = requests.get(base_url, headers=HEADERS, timeout=12)
        if resp.status_code != 200:
            return [], f"HTTP {resp.status_code}"
        soup = BeautifulSoup(resp.text, "html.parser")
        seen_urls: set[str] = set()
        articles: list[RawArticle] = []
        for a in soup.find_all("a", href=True):
            href = urljoin(base_url, a["href"].strip())
            if not re.search(r"chinapress\.com\.my/\d{8}/", href):
                continue
            title = clean_text(a.get_text(" ", strip=True))
            if len(title) < 10 or not is_chinese_text(title, min_cjk=5):
                continue
            if "倍敏说新闻" in title:
                continue
            if href in seen_urls:
                continue
            seen_urls.add(href)
            articles.append(
                RawArticle(
                    title=title,
                    summary="",
                    url=href,
                    source="中国报",
                    lang="zh",
                    published_dt=now_my,
                )
            )
            if len(articles) >= limit:
                break
        return articles, f"ok ({len(articles)})"
    except Exception as exc:
        return [], f"error: {type(exc).__name__}"


def fetch_enanyang(limit: int = 20) -> tuple[list[RawArticle], str]:
    """Fetch Finance and Nation Chinese articles from eNanyang HTML pages."""
    pages = [
        ("https://www.enanyang.my/%E8%B4%A2%E7%BB%8F", "财经"),
        ("https://www.enanyang.my/%E5%9B%BD%E5%86%85", None),
    ]
    now_my = datetime.now(MY_TZ)
    grouped: dict[str, dict[str, Any]] = {}
    statuses: list[str] = []

    for page_url, hint in pages:
        try:
            resp = requests.get(page_url, headers=HEADERS, timeout=12)
            if resp.status_code != 200:
                statuses.append(f"HTTP {resp.status_code}")
                continue
            soup = BeautifulSoup(resp.text, "html.parser")
            for a in soup.find_all("a", href=True):
                href = urljoin("https://www.enanyang.my/", a["href"].strip())
                if not re.search(r"/news/\d{8}/", href):
                    continue
                text = clean_text(a.get_text(" ", strip=True))
                if len(text) < 8 or not is_chinese_text(text, min_cjk=4):
                    continue
                entry = grouped.setdefault(href, {"texts": [], "hint": hint})
                if text not in entry["texts"]:
                    entry["texts"].append(text)
            statuses.append("ok")
        except Exception as exc:
            statuses.append(type(exc).__name__)

    articles: list[RawArticle] = []
    for href, info in grouped.items():
        texts = sorted(info["texts"], key=len)
        title = texts[0]
        summary = texts[-1] if len(texts) > 1 and len(texts[-1]) > len(title) + 8 else ""
        hint = info["hint"]
        if "/Finance/" in href and hint is None:
            hint = "财经"
        articles.append(
            RawArticle(
                title=title,
                summary=summary,
                url=href,
                source="南洋商报",
                lang="zh",
                published_dt=now_my,
                category_hint=hint,
            )
        )
        if len(articles) >= limit:
            break

    return articles, f"{', '.join(statuses)} ({len(articles)})"


def fetch_article_meta(url: str) -> tuple[str, str]:
    """Lightweight meta-description and og:image lookup for selected articles."""
    summary_out = ""
    image_out = ""
    try:
        resp = requests.get(url, headers=HEADERS, timeout=6)
        if resp.status_code != 200:
            return "", ""
        soup = BeautifulSoup(resp.text, "html.parser")
        for selector in (
            ("meta", {"property": "og:description"}),
            ("meta", {"name": "description"}),
        ):
            tag = soup.find(selector[0], attrs=selector[1])
            if tag and tag.get("content"):
                candidate = clean_text(tag["content"])
                if is_chinese_text(candidate, min_cjk=8):
                    summary_out = truncate_summary(candidate)
                    break
        for selector in (
            ("meta", {"property": "og:image"}),
            ("meta", {"name": "twitter:image"}),
        ):
            tag = soup.find(selector[0], attrs=selector[1])
            if tag and tag.get("content"):
                img = clean_image_url(tag["content"], url)
                if img:
                    image_out = img
                    break
    except Exception:
        pass
    return summary_out, image_out


def normalize_and_translate(raw_articles: list[RawArticle]) -> list[RawArticle]:
    """Ensure 100% of retained articles have clean Simplified Chinese title and summary."""
    zh_articles: list[RawArticle] = []
    en_translated_count = 0
    max_en_translations = 12

    for item in raw_articles:
        if item.lang == "zh" and is_chinese_text(item.title, min_cjk=4):
            item.summary = truncate_summary(item.summary) if item.summary else ""
            zh_articles.append(item)
            continue

        if en_translated_count >= max_en_translations:
            continue

        translated_title = translate_to_zh_cn(item.title)
        if not is_chinese_text(translated_title, min_cjk=4):
            continue

        translated_summary = ""
        if item.summary:
            translated_summary = translate_to_zh_cn(item.summary[:240])
            if not is_chinese_text(translated_summary, min_cjk=4):
                translated_summary = ""

        item.title = translated_title
        item.summary = truncate_summary(translated_summary) if translated_summary else DEFAULT_SUMMARY_FALLBACK
        item.lang = "zh"
        en_translated_count += 1
        zh_articles.append(item)
        time.sleep(0.15)

    return zh_articles


def classify_article(article: RawArticle) -> str:
    """Assign article to 政治, 财经, 股票, 社会, or 综合 via weighted keyword rules."""
    title_l = article.title.lower()
    summary_l = article.summary.lower()
    scores: dict[str, int] = {cat: 0 for cat in CORE_CATEGORIES}

    for cat, keywords in CATEGORY_KEYWORDS.items():
        for kw in keywords:
            if kw in title_l:
                scores[cat] += 3
            if kw in summary_l:
                scores[cat] += 1

    if article.category_hint in scores:
        scores[article.category_hint] += 2

    best_cat = max(CORE_CATEGORIES, key=lambda c: scores[c])
    if scores[best_cat] >= 2:
        return best_cat
    return "综合"


def _normalize_title_for_dedup(title: str) -> str:
    return re.sub(r"[^\w\u4e00-\u9fff]+", "", title.lower())


def _char_bigrams(text: str) -> set[str]:
    if len(text) < 2:
        return {text}
    return {text[i : i + 2] for i in range(len(text) - 1)}


def are_titles_similar(a: str, b: str) -> bool:
    """Detect duplicate coverage of the same event across different outlets."""
    na = _normalize_title_for_dedup(a)
    nb = _normalize_title_for_dedup(b)
    if not na or not nb:
        return False
    if na == nb:
        return True
    if difflib.SequenceMatcher(None, na, nb).ratio() >= 0.52:
        return True
    ba = _char_bigrams(na)
    bb = _char_bigrams(nb)
    union = len(ba | bb)
    if union == 0:
        return False
    return (len(ba & bb) / union) >= 0.45


def deduplicate_articles(articles: list[RawArticle]) -> list[RawArticle]:
    """Merge similar headlines across outlets, boosting cluster_count."""
    # Prefer direct URLs over aggregator links, articles with summaries, and newer timestamps
    sorted_items = sorted(
        articles,
        key=lambda a: (
            not a.is_aggregator,
            bool(a.summary and a.summary != DEFAULT_SUMMARY_FALLBACK),
            a.published_dt.timestamp(),
        ),
        reverse=True,
    )
    kept: list[RawArticle] = []
    for candidate in sorted_items:
        matched = None
        for existing in kept:
            if are_titles_similar(candidate.title, existing.title):
                matched = existing
                break
        if matched is not None:
            matched.cluster_count += 1
            if (not matched.summary or matched.summary == DEFAULT_SUMMARY_FALLBACK) and candidate.summary:
                matched.summary = candidate.summary
            if candidate.published_dt > matched.published_dt:
                matched.published_dt = candidate.published_dt
        else:
            kept.append(candidate)
    return kept


def serialize_article(article: RawArticle) -> dict[str, Any]:
    """Convert RawArticle to output JSON dictionary."""
    return {
        "id": article.id,
        "title": article.title,
        "summary": article.summary or DEFAULT_SUMMARY_FALLBACK,
        "url": article.url,
        "source": article.source,
        "category": article.category,
        "published_at": article.published_dt.strftime("%Y-%m-%d %H:%M"),
        "cluster_count": article.cluster_count,
        "image_url": article.image_url,
    }


def build_top_headlines(deduped: list[RawArticle], limit: int = 5) -> list[RawArticle]:
    """Select top 5 diverse hot stories across categories, prioritizing domestic Malaysian news."""
    ranked = sorted(
        deduped,
        key=lambda a: (
            not a.title.startswith("世界："),
            a.cluster_count,
            a.category != "综合",
            a.published_dt.timestamp(),
        ),
        reverse=True,
    )
    selected: list[RawArticle] = []
    used_ids: set[str] = set()

    # Pass 1: encourage category diversity across core categories
    for cat in CORE_CATEGORIES:
        for item in ranked:
            if item.category == cat and item.id not in used_ids:
                selected.append(item)
                used_ids.add(item.id)
                break
        if len(selected) >= limit:
            return selected[:limit]

    # Pass 2: fill remaining slots by highest rank
    for item in ranked:
        if item.id not in used_ids:
            selected.append(item)
            used_ids.add(item.id)
        if len(selected) >= limit:
            break

    return selected[:limit]


def enrich_missing_summaries(articles: list[RawArticle], max_lookups: int = 28) -> None:
    """Populate Chinese meta descriptions and og:image for top selected items."""
    lookups = 0
    for item in articles:
        needs_summary = not item.summary or item.summary == DEFAULT_SUMMARY_FALLBACK
        needs_image = not item.image_url
        if not needs_summary and not needs_image:
            continue
        if item.is_aggregator or lookups >= max_lookups:
            if not item.summary:
                item.summary = DEFAULT_SUMMARY_FALLBACK
            continue
        meta_sum, meta_img = fetch_article_meta(item.url)
        if needs_summary:
            item.summary = meta_sum or DEFAULT_SUMMARY_FALLBACK
        if needs_image and meta_img:
            item.image_url = meta_img
        lookups += 1


def is_bursa_trading_window(now_my: datetime) -> bool:
    """Return True if within Bursa Malaysia trading windows (Mon-Fri 08:55-12:35 or 14:25-17:10 UTC+8)."""
    if now_my.weekday() >= 5:
        return False
    hhmm = now_my.hour * 100 + now_my.minute
    return (855 <= hhmm <= 1235) or (1425 <= hhmm <= 1710)


def fetch_malaysia_stocks(previous_stocks: list[dict[str, Any]] | None = None) -> tuple[list[dict[str, Any]], bool, str]:
    """Fetch Bursa Malaysia indices & blue-chip counters; skip requests when market is closed."""
    prev_by_symbol = {s.get("symbol"): s for s in (previous_stocks or []) if isinstance(s, dict) and s.get("symbol")}
    now_my = datetime.now(MY_TZ)
    now_str = now_my.strftime("%Y-%m-%d %H:%M")

    # Skip yfinance requests during closed hours if we already have previous valid stock data
    if not is_bursa_trading_window(now_my) and len(prev_by_symbol) == len(MALAYSIA_STOCKS):
        preserved = []
        for meta in MALAYSIA_STOCKS:
            entry = dict(prev_by_symbol[meta["symbol"]])
            entry["stale"] = False
            preserved.append(entry)
        return preserved, False, "休市中"

    results: list[dict[str, Any]] = []
    latest_quote_date = None

    for meta in MALAYSIA_STOCKS:
        sym = meta["symbol"]
        record: dict[str, Any] | None = None
        try:
            ticker = yf.Ticker(sym)
            hist_1d = ticker.history(period="5d", interval="1d")
            closes_1d = hist_1d["Close"].dropna() if not hist_1d.empty and "Close" in hist_1d else None
            hist_5m = ticker.history(period="1d", interval="5m")
            closes_5m = hist_5m["Close"].dropna() if not hist_5m.empty and "Close" in hist_5m else None

            if closes_1d is not None and len(closes_1d) >= 1:
                latest = float(closes_1d.iloc[-1])
                prev = float(closes_1d.iloc[-2]) if len(closes_1d) >= 2 else latest
                quote_as_of = now_str

                if closes_5m is not None and len(closes_5m) >= 1:
                    latest_5m = float(closes_5m.iloc[-1])
                    if math.isfinite(latest_5m) and latest_5m > 0:
                        latest = latest_5m
                        ts_5m = closes_5m.index[-1]
                        try:
                            ts_my = ts_5m.tz_convert(MY_TZ) if ts_5m.tzinfo else ts_5m.replace(tzinfo=MY_TZ)
                            quote_as_of = ts_my.strftime("%Y-%m-%d %H:%M")
                            if latest_quote_date is None or ts_my.date() > latest_quote_date:
                                latest_quote_date = ts_my.date()
                            ts_1d = closes_1d.index[-1]
                            ts_1d_my = ts_1d.tz_convert(MY_TZ) if ts_1d.tzinfo else ts_1d.replace(tzinfo=MY_TZ)
                            if ts_my.date() > ts_1d_my.date():
                                prev = float(closes_1d.iloc[-1])
                        except Exception:
                            pass

                if math.isfinite(latest) and math.isfinite(prev) and prev > 0:
                    change = latest - prev
                    change_pct = round((change / prev) * 100.0, 2)
                    if change_pct > 0.0:
                        sign = "up"
                    elif change_pct < 0.0:
                        sign = "down"
                    else:
                        sign = "flat"

                    prefix = "+" if sign == "up" else ""
                    decimals = 3 if meta["unit"] == "FX" else 2
                    record = {
                        "symbol": sym,
                        "name": meta["name"],
                        "short_name": meta["short_name"],
                        "unit": meta["unit"],
                        "price": round(latest, decimals),
                        "price_display": f"{latest:,.{decimals}f}",
                        "change": round(change, 3),
                        "change_pct": change_pct,
                        "change_display": f"{prefix}{change_pct:.2f}%",
                        "change_sign": sign,
                        "as_of": quote_as_of,
                        "stale": False,
                    }
        except Exception:
            record = None

        if record is None and sym in prev_by_symbol:
            fallback = dict(prev_by_symbol[sym])
            fallback["stale"] = True
            record = fallback

        if record is not None:
            results.append(record)

    market_open = is_bursa_trading_window(now_my) and (latest_quote_date == now_my.date())
    market_status = "交易中" if market_open else "休市中"
    return results, market_open, market_status


def load_previous_payload(path: Path) -> dict[str, Any]:
    """Read previous docs/news.json for fail-safe fallback if needed."""
    if not path.exists():
        return {}
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except Exception:
        return {}


def fetch_google_trends_my() -> set[str]:
    """Fetch free Malaysia trending keywords from Google Trends RSS (best effort)."""
    url = "https://trends.google.com/trending/rss?geo=MY"
    keywords: set[str] = set()
    try:
        resp = requests.get(url, headers=HEADERS, timeout=6)
        if resp.status_code != 200:
            return keywords
        feed = feedparser.parse(resp.content)
        for entry in feed.entries[:25]:
            title = clean_text(entry.get("title", "")).lower()
            if len(title) >= 2:
                keywords.add(title)
    except Exception:
        pass
    return keywords


def load_recent_pool(now_my: datetime) -> list[dict[str, Any]]:
    """Load rolling 72-hour article pool from docs/recent_pool.json."""
    if not RECENT_POOL_PATH.exists():
        return []
    try:
        raw = json.loads(RECENT_POOL_PATH.read_text(encoding="utf-8"))
        if not isinstance(raw, list):
            return []
        cutoff = now_my - timedelta(hours=72)
        kept: list[dict[str, Any]] = []
        for item in raw:
            if not isinstance(item, dict) or not item.get("url") or not item.get("title"):
                continue
            dt = parse_datetime_my(item.get("published_at"), fallback=now_my)
            if dt >= cutoff:
                kept.append(item)
        return kept
    except Exception:
        return []


def merge_into_pool(
    existing_pool: list[dict[str, Any]],
    fresh_articles: list[RawArticle],
    now_my: datetime,
    max_items: int = 160,
) -> list[dict[str, Any]]:
    """Merge newly fetched serialized articles into the 72h rolling pool."""
    cutoff = now_my - timedelta(hours=72)
    by_url: dict[str, dict[str, Any]] = {}

    for item in existing_pool:
        url = str(item.get("url", "")).strip()
        if not url:
            continue
        dt = parse_datetime_my(item.get("published_at"), fallback=now_my)
        if dt >= cutoff:
            by_url[url] = dict(item)

    for art in fresh_articles:
        ser = serialize_article(art)
        url = ser["url"]
        prev = by_url.get(url)
        if prev is not None:
            if (not ser["summary"] or ser["summary"] == DEFAULT_SUMMARY_FALLBACK) and prev.get("summary"):
                ser["summary"] = prev["summary"]
            if not ser["image_url"] and prev.get("image_url"):
                ser["image_url"] = prev["image_url"]
        by_url[url] = ser

    merged = list(by_url.values())
    merged.sort(key=lambda x: str(x.get("published_at", "")), reverse=True)
    return merged[:max_items]


def _recency_decay(latest_dt: datetime, now_my: datetime) -> float:
    age_hours = max(0.0, (now_my - latest_dt).total_seconds() / 3600.0)
    if age_hours <= 12.0:
        return 1.0
    if age_hours <= 24.0:
        return 0.85
    if age_hours <= 48.0:
        return 0.65
    return 0.45


def _pick_topic_title(items: list[dict[str, Any]]) -> str:
    """Select the clearest representative Chinese title from a topic cluster."""
    preferred_sources = {"星洲网", "南洋商报", "中国报", "东方日报", "当今大马", "马新社"}
    ranked = sorted(
        items,
        key=lambda a: (
            not str(a.get("title", "")).startswith("世界："),
            a.get("source") in preferred_sources,
            12 <= len(str(a.get("title", ""))) <= 34,
            bool(a.get("image_url")),
            str(a.get("published_at", "")),
        ),
        reverse=True,
    )
    return str(ranked[0].get("title", "")).strip()


def build_topics(
    pool_items: list[dict[str, Any]],
    trend_keywords: set[str],
    now_my: datetime,
    limit: int = 10,
) -> list[dict[str, Any]]:
    """Cluster 72h pool articles into ranked hot topics with objective hot_score."""
    clusters: list[list[dict[str, Any]]] = []
    for item in pool_items:
        title = str(item.get("title", "")).strip()
        if not title or not is_chinese_text(title, min_cjk=4):
            continue
        matched_cluster = None
        for cluster in clusters:
            if any(are_titles_similar(title, str(member.get("title", ""))) for member in cluster):
                matched_cluster = cluster
                break
        if matched_cluster is not None:
            if all(m.get("url") != item.get("url") for m in matched_cluster):
                matched_cluster.append(item)
        else:
            clusters.append([item])

    raw_topics: list[dict[str, Any]] = []
    multi_clusters = [c for c in clusters if len(c) >= 2]
    chosen_clusters = list(multi_clusters)
    if len(chosen_clusters) < 3:
        singles = [
            c for c in clusters
            if len(c) == 1 and not str(c[0].get("title", "")).startswith("世界：")
        ]
        singles.sort(key=lambda c: str(c[0].get("published_at", "")), reverse=True)
        for s in singles:
            chosen_clusters.append(s)
            if len(chosen_clusters) >= 5:
                break

    for cluster in chosen_clusters:
        cluster.sort(key=lambda x: str(x.get("published_at", "")), reverse=True)
        sources = {str(x.get("source", "")).strip() for x in cluster if x.get("source")}
        source_count = len(sources)
        article_count = len(cluster)
        topic_title = _pick_topic_title(cluster)
        latest_str = str(cluster[0].get("published_at", now_my.strftime("%Y-%m-%d %H:%M")))
        latest_dt = parse_datetime_my(latest_str, fallback=now_my)

        title_l = topic_title.lower()
        trend_hit = any(kw in title_l for kw in trend_keywords if len(kw) >= 2)
        base_score = source_count * 10.0 + article_count * 3.0 + (8.0 if trend_hit else 0.0)
        hot_score = round(base_score * _recency_decay(latest_dt, now_my), 1)

        cat_counts: dict[str, int] = {}
        for x in cluster:
            c = str(x.get("category", "综合"))
            cat_counts[c] = cat_counts.get(c, 0) + 1
        dominant_cat = max(cat_counts.items(), key=lambda kv: kv[1])[0]
        topic_id = hashlib.sha1(topic_title.encode("utf-8")).hexdigest()[:12]

        raw_topics.append(
            {
                "topic_id": topic_id,
                "topic_title": topic_title,
                "category": dominant_cat,
                "hot_score": hot_score,
                "hot_level": "持续关注",
                "source_count": source_count,
                "article_count": article_count,
                "latest_at": latest_str,
                "articles": cluster[:8],
            }
        )

    raw_topics.sort(key=lambda t: (t["hot_score"], t["source_count"], t["latest_at"]), reverse=True)
    top_topics = raw_topics[:limit]
    for idx, t in enumerate(top_topics):
        if t["source_count"] >= 3 or (idx < 3 and t["hot_score"] >= 25.0):
            t["hot_level"] = "全马焦点"
        elif t["source_count"] >= 2:
            t["hot_level"] = "热门关注"
        else:
            t["hot_level"] = "持续关注"
    return top_topics


def build_payload() -> dict[str, Any]:
    """Run full data collection, translation, deduplication, and stock fetch pipeline."""
    prev_payload = load_previous_payload(OUTPUT_PATH)
    now_my = datetime.now(MY_TZ)
    sources_status: dict[str, str] = {}
    collected: list[RawArticle] = []

    fetch_jobs = [
        ("马新社中文", lambda: fetch_rss_source("https://www.bernama.com/man/rssfeed.php", "马新社", "zh", limit=12)),
        ("当今大马", lambda: fetch_rss_source("https://www.malaysiakini.com/zh/rss/news.rss", "当今大马", "zh", limit=12)),
        ("东方日报", lambda: fetch_oriental_daily(limit=20)),
        ("星洲网", lambda: fetch_sinchew(limit=20)),
        ("中国报", lambda: fetch_chinapress(limit=18)),
        ("南洋商报", lambda: fetch_enanyang(limit=20)),
        ("马新社英文", lambda: fetch_rss_source("https://www.bernama.com/en/rssfeed.php", "马新社", "en", limit=6)),
        (
            "The Star",
            lambda: fetch_rss_source(
                "https://news.google.com/rss/search?q=site:thestar.com.my+when:2d&hl=en-MY&gl=MY&ceid=MY:en",
                "The Star",
                "en",
                limit=6,
                is_aggregator=True,
            ),
        ),
        (
            "The Edge",
            lambda: fetch_rss_source(
                "https://news.google.com/rss/search?q=site:theedgemalaysia.com+when:2d&hl=en-MY&gl=MY&ceid=MY:en",
                "The Edge",
                "en",
                limit=6,
                category_hint="股票",
                is_aggregator=True,
            ),
        ),
    ]

    for label, fn in fetch_jobs:
        items, status = fn()
        sources_status[label] = status
        collected.extend(items)

    zh_articles = normalize_and_translate(collected)
    for item in zh_articles:
        item.category = classify_article(item)

    deduped = deduplicate_articles(zh_articles)

    categories: dict[str, list[dict[str, Any]]] = {}
    selected_objects: list[RawArticle] = []
    for cat in CORE_CATEGORIES:
        cat_items = [a for a in deduped if a.category == cat]
        cat_items.sort(key=lambda a: (a.cluster_count, a.published_dt.timestamp()), reverse=True)
        chosen = cat_items[:5]
        selected_objects.extend(chosen)
        categories[cat] = chosen  # temporary RawArticle list, serialized after summary enrichment

    general_items = [a for a in deduped if a.category == "综合"]
    general_items.sort(key=lambda a: (a.cluster_count, a.published_dt.timestamp()), reverse=True)
    if general_items:
        chosen_gen = general_items[:5]
        selected_objects.extend(chosen_gen)
        categories["综合"] = chosen_gen

    top_objects = build_top_headlines(deduped, limit=5)
    selected_objects.extend(top_objects)

    # Deduplicate object identities for summary and image enrichment
    unique_selected = list({id(obj): obj for obj in selected_objects}.values())
    enrich_missing_summaries(unique_selected, max_lookups=28)

    serialized_categories = {
        cat: [serialize_article(a) for a in items] for cat, items in categories.items()
    }
    serialized_top = [serialize_article(a) for a in top_objects]

    # Fail-safe: preserve previous news if all feeds unexpectedly returned 0 items
    if not serialized_top and prev_payload.get("top_headlines"):
        serialized_top = prev_payload["top_headlines"]
        serialized_categories = prev_payload.get("categories", serialized_categories)

    # Update 72h rolling pool and build ranked cross-outlet hot topics
    existing_pool = load_recent_pool(now_my)
    # Seed pool from enriched unique_selected + all zh_articles so multi-outlet clusters are retained
    pool_source = list(zh_articles)
    enriched_by_url = {a.url: a for a in unique_selected}
    pool_source = [enriched_by_url.get(a.url, a) for a in pool_source]
    merged_pool = merge_into_pool(existing_pool, pool_source, now_my, max_items=160)
    RECENT_POOL_PATH.parent.mkdir(parents=True, exist_ok=True)
    RECENT_POOL_PATH.write_text(json.dumps(merged_pool, ensure_ascii=False, indent=2), encoding="utf-8")

    trend_keywords = fetch_google_trends_my()
    topics = build_topics(merged_pool, trend_keywords, now_my, limit=10)

    stocks, market_open, market_status = fetch_malaysia_stocks(prev_payload.get("stocks"))

    return {
        "updated_at": now_my.strftime("%Y-%m-%d %H:%M"),
        "updated_time": now_my.strftime("%H:%M"),
        "timezone": "Asia/Kuala_Lumpur (UTC+8)",
        "market_open": market_open,
        "market_status": market_status,
        "stocks": stocks,
        "top_headlines": serialized_top,
        "categories": serialized_categories,
        "topics": topics,
        "sources_status": sources_status,
    }


def main() -> None:
    payload = build_payload()
    OUTPUT_PATH.parent.mkdir(parents=True, exist_ok=True)
    OUTPUT_PATH.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
    print(
        f"Saved {OUTPUT_PATH} | updated_at={payload['updated_at']} | "
        f"stocks={len(payload['stocks'])} | top={len(payload['top_headlines'])} | "
        f"sources={payload['sources_status']}"
    )


if __name__ == "__main__":
    main()
