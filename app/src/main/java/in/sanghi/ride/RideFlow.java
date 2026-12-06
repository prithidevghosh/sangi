package in.sanghi.ride;

import android.content.*;
import android.os.*;
import java.util.*;
import java.util.function.*;
import org.json.*;

final class RideFlow {
  enum Stage {
    IDLE,
    SEARCHING,
    NEED_PICKUP,
    PICKUPS,
    PICKUP_SET,
    RESUMING_DESTINATION,
    DESTINATIONS,
    DISPLAYED_DESTINATION,
    SELECTING,
    REVIEW,
    SUBMITTING,
    FINAL_PICKUP,
    UNCERTAIN,
    REQUESTED
  }

  interface Reply {
    void send(JSONObject data);
  }

  final Context ctx;
  final YoutubePlayback youtube = new YoutubePlayback();
  final Handler loop = new Handler(Looper.getMainLooper());
  final MediaHandoff media;
  final SharedPreferences prefs;
  volatile Stage stage;
  int generation;
  String query = "", chosen = "", pickup = "", fare = "", product = "";
  List<String> shown = List.of();
  String chosenPickup = "", locatedAddress = "", previousDrop = "";
  String reviewedCallWarning = "";
  String finalPickupId = "", finalAddress = "", finalPin = "";
  CurrentPickup.Request locationRequest;
  long deadline;
  boolean duplicateName, tappedDestination, sawSelectedFareSheet;

  static JSONObject json(Object... pairs) {
    JSONObject o = new JSONObject();
    try {
      for (int i = 0; i < pairs.length; i += 2) o.put((String) pairs[i], pairs[i + 1]);
    } catch (JSONException e) {
      throw new IllegalArgumentException(e);
    }
    return o;
  }

  RideFlow(Context c) {
    ctx = c;
    media = new MediaHandoff(c, loop);
    prefs = c.getSharedPreferences("ride", 0);
    stage = prefs.getBoolean("pending", false) ? Stage.UNCERTAIN : Stage.IDLE;
  }

  void message(String m) {
    prefs.edit().putString("message", m).apply();
  }

  void pause() {
    youtube.cancel();
    tappedDestination = sawSelectedFareSheet = false;
    generation++;
    cancelLocation();
    if (prefs.getBoolean("pending", false)) stage = Stage.UNCERTAIN;
    else stage = Stage.IDLE;
  }

  void cancelCommand(boolean keepFareRoute, boolean keepPickup) {
    boolean readable = keepFareRoute && (stage == Stage.SELECTING || stage == Stage.REVIEW);
    boolean resume = keepPickup && (stage == Stage.RESUMING_DESTINATION || stage == Stage.PICKUP_SET || stage == Stage.DESTINATIONS);
    pause();
    if (stage == Stage.IDLE && readable) stage = Stage.SELECTING;
    if (stage == Stage.IDLE && resume) stage = Stage.PICKUP_SET;
  }

  void finishError(Reply cb, String why) {
    generation++;
    stage = prefs.getBoolean("pending", false) ? Stage.UNCERTAIN : Stage.IDLE;
    message(why);
    cb.send(json("ok", false, "message", why, "state", stage.name()));
  }

  void await(long ms, BooleanSupplier step, Runnable timeout) {
    int token = generation;
    long end = SystemClock.elapsedRealtime() + ms;
    loop.post(
        new Runnable() {
          public void run() {
            if (token != generation) return;
            try {
              if (step.getAsBoolean()) return;
            } catch (RuntimeException transientView) {
              timeout.run();
              return;
            }
            if (SystemClock.elapsedRealtime() >= end) {
              timeout.run();
              return;
            }
            loop.postDelayed(this, 280);
          }
        });
  }

  RideAccess.Screen screen() {
    var a = RideAccess.current;
    return a == null ? null : a.screen();
  }

  void cancelLocation() {
    if (locationRequest != null) locationRequest.close();
    locationRequest = null;
    locatedAddress = "";
  }

  void locatePickup(Reply cb) {
    if ((stage != Stage.NEED_PICKUP && stage != Stage.PICKUPS) || RideAccess.current == null) {
      cb.send(json("ok", false, "message", "Start the pickup search again."));
      return;
    }
    cancelLocation();
    int token = generation;
    locationRequest = new CurrentPickup.Request((address, problem) -> {
      if (generation != token) return;
      locatedAddress = address;
      cb.send(address.isEmpty() ? json("ok", false, "message", problem) : json("ok", true));
    });
    locationRequest.start(RideAccess.current);
  }

  void prepareNewRide(boolean riderReportsNoRide, Reply cb) {
    var access = RideAccess.current;
    var launch = ctx.getPackageManager().getLaunchIntentForPackage(BuildConfig.RIDE_PACKAGE);
    if (access == null || launch == null) {
      cb.send(json("ok", false, "message", "I couldn’t open Uber to start this trip."));
      return;
    }
    pause();
    if (screen() == null) access.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    boolean[] leftPin = {false};
    await(6000, () -> {
      var view = screen();
      if (view == null) return false;
      String trip = view.trip();
      if (!trip.isEmpty()) {
        cb.send(json("ok", false, "state", trip, "message", trip.equals("driver_assigned")
            ? "Uber currently shows an assigned driver." : "Uber is currently searching for a driver."));
        return true;
      }
      // A pickup pin editor is still a draft. Back out once, never press Confirm or Cancel ride.
      if (view.pickupPinEditor()) {
        if (!leftPin[0]) {
          leftPin[0] = true;
          access.performGlobalAction(RideAccess.GLOBAL_ACTION_BACK);
        }
        return false;
      }
      boolean planner = view.destinationEntry() != null || view.pickupField() != null ||
          view.has("(?iu)choose a ride(?: .*|$)") || (view.dropField() != null && view.has("(?iu)enter destination"));
      if (!planner && !riderReportsNoRide) return false;
      if (!prefs.edit().remove("pending").remove("lastRideState").putString("message", "Ready for a new ride.").commit()) {
        cb.send(json("ok", false, "message", "I couldn’t prepare a new trip. Please try again."));
        return true;
      }
      stage = Stage.IDLE;
      cb.send(json("ok", true, "state", "new_ride_ready"));
      return true;
    }, () -> cb.send(json("ok", false, "state", "unknown_ride_status", "message",
        "I couldn't tell the ride status from Uber's screen. If the rider says there is no active ride, proceed with the new trip.")));
  }

  void execute(String action, JSONObject args, Reply cb) {
    if (action.equals("youtube") || action.equals("stop")) media.close();
    if (args.optBoolean("quietMedia")) {
      boolean paid = action.equals("submit") || action.equals("confirm_pickup_spot");
      if (!paid) media.acquire();
      executeCommand(action, args, result -> {
        // Bind the audible quote or pickup review to an uninterrupted quiet interval.
        if (action.equals("quote") || action.equals("quiet_media") || paid) {
          try { result.put("mediaEpoch", media.epoch()); }
          catch (JSONException invalid) { throw new IllegalStateException(invalid); }
        }
        cb.send(result);
      });
    } else executeCommand(action, args, cb);
  }

  void executeCommand(String action, JSONObject args, Reply cb) {
    if ((action.equals("open_ride_app") || action.equals("search")) && prefs.getBoolean("pending", false)) {
      prepareNewRide(args.optBoolean("riderReportsNoRide"), result -> {
        if (result.optBoolean("ok")) executeCommand(action, args, cb);
        else cb.send(result);
      });
      return;
    }
    switch (action) {
      case "quiet_media" -> cb.send(json("ok", !media.epoch().isEmpty()));
      case "youtube" -> youtube.execute(args, cb);
      case "trusted_contact_reply" -> cb.send(TrustedWhatsApp.status(ctx));
      case "check_recent_call" -> cb.send(CallProtection.assessDescription(ctx, args.optString("reported_request")));
      case "prepare_new_ride" -> prepareNewRide(args.optBoolean("riderReportsNoRide"), cb);
      case "search", "resume_destination", "search_pickup" -> search(action, args.optString("address"), args.optBoolean("forcePickup"), args.optBoolean("editDestination"), cb);
      case "locate_pickup" -> locatePickup(cb);
      case "search_current_pickup" -> search("search_pickup", locatedAddress, false, false, cb);
      case "open_ride_app" -> {
        if (RideAccess.current == null) {
          cb.send(json("ok", false, "message", "Enable Sangi ride assistance to open Uber."));
          return;
        }
        var launch = ctx.getPackageManager().getLaunchIntentForPackage(BuildConfig.RIDE_PACKAGE);
        if (launch == null) {
          cb.send(json("ok", false, "message", "Install Uber and sign in first."));
          return;
        }
        pause();
        if (screen() == null) RideAccess.current.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        await(8000, () -> {
          var view = screen();
          if (view == null) return false;
          if (!view.trip().isEmpty()) cb.send(json("ok", false, "state", view.trip(), "message", "Uber shows an active ride."));
          else cb.send(json("ok", true));
          return true;
        }, () -> finishError(cb, "I couldn’t open Uber on this phone."));
      }
      case "select_pickup" -> select(args, true, cb);
      case "select" -> select(args, false, cb);
      case "list_fares" -> listFares(args, cb);
      case "quote" -> quote(args, cb);
      case "submit" -> book(args, cb);
      case "confirm_pickup_spot" -> confirmPickupSpot(args, cb);
      case "status" -> status(args.optBoolean("openUber"), cb);
      case "stop" -> {
        pause();
        message("Stopped assisting. Check Uber for any existing request.");
        cb.send(json("ok", true));
      }
      default -> cb.send(json("ok", false, "message", "Unknown device command."));
    }
  }

  void search(String action, String address, boolean forcePickup, boolean editDestination, Reply cb) {
    boolean forPickup = action.equals("search_pickup");
    boolean resuming = action.equals("resume_destination");
    boolean canEdit = editDestination && !chosenPickup.isBlank() &&
        (stage == Stage.DESTINATIONS || stage == Stage.DISPLAYED_DESTINATION ||
         stage == Stage.SELECTING || stage == Stage.REVIEW);
    if ((forPickup && stage != Stage.NEED_PICKUP && stage != Stage.PICKUPS) ||
        (resuming && stage != Stage.PICKUP_SET && !canEdit)) {
      finishError(cb, "The pickup step changed. Please start the search again.");
      return;
    }
    if (prefs.getBoolean("pending", false)) {
      cb.send(
          json(
              "ok",
              false,
              "message",
              "A prior booking tap is unresolved. Check its status in Uber first."));
      return;
    }
    if (address.length() < 2 || address.length() > 220) {
      cb.send(json("ok", false, "message", "Ask for a more specific destination."));
      return;
    }
    if (RideAccess.current == null) {
      finishError(cb, "Enable Sangi ride assistance in Android Settings.");
      return;
    }
    cancelLocation();
    generation++;
    tappedDestination = sawSelectedFareSheet = false;
    if (action.equals("search")) chosenPickup = "";
    stage = resuming ? Stage.RESUMING_DESTINATION : Stage.SEARCHING;
    query = address;
    chosen = "";
    previousDrop = "";
    var launch = ctx.getPackageManager().getLaunchIntentForPackage(BuildConfig.RIDE_PACKAGE);
    if (launch == null) {
      finishError(cb, "Install Uber and sign in before requesting a ride.");
      return;
    }
    if ((action.equals("search") || forPickup) && screen() == null)
      RideAccess.current.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    message(forPickup && isCoordinateQuery(address) ? "Looking up your pickup pin in Uber…"
        : "Looking in Uber for “" + address + "”…");
    final boolean[] leftPin = {false}, opened = {false}, typed = {false}, leftFare = {false}, retried = {false};
    final int[] plannerTaps = {0};
    final long[] lastPlannerTap = {0};
    final String[] previous = {""}, stable = {""}, waitingFor = {"uber_window"};
    final long[] first = {0}, wrote = {0}, openedRouteAt = {0};
    await(
        20000,
        () -> {
          var s = screen();
          if (s == null) return false;
          if (!s.trip().isEmpty()) {
            cb.send(json("ok", false, "state", s.trip(), "message", "Uber shows an active ride."));
            return true;
          }
          if (s.pickupPinEditor()) {
            // A previous attempt can leave this screen open even after its checkpoint was cleared.
            waitingFor[0] = "leave_previous_pickup_pin";
            if (!leftPin[0]) leftPin[0] = RideAccess.current.performGlobalAction(RideAccess.GLOBAL_ACTION_BACK);
            return false;
          }
          if (!forPickup && !resuming) {
            var location = ctx.getSystemService(android.location.LocationManager.class);
            if (forcePickup || (location != null && !location.isLocationEnabled())
                || s.has("(?iu)enter pickup (?:location|point)")) {
              stage = Stage.NEED_PICKUP;
              message("Where should Uber pick you up?");
              cb.send(json("ok", true, "pickupRequired", true));
              return true;
            }
          }
          var field = forPickup ? s.pickupField() : s.dropField();
          if (!forPickup && field == null) {
            String displayed = s.displayedDropForPickup(chosenPickup);
            boolean fareSheet = !displayed.isBlank() || s.has("(?iu)choose a ride(?:\\s+.*)?");
            if (fareSheet && !s.offers().isEmpty()) {
              String title = displayed.split(" · ", 2)[0];
              if (resuming && !editDestination && !displayed.isBlank()
                  && (RideAccess.norm(address).equals(RideAccess.norm(displayed))
                      || RideAccess.norm(address).equals(RideAccess.norm(title)))) {
                shown = List.of(displayed);
                stage = Stage.DISPLAYED_DESTINATION;
                cb.send(json("ok", true, "options", new JSONArray(shown), "alreadyDisplayed", true));
                return true;
              }
              previousDrop = title;
              waitingFor[0] = "edit_previous_dropoff";
              if (openedRouteAt[0] == 0) {
                var edit = s.routeEditor(chosenPickup, displayed);
                if (edit != null && edit.tap()) {
                  openedRouteAt[0] = SystemClock.elapsedRealtime();
                  return false;
                }
              }
              // Some Uber versions only expose the editor after Back from the fare sheet.
              if (!leftFare[0] && SystemClock.elapsedRealtime() - openedRouteAt[0] >= 1200)
                leftFare[0] = RideAccess.current.performGlobalAction(RideAccess.GLOBAL_ACTION_BACK);
              return false;
            }
          }
          if (field == null || (resuming && s.pickupField() != null && s.pickupField().isFocused())) {
            waitingFor[0] = forPickup ? "pickup_editor" : "destination_editor";
            if (forPickup && !leftFare[0] && s.has("(?iu)choose a ride(?:\\s+.*)?")) {
              // Return to route editing before entering a new pickup on a warm start.
              leftFare[0] = RideAccess.current.performGlobalAction(RideAccess.GLOBAL_ACTION_BACK);
              return false;
            }
            var planner = s.tripPlannerEntry();
            if (planner != null && s.pickupEntry() == null && s.dropField() == null) {
              waitingFor[0] = "trip_planner";
              long elapsed = SystemClock.elapsedRealtime();
              if (plannerTaps[0] < 2 && (plannerTaps[0] == 0 || elapsed - lastPlannerTap[0] >= 1800)) {
                plannerTaps[0]++;
                lastPlannerTap[0] = elapsed;
                planner.tap();
              }
            } else if (!opened[0]) {
              var to = forPickup ? s.pickupEntry() : s.destinationEntry();
              if (to != null) opened[0] = to.tap();
            }
            return false;
          }
          // The confirmed row can become a shortened or reformatted pickup chip.
          // Only edit the destination here; verify the actual pickup again at the fare.
          waitingFor[0] = forPickup ? "pickup_text" : "destination_text";
          String text = RideAccess.str(field.getText());
          // Uber can recreate the editor when it finishes applying the pickup.
          if ((resuming || forPickup) && typed[0] && !retried[0]
              && SystemClock.elapsedRealtime() - wrote[0] > 1000
              && (text.isEmpty() || text.equalsIgnoreCase("Where to?") || text.equalsIgnoreCase("Enter pickup location"))) {
            typed[0] = false;
            retried[0] = true;
          }
          if (!typed[0]) {
            previous[0] = labels(addressRows(s, forPickup)).toString();
            boolean alreadyEntered = address.contentEquals(RideAccess.str(field.getText()));
            if (alreadyEntered) previous[0] = "";
            typed[0] = alreadyEntered || s.setAddress(field, address);
            wrote[0] = SystemClock.elapsedRealtime();
            return false;
          }
          if (!address.equals(RideAccess.str(field.getText()))
              || SystemClock.elapsedRealtime() - wrote[0] < 650) return false;
          waitingFor[0] = "address_matches";
          var opts = labels(addressRows(s, forPickup));
          String key = opts.toString();
          if (opts.isEmpty()) return false;
          if (key.equals(previous[0]) && (forPickup || !opts.stream().allMatch(this::matchesQuery))) return false;
          if (!key.equals(stable[0])) {
            stable[0] = key;
            first[0] = SystemClock.elapsedRealtime();
            return false;
          }
          if (SystemClock.elapsedRealtime() - first[0] < 550) return false;
          shown = opts;
          stage = forPickup ? Stage.PICKUPS : Stage.DESTINATIONS;
          message((forPickup ? "Is this your pickup?" : "Is this your destination?")
              + "\n" + String.join("\n", shown));
          cb.send(json("ok", true, "options", new JSONArray(shown)));
          return true;
        },
        () -> {
          if (forPickup) {
            stage = Stage.NEED_PICKUP;
            cb.send(json("ok", false, "pickupRequired", true, "waitingFor", waitingFor[0],
                "plannerTaps", plannerTaps[0], "message", "Uber did not show a clear pickup match. What nearby landmark should I search for?"));
          } else if (resuming) {
            stage = Stage.PICKUP_SET;
            cb.send(json("ok", false, "pickupKept", true, "waitingFor", waitingFor[0],
                "message", "Your pickup is set. I couldn’t verify a drop-off match. Which branch or nearby landmark should I search for?"));
          } else {
            finishError(cb, "Uber’s address suggestions weren’t readable. Try a more specific address.");
          }
        });
  }

  boolean matchesQuery(String label) {
    var words = Arrays.asList(RideAccess.norm(label).split(" +"));
    return words.containsAll(Arrays.asList(RideAccess.norm(query).split(" +")));
  }

  static boolean isCoordinateQuery(String text) {
    return text.matches("-?[0-9]{1,2}\\.[0-9]{5}, -?[0-9]{1,3}\\.[0-9]{5}");
  }

  List<RideAccess.Row> addressRows(RideAccess.Screen screen, boolean forPickup) {
    var rows = screen.options(query, forPickup);
    if (forPickup && isCoordinateQuery(query)) {
      // Offer a named pickup only. Never read coordinates back or accept an echoed search string.
      var named = new ArrayList<RideAccess.Row>();
      for (var row : rows) {
        if (!row.label.matches("(?s).*[+-]?[0-9]{1,2}\\.[0-9]+\\s*,\\s*[+-]?[0-9]{1,3}\\.[0-9]+.*")) named.add(row);
      }
      return named;
    }
    if (forPickup || previousDrop.isEmpty()) return rows;
    var fresh = new ArrayList<RideAccess.Row>();
    for (var row : rows) {
      String name = row.label.split(" · ", 2)[0];
      if (!RideAccess.norm(previousDrop).equals(RideAccess.norm(name)) || matchesQuery(row.label))
        fresh.add(row);
    }
    return fresh;
  }

  static List<String> labels(List<RideAccess.Row> opts) {
    List<String> l = new ArrayList<>();
    for (var r : opts) l.add(r.label);
    return l;
  }

  void select(JSONObject a, boolean forPickup, Reply cb) {
    int i = shown.indexOf(a.optString(forPickup ? "pickup" : "destination"));
    if (!forPickup && stage == Stage.DISPLAYED_DESTINATION && i == 0
        && new JSONArray(shown).toString().equals(String.valueOf(a.optJSONArray("options")))) {
      var view = screen();
      if (view == null || !shown.get(0).equals(view.displayedDropForPickup(chosenPickup)) || view.offers().isEmpty()) {
        finishError(cb, "The displayed route changed. Check the drop-off again.");
        return;
      }
      chosen = shown.get(0);
      duplicateName = false;
      stage = Stage.SELECTING;
      cb.send(json("ok", true, "canListFares", true));
      return;
    }
    if (stage != (forPickup ? Stage.PICKUPS : Stage.DESTINATIONS)
        || i < 0
        || !new JSONArray(shown).toString().equals(String.valueOf(a.optJSONArray("options")))) {
      finishError(cb, "The selected address is no longer displayed.");
      return;
    }
    var s = screen();
    var field = s == null ? null : (forPickup ? s.pickupField() : s.dropField());
    if (field == null || !query.equals(RideAccess.str(field.getText()))) {
      finishError(cb, "Uber’s address screen changed. Search again.");
      return;
    }
    var options = addressRows(s, forPickup);
    chosen = shown.get(i);
    duplicateName =
        shown.stream()
                .filter(x -> RideAccess.Screen.farePlaceName(x).equals(RideAccess.Screen.farePlaceName(chosen)))
                .count()
            > 1;
    if (!labels(options).equals(shown) || !options.get(i).tap()) {
      finishError(cb, "The addresses changed. Ask me to search again.");
      return;
    }
    if (forPickup) {
      chosenPickup = chosen;
      stage = Stage.PICKUP_SET;
      message("Pickup selected. Looking for your destination…");
      cb.send(json("ok", true));
      return;
    }
    tappedDestination = true; // The complete ordered list and specific row were re-read immediately before tapping.
    stage = Stage.SELECTING;
    if (a.optBoolean("readFaresAfterSelect")) {
      // The fare reader waits for this exact route and its prices together.
      // A slow-loading sheet should not erase a destination already tapped.
      cb.send(json("ok", true, "canListFares", true));
      return;
    }
    await(
        15000,
        () -> {
          var view = screen();
          if (view == null || (!view.showsDestination(chosen, duplicateName)
              && selectedSummaryPickup(view).isEmpty())) return false;
          var products = new JSONArray();
          for (var offer : view.offers()) products.put(offer.product());
          if (products.length() == 0) return false;
          cb.send(json("ok", true, "products", products, "canListFares", true));
          return true;
        },
        () -> finishError(cb, "The ride options could not be read in Uber."));
  }

  // Scroll only Uber's ride list. Re-read the screen after each accessibility action.
  // First reach the top so a repeat inquiry or a changed selection can start anywhere.
  static final class FarePages {
    boolean expanded, forward;
    long nextRead = SystemClock.elapsedRealtime() + 850;
    List<String> previous = List.of();

    boolean settling() { return SystemClock.elapsedRealtime() < nextRead; }

    boolean advance(RideAccess.Screen view, List<String> visible) {
      if (!expanded) {
        expanded = true;
        if (view.expandFares()) {
          nextRead = SystemClock.elapsedRealtime() + 700;
          return true;
        }
      }
      boolean changed = !previous.equals(visible);
      previous = visible;
      if (!forward) {
        if (changed && view.scrollFares(false)) {
          nextRead = SystemClock.elapsedRealtime() + 650;
          return true;
        }
        forward = true;
        changed = true;
      }
      if (changed && view.scrollFares(true)) {
        nextRead = SystemClock.elapsedRealtime() + 650;
        return true;
      }
      return false;
    }
  }

  String selectedSummaryPickup(RideAccess.Screen view) {
    String from = view.summaryPickup(chosen, duplicateName && !tappedDestination);
    if (duplicateName && !from.isBlank() && !chosenPickup.isBlank()
        && !RideAccess.Screen.samePickupStreet(from, chosenPickup)) return "";
    if (!from.isBlank()) sawSelectedFareSheet = true;
    return from;
  }

  void onRouteEdit(android.view.accessibility.AccessibilityEvent event) {
    if (!duplicateName || !tappedDestination || !sawSelectedFareSheet
        || (stage != Stage.SELECTING && stage != Stage.REVIEW)) return;
    var node = event.getSource();
    if (node == null) return;
    String label = RideAccess.Screen.own(node);
    if (node.isEditable() || RideAccess.Screen.inside(node, "ub__text_search_v2_results")
        || !RideAccess.Screen.pickupFromRoute(label, chosen).isEmpty()) tappedDestination = false;
  }

  String routePickup(RideAccess.Screen view) {
    if (view == null) return "";
    String summary = selectedSummaryPickup(view);
    if (!view.showsDestination(chosen, duplicateName) && summary.isEmpty()) return "";
    String from = view.pickup();
    return from.isBlank() ? summary : from;
  }

  void listFares(JSONObject args, Reply cb) {
    if ((stage != Stage.SELECTING && stage != Stage.REVIEW) || !chosen.equals(args.optString("destination"))) {
      cb.send(json("ok", false, "message", "Choose the trip destination before comparing prices."));
      return;
    }
    stage = Stage.SELECTING; // Reading another price invalidates the previous booking approval.
    var pages = new FarePages();
    var fares = new LinkedHashMap<String, String>();
    final String[] origin = {""};
    final long[] unboundSince = {0};
    await(16000, () -> {
      if (pages.settling()) return false;
      var view = screen();
      String from = routePickup(view);
      if (from.isEmpty()) {
        // A collapsed fare sheet sometimes omits route details. Its visible prices can
        // still be read aloud, but this result cannot create a payment review.
        if (view == null || !view.has("(?iu)choose a ride(?:\\s+.*)?")) { unboundSince[0] = 0; return false; }
        var visiblePrices = new LinkedHashMap<String, String>();
        for (var offer : view.offers()) visiblePrices.put(offer.product(), offer.fare());
        if (visiblePrices.isEmpty()) { unboundSince[0] = 0; return false; }
        if (unboundSince[0] == 0) unboundSince[0] = SystemClock.elapsedRealtime();
        if (SystemClock.elapsedRealtime() - unboundSince[0] < 1400) return false;
        cb.send(json("ok", true, "displayOnly", true, "fares", new JSONObject(visiblePrices)));
        return true;
      }
      unboundSince[0] = 0;
      if (!origin[0].isEmpty() && !origin[0].equals(from)) {
        finishError(cb, "The pickup changed. Review the route before comparing fares.");
        return true;
      }
      origin[0] = from;
      var visible = new ArrayList<String>();
      for (var offer : view.offers()) {
        fares.put(offer.product(), offer.fare());
        visible.add(offer.product());
      }
      if (pages.advance(view, visible)) return false;
      if (fares.isEmpty()) return false;
      cb.send(json("ok", true, "destination", chosen, "pickup", from, "fares", new JSONObject(fares)));
      return true;
    }, () -> cb.send(json("ok", false, "message", "Uber’s prices could not be verified for this route.")));
  }

  void quote(JSONObject args, Reply cb) {
    if (stage != Stage.SELECTING || !chosen.equals(args.optString("destination"))) {
      finishError(cb, "The destination changed.");
      return;
    }
    var pages = new FarePages();
    final String[] selected = {""};
    await(
        15000,
        () -> {
          var view = screen();
          if (view == null || (!view.showsDestination(chosen, duplicateName)
              && selectedSummaryPickup(view).isEmpty())) return false;
          var offer = exactOffer(view, args.optString("vehicle"));
          if (offer == null) {
            if (!pages.settling()) {
              var visible = new ArrayList<String>();
              for (var item : view.offers()) visible.add(item.product());
              if (!pages.advance(view, visible)) {
                cb.send(json("ok", false, "message", "Uber is not showing that vehicle for this trip. Check fares again."));
                return true;
              }
            }
            return false;
          }
          String observedPickup = view.pickup();
          if (observedPickup.isBlank()) observedPickup = selectedSummaryPickup(view);
          if (observedPickup.isBlank()) return false;
          boolean selectedFareRow = offer.label().toLowerCase(Locale.ROOT).startsWith("selected,")
              && RideAccess.Screen.ORDER_FARE.matcher(offer.label()).find();
          if (!selectedFareRow && !selectedFor(view, offer)) {
            if (selected[0].isEmpty()) {
              selected[0] = offer.product();
              if (offer.row().tap()) {
                pages.forward = false;
                pages.previous = List.of();
                pages.nextRead = SystemClock.elapsedRealtime() + 650;
              }
            }
            return false;
          }
          product = offer.product();
          fare = offer.fare();
          pickup = observedPickup;
          deadline = SystemClock.elapsedRealtime() + 90000;
          reviewedCallWarning = CallProtection.warningAtReview(ctx);
          stage = Stage.REVIEW;
          rememberRideState("quote_only");
          message(product + " · " + fare + "\n" + pickup + " → " + chosen);
          cb.send(
              json(
                  "ok",
                  true,
                  "pickup",
                  pickup,
                  "destination",
                  chosen,
                  "vehicle",
                  product,
                  "fare",
                  fare));
          return true;
        },
        () ->
            finishError(
                cb,
                "I couldn’t verify the pickup, destination, selected vehicle and fare together."
                    + " Please review them in Uber."));
  }

  static RideAccess.Screen.Offer exactOffer(RideAccess.Screen screen, String product) {
    for (var offer : screen.offers()) if (offer.product().equals(product)) return offer;
    return null;
  }

  boolean selectedFor(RideAccess.Screen s, RideAccess.Screen.Offer o) {
    var b = s.commit(o.product());
    if (b == null) return false;
    if (b.label.matches("(?iu)(?:choose|request|confirm|book) " + java.util.regex.Pattern.quote(o.product()))) return true;
    return o.label().toLowerCase(Locale.ROOT).startsWith("selected,")
        || o.row().action.isSelected() || o.row().action.isChecked();
  }

  void book(JSONObject a, Reply cb) {
    if (stage != Stage.REVIEW
        || prefs.getBoolean("pending", false)
        || !chosen.equals(a.optString("destination"))
        || !pickup.equals(a.optString("pickup"))
        || !product.equals(a.optString("vehicle"))
        || !fare.equals(a.optString("fare"))) {
      cb.send(json("ok", false, "noTap", true, "message", "The phone cannot verify this quote."));
      return;
    }
    var s = screen();
    var o = s == null ? null : exactOffer(s, product);
    if (o == null
        || !selectedFor(s, o)
        || !pickup.equals(routePickup(s))
        || SystemClock.elapsedRealtime() > deadline) {
      stage = Stage.IDLE;
      cb.send(
          json(
              "ok",
              false,
              "noTap",
              true,
              "message",
              "The route or ride review changed or expired. Please review again."));
      return;
    }
    if (!fare.equals(o.fare())) {
      fare = o.fare();
      deadline = SystemClock.elapsedRealtime() + 90000;
      message("Fare changed to " + fare + ". A new yes is needed.");
      cb.send(json("ok", false, "noTap", true, "changedFare", fare));
      return;
    }
    var callCheck = CallProtection.rideCheck(ctx, reviewedCallWarning);
    if (callCheck == CallProtection.RideCheck.ACTIVE_CALL) {
      cb.send(json("ok", false, "noTap", true, "message", "The phone is currently in a call. End the call before requesting a ride. No ride was requested."));
      return;
    }
    if (callCheck == CallProtection.RideCheck.REVIEW_AGAIN) {
      reviewedCallWarning = CallProtection.warningAtReview(ctx);
      cb.send(json("ok", false, "noTap", true, "reviewInterrupted", true,
          "message", "A new call warning interrupted the fare review. Ask again before requesting this ride."));
      return;
    }
    if (!quietSinceReview(a)) {
      media.acquire();
      cb.send(json("ok", false, "noTap", true, "reviewInterrupted", true,
          "message", "The phone's media changed after the quote. Read the fare and ask again."));
      return;
    }
    // Commit locally before a click. A crash or timeout must never replay an irreversible tap.
    if (!prefs
        .edit()
        .putBoolean("pending", true)
        .putString("lastRideState", "unverified_submission")
        .putLong("lastRideAt", System.currentTimeMillis())
        .putString("message", "Booking sent or pending. Check Uber before trying again.")
        .commit()) {
      finishError(cb, "Couldn’t save the booking checkpoint. Please try again.");
      return;
    }
    stage = Stage.SUBMITTING;
    var button = s.commit(product);
    boolean sent = button.tap();
    if (!sent) {
      finishError(cb, "Uber didn’t confirm receipt of the tap. Check the ride in Uber.");
      return;
    }
    awaitBookingResult(true, cb);
  }

  void askFinalPickup(RideAccess.Screen.FinalPickup spot, Reply cb) {
    stage = Stage.FINAL_PICKUP;
    reviewedCallWarning = CallProtection.warningAtReview(ctx);
    finalPickupId = UUID.randomUUID().toString();
    finalAddress = spot.address();
    finalPin = spot.pin();
    message("Uber needs you to confirm the pickup spot.");
    cb.send(json("ok", true, "state", "final_pickup", "pickup", finalAddress,
        "pin", finalPin, "spotId", finalPickupId));
  }

  void confirmPickupSpot(JSONObject args, Reply cb) {
    if (stage != Stage.FINAL_PICKUP || !prefs.getBoolean("pending", false)
        || !finalPickupId.equals(args.optString("spotId"))) {
      cb.send(json("ok", false, "message", "The pickup approval is no longer current. Check Uber."));
      return;
    }
    var view = screen();
    var spot = view == null ? null : view.finalPickup(chosen, product, fare);
    if (spot == null) {
      finishError(cb, "Uber’s pickup screen changed. Check the pickup in Uber before continuing.");
      return;
    }
    if (!finalAddress.equals(spot.address()) || !finalPin.equals(spot.pin())) {
      askFinalPickup(spot, cb);
      return;
    }
    var callCheck = CallProtection.rideCheck(ctx, reviewedCallWarning);
    if (callCheck == CallProtection.RideCheck.ACTIVE_CALL) {
      cb.send(json("ok", false, "state", "final_pickup_held", "message", "The phone is currently in a call. End it before confirming the pickup in Uber."));
      return;
    }
    if (callCheck == CallProtection.RideCheck.REVIEW_AGAIN) {
      askFinalPickup(spot, cb);
      return;
    }
    if (!quietSinceReview(args)) {
      media.acquire();
      askFinalPickup(spot, cb);
      return;
    }
    stage = Stage.SUBMITTING;
    finalPickupId = "";
    if (!spot.button().tap()) {
      finishError(cb, "Uber didn’t confirm the pickup tap. Check its screen.");
      return;
    }
    awaitBookingResult(false, cb);
  }

  private boolean quietSinceReview(JSONObject args) {
    if (!args.optBoolean("quietMedia")) return true;
    String expected = args.optString("mediaEpoch");
    return !expected.isEmpty() && expected.equals(media.epoch());
  }

  void awaitBookingResult(boolean canAskPickup, Reply cb) {
    await(16000, () -> {
      var now = screen();
      if (now == null) return false;
      if (!now.trip().isEmpty()) {
        report(now, cb);
        return true;
      }
      if (canAskPickup) {
        var spot = now.finalPickup(chosen, product, fare);
        if (spot != null) {
          askFinalPickup(spot, cb);
          return true;
        }
      }
      return false;
    }, () -> finishError(cb, "Uber hasn’t shown a request result. Check its screen before taking another action."));
  }

  void report(RideAccess.Screen screen, Reply cb) {
    String result = screen.trip();
    stage = Stage.REQUESTED;
    rememberRideState(result);
    message(
        result.equals("driver_assigned")
            ? "Uber shows a driver assigned."
            : "Uber is looking for a driver.");
    cb.send(json("ok", true, "state", result, "details",
        result.equals("driver_assigned") ? screen.driverDetails() : json()));
  }

  void rememberRideState(String state) {
    prefs.edit().putString("lastRideState", state).putLong("lastRideAt", System.currentTimeMillis()).apply();
  }

  void status(boolean openUber, Reply cb) {
    var view = screen();
    if (readLiveStatus(view, cb)) return;
    var access = RideAccess.current;
    if (openUber && access != null) {
      if (view == null) {
        var intent = ctx.getPackageManager().getLaunchIntentForPackage(BuildConfig.RIDE_PACKAGE);
        if (intent == null) {
          savedStatus(cb);
          return;
        }
        try {
          // Only explicit rider questions may foreground Uber. Background polls never launch it.
          access.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (SecurityException | ActivityNotFoundException unavailable) {
          savedStatus(cb);
          return;
        }
      }
      // The first focused window may be Uber's splash screen while it restores the trip.
      await(4000, () -> readLiveStatus(screen(), cb), () -> savedStatus(cb));
    } else savedStatus(cb);
  }

  boolean readLiveStatus(RideAccess.Screen s, Reply cb) {
    if (s != null && s.has("(?iu)(?:your |this )?(?:trip|ride) (?:was |is )?cancelled")) {
      rememberRideState("trip_cancelled");
      cb.send(json("ok", true, "state", "trip_cancelled"));
      return true;
    }
    if (s != null && s.has("(?iu)(?:your )?(?:trip|ride) (?:complete|completed|has ended)")) {
      rememberRideState("trip_ended");
      cb.send(json("ok", true, "state", "trip_ended"));
      return true;
    }
    if (s != null && !s.trip().isEmpty()) {
      report(s, cb);
      return true;
    }
    return false;
  }

  void savedStatus(Reply cb) {
    cb.send(json("state", stage.name(), "lastRideState", prefs.getString("lastRideState", ""),
        "lastRideAt", prefs.getLong("lastRideAt", 0), "localPending", prefs.getBoolean("pending", false)));
  }
}
