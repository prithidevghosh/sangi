package in.sanghi.fixture;

import android.app.Activity;
import android.app.SearchManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Stand-in YouTube window with a sponsored row, playable titles and independently advancing time. */
public final class VideoFixture extends Activity {
  final Handler main = new Handler(Looper.getMainLooper());
  LinearLayout page;
  String query;
  int index, seconds;
  boolean paused, silent, compact, controlsVisible, showAd, adShown;
  TextView position;

  @Override public void onCreate(Bundle state) {
    super.onCreate(state);
    var uri = getIntent().getData();
    if (uri != null && "/watch".equals(uri.getPath())) {
      if (!"dQw4w9WgXcQ".equals(uri.getQueryParameter("v"))) { finish(); return; }
      query = "Taught channel"; open(1); return;
    }
    query = getIntent().getStringExtra(SearchManager.QUERY);
    if (query == null && getIntent().getData() != null) query = getIntent().getData().getQueryParameter("search_query");
    if (query == null) { finish(); return; }
    silent = query.equals("quiet fixture");
    compact = query.equals("compact results");
    reset();
    if (query.equals("hidden_player_controls")) {
      text(R.id.player_video_title, "Evening Raag");
      button(R.id.player_overlays, "Video player", () -> { throw new AssertionError("Status tapped the player"); });
      return;
    }
    if (query.equals("failed_player")) {
      text(R.id.player_error_view, "There was a problem while playing");
      return;
    }
    if (compact) {
      var toolbar = new LinearLayout(this);
      toolbar.setId(R.id.toolbar);
      var heading = new TextView(this);
      heading.setText(query);
      toolbar.addView(heading);
      page.addView(toolbar);
      var feed = new android.widget.ScrollView(this);
      feed.setId(R.id.results);
      page.addView(feed);
      page = new LinearLayout(this);
      page.setOrientation(LinearLayout.VERTICAL);
      feed.addView(page);
      button(android.view.View.NO_ID, "Sponsored · An advert, 4 minutes", () -> { throw new AssertionError("Tapped an ad"); });
      button(android.view.View.NO_ID, "Mix • Raag - Singer and more - 50 videos", () -> { throw new AssertionError("Tapped a mix"); });
      var artist = text(android.view.View.NO_ID, "Artist channel");
      artist.setMinHeight(getResources().getDisplayMetrics().heightPixels);
      button(android.view.View.NO_ID, "Morning - Raag – 4 minutes, 12 seconds – Go to channel Singer – Singer - 3 lakh views – play video", () -> open(0));
      button(android.view.View.NO_ID, "Evening - Raag, 5 minutes, 12 seconds, Go to channel, Singer", () -> open(1));
      return;
    }
    text(R.id.video_search_query, query);
    button(R.id.video_title, "Sponsored · Buy something", () -> { throw new AssertionError("Tapped an ad"); });
    if (getIntent().getBooleanExtra("reverseResults", false)) {
      button(R.id.video_title, query + " – second performance", () -> open(1));
      button(R.id.video_title, query + " – first performance", () -> open(0));
    } else {
      button(R.id.video_title, query + " – first performance", () -> open(0));
      button(R.id.video_title, query + " – second performance", () -> open(1));
    }
  }
  void reset() {
    main.removeCallbacksAndMessages(null);
    page = new LinearLayout(this);
    page.setOrientation(LinearLayout.VERTICAL);
    setContentView(page);
  }
  TextView text(int id, String value) {
    var view = new TextView(this); view.setId(id); view.setText(value); page.addView(view);
    return view;
  }
  void button(int id, String value, Runnable action) {
    var button = new Button(this); button.setId(id); button.setAllCaps(false); button.setText(value);
    button.setOnClickListener(v -> action.run()); page.addView(button);
  }
  void open(int item) {
    index = item;
    seconds = 0;
    paused = compact && item == 0;
    controlsVisible = !compact || item != 0;
    showAd = !adShown && (compact || query.equals("evening music"));
    adShown |= showAd;
    player();
  }
  void player() {
    reset();
    if (showAd || !controlsVisible) {
      var player = new FrameLayout(this);
      player.setId(R.id.watch_player);
      page.addView(player, new LinearLayout.LayoutParams(-1, 360));
      if (showAd) {
        var ad = new Button(this);
        ad.setId(R.id.ad_progress_text);
        ad.setText("Sponsored");
        player.addView(ad);
        if (!query.equals("evening music")) {
          var skip = new Button(this);
          skip.setId(R.id.skip_ad_button);
          skip.setText("Skip ad");
          skip.setOnClickListener(v -> {showAd = false; player();});
          player.addView(skip);
        }
        return;
      }
      var overlay = new FrameLayout(this) {
        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
          super.onInitializeAccessibilityNodeInfo(info);
          info.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK);
        }
      };
      overlay.setId(R.id.player_overlays);
      overlay.setOnClickListener(v -> {controlsVisible = true; player();});
      player.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
      return;
    }
    String title = compact ? (index == 0 ? "Morning - Raag" : "Evening - Raag")
        : query + (index == 0 ? " – first performance" : " – second performance");
    text(compact ? R.id.player_video_title_view : R.id.player_video_title, title);
    text(R.id.player_channel_handle, "@FixtureChannel");
    position = text(compact ? R.id.time_bar_current_time : R.id.player_current_time, "0:" + (seconds < 10 ? "0" : "") + seconds);
    button(R.id.player_play_pause, paused ? "Play" : "Pause", () -> { paused = !paused; player(); });
    button(R.id.player_next_button, "Next video", () -> open(1));
    button(R.id.player_previous_button, "Previous video", () -> open(0));
    if (!paused && !silent) tick();
  }
  void tick() {
    main.postDelayed(() -> { seconds++; position.setText("0:" + (seconds < 10 ? "0" : "") + seconds); tick(); }, 1000);
  }
  @Override public void onDestroy() { main.removeCallbacksAndMessages(null); super.onDestroy(); }
}
