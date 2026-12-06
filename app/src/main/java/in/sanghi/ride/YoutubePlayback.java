package in.sanghi.ride;

import android.accessibilityservice.GestureDescription;
import android.app.SearchManager;
import android.graphics.Path;
import android.graphics.Rect;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/** Operates only the focused YouTube application window during an explicit voice request. */
final class YoutubePlayback {
  static final String PACKAGE = BuildConfig.YOUTUBE_PACKAGE;
  private final Handler main = new Handler(Looper.getMainLooper());
  private int generation;
  private String previousSearch = "";
  private List<String> previousTitles = List.of();
  private static final int CLICK = AccessibilityNodeInfo.ACTION_CLICK;

  void cancel() { generation++; previousSearch = ""; previousTitles = List.of(); }

  void execute(JSONObject args, RideFlow.Reply reply) {
    String action = args.optString("action");
    if (action.equals("choose")) generation++;
    else cancel();
    String query = args.optString("query").trim();
    boolean search = action.equals("play") || action.equals("search");
    var service = RideAccess.current;
    if (service == null) {
      reply.send(failure("accessibility"));
      return;
    }
    if (action.equals("routine_source")) {
      String source = "";
      if (args.optBoolean("shared")) {
        source = service.getSharedPreferences(TeachChannel.PREFS, 0).getString("source", "");
      } else {
        var active = root();
        if (active != null) {
          var view = new View(active);
          if (!view.playerTitle().isEmpty() && !view.advertising()) source = view.playerHandle();
        }
      }
      reply.send(source.isEmpty() ? failure("unverified")
          : RideFlow.json("ok", true, "state", "channel_observed", "source", source));
      return;
    }
    if (action.equals("open_upload")) {
      String videoId = args.optString("videoId"), title = args.optString("title");
      if (!videoId.matches("[A-Za-z0-9_-]{11}") || title.isBlank() || title.length() > 300) {
        reply.send(failure("unverified")); return;
      }
      var watch = new Uri.Builder().scheme("https").authority("www.youtube.com").path("/watch")
          .appendQueryParameter("v", videoId).build();
      try {
        service.startActivity(new Intent(Intent.ACTION_VIEW, watch).setPackage(PACKAGE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
      } catch (ActivityNotFoundException | SecurityException unavailable) {
        reply.send(failure("unavailable")); return;
      }
      var request = new Request(generation, action, "", reply);
      request.chosen = title;
      request.operated = true;
      request.run(); return;
    }
    if (search) {
      if (query.isEmpty() || query.length() > 200) {
        reply.send(failure("unverified"));
        return;
      }
      var current = root();
      if (current != null) {
        var visible = new View(current);
        if (visible.showsQuery(query) && !visible.results().isEmpty()) {
          // Reopening the same results would replace the window under the pending click.
          new Request(generation, action, query, reply).run();
          return;
        }
      }
      Intent find = new Intent(Intent.ACTION_SEARCH).setPackage(PACKAGE)
          .putExtra(SearchManager.QUERY, query).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
      try {
        service.startActivity(find);
      } catch (ActivityNotFoundException unsupported) {
        Uri results = new Uri.Builder().scheme("https").authority("www.youtube.com").path("/results")
            .appendQueryParameter("search_query", query).build();
        try {
          service.startActivity(new Intent(Intent.ACTION_VIEW, results).setPackage(PACKAGE)
              .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
        } catch (ActivityNotFoundException | SecurityException missing) {
          reply.send(failure("unavailable"));
          return;
        }
      } catch (SecurityException denied) {
        reply.send(failure("unavailable"));
        return;
      }
    }
    if (action.equals("choose")) {
      int number = args.optInt("number", 0);
      if (number <= 0 || number > previousTitles.size()) {
        reply.send(failure("unverified")); return;
      }
      var request = new Request(generation, action, previousSearch, reply);
      request.chosen = previousTitles.get(number - 1);
      request.run();
    } else new Request(generation, action, query, reply).run();
  }

  static JSONObject failure(String reason) {
    return RideFlow.json("ok", false, "state", "youtube_unverified", "reason", reason);
  }

  static AccessibilityNodeInfo root() {
    var service = RideAccess.current;
    if (service == null) return null;
    for (var window : service.getWindows()) {
      if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION || !window.isActive() || !window.isFocused()) continue;
      var n = window.getRoot();
      if (n != null && n.refresh() && n.isVisibleToUser() && PACKAGE.contentEquals(n.getPackageName())) return n;
    }
    return null;
  }

  static boolean click(AccessibilityNodeInfo n) {
    var active = root();
    return n != null && active != null && n.getWindowId() == active.getWindowId() && n.refresh()
        && n.isVisibleToUser() && n.isEnabled() && n.isClickable()
        && PACKAGE.contentEquals(n.getPackageName()) && n.performAction(CLICK);
  }

  static boolean reveal(AccessibilityNodeInfo overlay) {
    if (overlay == null) return false;
    if (overlay.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
        && click(overlay)) return true;
    // YouTube marks the player overlay clickable but omits ACTION_CLICK on some releases.
    // A single touch can expose the player controls; only target this exact visible node.
    var active = root();
    var service = RideAccess.current;
    if (service == null || active == null || !id(overlay).equals("player_overlays")
        || overlay.getWindowId() != active.getWindowId() || !overlay.refresh()
        || !overlay.isVisibleToUser() || !PACKAGE.contentEquals(overlay.getPackageName())
        || !View.within(overlay, "watch_player")) return false;
    Rect area = new Rect(), window = new Rect();
    overlay.getBoundsInScreen(area);
    active.getBoundsInScreen(window);
    if (!area.intersect(window) || area.isEmpty()) return false;
    Path tap = new Path();
    // The center contains Play/Pause itself when the controls are fading in.
    // Reveal from the upper-left quarter, clear of the transport controls.
    tap.moveTo(area.left + area.width() * .30f, area.top + area.height() * .30f);
    return service.dispatchGesture(new GestureDescription.Builder()
        .addStroke(new GestureDescription.StrokeDescription(tap, 0, 50)).build(), null, null);
  }

  static String id(AccessibilityNodeInfo n) {
    String name = RideAccess.str(n.getViewIdResourceName());
    int slash = name.indexOf('/');
    return slash < 0 ? "" : name.substring(slash + 1);
  }

  static String label(AccessibilityNodeInfo n) { return RideAccess.Screen.own(n); }
  static String normalized(String s) { return RideAccess.norm(s); }

  private record Position(String source, double value) {}

  private static final class View {
    final List<AccessibilityNodeInfo> nodes = new ArrayList<>();
    View(AccessibilityNodeInfo node) { visit(node, 0); }
    void visit(AccessibilityNodeInfo node, int depth) {
      if (node == null || depth > 48 || nodes.size() >= 540 || !node.isVisibleToUser() || node.isPassword()) return;
      nodes.add(node);
      for (int i = 0; i < node.getChildCount(); i++) visit(node.getChild(i), depth + 1);
    }
    static boolean within(AccessibilityNodeInfo node, String resource) {
      for (int depth = 0; node != null && depth < 7; depth++, node = node.getParent())
        if (id(node).matches(resource)) return true;
      return false;
    }
    boolean showsQuery(String query) {
      for (var n : nodes) {
        String text = normalized(label(n));
        if ((id(n).contains("search") || n.isEditable() || within(n, "toolbar|toolbar_container|toolbar_title|search_bar"))
            && text.equals(normalized(query))) return true;
      }
      return false;
    }
    boolean hasAd(AccessibilityNodeInfo row, int depth) {
      if (row == null || depth > 5 || !row.isVisibleToUser()) return false;
      if (id(row).matches("(?:heading_|subheading_)?ad_badge(?:_label|_container)?|ad_attribution|promoted_badge")
          || label(row).matches("(?iu)^(ad|sponsored|promoted|विज्ञापन|प्रायोजित)(?:$|[ ·,:].*)")) return true;
      for (int i = 0; i < row.getChildCount(); i++) if (hasAd(row.getChild(i), depth + 1)) return true;
      return false;
    }
    // YouTube exposes some result cards as one TalkBack label, with no title child.
    // Split only at recognizable video metadata so a hyphen in the title is kept.
    static final Pattern VIDEO_DESCRIPTION = Pattern.compile(
        "(?isu)^(.{1,300}?)(?:\\s+[-–·]\\s+|,\\s+|\\n+)"
        + "(?:go to channel\\b|\\d[\\d.,]*[kmb]?\\s+(?:minutes?|seconds?|hours?|views?)\\b|"
        + "\\d{1,3}:\\d{2}(?=\\s|$)|play video\\b).*");
    LinkedHashMap<String, AccessibilityNodeInfo> results() {
      var rows = new LinkedHashMap<String, AccessibilityNodeInfo>();
      for (var node : nodes) {
        if (rows.size() == 4) break;
        String text = label(node);
        String title = "";
        boolean metadata = false;
        if (id(node).matches("video_title|video_title_text|video_name|title")) title = text;
        else {
          var match = VIDEO_DESCRIPTION.matcher(text);
          if (match.matches() && !text.matches("(?iu)^\\d+ (?:hours?|minutes?|seconds?)(?:,.*)?$")) {
            title = match.group(1).trim(); metadata = true;
          }
        }
        if (title.isBlank() || title.length() > 300) continue;
        var row = node;
        for (int i = 0; row != null && i < 5; i++, row = row.getParent()) {
          if (!row.isClickable() || !row.isEnabled()) continue;
          // A generic title can also be a channel, playlist, store or navigation item.
          boolean video = metadata || id(node).matches("video_title|video_title_text|video_name")
              || id(row).matches("video_result|video_item|video_renderer")
              || label(row).matches("(?isu).*(go to channel|\\d+ (minutes?|seconds?|hours?)|\\d+ views).*");
          if (video && !rows.containsValue(row) && !hasAd(row, 0)) rows.putIfAbsent(title, row);
          break;
        }
      }
      return rows;
    }
    String playerHandle() {
      for (var node : nodes) {
        String value = label(node).trim();
        if (!value.matches("@[\\p{L}\\p{M}\\p{N}_.·-]{1,100}")) continue;
        if (id(node).equals("player_channel_handle") || within(node, "channel_navigation_container")) return value;
        // In the virtual watch header the handle is a child of its own channel button.
        var channel = node.getParent();
        var header = channel == null ? null : channel.getParent();
        var watch = header == null ? null : header.getParent();
        if (channel != null && channel.isClickable() && channel.getChildCount() == 1
            && header != null && "android.widget.Button".contentEquals(header.getClassName())
            && watch != null && id(watch).equals("watch_list") && within(watch, "video_metadata_layout")
            && header.equals(watch.getChild(0))) return value;
      }
      return "";
    }
    String playerTitle() {
      for (var n : nodes) {
        if (id(n).matches("player_video_title|player_video_title_view|player_title|watch_title|miniplayer_title|current_video_title")) {
          String title = label(n);
          if (!title.isBlank() && title.length() <= 300) return title;
        }
        // The current YouTube watch page uses a virtual title under its details button.
        // Restrict this to the header with a channel handle in the same group. A title
        // from the recommended-video list must never become the current player title.
        if (id(n).equals("watch_list") && within(n, "video_metadata_layout") && n.getChildCount() > 0) {
          var header = n.getChild(0);
          if (header != null && "android.widget.Button".contentEquals(header.getClassName()) && header.getChildCount() > 1) {
            var titleNode = header.getChild(0);
            boolean channel = false;
            for (int i = 1; i < header.getChildCount(); i++) {
              var sibling = header.getChild(i);
              if (sibling == null || !sibling.isClickable() || sibling.getChildCount() != 1) continue;
              var handle = sibling.getChild(0);
              if (handle != null && label(handle).trim().startsWith("@")) channel = true;
            }
            if (channel && titleNode != null && titleNode.isVisibleToUser()) {
              String title = label(titleNode);
              if (!title.isBlank() && title.length() <= 300) return title;
            }
          }
        }
        if (id(n).matches("video_title|video_title_text|title")) {
          if (within(n, "channel_navigation_container") && within(n, "watch_list")) {
            String title = label(n);
            if (!title.isBlank() && title.length() <= 300) return title;
          }
          var parent = n.getParent();
          for (int d = 0; parent != null && d < 6; parent = parent.getParent(), d++) {
            if (id(parent).matches("watch_metadata.*|player_overlays|player_overlay|(?:elements_)?video_title_container|"
                + "miniplayer.*|slim_video_information_renderer.*")) {
              String title = label(n);
              if (!title.isBlank() && title.length() <= 300) return title;
            }
          }
        }
      }
      return "";
    }
    AccessibilityNodeInfo control(String which) {
      String expression = switch (which) {
        case "pause" -> "pause(?: video)?|रोकें|पॉज़(?: करें)?";
        case "resume" -> "play(?: video)?|resume(?: video)?|चलाएँ|चलाएं|प्ले(?: करें)?";
        case "next" -> "next(?: video)?|अगला(?: वीडियो)?";
        case "previous" -> "previous(?: video)?|पिछला(?: वीडियो)?";
        default -> "(?!)";
      };
      for (var n : nodes) {
        if (n.isClickable() && n.isEnabled() && label(n).matches("(?iu)(?:" + expression + ")")
            && (id(n).isEmpty() || id(n).matches(".*(?:player|play_pause|play_button|next_button|previous_button).*"))) return n;
      }
      return null;
    }
    AccessibilityNodeInfo overlay() {
      for (var n : nodes)
        if (n.isClickable() && (id(n).matches("player_overlays|player_overlay_tap_listener|player_touch_area|watch_player|accessibility_touch_capture")
            || label(n).equalsIgnoreCase("Player"))) return n;
      return null;
    }
    boolean playbackFailed() {
      for (var n : nodes) if (id(n).equals("player_error_view") && !label(n).isBlank()) return true;
      return false;
    }
    boolean advertising() {
      for (var n : nodes) if (id(n).matches("ad_progress_text|ad_countdown|skip_ad_button|ad_badge_text")
          || label(n).matches("(?iu)(?:skip ad(?:s)?|ad [0-9]+ of [0-9]+|विज्ञापन छोड़ें)")) return true;
      return false;
    }
    static final Pattern SPOKEN_TIME = Pattern.compile(
        "(?i)^(?:(\\d+) hours?\\s*)?(?:(\\d+) minutes?\\s*)?(?:(\\d+) seconds?)? of .+$");
    AccessibilityNodeInfo skipPlayerAd() {
      for (var n : nodes) {
        if (id(n).equals("skip_ad_button") && n.isEnabled() && n.isClickable()
            && within(n, "watch_player|player_overlays")) return n;
      }
      return null;
    }
    Position position() {
      for (var n : nodes) {
        String resource = id(n);
        if (resource.matches("player_current_time|time_bar_current_time|current_time|time_elapsed|elapsed_time")) {
          String t = label(n);
          if (t.matches("(?:[0-9]{1,3}:)?[0-9]{1,3}:[0-9]{2}")) {
            long sec = 0;
            for (String field : t.split(":")) sec = sec * 60 + Long.parseLong(field);
            return new Position("seconds", sec);
          }
        }
        String description = RideAccess.str(n.getContentDescription());
        if ("android.widget.SeekBar".contentEquals(n.getClassName())
            && within(n, "watch_while_time_bar_view|floaty_bar_time_bar_view")) {
          var spoken = SPOKEN_TIME.matcher(description);
          if (spoken.matches() && (spoken.group(1) != null || spoken.group(2) != null || spoken.group(3) != null)) {
            long seconds = 0;
            for (int i = 1; i <= 3; i++) seconds = seconds * 60
                + (spoken.group(i) == null ? 0 : Long.parseLong(spoken.group(i)));
            return new Position("seconds", seconds);
          }
        }
        var elapsed = java.util.regex.Pattern.compile("^(\\d{1,3}:\\d{2}(?::\\d{2})?) (?:elapsed of|of|/) \\d.*$").matcher(description);
        if (n.getRangeInfo() != null && elapsed.matches()) {
          long sec = 0;
          for (String field : elapsed.group(1).split(":")) sec = sec * 60 + Long.parseLong(field);
          return new Position("seconds", sec);
        }
      }
      // Some YouTube versions expose just the scrubber range to TalkBack.
      for (var n : nodes) {
        var range = n.getRangeInfo();
        if (range != null && id(n).matches("time_bar|timebar|seek_bar|player_progress_bar|player_scrubber")
            && range.getMax() > range.getMin()) return new Position(id(n) + ":" + range.getMax(), range.getCurrent());
      }
      return null;
    }
  }

  private final class Request implements Runnable {
    final int token;
    final String action, query;
    final RideFlow.Reply reply;
    final long started = SystemClock.elapsedRealtime();
    final long deadline = started + 13500;
    String chosen = "", before = "", observedTitle = "", waitingFor = "youtube_window";
    boolean operated, revealed, resumedSelection, continuePlayback, skippedAd;
    long nextResultScroll = started + 900;
    Position lastPosition;
    Request(int token, String action, String query, RideFlow.Reply reply) {
      this.token = token; this.action = action; this.query = query; this.reply = reply;
    }
    public void run() {
      if (token != generation) return;
      try {
        var foreground = root();
        var view = foreground == null ? null : new View(foreground);
        if (view != null && step(view)) return;
        if (SystemClock.elapsedRealtime() >= deadline) {
          String title = view == null || view.advertising() ? "" : view.playerTitle();
          boolean verifiedTitle = !title.isEmpty() && title.equals(observedTitle)
              && (chosen.isEmpty() || normalized(chosen).equals(normalized(title)));
          boolean openResult = action.equals("status") || (action.equals("play") || action.equals("choose") || action.equals("open_upload")) && operated
              || (action.equals("next") || action.equals("previous")) && operated && !title.equals(before);
          if (verifiedTitle && openResult) receipt("video_opened", title);
          else reply.send(RideFlow.json("ok", false, "state", "youtube_unverified",
              "reason", "unverified", "waitingFor", waitingFor));
          return;
        }
        main.postDelayed(this, 260);
      } catch (RuntimeException stale) {
        reply.send(failure("unverified"));
      }
    }
    boolean step(View view) {
      if (action.equals("search") || (action.equals("play") || action.equals("choose")) && !operated) {
        waitingFor = "matching_search";
        if (!view.showsQuery(query)) return false;
        waitingFor = "video_results";
        var rows = view.results();
        if (rows.isEmpty()) {
          // A sponsored panel and an artist profile can fill the first screen.
          // Advance only the matched YouTube search feed, leaving cards untouched.
          long now = SystemClock.elapsedRealtime();
          if (!action.equals("choose") && now >= nextResultScroll) {
            for (var list : view.nodes) {
              if (id(list).equals("results") && list.isScrollable() && list.isEnabled()) {
                list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
                break;
              }
            }
            nextResultScroll = now + 900;
          }
          return false;
        }
        if (action.equals("search")) {
          previousSearch = query;
          previousTitles = new ArrayList<>(rows.keySet());
          reply.send(RideFlow.json("ok", true, "state", "search_results", "titles", new JSONArray(rows.keySet())));
          return true;
        }
        if (action.equals("choose")) {
          if (!previousTitles.equals(new ArrayList<>(rows.keySet()))) {
            reply.send(failure("unverified")); return true;
          }
          previousTitles = List.of();
          previousSearch = "";
        } else chosen = rows.keySet().iterator().next();
        if (!click(rows.get(chosen))) { reply.send(failure("unverified")); return true; }
        operated = true;
        return false;
      }
      waitingFor = "video_player";
      if (view.playbackFailed()) {
        reply.send(failure("player_error"));
        return true;
      }
      if (view.advertising()) {
        waitingFor = "player_ad";
        if (operated && !chosen.isEmpty() && (action.equals("play") || action.equals("choose"))) {
          if (!skippedAd) skippedAd = click(view.skipPlayerAd());
          if (SystemClock.elapsedRealtime() >= deadline) return receipt("ad_before_video", chosen);
          return false;
        }
        reply.send(failure("ad_playing"));
        return true;
      }
      String title = view.playerTitle();
      if (title.isEmpty()) {
        if (!revealed && !action.equals("status")) revealed = reveal(view.overlay());
        return false;
      }
      if (!chosen.isEmpty() && !normalized(chosen).equals(normalized(title))) return false;
      if (!title.equals(observedTitle)) { lastPosition = null; observedTitle = title; }
      var play = view.control("resume");
      boolean paused = play != null;
      waitingFor = "player_control";
      boolean pauseVisible = view.control("pause") != null;
      if (!operated && !action.equals("status")) {
        if (action.equals("pause") && paused) return receipt("paused", title);
        if (!(action.equals("resume") && pauseVisible)) {
          var button = view.control(action);
          if (button == null) {
            if (!revealed) revealed = reveal(view.overlay());
            return false;
          }
          before = title;
          continuePlayback = pauseVisible && (action.equals("next") || action.equals("previous"));
          if (!click(button)) { reply.send(failure("control_unavailable")); return true; }
        }
        operated = true;
        return false;
      }
      if ((action.equals("next") || action.equals("previous")) && before.equals(title)) return false;
      if (paused && (action.equals("pause") || action.equals("status"))) return receipt("paused", title);
      if (paused && !resumedSelection && (action.equals("play") || action.equals("choose") || action.equals("open_upload") || continuePlayback)) {
        // Some devices open a selected result paused. Start the observed selection once.
        resumedSelection = click(play);
        return false;
      }
      waitingFor = "playback_progress";
      if (!action.equals("status") && !revealed && !paused && !pauseVisible) revealed = reveal(view.overlay());
      var position = view.position();
      if (!paused && position != null && lastPosition != null && position.source().equals(lastPosition.source())
          && position.value() > lastPosition.value() && !action.equals("pause")) return receipt("playing", title);
      lastPosition = position;
      // Status is read-only. A hidden control and stationary clock can also mean buffering.
      if (action.equals("status") && SystemClock.elapsedRealtime() - started > 2300)
        return receipt("video_opened", title);
      return false;
    }
    boolean receipt(String state, String title) {
      if (action.equals("open_upload")) {
        var active = root();
        var view = active == null ? null : new View(active);
        String handle = view == null || !title.equals(view.playerTitle()) ? "" : view.playerHandle();
        if (handle.isEmpty()) { reply.send(failure("unverified")); return true; }
        reply.send(RideFlow.json("ok", true, "state", state, "title", title, "source", handle));
      } else reply.send(RideFlow.json("ok", true, "state", state, "title", title));
      return true;
    }
  }
}
