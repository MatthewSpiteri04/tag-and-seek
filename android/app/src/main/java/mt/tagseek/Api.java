package mt.tagseek;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

final class Api {
  static final String DEFAULT_BASE = "https://tag-seek-api.onrender.com";
  static final String STARTING =
      "The game server may still be starting. Please wait a moment and retry. If this continues,"
          + " check your internet connection.";

  static void requireV5(String base) throws Exception {
    checkHealth(base, false);
  }

  static JSONObject checkHealth(String base, boolean catalog) throws Exception {
    JSONObject health = call(base, "GET", catalog ? "/health?catalog=true" : "/health", null, null);
    if (health.optInt("version") != 5)
      throw new Failure(
          409,
          health.optInt("version") > 5
              ? "Install the latest Pixelbound APK to play."
              : "The server needs the v5 backend update.");
    if (!health.optBoolean("ok", false)) throw new Failure(503, STARTING);
    return health;
  }

  static class Failure extends Exception {
    final int status;

    Failure(int status, String message) {
      super(message);
      this.status = status;
    }
  }

  static String server(String raw) throws Exception {
    String s = raw.trim();
    while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
    URI u = new URI(s);
    String host = u.getHost();
    if (host == null
        || u.getUserInfo() != null
        || u.getQuery() != null
        || u.getFragment() != null
        || (u.getPath() != null && !u.getPath().isEmpty()))
      throw new Exception("Enter the backend origin, e.g. https://your-app.onrender.com");
    boolean local =
        host.equals("localhost")
            || host.equals("127.0.0.1")
            || host.equals("10.0.2.2")
            || host.matches("192\\.168\\.\\d+\\.\\d+")
            || host.matches("10\\.\\d+\\.\\d+\\.\\d+")
            || host.matches("172\\.(1[6-9]|2[0-9]|3[01])\\.\\d+\\.\\d+");
    if (!"https".equalsIgnoreCase(u.getScheme())
        && !(local && "http".equalsIgnoreCase(u.getScheme())))
      throw new Exception(
          "Use HTTPS for online games. HTTP is only allowed on a private test network.");
    return s;
  }

  static JSONObject call(String base, String method, String path, String token, JSONObject data)
      throws Exception {
    HttpURLConnection c = (HttpURLConnection) new URL(base + path).openConnection();
    try {
      c.setConnectTimeout(12000);
      c.setReadTimeout(15000);
      c.setInstanceFollowRedirects(false);
      c.setRequestMethod(method);
      c.setRequestProperty("Accept", "application/json");
      c.setRequestProperty("Cache-Control", "no-store");
      if (token != null && !token.isEmpty())
        c.setRequestProperty("Authorization", "Bearer " + token);
      if (data != null) {
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        try (OutputStream out = c.getOutputStream()) {
          out.write(data.toString().getBytes(StandardCharsets.UTF_8));
        }
      }
      int status = c.getResponseCode();
      InputStream stream = status >= 200 && status < 300 ? c.getInputStream() : c.getErrorStream();
      ByteArrayOutputStream buf = new ByteArrayOutputStream();
      if (stream != null)
        try (InputStream in = stream) {
          byte[] b = new byte[4096];
          int n;
          while ((n = in.read(b)) != -1) {
            buf.write(b, 0, n);
            if (buf.size() > 1500000) throw new IOException("Response too large");
          }
        }
      JSONObject json;
      try {
        json = new JSONObject(buf.toString("UTF-8"));
      } catch (Exception e) {
        if (status == 502 || status == 503 || status == 504) throw new Failure(status, STARTING);
        throw new Failure(
            status,
            "Backend returned an unexpected response (HTTP " + status + "). Check the server URL.");
      }
      if (status < 200 || status >= 300) {
        Object detail = json.opt("detail");
        if (detail instanceof org.json.JSONArray) {
          JSONObject issue = ((org.json.JSONArray) detail).optJSONObject(0);
          if (issue != null) detail = issue.optString("loc") + " " + issue.optString("msg");
        }
        throw new Failure(
            status,
            detail instanceof String ? (String) detail : "Request rejected (HTTP " + status + ").");
      }
      return json;
    } catch (java.net.SocketTimeoutException
        | java.net.ConnectException
        | java.net.UnknownHostException
        | java.net.NoRouteToHostException e) {
      throw new IOException(STARTING, e);
    } finally {
      c.disconnect();
    }
  }
}
