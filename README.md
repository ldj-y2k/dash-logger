# Dash Logger 0.11

## [Download dash-logger-0.11.apk](https://github.com/ldj-y2k/dash-logger/raw/main/dash-logger-0.11.apk)

Logs the offers shown in the Dasher app, the Dasher screens around them, and Dasher notifications. It never taps or changes anything in Dasher, and has no internet or location permission.

## Install on the A16

1. On the phone, tap the download link above, then open the downloaded file. The main page of the app shows which version is installed. To update, export first, then install over the old version without uninstalling.
2. If Android blocks it, allow installs from the browser. If Auto Blocker stops it, turn that off (Settings > Security and privacy) and turn it back on afterward.
3. Open Dash Logger and tap **Turn on in Accessibility settings** > Installed apps > Dash Logger.
4. If the switch is greyed out: Settings > Apps > Dash Logger > three-dot menu > **Allow restricted settings**, then try again.
5. Settings > Apps > Dash Logger > Battery > **Unrestricted**.

Open the Dasher app, then return to Dash Logger. "Dasher app last read" should show the current time.

## Detail page

Tap an offer or a delivery to see everything saved about it. Every page has the same sections and labels in the same order. A dash means Dasher never showed it, and * means the app worked it out. **Not used yet** lists other text from the same job, by Dasher's internal name, with repeats merged.

## Pay overlay

A small label over Dasher. Drag it anywhere. Keep it off Accept and Decline, because it catches taps that land on it. Turn it off or reset its position on the main page.

- **Offer**: pay per mile and estimated pay per hour, from Dasher's own pay, distance and time.
- **Shift**: this dash's total divided by time since it began, waiting included. Dasher adds a delivery's pay when it ends, so the rate falls during a delivery. It shows —/hr until there is a rate. If the logger starts partway through a dash, it works out the shift from saved screens, or from the next delivery summary. The main page says why the label is hidden.
- **Hidden** inside a store (from "Arrived at store" until you drive on or the delivery screen appears), in chats and anywhere with a typing box, and when you are not dashing. An offer that arrives while you are in a store still shows its rate.

## GPSLogger

Dash Logger can follow the CSV file that [GPSLogger](https://gpslogger.app) writes. It needs no location permission: you pick the folder once, and it only reads.

- Tap **Connect GPSLogger's folder**. Android blocks folders under `Android/data`, the top of the storage, and `Download` itself, so GPSLogger must save somewhere else, such as `Documents/GPSLogger`. CSV must be turned on in GPSLogger.
- **Warning**: during a dash, if nothing new is written for 45 seconds, it vibrates, plays your notification sound and shows a red label, then repeats every 3 minutes. It waits while you are in a store or a chat. Tap the label to open GPSLogger, or hold it to silence that dash.
- **Miles driven** count only driving. Each order is split into driving, on foot, waiting and unsure, from speed, the store and customer visits Dasher shows, and whether the phone was charging. A phone in a parked car reads a speed of exactly 0, while a carried one wobbles, which shows short walks. All of your time out of the car at a drop-off counts as on foot, but at a store only the way in and out. A stop between drives with the phone perfectly still counts as traffic for up to 4 minutes. Slow movement away from any visit is left as unsure. Each order's page has the timeline, and asks whether it is right.

## Screen types

**Screen types** on the main page lists every kind of Dasher screen that has been saved, how often and when. New or changed screens appear under **Not recognized**. The names are also in `screen_types.csv`, and as `type` on each line of `screens.jsonl`.

## Offline map (optional)

Put a file named `dash-map.csv` in GPSLogger's folder and Dash Logger will know about traffic lights, parking lots and apartment buildings near you. It needs no internet, and no map comes with the app, so the app says nothing about where you drive. The app keeps its own copy, and reads the file again if you change it.

The first line must be `kind,name,south,west,north,east`. After that, `light` lines need a name, latitude (south) and longitude (west). `parking` and `apartments` lines need all four edges.

With a map, each order shows the time stopped at each light and whether the drop-off was at an apartment building. A longer stop in a parking lot counts as waiting, and one at a light counts as driving. OpenStreetMap is a good source; credit it if you share the file.

## What the export holds

- `offers.csv`: one row per offer.
  - `started_ms` / `started_utc` / `started_local`: when it was first seen. `started_ms` is UTC milliseconds; use it to match your location log.
  - `last_seen_ms`, `ended_ms`: last time it was visible, and when it was noticed gone.
  - `end_reason`: `screen_changed`, `replaced` or `dasher_not_visible`. **This is not your decision.**
  - `decision`: what you marked by hand.
  - `outcome_guess`: the app's own reading, kept separate from yours. `declined`, `timed_out`, `likely_accepted` or `unclear`. Only `declined` has been checked against a real offer.
  - `store` / `store_address`: for a stacked offer, every store is listed, joined with ` + `.
  - `seconds_left`: time left on the countdown when the offer went away. `countdown_start` is the first value seen.
  - `decline_prompts`: how many times the "Are you sure?" pop-up opened. `decline_note` and `acceptance_rate` come from it.
  - `found_by`: `layout` is the current Dasher screen (tested with 8.114.0), `id` an older one, `text` a last-resort check.
  - `paused_store` is 1 if you chose "Decline & pause store".
- `stops.csv`: one row per pickup and drop-off.
  - `arrived_ms`: for a store, your "Arrived at store" tap. For a drop-off, when Dasher first said "Arriving soon". `done_ms` is "Confirm pickup", or when the drop-off was finished. `seconds_at_stop` is the difference.
  - `customer_id` is made from street, apartment and ZIP with a secret key kept on the phone. `building_id` leaves out the apartment.
  - `instructions` for a store are its parking and entry directions. `priority` is 1 if DoorDash support called it a priority customer.
  - `status` is `unassigned` if you dropped the order. `unassigned_ms`, `unassign_issue`, `unassign_reason` and `completion_protected` come from Dasher's Help screens.
  - `store_alert` is a warning such as "Have staff check DoorDash tablet".
  - `offer_started_ms` matches `offers.csv`. `pickup_id` is the pickup a drop-off came from.
- `customers.csv`: visits, average time and difficulty for each customer ID.
- `items.csv`: order items. `note` is everything shown under the item, mostly menu choices. `request` is only what the customer wrote. `stop_id` is the pickup, or the offer if you opened the list before accepting. When one store has orders for several customers, `order_part` (0, 1, ...) keeps them apart and `customer_id` says whose they are, once the drop-off is known.
- `signals.csv`: what Dasher said about demand, and from when to when. `zone_wait` is its "Zone offer wait" in minutes, `place` is whether it called your spot good or pointed to a hotspot, `peak_pay` is the bonus per order, `peak_pay_promos` lists each running promo, and `busy` is its rush messages. It only covers times when Dasher was showing them.
- `past_offers.csv`: your last 100 offers as listed in Ratings, one list per tab and visit (`viewed_ms`), newest first. Open Acceptance rate > View all offers and scroll through the Accepted and Declined tabs to fill it. If you scroll too fast, a list is split into parts (`part`), because something may be missing in between.
- `tips.csv`: tip per store. `summary` comes from the end-of-delivery screen, `earnings` from the dash's page in Earnings.
- `earnings.csv`: pay for each offer on a dash's page in Earnings, newest first. `first_total_cents` is the total when first seen, so a difference from `total_cents` means the pay changed later. `offer_started_ms` is filled only when exactly one logged offer fits.
- `messages.csv`: chat text. `support` is 1 for DoorDash support.
- `map_labels` in `offers.csv` is what the offer's map showed about demand, such as "Very busy" and "+$1".
- New in `offers.csv`: `outcome_guess` can be `accepted` (confirmed by the pickup screen); `returned_from_ms` and `returned_why` when an offer came back; `idle_since_ms` is when your last drop-off ended, or when you started waiting; `final_cents`, `final_base_cents` and `final_peak_cents` come from the end-of-delivery summary.
- `drives.csv`: miles and minutes by activity, for each accepted order and for the time between orders. `share_recorded` below 1 means GPSLogger was silent for part of it.
- `lights.csv`: each stop at a traffic light, with the seconds spent standing still. `light_stops` and `minutes_at_lights` in `drives.csv` add them up. Empty without a map.
- `at_apartments` in `stops.csv` is 1 if a drop-off was at a mapped apartment building, 0 if not, and empty without a map or a good position. 0 only means the map doesn't call it apartments.
- `moves.csv`: the timeline behind it. These labels are recalculated on every export.
- `locations.csv`: every point read from GPSLogger. `fix_ms` is when the position was measured, `read_ms` when Dash Logger read it.
- `screens.jsonl`: the last screen before the offer (`before`), the offer, its final frame (`offer_last`), and new screens for 2 minutes after (`after`).
  With **Save every Dasher screen** on, everything else is saved as `other`, with no offer attached.
  - Per element: `id` internal name, `t` text, `desc` description, `c` type, `d` nesting, `click`, `off` (disabled), `hidden`.
  - Extra details when Dasher provides them: `box` position in pixels (left, top, right, bottom), `range` progress, `selected`, `checked`, `state`, `pane`, `title` (window), `hint`, `error`, `heading`, `tip`, `list`, `item`, `actions`.
  - `input` marks a typing box. What is typed there is never saved.
- `notices.csv`: text of Dasher notifications and short pop-up messages.
- `health.csv`: when logging started or stopped, when Dasher appeared or went away, and the Dasher version. `not_running_since` means the logger was paused, usually because the phone was asleep; `detail` is the time it last ran.
- `clicks.csv`: taps the Dasher app reported. It may be empty; not every app reports them.

## Privacy

This version does not mask anything. With GPSLogger connected, exports also contain your route, which can show where you live. Exports can include gate codes, instructions and messages beside full addresses, so keep them private. Saved screens and exports **contain customer names and addresses**. On the ID-checking screen itself, recognized by its view IDs, the words are dropped and the layout is kept. If a screen only *talks* about scanning an ID, the words are kept and dates and long numbers become `[hidden]`. Offers are always saved in full. **Delete saved screens** removes the screens, taps and notifications but keeps your offers, deliveries, addresses, instructions and messages.

## Known limits

- It cannot read an offer unless the Dasher app is on screen. It may still log the notification.
- Messages you have already sent can appear on screen as ordinary text, so they are saved like anything else on screen.
- Taps on Accept and Decline are not reported by the Dasher app.
- Declines and accepts have been checked against real offers. Timeouts have not.
- If the app is stopped mid-delivery, that delivery may be split or incomplete.
- Customer chat and gate codes have only been tested with made-up examples.

## Building it yourself

Open this folder in Android Studio. The included APK was built with command-line tools, so the Android Studio setup has not been tested. The signing key is private and not in this repository, so your own build will not install over the published APK.
