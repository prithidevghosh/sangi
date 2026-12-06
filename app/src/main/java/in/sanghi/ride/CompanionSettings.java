package in.sanghi.ride;

import android.Manifest;
import android.content.Intent;
import android.graphics.Typeface;
import android.location.LocationManager;
import android.net.Uri;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** The companion's settings sheet. Android owns the permission screens behind its links. */
final class CompanionSettings {
  private final Home home;
  private TextView access, location, precise, microphone, review;

  CompanionSettings(Home home) { this.home = home; }

  View screen() {
    home.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    ScrollView scroll = new ScrollView(home);
    scroll.setFitsSystemWindows(true);
    scroll.setFillViewport(true);
    scroll.setBackgroundColor(Home.APRICOT);
    LinearLayout page = home.column();
    scroll.addView(page);
    LinearLayout header = home.column();
    pad(header, 24, 10, 24, 22);
    page.addView(header);
    LinearLayout nav = row(header);
    TextView back = home.label("‹  Back", 17, Home.INK);
    back.setContentDescription("Back to Sangi");
    back.setGravity(Gravity.CENTER_VERTICAL);
    back.setMinHeight(home.dp(48));
    back.setOnClickListener(v -> home.finish());
    nav.addView(back, new LinearLayout.LayoutParams(0, -2, 1));
    nav.addView(title("Sangi", 29, Home.INK));
    header.addView(title("Settings", 53, Home.INK));
    LinearLayout body = home.column();
    pad(body, 20, 20, 20, 24);
    body.setBackground(home.sheet(32));
    page.addView(body, new LinearLayout.LayoutParams(-1, -2, 1));
    section(body, "Family sharing", "Connect this phone to your family’s activity journal.");
    link(body, "Manage family sharing", Home.INK, v -> home.startActivity(new Intent(home, FamilySharing.class)));
    LinearLayout card = home.column();
    card.setBackground(home.box(0xff243d60, 22, 0));
    pad(card, 19, 17, 19, 12);
    body.addView(card);
    LinearLayout cardHead = row(card);
    cardHead.addView(title("Uber and YouTube", 32, Home.PAPER), new LinearLayout.LayoutParams(0, -2, 1));
    access = home.label("", 16, 0xfffff5d7);
    pad(access, 13, 4, 13, 4);
    access.setBackground(home.box(0xff415873, 20, 0));
    cardHead.addView(access);
    home.gap(card, 9);
    card.addView(home.label("Sangi reads the Uber quote or visible YouTube titles and controls when you ask. It sends the selected details to Gemini for your voice reply.", 16, 0xffecf0f4));
    link(card, "Manage app access in Android", Home.PAPER, v -> home.access());
    section(body, "Scam protection", "While a call is ringing, open the call check for a warning. To check a message, select its text and share it with Sangi.");
    link(body, "Call protection settings", Home.INK, v -> home.startActivity(new Intent(home, CallCheckActivity.class)));
    link(body, "Incoming SMS protection", Home.INK, v -> IncomingSms.settings(home));
    section(body, "Pickup location", "Sangi checks your location when you ask Uber to pick you up where you are.");
    location = field(body, "Phone location");
    link(body, "Open phone location settings", Home.INK, v -> home.startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)));
    precise = field(body, "Precise location");
    link(body, "Manage Sangi’s permissions", Home.INK, v -> openPermissions());
    section(body, "Voice", "");
    field(body, "Reply language").setText("Automatic");
    body.addView(home.label("Sangi follows the language you speak.", 16, Home.MUTED));
    home.gap(body, 12);
    microphone = field(body, "Microphone");
    body.addView(home.label("The mic stays on during a conversation, even when Uber is open.", 16, Home.MUTED));
    link(body, "Manage microphone in Android", Home.INK, v -> openPermissions());
    section(body, "Previous booking", "Check an earlier request if you’re unsure whether it went through.");
    review = link(body, "Check saved attempt", Home.INK, v -> home.reviewCheckpoint());
    refresh();
    return scroll;
  }

  void refresh() {
    value(access, RideAccess.current == null ? "Off" : "On");
    LocationManager manager = home.getSystemService(LocationManager.class);
    value(location, manager != null && manager.isLocationEnabled() ? "On" : "Off");
    value(precise, home.permissionState(Manifest.permission.ACCESS_FINE_LOCATION));
    value(microphone, home.permissionState(Manifest.permission.RECORD_AUDIO));
    review.setEnabled(Voice.active == null);
    review.setAlpha(review.isEnabled() ? 1f : .5f);
  }

  private static void value(TextView field, String current) {
    if (!current.contentEquals(field.getText())) field.setText(current);
  }

  private void openPermissions() {
    home.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", home.getPackageName(), null)));
  }

  private void pad(View view, int left, int top, int right, int bottom) {
    view.setPadding(home.dp(left), home.dp(top), home.dp(right), home.dp(bottom));
  }

  private LinearLayout row(LinearLayout parent) {
    LinearLayout line = new LinearLayout(home);
    line.setGravity(Gravity.CENTER_VERTICAL);
    parent.addView(line, -1, -2);
    return line;
  }

  private TextView title(String text, int size, int color) {
    TextView t = home.label(text, size, color);
    t.setTypeface(home.serif);
    t.setAccessibilityHeading(true);
    return t;
  }

  private void section(LinearLayout parent, String heading, String copy) {
    home.gap(parent, 23);
    parent.addView(title(heading, 30, Home.INK));
    if (!copy.isEmpty()) {
      home.gap(parent, 5);
      parent.addView(home.label(copy, 16, Home.MUTED));
    }
  }

  private TextView field(LinearLayout parent, String label) {
    LinearLayout line = row(parent);
    TextView name = home.label(label, 18, Home.INK);
    line.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
    TextView value = home.label("", 16, 0xff38645c);
    line.addView(value);
    return value;
  }

  private TextView link(LinearLayout parent, String text, int color, View.OnClickListener action) {
    TextView label = home.label(text + "   ›", 16, color);
    label.setContentDescription(text);
    label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    label.setMinHeight(home.dp(48));
    label.setGravity(Gravity.CENTER_VERTICAL);
    label.setOnClickListener(action);
    parent.addView(label);
    return label;
  }
}
