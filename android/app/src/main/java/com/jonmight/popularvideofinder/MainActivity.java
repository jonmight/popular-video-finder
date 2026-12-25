package com.jonmight.popularvideofinder;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.*;
import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.Connection;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.regex.*;

public class MainActivity extends Activity {
    private static final String AGENT = "PopularVideoMetadataIndexer/1.0";
    private EditText urls, filter;
    private LinearLayout results;
    private TextView status;
    private Button search, export;
    private CheckBox adult;
    private final List<Video> videos = new ArrayList<>();
    private final Map<String, List<String>> robots = new HashMap<>();
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final int SAVE_CSV = 17;

    static class Video {
        String title, tags, duration, published, site, url;
        Long views;
    }

    private int dp(int value) { return (int)(value * getResources().getDisplayMetrics().density); }
    private TextView text(String value, int size) {
        TextView t = new TextView(this); t.setText(value); t.setTextSize(size);
        t.setPadding(0, dp(7), 0, dp(7)); return t;
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView scroller = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(18), dp(18), dp(30));
        scroller.addView(root);
        root.addView(text("Popular Video Finder", 24));
        root.addView(text("Public metadata from listing pages you provide. No video downloads or playback.", 14));
        adult = new CheckBox(this);
        adult.setText("I am an adult and will access only sites that permit automated retrieval");
        root.addView(adult);
        urls = new EditText(this);
        urls.setHint("Popular / most-viewed page URLs, one per line");
        urls.setMinLines(3); urls.setInputType( android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        root.addView(urls);
        search = new Button(this); search.setText("Find videos"); root.addView(search);
        filter = new EditText(this); filter.setHint("Filter by title or tag"); root.addView(filter);
        export = new Button(this); export.setText("Export CSV"); export.setEnabled(false); root.addView(export);
        status = text("Enter up to 5 listing URLs. Results depend on each site's public metadata.", 13);
        root.addView(status);
        results = new LinearLayout(this); results.setOrientation(LinearLayout.VERTICAL);
        root.addView(results);
        setContentView(scroller);
        search.setOnClickListener(v -> startSearch());
        export.setOnClickListener(v -> {
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            intent.setType("text/csv"); intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.putExtra(Intent.EXTRA_TITLE, "popular_videos.csv");
            startActivityForResult(intent, SAVE_CSV);
        });
        filter.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s,int start,int count,int after) {}
            public void onTextChanged(CharSequence s,int start,int before,int count) { render(); }
            public void afterTextChanged(android.text.Editable e) {}
        });
    }

    private void startSearch() {
        if (!adult.isChecked()) { Toast.makeText(this, "Confirm adult access first", Toast.LENGTH_SHORT).show(); return; }
        String[] lines = urls.getText().toString().split("\\r?\\n");
        if (urls.getText().toString().trim().isEmpty()) { status.setText("Enter a listing URL."); return; }
        search.setEnabled(false); export.setEnabled(false);
        videos.clear(); render(); status.setText("Checking pages…");
        worker.execute(() -> {
            List<Video> found = new ArrayList<>();
            List<String> errors = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();
            int listings = 0;
            for (String line : lines) {
                String listing = line.trim(); if (listing.isEmpty()) continue;
                if (++listings > 5) break;
                try {
                    Document page = fetch(listing);
                    String host = new java.net.URI(listing).getHost();
                    int added = 0;
                    for (Element a : page.select("a[href]")) {
                        String link = a.absUrl("href").split("#", 2)[0];
                        java.net.URI uri;
                        try { uri = new java.net.URI(link); } catch (Exception e) { continue; }
                        if (host == null || uri.getHost() == null || !host.equalsIgnoreCase(uri.getHost())) continue;
                        if (!uri.getPath().matches("(?i).*/(video|videos|watch|view_video)(/.*|\\.php|)$")) continue;
                        if (!seen.add(link)) continue;
                        try {
                            Video video = details(link);
                            if (video != null) found.add(video);
                        } catch (Exception e) { errors.add("Video skipped: " + e.getMessage()); }
                        if (++added >= 30) break;
                    }
                } catch (Exception e) { errors.add("Listing skipped: " + e.getMessage()); }
            }
            found.sort((a,b) -> {
                if (a.views == null) return b.views == null ? 0 : 1;
                if (b.views == null) return -1;
                return Long.compare(b.views,a.views);
            });
            runOnUiThread(() -> {
                videos.addAll(found); render(); search.setEnabled(true);
                export.setEnabled(!videos.isEmpty());
                status.setText("Found " + found.size() + " videos from supplied pages." +
                    (errors.isEmpty() ? "" : " " + errors.size() + " pages skipped; check site permissions or metadata."));
            });
        });
    }

    private Document fetch(String url) throws Exception {
        java.net.URI uri = new java.net.URI(url);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null)
            throw new IllegalArgumentException("Use a valid HTTPS URL");
        if (!allowed(uri)) throw new IllegalArgumentException("Blocked or robots.txt unavailable: " + uri.getHost());
        Connection.Response response = Jsoup.connect(url).userAgent(AGENT).timeout(15000)
                .followRedirects(false).ignoreHttpErrors(false).maxBodySize(3_000_000).execute();
        if (!response.contentType().toLowerCase(Locale.ROOT).contains("html")) throw new IllegalArgumentException("Not HTML");
        Thread.sleep(800);
        return response.parse();
    }

    // Conservative robots.txt handling: fail closed if unavailable or directives are unsupported.
    private boolean allowed(java.net.URI uri) throws Exception {
        String origin = uri.getScheme() + "://" + uri.getRawAuthority();
        if (!robots.containsKey(origin)) {
            try {
                Connection.Response response = Jsoup.connect(origin + "/robots.txt")
                        .userAgent(AGENT).timeout(10000).followRedirects(false)
                        .ignoreHttpErrors(true).execute();
                if (response.statusCode() == 404) robots.put(origin, Collections.emptyList());
                else if (response.statusCode() != 200) robots.put(origin, null);
                else robots.put(origin, Arrays.asList(response.body().split("\\r?\\n")));
            } catch (Exception e) { robots.put(origin, null); }
        }
        List<String> lines = robots.get(origin);
        if (lines == null) return false;
        String agent = AGENT.split("/")[0].toLowerCase(Locale.ROOT);
        int specificity = -1, group = -1;
        List<String[]> rules = new ArrayList<>();
        for (String raw : lines) {
            String line = raw.split("#",2)[0].trim();
            if (line.isEmpty()) { group = -1; continue; }
            int colon = line.indexOf(':'); if (colon < 0) continue;
            String key = line.substring(0,colon).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(colon+1).trim();
            if (key.equals("user-agent")) {
                int match = value.equals("*") ? 0 : value.equalsIgnoreCase(agent) ? 1 : -1;
                group = Math.max(group,match);
                if (group > specificity) { specificity = group; rules.clear(); }
            } else if ((key.equals("allow") || key.equals("disallow")) && group >= 0 && group == specificity) {
                rules.add(new String[]{key,value});
            }
        }
        String path = uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
        int best = -1; boolean permit = true;
        for (String[] rule : rules) {
            String pattern = rule[1]; if (pattern.isEmpty()) continue;
            String regex = "^" + Pattern.quote(pattern).replace("*", "\\E.*\\Q").replace("$", "\\E$\\Q");
            if (Pattern.compile(regex).matcher(path).find() && pattern.length() >= best) {
                if (pattern.length() > best || rule[0].equals("allow")) { best = pattern.length(); permit = rule[0].equals("allow"); }
            }
        }
        return permit;
    }

    private String meta(Document doc, String name) {
        Element element = doc.selectFirst("meta[property=\"" + name + "\"],meta[name=\"" + name + "\"]");
        return element == null ? "" : element.attr("content");
    }
    private JSONObject videoObject(Object object) {
        if (object instanceof JSONArray) {
            JSONArray array = (JSONArray)object;
            for (int i=0; i<array.length(); i++) { JSONObject found = videoObject(array.opt(i)); if (found != null) return found; }
        } else if (object instanceof JSONObject) {
            JSONObject json = (JSONObject)object;
            if (json.optString("@type").contains("VideoObject")) return json;
            return videoObject(json.opt("@graph"));
        }
        return null;
    }
    private Long count(Object value) {
        if (value == null) return null;
        Matcher m = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*([KMB])?", Pattern.CASE_INSENSITIVE).matcher(value.toString());
        if (!m.find()) return null;
        double multiplier = m.group(2) == null ? 1 : "K".equalsIgnoreCase(m.group(2)) ? 1000 : "M".equalsIgnoreCase(m.group(2)) ? 1000000 : 1000000000;
        return (long)(Double.parseDouble(m.group(1))*multiplier);
    }
    private Video details(String url) throws Exception {
        Document doc = fetch(url);
        JSONObject obj = null;
        for (Element script : doc.select("script[type=application/ld+json]")) {
            try { obj = videoObject(new org.json.JSONTokener(script.data()).nextValue()); if (obj != null) break; }
            catch (Exception ignored) {}
        }
        if (obj == null && meta(doc,"og:video").isEmpty() && meta(doc,"twitter:player").isEmpty()) return null;
        Video v = new Video(); v.url = url; v.site = new java.net.URI(url).getHost();
        v.title = obj == null ? "" : obj.optString("name","");
        if (v.title.isEmpty()) v.title = meta(doc,"og:title");
        if (v.title.isEmpty()) v.title = doc.title();
        v.duration = obj == null ? "" : obj.optString("duration","");
        v.published = obj == null ? "" : obj.optString("uploadDate","");
        Object keywords = obj == null ? null : obj.opt("keywords");
        Set<String> tags = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        if (keywords instanceof JSONArray) {
            JSONArray array = (JSONArray)keywords;
            for (int i=0;i<array.length();i++) tags.add(array.optString(i));
        } else {
            String raw = keywords == null ? meta(doc,"keywords") : keywords.toString();
            for (String tag : raw.split(",")) if (!tag.trim().isEmpty()) tags.add(tag.trim());
        }
        for (Element tag : doc.select("a[rel=tag]")) tags.add(tag.text());
        v.tags = String.join(", ",tags);
        if (obj != null) {
            Object stats = obj.opt("interactionStatistic");
            if (stats instanceof JSONObject) stats = new JSONArray().put(stats);
            if (stats instanceof JSONArray) {
                JSONArray array = (JSONArray)stats;
                for (int i=0;i<array.length();i++) {
                    JSONObject stat = array.optJSONObject(i);
                    if (stat != null && (stat.optString("interactionType").contains("WatchAction") || stat.optString("interactionType").contains("ViewAction"))) {
                        v.views = count(stat.opt("userInteractionCount")); if (v.views != null) break;
                    }
                }
            }
        }
        if (v.views == null) v.views = count(meta(doc,"video:views"));
        return v;
    }

    private void render() {
        if (results == null) return;
        results.removeAllViews();
        String q = filter.getText().toString().toLowerCase(Locale.ROOT).trim();
        for (Video video : videos) {
            if (!video.title.toLowerCase(Locale.ROOT).contains(q) && !video.tags.toLowerCase(Locale.ROOT).contains(q)) continue;
            TextView card = text(video.title + "\n" + video.site + " · " + (video.views == null ? "Views unavailable" : String.format(Locale.US,"%,d views",video.views)) +
                (video.tags.isEmpty() ? "" : "\nTags: " + video.tags) + "\nTap to open video page", 15);
            results.addView(card);
            card.setOnClickListener(v -> startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(video.url))));
            View divider = new View(this); divider.setBackgroundColor(0xffcccccc);
            results.addView(divider, new LinearLayout.LayoutParams(-1,dp(1)));
        }
    }
    private String csv(String value) { return "\"" + (value == null ? "" : value).replace("\"","\"\"") + "\""; }
    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request,result,data);
        if (request != SAVE_CSV || result != RESULT_OK || data == null) return;
        try (OutputStream stream = getContentResolver().openOutputStream(data.getData())) {
            StringBuilder out = new StringBuilder("title,views,tags,duration,published,site,url\n");
            for (Video v : videos) out.append(csv(v.title)).append(',').append(v.views == null ? "" : v.views).append(',')
                    .append(csv(v.tags)).append(',').append(csv(v.duration)).append(',').append(csv(v.published))
                    .append(',').append(csv(v.site)).append(',').append(csv(v.url)).append('\n');
            stream.write(out.toString().getBytes(StandardCharsets.UTF_8));
            Toast.makeText(this,"CSV saved",Toast.LENGTH_SHORT).show();
        } catch (Exception e) { Toast.makeText(this,"Export failed: " + e.getMessage(),Toast.LENGTH_LONG).show(); }
    }
    @Override protected void onDestroy() { worker.shutdownNow(); super.onDestroy(); }
}
