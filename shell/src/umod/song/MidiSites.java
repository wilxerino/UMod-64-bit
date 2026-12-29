package umod.song;

import android.util.Xml;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Searches bitmidi.com and midisfree.com and fetches single files from them, only when the player asks. This is the one
 * thing the app uses the internet for. Neither site documents an interface for this, so either may stop working.
 */
public final class MidiSites {
    public static final class Hit {
        public final Site site;
        public final String title;
        /** Its page on the site, for the browser. */
        public final String page;
        /** How often it was played there, -1 when the site does not tell. */
        public final int plays;
        private final String path;
        private byte[] file; // once fetched

        private Hit(Site site, String title, String page, int plays, String path) {
            this.site = site;
            this.title = Imports.name(title.replaceAll("(?i)\\.(midi?|kar|rmi)$", "").replace('_', ' '), "No title");
            this.page = page;
            this.plays = plays;
            this.path = path;
        }
    }

    /** Told what is going on; false gives up. */
    public interface Alive { boolean at(String stage); }

    public enum Site {
        BITMIDI("BitMidi", "bitmidi.com") {
            @Override boolean page(String words, int page, List<Hit> out) throws IOException, JSONException {
                JSONArray l = new JSONObject(text("/api/midi/search?q=" + words + "&page=" + page)).getJSONObject("result").getJSONArray("results");
                for (int i = 0; i < l.length(); i++) {
                    JSONObject o = l.getJSONObject(i);
                    String path = o.getString("downloadUrl"), at = o.getString("url");
                    if (path.matches("/uploads/[\\w.-]+") && at.matches("/[\\w./%-]{1,300}")) out.add(new Hit(this, o.getString("name"), "https://" + host + at, o.optInt("plays", -1), path));
                }
                return l.length() == 15;
            }

            @Override void fetch(Hit h, OutputStream out, Alive alive) throws IOException { load(h.path, null, out, MAX_FILE, alive); }
        },
        MIDISFREE("midisfree.com", "midisfree.com") {
            @Override boolean page(String words, int page, List<Hit> out) throws IOException, XmlPullParserException {
                XmlPullParser p = Xml.newPullParser();
                String feed;
                try { feed = text("/?feed=rss2&s=" + words + "&paged=" + (page + 1)); }
                catch (Missing e) { return false; } // past the last page
                p.setInput(new ByteArrayInputStream(feed.getBytes("UTF-8")), "UTF-8");
                String title = null;
                boolean item = false;
                int items = 0;
                for (int e = p.next(); e != XmlPullParser.END_DOCUMENT; e = p.next()) {
                    if (e != XmlPullParser.START_TAG) continue;
                    if (p.getName().equals("item")) { item = true; title = null; items++; }
                    else if (item && p.getName().equals("title")) title = p.nextText();
                    else if (item && p.getName().equals("link")) {
                        String at = p.nextText().trim(), start = "https://" + host;
                        if (title != null && at.matches(Pattern.quote(start) + "/download/[^/?#\\s\\p{Cntrl}]{1,300}/")) out.add(new Hit(this, title, at, -1, at.substring(start.length())));
                    }
                }
                return items > 0;
            }

            /** Its download link is made for each visit and offered after a countdown, which is waited for like in a browser. */
            @Override void fetch(Hit h, OutputStream out, Alive alive) throws IOException {
                Matcher m = Pattern.compile("location\\.href='https://midisfree\\.com(/download/[^'\"\\s]*[?&](?:amp;|#038;)?wpdmdl=[^'\"\\s]*)'").matcher(text(h.path));
                if (!m.find()) throw new IOException(name + " offers no direct download for this song");
                for (int i = 16; i > 0; i--) {
                    if (!alive.at("midisfree.com asks to wait, " + i + " s")) throw new CancellationException();
                    try { Thread.sleep(1000); } catch (InterruptedException e) { throw new CancellationException(); }
                }
                load(m.group(1).replace("&#038;", "&").replace("&amp;", "&"), h.page, out, MAX_FILE, alive);
            }
        };

        public final String name;
        final String host;

        Site(String name, String host) { this.name = name; this.host = host; }

        /** Adds one page of results; returns whether there may be another. */
        abstract boolean page(String words, int page, List<Hit> out) throws Exception;
        abstract void fetch(Hit h, OutputStream out, Alive alive) throws IOException;

        String text(String path) throws IOException {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            load(path, null, b, MAX_TEXT, null);
            return b.toString("UTF-8");
        }

        void load(String path, String from, OutputStream out, int most, Alive alive) throws IOException {
            HttpURLConnection c = (HttpURLConnection) new URL("https://" + host + path).openConnection();
            try {
                c.setConnectTimeout(WAIT);
                c.setReadTimeout(WAIT);
                c.setInstanceFollowRedirects(false); // stays on this site
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Android)");
                if (from != null) c.setRequestProperty("Referer", from);
                int code;
                try { code = c.getResponseCode(); }
                catch (IOException e) { throw new IOException(name + " cannot be reached", e); }
                if (code == 404) throw new Missing(name + " no longer has this");
                if (code != 200) throw new IOException(code == 429 || code >= 500 ? name + " is busy" : name + " did not hand it over");
                try (InputStream in = c.getInputStream()) {
                    byte[] b = new byte[1 << 14];
                    int n = 0;
                    for (int k; (k = in.read(b)) > 0; out.write(b, 0, k)) {
                        if (alive != null && !alive.at("Downloading")) throw new CancellationException();
                        if ((n += k) > most) throw new IOException(name + " sent something too large");
                    }
                }
            } finally { c.disconnect(); }
        }
    }

    private static final class Missing extends IOException { Missing(String s) { super(s); } }

    /** The results of one site for some words, handed out in small lots. */
    public static final class Search {
        private static final int LOT = 15;
        public final Site site;
        private final String words;
        private final ArrayDeque<Hit> ready = new ArrayDeque<>();
        private int page;
        private boolean more = true;

        public Search(Site site, String words) { this.site = site; this.words = words; }

        public boolean more() { return more || !ready.isEmpty(); }

        /** Blocks. */
        public List<Hit> next() throws IOException {
            if (ready.size() < LOT && more) {
                List<Hit> l = new ArrayList<>();
                try { more = site.page(URLEncoder.encode(words, "UTF-8"), page, l); }
                catch (IOException e) { throw e; }
                catch (Exception e) { throw new IOException(site.name + " sent an answer this app does not understand", e); }
                page++;
                ready.addAll(l);
            }
            List<Hit> out = new ArrayList<>();
            while (out.size() < LOT && !ready.isEmpty()) out.add(ready.poll());
            return out;
        }
    }

    private static final int MAX_TEXT = 4 << 20, MAX_FILE = 8 << 20, WAIT = 30000; // midisfree.com takes up to 15 s for a common word

    private MidiSites() {}

    /** Its MIDI file; blocks unless it was fetched before. */
    public static byte[] fetch(Hit h, Alive alive) throws IOException {
        synchronized (h) { if (h.file != null) return h.file; }
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        h.site.fetch(h, b, alive);
        synchronized (h) { return h.file = b.toByteArray(); }
    }

    public static void download(Hit h, File to, Alive alive) throws IOException {
        byte[] all = fetch(h, alive);
        try (OutputStream out = new FileOutputStream(to)) { out.write(all); }
    }

    /**
     * Keeps the rest of the process offline. The original game's Java code would still talk to its servers if it could;
     * everything but these sites is sent to a proxy that does not exist. libumod.so does the same for the engine.
     */
    public static void guard() {
        final ProxySelector real = ProxySelector.getDefault();
        final InetSocketAddress nowhere = InetSocketAddress.createUnresolved("127.0.0.1", 9);
        ProxySelector.setDefault(new ProxySelector() {
            @Override public List<Proxy> select(URI to) {
                if (ours(to)) return real == null ? Collections.singletonList(Proxy.NO_PROXY) : real.select(to);
                return Collections.singletonList(new Proxy("socket".equals(to.getScheme()) ? Proxy.Type.SOCKS : Proxy.Type.HTTP, nowhere));
            }
            @Override public void connectFailed(URI to, SocketAddress at, IOException e) { if (real != null && ours(to)) real.connectFailed(to, at, e); }
            private boolean ours(URI to) {
                for (Site s : Site.values()) if ("https".equals(to.getScheme()) && s.host.equals(to.getHost()) && (to.getPort() == -1 || to.getPort() == 443)) return true;
                return false;
            }
        });
    }
}
