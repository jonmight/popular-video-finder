"""Local Streamlit app for indexing public video metadata on permitted sites."""
import json
import re
import time
from urllib.parse import urldefrag, urljoin, urlparse
from urllib.robotparser import RobotFileParser

import pandas as pd
import requests
import streamlit as st
from bs4 import BeautifulSoup

AGENT = "PopularVideoMetadataIndexer/1.0"
session = requests.Session()
session.headers.update({"User-Agent": AGENT})
robots_cache = {}


def permitted(url):
    parsed = urlparse(url)
    if parsed.scheme not in ("http", "https") or not parsed.hostname or parsed.username:
        return False
    origin = f"{parsed.scheme}://{parsed.netloc}"
    if origin not in robots_cache:
        parser = RobotFileParser()
        try:
            response = session.get(origin + "/robots.txt", timeout=10, allow_redirects=False)
            if response.status_code == 404:
                robots_cache[origin] = None
            elif response.ok:
                parser.parse(response.text.splitlines())
                robots_cache[origin] = parser
            else:
                robots_cache[origin] = False
        except requests.RequestException:
            robots_cache[origin] = False
    rules = robots_cache[origin]
    return rules is None or (rules is not False and rules.can_fetch(AGENT, url))


def fetch(url):
    if not permitted(url):
        raise ValueError("URL invalid, disallowed, or robots.txt unavailable")
    response = session.get(url, timeout=15, allow_redirects=False)
    response.raise_for_status()
    if 300 <= response.status_code < 400:
        raise ValueError("Redirect not followed; provide the destination URL directly")
    if "html" not in response.headers.get("Content-Type", "").lower():
        raise ValueError("Not an HTML page")
    if len(response.content) > 3_000_000:
        raise ValueError("Page too large")
    time.sleep(0.8)
    return BeautifulSoup(response.content, "html.parser")


def metadata(soup, *names):
    for name in names:
        tag = soup.find("meta", property=name) or soup.find("meta", attrs={"name": name})
        if tag and tag.get("content"):
            return tag["content"].strip()
    return ""


def video_objects(soup):
    for script in soup.select('script[type="application/ld+json"]'):
        try:
            data = json.loads(script.string or script.get_text())
        except (ValueError, TypeError):
            continue
        queue = data if isinstance(data, list) else [data]
        while queue:
            obj = queue.pop()
            if not isinstance(obj, dict):
                continue
            if "VideoObject" in str(obj.get("@type", "")):
                yield obj
            graph = obj.get("@graph", [])
            queue.extend(graph if isinstance(graph, list) else [graph])


def parse_count(value):
    match = re.search(r"(\d+(?:\.\d+)?)\s*([KMB])?", str(value), re.I)
    if not match:
        return None
    factor = {"K": 1_000, "M": 1_000_000, "B": 1_000_000_000}
    return int(float(match[1]) * factor.get((match[2] or "").upper(), 1))


def views(obj, soup):
    stats = obj.get("interactionStatistic", [])
    if isinstance(stats, dict):
        stats = [stats]
    for stat in stats:
        if isinstance(stat, dict) and any(
            action in str(stat.get("interactionType", ""))
            for action in ("WatchAction", "ViewAction")
        ):
            result = parse_count(stat.get("userInteractionCount"))
            if result is not None:
                return result
    return parse_count(metadata(soup, "video:views", "video:view_count"))


def links(soup, listing, selector):
    result = set()
    try:
        anchors = soup.select(selector)
    except Exception as exc:
        raise ValueError(f"Invalid CSS selector: {exc}") from exc
    for anchor in anchors:
        href = anchor.get("href")
        if not href:
            continue
        url = urldefrag(urljoin(listing, href)).url
        if (urlparse(url).netloc == urlparse(listing).netloc
                and re.search(r"/(?:video|videos|watch|view_video)(?:/|\.|\?|$)", url, re.I)):
            result.add(url)
    return sorted(result)


def details(url):
    soup = fetch(url)
    obj = next(video_objects(soup), {})
    if not obj and not metadata(soup, "og:video", "og:video:url", "twitter:player"):
        return None
    title = obj.get("name") or metadata(soup, "og:title", "twitter:title")
    if not title and soup.title:
        title = soup.title.get_text(" ", strip=True)
    keywords = obj.get("keywords") or metadata(soup, "keywords")
    tags = ([part.strip() for part in keywords.split(",")]
            if isinstance(keywords, str) else keywords if isinstance(keywords, list) else [])
    tags += [a.get_text(" ", strip=True) for a in soup.select('a[rel="tag"]')]
    creator = obj.get("creator") or obj.get("author") or ""
    if isinstance(creator, dict):
        creator = creator.get("name", "")
    return {"title": title or "(Untitled)", "views": views(obj, soup),
            "tags": ", ".join(sorted({str(t).strip() for t in tags if str(t).strip()})),
            "duration": obj.get("duration", ""), "published": obj.get("uploadDate", ""),
            "creator": creator, "site": urlparse(url).netloc, "url": url}


st.set_page_config(page_title="Popular Video Finder", layout="wide")
st.title("Popular Video Finder")
st.caption("Public metadata only. Results cover supplied listing pages, not the entire internet.")
if not st.checkbox("I am an adult and will access only sites that permit automated retrieval"):
    st.stop()

raw_urls = st.text_area("Popular / most-viewed listing URLs (one per line)")
selector = st.text_input("Video-link CSS selector", value="a[href]")
limit = st.slider("Maximum video pages per listing", 5, 100, 30)
if st.button("Find videos", type="primary"):
    st.session_state["results"] = []
    listings = list(dict.fromkeys(line.strip() for line in raw_urls.splitlines() if line.strip()))
    if not listings:
        st.warning("Enter at least one listing URL.")
    else:
        candidates = set()
        for listing in listings[:10]:
            try:
                candidates.update(links(fetch(listing), listing, selector)[:limit])
            except (ValueError, requests.RequestException) as exc:
                st.warning(f"Skipped {listing}: {exc}")
        rows = []
        progress = st.progress(0)
        for index, url in enumerate(sorted(candidates), 1):
            try:
                record = details(url)
                if record:
                    rows.append(record)
            except (ValueError, requests.RequestException) as exc:
                st.warning(f"Skipped {url}: {exc}")
            progress.progress(index / len(candidates))
        st.session_state["results"] = rows
        st.success(f"Found {len(rows)} videos from {len(candidates)} candidate links.")

if st.session_state.get("results"):
    df = pd.DataFrame(st.session_state["results"])
    query = st.text_input("Filter by tag or title").strip()
    if query:
        df = df[df["tags"].str.contains(query, case=False, regex=False)
                | df["title"].str.contains(query, case=False, regex=False)]
    df = df.sort_values("views", ascending=False, na_position="last")
    st.dataframe(df, column_config={"url": st.column_config.LinkColumn("Video page")},
                 hide_index=True, use_container_width=True)
    st.download_button("Download CSV", df.to_csv(index=False).encode("utf-8"),
                       "popular_videos.csv", "text/csv")
