package in.sanghi.ride;

import android.accessibilityservice.AccessibilityService;
import android.os.Bundle;
import android.view.accessibility.*;
import java.util.*;
import java.util.regex.*;

public final class RideAccess extends AccessibilityService {
  static RideAccess current;


  protected void onServiceConnected() {
    var info = getServiceInfo();
    info.packageNames = new String[]{BuildConfig.RIDE_PACKAGE, BuildConfig.YOUTUBE_PACKAGE, TrustedWhatsApp.PACKAGE};
    setServiceInfo(info);
    current = this;
  }

  public void onDestroy() {
    if (current == this) current = null;
    super.onDestroy();
  }

  public void onAccessibilityEvent(AccessibilityEvent e) {
    if (e != null && TrustedWhatsApp.PACKAGE.contentEquals(str(e.getPackageName())))
      TrustedWhatsApp.schedule(this);
    if (e == null || !BuildConfig.RIDE_PACKAGE.contentEquals(str(e.getPackageName()))) return;
    int type = e.getEventType();
    var voice = Voice.active;
    if (voice != null && voice.flow != null && (type == AccessibilityEvent.TYPE_VIEW_CLICKED
        || type == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED)) voice.flow.onRouteEdit(e);
  }

  public void onInterrupt() {
    // Android is interrupting accessibility feedback. The microphone session is independent.
  }

  // An AccessibilityNodeInfo can still accept clicks after its activity loses focus.
  // Cross-check the window manager's focused application window before each operation.
  AccessibilityNodeInfo foregroundRideRoot() { return foregroundRoot(BuildConfig.RIDE_PACKAGE); }

  AccessibilityNodeInfo foregroundRoot(String pkg) {
    for (var window : getWindows()) {
      if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION
          || !window.isActive()
          || !window.isFocused()) continue;
      var root = window.getRoot();
      if (root != null
          && root.refresh()
          && root.isVisibleToUser()
          && pkg.contentEquals(str(root.getPackageName()))) return root;
    }
    return null;
  }

  static boolean stillOnScreen(AccessibilityNodeInfo node) {
    if (current == null || node == null) return false;
    var root = current.foregroundRideRoot();
    return root != null
        && root.getWindowId() == node.getWindowId()
        && node.refresh()
        && node.isVisibleToUser()
        && node.isEnabled();
  }

  Screen screen() {
    var root = foregroundRideRoot();
    return root == null ? null : new Screen(root);
  }

  static String str(CharSequence x) {
    return x == null ? "" : x.toString().trim();
  }

  static String norm(String x) {
    return x.toLowerCase(Locale.ROOT).replaceAll("[\\p{Punct}\\p{Z}\\s]+", " ").trim();
  }

  static final class Row {
    final AccessibilityNodeInfo action;
    final String label;

    Row(AccessibilityNodeInfo a, String l) {
      action = a;
      label = l;
    }

    boolean tap() {
      return stillOnScreen(action) && action.performAction(AccessibilityNodeInfo.ACTION_CLICK);
    }
  }

  static final class Screen {
    final List<AccessibilityNodeInfo> nodes = new ArrayList<>();
    final List<Row> rows = new ArrayList<>();

    Screen(AccessibilityNodeInfo root) {
      visit(root, 0);
      for (var n : nodes)
        if (n.isClickable() && n.isEnabled() && !n.isEditable()) {
          var labels = new LinkedHashSet<String>();
          collect(n, labels, 0);
          String label = String.join(" · ", labels);
          if (!label.isBlank() && label.length() <= 430) rows.add(new Row(n, label));
        }
    }

    void visit(AccessibilityNodeInfo n, int d) {
      if (n == null || d > 64 || nodes.size() >= 650 || !n.isVisibleToUser()) return;
      nodes.add(n);
      for (int i = 0; i < n.getChildCount(); i++) visit(n.getChild(i), d + 1);
    }

    static String own(AccessibilityNodeInfo n) {
      var t = str(n.getText());
      return t.isEmpty() ? str(n.getContentDescription()) : t;
    }

    void collect(AccessibilityNodeInfo n, Set<String> out, int d) {
      if (n == null || d > 7 || !n.isVisibleToUser() || n.isPassword()) return;
      String v = own(n);
      if (!v.isEmpty()) out.add(v);
      for (int i = 0; i < n.getChildCount(); i++) collect(n.getChild(i), out, d + 1);
    }

    Row button(String regex) {
      for (var r : rows) if (r.label.matches("(?iu)" + regex)) return r;
      return null;
    }

    static boolean inside(AccessibilityNodeInfo n, String resource) {
      for (int i = 0; n != null && i < 6; i++, n = n.getParent()) {
        String id = str(n.getViewIdResourceName());
        if (id.equals(resource) || id.endsWith(":id/" + resource)) return true;
      }
      return false;
    }

    AccessibilityNodeInfo pickupField() {
      for (var n : nodes)
        if (n.isEditable() && !n.isPassword() && inside(n, "ub__location_edit_search_pickup_edit"))
          return n;
      return null;
    }

    Row tripPlannerEntry() {
      // Uber Home puts the label on a child inside two separately clickable Views.
      // A successful click on the outer wrapper need not open the planner.
      for (var node : nodes) {
        if (node.isEditable() || !own(node).matches("(?iu)where to[?]?")) continue;
        var action = node;
        for (int i = 0; i < 4 && action != null; i++, action = action.getParent())
          if (action.isEnabled() && action.isClickable()) return new Row(action, own(node));
      }
      return null;
    }

    boolean pickupPinEditor() {
      return fieldById("header_view__label_text_view", null)
          .matches("(?iu)confirm (?:the |your )?pick[ -]?up (?:spot|location|point|area)");
    }

    Row destinationEntry() {
      for (var n : nodes) {
        if (!str(n.getViewIdResourceName()).endsWith(":id/ub__location_edit_search_destination_view")) continue;
        for (var action = n; action != null; action = action.getParent()) {
          if (action.isClickable() && action.isEnabled()) return new Row(action, own(n));
        }
      }
      var planner = tripPlannerEntry();
      if (planner != null) return planner;
      return button("(?:Where to\\??|Enter (?:a )?destination|Search destination|Change destination)(?: · .*?)?");
    }

    Row pickupEntry() {
      for (var n : nodes) {
        String label = own(n);
        if (!label.matches("(?iu)enter pickup (?:location|point)")
            && !str(n.getViewIdResourceName()).endsWith(":id/ub__location_edit_search_pickup_view"))
          continue;
        var action = n;
        for (int depth = 0; action != null && depth < 3; depth++, action = action.getParent())
          if (action.isClickable() && action.isEnabled()) return new Row(action, label);
      }
      return null;
    }

    AccessibilityNodeInfo dropField() {
      var candidates = new ArrayList<AccessibilityNodeInfo>();
      for (var n : nodes)
        if (n.isEditable() && !n.isPassword()) {
          if (inside(n, "ub__location_edit_search_pickup_edit")) continue;
          if (inside(n, "ub__location_edit_search_destination_edit")) return n;
          String hint =
              (str(n.getHintText())
                      + " "
                      + str(n.getContentDescription())
                      + " "
                      + str(n.getViewIdResourceName()))
                  .toLowerCase(Locale.ROOT);
          if (hint.matches(".*(pick.?up|origin|starting location).*")) continue;
          if (hint.matches(".*(where to|destination|drop.?off|drop location).*")) return n;
          candidates.add(n);
        }
      // A generic search field is usable only when the screen identifies it as destination entry.
      return candidates.size() == 1
              && has("(?iu)(Where to\\??|Enter destination|Choose a destination|Drop.?off)")
          ? candidates.get(0)
          : null;
    }

    boolean setAddress(AccessibilityNodeInfo n, String query) {
      Bundle b = new Bundle();
      b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, query);
      return stillOnScreen(n) && n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
    }

    boolean has(String pattern) {
      for (var n : nodes) if (own(n).matches(pattern)) return true;
      return false;
    }

    static final Pattern MONEY =
        Pattern.compile(
            "(?:₹|INR|Rs\\.?)\\s*[0-9][0-9,]*(?:\\.[0-9]{1,2})?", Pattern.CASE_INSENSITIVE);

    List<Row> options(String query, boolean forPickup) {
      if ((forPickup ? pickupField() : dropField()) == null) return List.of();
      var matched = new LinkedHashMap<String, Row>();
      boolean hasUberResults = nodes.stream().anyMatch(n ->
          str(n.getViewIdResourceName()).endsWith(":id/ub__text_search_v2_results"));
      if (forPickup && !hasUberResults) return List.of();
      for (var r : rows) {
        var n = r.action;
        if (hasUberResults) {
          if (!inside(n, "ub__text_search_v2_results")) continue;
          // Uber's result button contains a full description plus separate name,
          // distance and address children. Distances can change between snapshots.
          String description = str(n.getContentDescription());
          for (var child : nodes) {
            String title = str(child.getText());
            if (title.isEmpty() || !description.startsWith(title + ", ")) continue;
            var parent = child.getParent();
            for (int depth = 0; parent != null && depth < 8; depth++, parent = parent.getParent()) {
              if (!parent.equals(n)) continue;
              String label = title + " · " + description.substring(title.length() + 2);
              if (matched.size() < 4) matched.putIfAbsent(label, new Row(n, label));
              break;
            }
          }
          continue;
        }
        String id = str(n.getViewIdResourceName()).toLowerCase(Locale.ROOT);
        boolean list = false;
        for (int i = 0; i < 4 && n != null; i++, n = n.getParent()) {
          String cls = str(n.getClassName()).toLowerCase(Locale.ROOT);
          String rid = str(n.getViewIdResourceName()).toLowerCase(Locale.ROOT);
          if (cls.contains("recyclerview")
              || cls.contains("listview")
              || rid.matches(".*(suggest|autocomplete|search_result|place_result).*")) list = true;
        }
        boolean trustedRow = id.matches(".*(suggest|search_result|place_result|autocomplete).*");
        boolean fullAddress =
            r.label.contains(" · ") && norm(r.label).startsWith(norm(query) + " ");
        if (!trustedRow && !list && !fullAddress) continue;
        if (r.label.matches(
            "(?iu).*(choose on map|set location on map|saved places|add a place|where to\\?|current"
                + " location|confirm pickup).*")) continue;
        if (MONEY.matcher(r.label).find()
            || r.label.length() < 3
            || r.label.contains(" · ") && r.label.split(" · ").length > 5) continue;
        if (matched.size() < 4) matched.putIfAbsent(r.label, r);
      }
      return new ArrayList<>(matched.values());
    }

    static final Pattern PRODUCT =
        Pattern.compile(
            "(?iu)\\b((?:Uber\\s*)?Go\\s*Sedan|Sedan|Uber\\s*Go|(?:Uber\\s*)?Auto|Premier|Uber\\s*XL|(?:Uber\\s*)?(?:Moto|Bike)(?:\\s+(?:Saver|Priority))?|Uber\\s*X|Comfort)\\b");

    static final Pattern FARE_RANGE = Pattern.compile(
        MONEY.pattern() + "\\s*[-–—]\\s*(?:(?:₹|rs\\.?|inr)\\s*)?[0-9]"
        + "|[0-9]\\s*[-–—]\\s*" + MONEY.pattern(), Pattern.CASE_INSENSITIVE);

    record Offer(String label, String product, String fare, Row row) {}

    static final Pattern ORDER_FARE = Pattern.compile(
        "(?iu)^(?:selected,\\s*)?([^,]+),\\s*Fare\\s*:?\\s*(" + MONEY.pattern() + ")(?:,|$)");

    List<Offer> offers() {
      var out = new LinkedHashMap<String, Offer>();
      for (var n : nodes) {
        String label = str(n.getContentDescription());
        var match = ORDER_FARE.matcher(label);
        if (!match.find() || !inside(n, "order_selection_order_list")) continue;
        String product = match.group(1).trim();
        // The semantic label and its clickable fare row are separate Compose nodes.
        var parent = n.getParent();
        var action = !n.isClickable() && parent != null && parent.isClickable() ? parent : n;
        out.putIfAbsent(
            norm(product), new Offer(label, product, match.group(2), new Row(action, label)));
      }
      for (var r : rows) {
        Matcher m = PRODUCT.matcher(r.label), f = MONEY.matcher(r.label);
        if (!m.find()
            || !f.find()
            || isCommit(r.label)
            || r.label.matches("(?iu).*(choose|confirm|request|book|schedule).*")) continue;
        if (FARE_RANGE.matcher(r.label).find()) continue;
        String p = m.group(), fare = f.group();
        if (m.find() || f.find())
          continue; // Multiple fares or products in a container are ambiguous.
        boolean sameRow = out.values().stream().anyMatch(o -> o.row().action.equals(r.action));
        if (!sameRow) out.putIfAbsent(norm(p), new Offer(r.label, p, fare, r));
      }
      return new ArrayList<>(out.values());
    }

    boolean expandFares() {
      var more = button("(?:See|Show|View) (?:all|more)(?: ride)? (?:options|rides)");
      if (more != null && more.tap()) return true;
      for (var list : nodes) {
        if (!str(list.getViewIdResourceName()).endsWith(":id/order_selection_order_list")) continue;
        for (var sheet = list; sheet != null; sheet = sheet.getParent()) {
          if (sheet.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_EXPAND)
              && stillOnScreen(sheet)) return sheet.performAction(AccessibilityNodeInfo.ACTION_EXPAND);
        }
      }
      return false;
    }

    boolean scrollFares(boolean forward) {
      int action = forward ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
          : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
      for (var node : nodes) {
        if (!str(node.getViewIdResourceName()).endsWith(":id/order_selection_order_list")) continue;
        for (var candidate : nodes) {
          if (inside(candidate, "order_selection_order_list") && candidate.isScrollable()
              && stillOnScreen(candidate) && candidate.performAction(action)) return true;
        }
        // A Compose sheet can expose the scrolling action on the list's parent.
        var parent = node.getParent();
        if (parent != null && parent.isScrollable() && stillOnScreen(parent))
          return parent.performAction(action);
      }
      return false;
    }

    static boolean isCommit(String s) {
      return s.matches("(?iu)(?:choose|confirm|request|book)\\s+(?:ride|pickup|pick.up|"
          + PRODUCT.pattern() + ")(?:\\s+now)?") || s.equalsIgnoreCase("Book now");
    }

    Row commit(String product) {
      List<Row> hits = new ArrayList<>();
      for (var r : rows) {
        if (r.label.matches("(?iu)(?:choose|request|confirm|book) (?:ride|" + Pattern.quote(product) + ")")
            || r.label.matches("(?iu)book now|confirm pick.?up")) hits.add(r);
      }
      return hits.size() == 1 ? hits.get(0) : null;
    }

    String place(String pattern) {
      for (var n : nodes) {
        String val = own(n), id = str(n.getViewIdResourceName()).toLowerCase(Locale.ROOT);
        if (id.matches(".*(?:/(?:" + pattern + ")(?:_address|_name|_label|_location)?)$")
            && !val.isBlank()
            && !val.matches("(?iu)(pickup|dropoff|destination|current location|your location)"))
          return val;
        var m =
            Pattern.compile("(?iu)^(?:" + pattern + ")(?: address| location)?\\s*[:·,]\\s*(.{3,})$")
                .matcher(val);
        if (m.find()) return m.group(1);
      }
      return "";
    }

    String pickup() {
      return place("pickup|pick.up|origin");
    }

    static String farePlaceName(String address) {
      String name = norm(address.split(" · ", 2)[0]);
      // These two labels identify the same Bengaluru bridge on Uber's search and fare screens.
      return name.equals("marathalli bridge") ? "marathahalli bridge" : name;
    }

    static boolean samePickupStreet(String displayed, String confirmed) {
      String street = confirmed.split(" · ", 2)[0];
      return norm(displayed).replaceAll("\\brd\\b", "road").equals(norm(street).replaceAll("\\brd\\b", "road"));
    }

    static String pickupFromRoute(String route, String chosen) {
      int separator = route.toLowerCase(Locale.ROOT).lastIndexOf(" to ");
      if (separator <= 0) return "";
      String drop = route.substring(separator + 4);
      if (!norm(chosen.split(" · ", 2)[0]).equals(norm(drop))
          && !(norm(chosen).contains("bengaluru") && !drop.contains(" · ")
              && farePlaceName(chosen).equals(farePlaceName(drop)))) return "";
      return route.substring(0, separator).trim();
    }

    String summaryPickup(String chosen, boolean duplicateName) {
      if (duplicateName || !has("(?iu)choose a ride(?:\\s+.*)?")) return "";
      String pickup = "";
      for (var n : nodes) {
        if (!str(n.getClassName()).endsWith("Button")) continue;
        String from = pickupFromRoute(own(n), chosen);
        if (from.isEmpty()) continue;
        if (!pickup.isEmpty() && !pickup.equals(from)) return "";
        pickup = from;
      }
      return pickup;
    }

    // Uber's fare sheet can expose route editing as one button labelled
    // "<pickup> to <drop-off>". Resolve that button again on the current screen.
    Row routeEditor(String confirmedPickup, String displayedDrop) {
      Row edit = destinationEntry();
      if (edit != null) return edit;
      if (displayedDrop.isEmpty()) return null;
      String from = confirmedPickup.split(" · ", 2)[0];
      String expected = norm(from + " to " + displayedDrop);
      for (var node : nodes) {
        if (!norm(own(node)).equals(expected)) continue;
        var action = node;
        // Compose may put the route name on a child of the actual button.
        for (int depth = 0; action != null && depth < 3; depth++, action = action.getParent()) {
          if (action.isClickable() && action.isEnabled()) return new Row(action, own(node));
        }
      }
      return null;
    }

    String displayedDropForPickup(String confirmed) {
      String origin = confirmed.split(" · ", 2)[0].trim();
      if (origin.isEmpty()) return "";
      String explicit = place("destination|drop.off|dropoff");
      if (!explicit.isEmpty() && norm(pickup()).equals(norm(origin))) return explicit;
      if (!has("(?iu)choose a ride(?:\\s+.*)?")) return "";
      String prefix = origin + " to ", drop = "";
      for (var n : nodes) {
        String route = own(n);
        if (!str(n.getClassName()).endsWith("Button") ||
            !route.regionMatches(true, 0, prefix, 0, prefix.length())) continue;
        String label = route.substring(prefix.length()).trim();
        if (!drop.isEmpty() && !drop.equals(label)) return "";
        drop = label;
      }
      return drop;
    }

    boolean showsDestination(String chosen, boolean duplicatedName) {
      String full = norm(chosen), first = norm(chosen.split(" · ")[0]);
      for (var n : nodes) {
        String val = norm(own(n)).replaceFirst("^(?:destination|drop off|dropoff) ", "");
        if (val.equals(full) || (!duplicatedName && first.length() >= 3 && val.equals(first)))
          return true;
      }
      return false;
    }

    record FinalPickup(String address, String pin, Row button) {}

    String fieldById(String id, String container) {
      var values = new LinkedHashSet<String>();
      for (var n : nodes) {
        if (!str(n.getViewIdResourceName()).endsWith(":id/" + id)
            || (container != null && !inside(n, container)) || n.isEditable() || n.isPassword()) continue;
        String value = own(n);
        if (!value.isBlank()) values.add(value);
      }
      return values.size() == 1 ? values.iterator().next() : "";
    }

    FinalPickup finalPickup(String destination, String product, String fare) {
      var buttons = new ArrayList<Row>();
      for (var r : rows) if (r.label.matches(
          "(?iu)confirm (?:the |your )?pick[ -]?up(?: (?:spot|location|point|area|at pin location))?")) buttons.add(r);
      if (buttons.size() != 1) return null;
      String title = fieldById("header_view__label_text_view", null);
      String address = pickup();
      String pin = "";
      if (title.matches("(?iu)confirm (?:the |your )?pick[ -]?up(?: (?:spot|location|point|area))?")) {
        String selected = fieldById("title_text", "ub__location_refinement_sheet_selection_section_list_item_view");
        String header = fieldById("header_view__paragraph_text_view", null);
        if (!header.isEmpty() && !selected.isEmpty() && !norm(header).equals(norm(selected))) return null;
        address = selected.isEmpty() ? header : selected;
        pin = fieldById("address_text", null).replaceFirst("(?iu)^pick[ -]?up (?:on|at) ", "").trim();
      }
      if (address.isBlank() || address.length() > 430 || pin.length() > 430) return null;
      String drop = place("destination|drop.off|dropoff");
      if (!drop.isEmpty() && !norm(drop).equals(norm(destination)) &&
          !norm(drop).equals(norm(destination.split(" · ")[0]))) return null;
      for (var n : nodes) {
        var prices = MONEY.matcher(own(n));
        while (prices.find()) if (!fare.equals(prices.group())) return null;
      }
      for (var offer : offers()) if (!offer.product().equals(product)) return null;
      if (norm(address).equals(norm(pin))) pin = "";
      return new FinalPickup(address, pin, buttons.get(0));
    }

    // Bind each value to a field on the assigned-driver screen. Ignore chat, PINs,
    // notification text and ambiguous values rather than reading an entire screen aloud.
    String tripField(String ids, String prefix, String format) {
      var values = new LinkedHashSet<String>();
      var labelled = Pattern.compile("(?iu)^(?:" + prefix + ")\\s*[:·,]\\s*(.+)$");
      for (var n : nodes) {
        if (n.isPassword() || n.isEditable()) continue;
        String value = own(n);
        String id = str(n.getViewIdResourceName()).replaceFirst("^.*/", "");
        var m = labelled.matcher(value);
        if (m.matches()) value = m.group(1).trim();
        else if (!id.matches("(?i)(?:.*_)?(?:" + ids + ")")) continue;
        if (value.matches(format)) values.add(value);
      }
      return values.size() == 1 ? values.iterator().next() : "";
    }

    static final String PLATE = "(?i)(?:[A-Z]{2}[ -]?[0-9]{1,2}[ -]?[A-Z]{0,3}[ -]?[0-9]{4}"
        + "|[0-9]{2}[ -]?BH[ -]?[0-9]{4}[ -]?[A-Z]{1,2})";
    static final String ETA = "(?iu)[0-9]{1,3}(?:\\s*[-–]\\s*[0-9]{1,3})?\\s*(?:min(?:ute)?s?|मिनट)(?: away)?";

    org.json.JSONObject driverDetails() {
      var details = RideFlow.json();
      String driver = tripField("driver_(?:first_)?name", "driver(?: name)?", "[\\p{L}\\p{M} .’'-]{1,55}");
      String vehicle = tripField("vehicle_(?:model|description|make_model)|car_model", "car|vehicle(?: model)?",
          "[\\p{L}\\p{M}0-9][\\p{L}\\p{M}0-9 .-]{1,55}");
      String plate = tripField("license_plate(?:_number)?|number_plate|vehicle_(?:registration|plate|number)",
          "license plate|number plate|registration|vehicle number", PLATE);
      String eta = tripField("pickup_eta|driver_eta|arrival_eta", "pickup ETA|driver ETA|arriving in", ETA);
      for (var n : nodes) {
        if (n.isEditable() || n.isPassword()) continue;
        String label = own(n);
        if (plate.isEmpty() && label.matches(PLATE)
            && nodes.stream().map(Screen::own).filter(t -> t.matches(PLATE)).distinct().count() == 1) plate = label;
        var arrival = Pattern.compile("(?iu)^(?:your driver arrives in |arriving in |driver arriving in )(" + ETA + ")$").matcher(label);
        if (eta.isEmpty() && arrival.matches()) eta = arrival.group(1);
      }
      try {
        if (!driver.isEmpty()) details.put("driver", driver);
        if (!vehicle.isEmpty()) details.put("car", vehicle);
        if (!plate.isEmpty()) details.put("plate", plate);
        if (!eta.isEmpty()) details.put("eta", eta);
      } catch (org.json.JSONException invalid) { throw new IllegalStateException(invalid); }
      return details;
    }

    String trip() {
      if (has(
          "(?iu)(your driver is on the way|driver is arriving|your driver has arrived|driver assigned|आपका ड्राइवर रास्ते में है|आपका ड्राइवर आ गया है|meet (?:your driver|at the pickup"
              + " point))([ .!].*)?")) return "driver_assigned";
      if (has("(?iu)arriving in [0-9]+ min(?:ute)?s?") && driverDetails().has("plate")) return "driver_assigned";
      if (has(
          "(?iu)(looking for (?:your |a )?(?:ride|driver)|finding (?:your |a"
              + " )?(?:ride|driver)|matching you with a driver|confirming your ride|requesting your ride|searching for (?:your |a )?driver)(["
              + " .!…].*)?")) return "searching_driver";
      return "";
    }
  }
}
