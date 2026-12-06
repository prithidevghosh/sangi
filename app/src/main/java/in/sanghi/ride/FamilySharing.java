package in.sanghi.ride;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.content.Intent;
import android.os.Bundle;
import android.widget.*;
import com.google.zxing.integration.android.IntentIntegrator;
import java.util.Locale;
import java.util.function.Consumer;
import org.json.JSONObject;

public final class FamilySharing extends CompanionActivity {
  static boolean linked(android.content.Context context) {
    return !context.getSharedPreferences("family", MODE_PRIVATE).getString("member", "").isEmpty();
  }

  static boolean require(Activity activity) {
    if (linked(activity)) return true;
    activity.startActivity(new Intent(activity, FamilySharing.class));
    return false;
  }

  private LinearLayout page, panel;
  private TextView status;
  private EditText code;
  private boolean busy;
  private boolean refreshingMembership;
  private String pendingInvite;

  @Override public void onCreate(Bundle state) {
    super.onCreate(state);
    ScrollView scroll = new ScrollView(this);
    scroll.setFillViewport(true);
    scroll.setFitsSystemWindows(true);
    scroll.setBackgroundColor(APRICOT);
    page = column();
    page.setFocusableInTouchMode(true);
    scroll.addView(page);
    setContentView(scroll);
    show();
    refreshingMembership = true;
    request("GET", "/device", null, link -> {
      var prefs = getSharedPreferences("family", 0);
      if (!prefs.getString("member", "").equals(link.optString("member"))
          || !prefs.getString("name", "").equals(link.optString("name"))) remember(link);
    });
  }

  private void remember(JSONObject link) {
    if (!link.optString("member").equals(IncomingSms.member(this))) {
      IncomingSms.prefs(this).edit().remove("enabled_member").apply();
      getSharedPreferences("family", 0).edit().remove("detailMember").apply();
    }
    getSharedPreferences("family", 0).edit().putString("member", link.optString("member"))
        .putString("name", link.optString("name")).apply();
    show();
  }

  private void pad(View view, int x, int top, int bottom) {
    view.setPadding(dp(x), dp(top), dp(x), dp(bottom));
  }

  private TextView heading(String text, int size) {
    TextView title = label(text, size, INK);
    title.setTypeface(serif);
    title.setLetterSpacing(-.025f);
    title.setAccessibilityHeading(true);
    return title;
  }

  private TextView copy(String text) {
    TextView t = label(text, 17, MUTED);
    t.setLineSpacing(dp(2), 1);
    return t;
  }

  private Button button(String text, boolean filled, Runnable action) {
    Button b = new Button(this);
    b.setAllCaps(false);
    b.setText(text);
    b.setTextSize(17);
    b.setTextColor(filled ? PAPER : INK);
    b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    b.setMinWidth(0);
    b.setStateListAnimator(null);
    b.setMinHeight(dp(filled ? 56 : 48));
    pad(b, 19, 8, 8);
    b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x456f8196),
        box(filled ? INK : Color.TRANSPARENT, 28, filled ? 0 : RULE), null));
    b.setOnClickListener(v -> action.run());
    return b;
  }

  private void show() {
    page.removeAllViews();
    code = null;
    boolean connected = linked(this);
    LinearLayout header = column();
    pad(header, 24, 10, 26);
    page.addView(header);
    LinearLayout nav = new LinearLayout(this);
    nav.setGravity(Gravity.CENTER_VERTICAL);
    header.addView(nav);
    TextView wordmark = label("Sangi", 49, INK);
    wordmark.setTypeface(serif);
    wordmark.setLetterSpacing(-.034f);
    nav.addView(wordmark, new LinearLayout.LayoutParams(0, -2, 1));
    Button back = button("‹  Back", false, this::finish);
    back.setContentDescription("Back");
    nav.addView(back);

    gap(header, 16);
    LinearLayout hero = new LinearLayout(this);
    hero.setGravity(Gravity.CENTER_VERTICAL);
    header.setClipChildren(false);
    header.setClipToPadding(false);
    hero.setClipChildren(false);
    header.addView(hero, -1, -2);
    LinearLayout intro = column();
    intro.setPadding(0, 0, dp(14), 0);
    hero.addView(intro, new LinearLayout.LayoutParams(0, -2, 1));
    intro.addView(heading(connected ? "Your family" : "Join a family", 43));
    gap(intro, 8);
    intro.addView(copy(connected ? "This phone is connected to your family’s Sangi journal."
        : "Ask someone in your family for an invite from their Sangi dashboard."));

    ImageView album = new ImageView(this);
    int width = Math.min(133, getResources().getConfiguration().screenWidthDp / 3);
    album.setImageResource(R.drawable.sangi_family_album);
    album.setScaleType(ImageView.ScaleType.FIT_XY);
    album.setBackground(box(PAPER, 2, RULE));
    album.setPadding(dp(5), dp(5), dp(5), dp(9));
    album.setRotation(3);
    album.setElevation(dp(2));
    album.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    hero.addView(album, dp(width), dp(width * 1.25f));

    panel = column();
    pad(panel, 24, 23, 26);
    panel.setBackground(sheet(34));
    page.addView(panel, new LinearLayout.LayoutParams(-1, -2, 1));
    if (connected) showMembership();
    else showInvite();

    status = label("", 16, 0xff8c322e);
    status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    pad(status, 0, 10, 0);
    panel.addView(status);
  }

  private void showInvite() {
    panel.addView(heading("Scan an invite", 33));
    gap(panel, 5);
    panel.addView(copy("Point your camera at the QR code on your family member’s screen."));
    gap(panel, 14);
    Button scan = button("Scan QR code", true, () -> new IntentIntegrator(this)
        .setDesiredBarcodeFormats(IntentIntegrator.QR_CODE).setPrompt("Scan the Sangi family code")
        .setBeepEnabled(false).initiateScan());
    scan.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.family_scan, 0, 0, 0);
    panel.addView(scan, -1, -2);

    gap(panel, 21);
    View rule = new View(this);
    rule.setBackgroundColor(RULE);
    panel.addView(rule, -1, dp(1));
    gap(panel, 16);
    TextView fieldLabel = heading("Have a code instead?", 29);
    panel.addView(fieldLabel);
    gap(panel, 8);
    code = new EditText(this);
    code.setId(R.id.family_code);
    fieldLabel.setLabelFor(code.getId());
    code.setSingleLine(true);
    code.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
    code.setHint("Pairing code");
    code.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
    code.setTextSize(18);
    code.setTextColor(INK);
    code.setHintTextColor(MUTED);
    code.setMinHeight(dp(53));
    pad(code, 16, 8, 8);
    StateListDrawable field = new StateListDrawable();
    field.addState(new int[] {android.R.attr.state_focused}, box(Color.WHITE, 12, INK));
    field.addState(new int[0], box(PAPER, 12, RULE));
    code.setBackground(field);
    code.setImeOptions(EditorInfo.IME_ACTION_GO);
    code.setOnEditorActionListener((v, action, event) -> {
      if (action != EditorInfo.IME_ACTION_GO) return false;
      submitCode();
      return true;
    });
    panel.addView(code);
    gap(panel, 10);
    panel.addView(button("Enter code", false, this::submitCode), -1, -2);
  }

  private void submitCode() {
    getSystemService(InputMethodManager.class).hideSoftInputFromWindow(code.getWindowToken(), 0);
    check(code.getText().toString());
  }

  private void showMembership() {
    String family = getSharedPreferences("family", 0).getString("name", "Your family");
    panel.addView(heading(family, 34));
    gap(panel, 9);
    var prefs = getSharedPreferences("family", 0);
    String member = prefs.getString("member", "");
    boolean detailed = member.equals(prefs.getString("detailMember", ""));
    panel.addView(copy("Your family sees activity times and safety results. You can also share Uber routes and fares, YouTube searches and video titles."));
    panel.addView(button(detailed ? "Stop sharing ride and video details" : "Share ride and video details", false, () -> {
      prefs.edit().putString("detailMember", detailed ? "" : member).apply();
      show();
    }), -1, -2);
    gap(panel, 20);
    panel.addView(button("Stop sharing", false, () -> confirm("Leave this family?",
        "New activity will stop appearing in this family’s journal. Join a family again to use Sangi.",
        "Stay connected", "Leave family", () -> request("DELETE", "/device", null, ignored -> {
          TrustedWhatsApp.prefs(this).edit().remove("state").remove("body").remove("reply").apply();
          remember(new JSONObject());
          stopService(new Intent(this, Voice.class));
        }))), -1, -2);
  }

  private void confirm(String title, String message, String cancel, String accept, Runnable action) {
    Dialog dialog = new Dialog(this);
    LinearLayout card = column();
    card.setBackground(box(PAPER, 24, 0));
    pad(card, 23, 22, 20);
    card.addView(heading(title, 32));
    gap(card, 12);
    card.addView(copy(message));
    gap(card, 20);
    card.addView(button(accept, true, () -> { dialog.dismiss(); action.run(); }));
    gap(card, 8);
    card.addView(button(cancel, false, dialog::dismiss));
    ScrollView scroll = new ScrollView(this);
    scroll.addView(card);
    dialog.setContentView(scroll);
    dialog.setTitle(title);
    dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
    dialog.getWindow().setLayout(dp(Math.min(420, getResources().getConfiguration().screenWidthDp - 32)), -2);
    dialog.show();
  }

  @Override protected void onActivityResult(int request, int result, Intent intent) {
    super.onActivityResult(request, result, intent);
    var scan = IntentIntegrator.parseActivityResult(request, result, intent);
    if (scan != null && scan.getContents() != null && code != null) {
      code.setText(scan.getContents());
      check(scan.getContents());
    }
  }

  static String normalize(String text) {
    return text.replace("-", "").replace(" ", "").toUpperCase(Locale.ROOT);
  }

  private void check(String text) {
    String value = normalize(text);
    if (!value.matches("[A-Z2-9]{12}")) {
      status.setText("Enter the 12-character code shown on the Sangi dashboard.");
      return;
    }
    if (refreshingMembership) {
      pendingInvite = value;
      return;
    }
    JSONObject body = RideFlow.json("code", value);
    request("POST", "/invitation", body, invite -> confirm(
        "Share activity with " + invite.optString("family") + "?",
        "Your family will see " + invite.optString("member")
            + " in their journal, with the time and type of each voice, ride, YouTube or safety activity. Safety results are included. You can choose to share ride routes and YouTube titles in Family sharing. You can leave at any time.",
        "Cancel", "Start sharing", () -> request("POST", "/device", body, joined -> { remember(joined); FamilyEvent.record(this, "sangi", "joined"); finish(); })));
  }

  private void finishRefresh() {
    refreshingMembership = false;
    String value = pendingInvite;
    pendingInvite = null;
    if (value != null && code != null) check(value);
  }

  private void request(String method, String path, JSONObject body, Consumer<JSONObject> success) {
    if (busy) return;
    busy = true;
    Backend.http.dispatcher().executorService().execute(() -> {
      try {
        var response = Backend.request(method, "/v1/family" + path, body);
        runOnUiThread(() -> {
          busy = false;
          if (isFinishing() || isDestroyed()) return;
          success.accept(response);
          if (refreshingMembership) finishRefresh();
        });
      } catch (Exception e) {
        android.util.Log.w("FamilySharing", method + " " + path + " failed: " + e.getClass().getSimpleName());
        runOnUiThread(() -> {
          busy = false;
          if (isDestroyed() || isFinishing()) return;
          if (e instanceof Backend.ResponseError error && error.status == 409 && method.equals("POST")) {
            request("GET", "/device", null, this::remember);
          } else if (e instanceof Backend.ResponseError error && error.status == 404 && path.equals("/invitation")) {
            status.setText("This invite is invalid or already used. Ask your family for a new code.");
          } else status.setText("Couldn’t reach the family dashboard. Check your connection and try again.");
          if (refreshingMembership) finishRefresh();
        });
      }
    });
  }
}
