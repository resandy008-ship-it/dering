package app.dering;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;


/** Talks to the Dering server with the address and token saved in the app. */
final class Api {
    private Api() {}

    static SharedPreferences prefs(Context c) {
        SharedPreferences p = c.getSharedPreferences("Dering", Context.MODE_PRIVATE);
        Ui.lang = p.getString("lang", "");
        return p;
    }

    static boolean relay(Context c) {
        return !prefs(c).getString("relay", "").isEmpty();
    }

    static boolean configured(Context c) {
        SharedPreferences p = prefs(c);
        return relay(c) ? !p.getString("room", "").isEmpty() && !p.getString("key", "").isEmpty()
                : !p.getString("url", "").isEmpty() && !p.getString("token", "").isEmpty();
    }

    /** GET when body is null, POST JSON otherwise. Throws with the server's error text on 4xx/5xx. */
    static String call(Context c, String path, String body) throws IOException {
        SharedPreferences p = prefs(c);
        String[] r = relay(c) ? RelayLink.get(c).request(path, body)
                : http(p.getString("url", "").replaceAll("/+$", "") + path, body, "application/json", p.getString("token", ""));
        if (Integer.parseInt(r[0]) >= 400) throw new IOException(r[0] + " " + r[1]);
        return r[1];
    }

    /** Returns {status code, body}; POSTs when body is not null. */
    private static String[] http(String u, String body, String ctype, String token) throws IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(u).openConnection();
        h.setConnectTimeout(10_000);
        h.setReadTimeout(200_000);  // /say waits for Claude, /calls?wait for a ring
        if (token != null) h.setRequestProperty("X-Token", token);
        if (body != null) {
            h.setRequestMethod("POST");
            h.setDoOutput(true);
            h.setRequestProperty("Content-Type", ctype);
            h.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
        }
        int code = h.getResponseCode();
        String text = read(code < 400 ? h.getInputStream() : h.getErrorStream());
        h.disconnect();
        return new String[]{String.valueOf(code), text};
    }

    private static String read(InputStream in) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        in.close();
        return out.toString("UTF-8");
    }
}
