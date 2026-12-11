//! Presence: the Host learns it from Wayland's idle notifications and from logind, sends it in
//! every Snapshot, and sends only on change while the PC is idle or locked.

mod support;

use std::time::{Duration, Instant};

use support::*;

const SOON: Duration = Duration::from_secs(5);

fn presence(snapshot: &serde_json::Value) -> &str {
    snapshot["presence"].as_str().unwrap_or("missing")
}

#[test]
fn sends_active_presence_while_nothing_says_otherwise() {
    let rig = Rig::new();
    rig.tablet_present();
    let host = rig.start();
    let mut app = host.app();
    let snapshot = app.next_snapshot();
    assert_eq!(snapshot["presence"], "active");
}

#[test]
fn follows_wayland_idle_and_resume_in_the_presence_it_sends() {
    let rig = Rig::new();
    rig.tablet_present();
    let compositor = rig.compositor();
    let host = rig.start_on_wayland();
    compositor.wait_notifications(1);
    let mut app = host.app();
    compositor.idle();
    app.snapshot_where(SOON, |s| presence(s) == "idle");
    compositor.resume();
    app.snapshot_where(SOON, |s| presence(s) == "active");
}

#[test]
fn asks_wayland_for_idle_after_five_minutes_by_default() {
    let rig = Rig::new();
    let compositor = rig.compositor();
    let _host = rig.start_on_wayland();
    assert_eq!(compositor.wait_notifications(1), vec![5 * 60 * 1000]);
}

#[test]
fn asks_wayland_for_idle_after_the_minutes_its_config_names() {
    let rig = Rig::new();
    rig.write_config(&format!("{}idle_minutes = 7\n", rig.base_config()));
    let compositor = rig.compositor();
    let _host = rig.start_on_wayland();
    assert_eq!(compositor.wait_notifications(1), vec![7 * 60 * 1000]);
}

/// Puts the PC in Standby through the fake compositor and returns the first idle Snapshot.
fn go_idle(compositor: &Compositor, app: &mut App) -> serde_json::Value {
    compositor.wait_notifications(1);
    compositor.idle();
    app.snapshot_where(SOON, |s| presence(s) == "idle")
}

#[test]
fn sends_nothing_while_idle_until_presence_changes() {
    let rig = Rig::new();
    rig.tablet_present();
    let compositor = rig.compositor();
    let host = rig.start_on_wayland();
    let mut app = host.app();
    go_idle(&compositor, &mut app);
    app.assert_silent(Duration::from_secs(3));
    compositor.resume();
    let back = app
        .next_line(Duration::from_millis(500))
        .expect("no Snapshot right after the PC woke from idle");
    assert_eq!(presence(&check_snapshot(&back)), "active");
    // Active again: about one a second.
    app.next_snapshot();
    app.next_snapshot();
}

#[test]
fn a_link_dialled_while_idle_gets_a_snapshot_at_once() {
    let rig = Rig::new();
    rig.tablet_present();
    let compositor = rig.compositor();
    let host = rig.start_on_wayland();
    let mut app = host.app();
    go_idle(&compositor, &mut app);
    // The app restarts: the Host dials it again, in Standby too.
    app.hang_up();
    let line = app
        .next_line(Duration::from_millis(1500))
        .expect("no Snapshot on a link the Host dialled during Standby");
    assert_eq!(presence(&check_snapshot(&line)), "idle");
}

/// The Host on `logind`, once it is listening to it: it takes its sleep delay lock last.
fn start_on_logind(rig: &Rig, logind: &Logind) -> Host {
    let host = rig.start_on_logind(logind);
    logind.wait_inhibitors(1);
    host
}

#[test]
fn locking_the_session_sends_locked_and_unlocking_sends_active() {
    let rig = Rig::new();
    rig.tablet_present();
    let logind = Logind::start(&rig);
    let host = start_on_logind(&rig, &logind);
    let mut app = host.app();
    assert_eq!(presence(&app.next_snapshot()), "active");
    logind.lock();
    app.snapshot_where(SOON, |s| presence(s) == "locked");
    app.assert_silent(Duration::from_secs(2));
    logind.unlock();
    let back = app
        .next_line(Duration::from_millis(500))
        .expect("no Snapshot right after the unlock");
    assert_eq!(presence(&check_snapshot(&back)), "active");
}

#[test]
fn a_lock_outranks_idle() {
    let rig = Rig::new();
    rig.tablet_present();
    let compositor = rig.compositor();
    let logind = Logind::start(&rig);
    let host = rig.start_on_desk(Some(()), Some(&logind));
    logind.wait_inhibitors(1);
    let mut app = host.app();
    go_idle(&compositor, &mut app);
    logind.lock();
    app.snapshot_where(SOON, |s| presence(s) == "locked");
    // Typing at the lock screen ends idle, but the PC is still locked.
    compositor.resume();
    app.assert_silent_or(Duration::from_secs(1), |s| presence(s) == "locked");
    logind.unlock();
    app.snapshot_where(SOON, |s| presence(s) == "active");
}

#[test]
fn ignores_the_lock_of_another_session() {
    let rig = Rig::new();
    rig.tablet_present();
    let logind = Logind::start(&rig);
    let host = start_on_logind(&rig, &logind);
    let mut app = host.app();
    logind.lock_other_session();
    for _ in 0..3 {
        assert_eq!(presence(&app.next_snapshot()), "active");
    }
}

#[test]
fn starts_locked_when_the_session_already_is() {
    let rig = Rig::new();
    rig.tablet_present();
    let logind = Logind::start_locked(&rig, true);
    let host = start_on_logind(&rig, &logind);
    let mut app = host.app();
    assert_eq!(presence(&app.next_snapshot()), "locked");
}

#[test]
fn follows_the_sessions_locked_hint() {
    let rig = Rig::new();
    rig.tablet_present();
    let logind = Logind::start(&rig);
    let host = start_on_logind(&rig, &logind);
    let mut app = host.app();
    logind.set_locked_hint(true);
    app.snapshot_where(SOON, |s| presence(s) == "locked");
    logind.set_locked_hint(false);
    app.snapshot_where(SOON, |s| presence(s) == "active");
}

#[test]
fn closes_the_apps_link_before_the_pc_sleeps_and_sends_again_on_waking() {
    let rig = Rig::new();
    rig.tablet_present();
    let logind = Logind::start(&rig);
    let host = start_on_logind(&rig, &logind);
    let mut app = host.app();
    app.next_snapshot();
    app.catch_up();
    logind.prepare_for_sleep(true);
    app.assert_closed(SOON);
    let dialled = rig.dials().len();
    // Until the PC wakes, the Host dials no link and the app hears nothing.
    app.assert_silent(Duration::from_secs(2));
    assert_eq!(
        rig.dials().len(),
        dialled,
        "the Host dialled while the PC slept"
    );
    logind.prepare_for_sleep(false);
    let line = app
        .next_line(Duration::from_millis(1500))
        .expect("no Snapshot right after the PC woke");
    assert_eq!(presence(&check_snapshot(&line)), "active");
    app.next_snapshot();
}

#[test]
fn opens_no_link_when_the_pc_sleeps_during_a_dial() {
    let rig = Rig::new();
    rig.tablet_present();
    std::fs::write(rig.adb_dir().join("dial-delay"), "1.5").unwrap();
    let logind = Logind::start(&rig);
    let host = start_on_logind(&rig, &logind);
    let mut app = host.app();
    rig.wait_dials(1);

    logind.prepare_for_sleep(true);
    logind.wait_released(0);

    app.assert_unlinked(Duration::from_secs(3));
}

#[test]
fn asks_the_tablet_nothing_more_once_the_pc_sleeps_during_the_look_for_a_reverse() {
    let rig = Rig::new();
    rig.tablet_present();
    std::fs::write(rig.adb_dir().join("transport-delay"), "1.5").unwrap();
    let logind = Logind::start(&rig);
    let _host = start_on_logind(&rig, &logind);
    rig.wait_adb_requests(1);

    logind.prepare_for_sleep(true);
    logind.wait_released(0);
    std::thread::sleep(Duration::from_secs(2));

    let asked: Vec<_> = rig
        .adb_requests()
        .into_iter()
        .filter(|r| !r.starts_with("host:"))
        .collect();
    assert_eq!(asked, Vec::<String>::new());
}

#[test]
fn keeps_its_dial_pace_across_a_dial_the_pcs_sleep_called_off() {
    let rig = Rig::new();
    rig.tablet_present();
    std::fs::write(rig.adb_dir().join("reverse-delay"), "0.8").unwrap();
    std::fs::write(rig.adb_dir().join("dial-delay"), "1.5").unwrap();
    let logind = Logind::start(&rig);
    let _host = start_on_logind(&rig, &logind);
    rig.wait_dials(1);
    // The next look for a reverse is quick: the dial after waking may follow at once.
    std::fs::remove_file(rig.adb_dir().join("reverse-delay")).unwrap();

    logind.prepare_for_sleep(true);
    logind.wait_released(0);
    logind.prepare_for_sleep(false);
    rig.wait_dials(2);

    let times = rig.dial_times();
    assert!(
        times[1] - times[0] >= Duration::from_millis(900),
        "the Host dialled the app again {:?} after its last dial",
        times[1] - times[0]
    );
}

#[test]
fn back_from_standby_sends_the_news_then_keeps_the_cadence() {
    let rig = Rig::new();
    rig.tablet_present();
    let logind = Logind::start(&rig);
    let host = start_on_logind(&rig, &logind);
    let mut app = host.app();
    app.next_snapshot();
    logind.set_locked_hint(true);
    app.snapshot_where(SOON, |s| presence(s) == "locked");
    // Long enough for the in-use cadence to fall more than a beat behind.
    std::thread::sleep(Duration::from_secs(5));

    logind.set_locked_hint(false);
    app.snapshot_where(SOON, |s| presence(s) == "active");

    app.assert_silent(Duration::from_millis(1500));
}

#[test]
fn back_from_a_short_standby_waits_a_full_cadence_before_its_next_beat() {
    let rig = Rig::new();
    rig.tablet_present();
    let logind = Logind::start(&rig);
    let host = start_on_logind(&rig, &logind);
    let mut app = host.app();
    // The link's first Snapshot, then a beat: the next is due 2 s after it.
    app.next_snapshot();
    app.next_snapshot();
    let beat = Instant::now();
    logind.set_locked_hint(true);
    app.snapshot_where(SOON, |s| presence(s) == "locked");
    // The beat falls due in Standby; the PC is in use again less than a cadence after it.
    std::thread::sleep((beat + Duration::from_secs(3)).saturating_duration_since(Instant::now()));

    logind.set_locked_hint(false);
    app.snapshot_where(SOON, |s| presence(s) == "active");

    app.assert_silent(Duration::from_millis(1500));
}

#[test]
fn delays_sleep_only_until_the_apps_link_is_closed() {
    let rig = Rig::new();
    rig.tablet_present();
    let logind = Logind::start(&rig);
    let host = start_on_logind(&rig, &logind);
    logind.inhibitors(|all| {
        assert_eq!(
            (all[0].what.as_str(), all[0].mode.as_str()),
            ("sleep", "delay")
        );
        assert!(!all[0].released());
    });
    let mut app = host.app();
    app.next_snapshot();
    app.catch_up();
    logind.prepare_for_sleep(true);
    logind.wait_released(0);
    // By the time the PC may sleep, the link is already closed.
    app.assert_closed(Duration::from_millis(100));
    // Awake again, the Host takes a new lock for the next sleep.
    logind.prepare_for_sleep(false);
    logind.wait_inhibitors(2);
    logind.inhibitors(|all| assert!(!all[1].released()));
}

#[test]
fn closes_the_link_and_lets_the_pc_sleep_however_slowly_the_app_reads() {
    let rig = Rig::new();
    rig.use_fake_factory();
    // Far more than a loopback link holds for an app that stops reading, so each Snapshot to
    // it blocks the Host's writer until the link closes.
    let pad = "x".repeat(8 << 20);
    std::fs::write(
        rig.factory_dir().join("feed.json"),
        format!(r#"{{"version":1,"glance":[],"sections":[],"pad":"{pad}"}}"#),
    )
    .unwrap();
    rig.tablet_present();
    let logind = Logind::start(&rig);
    let host = start_on_logind(&rig, &logind);
    let mut app = host.app();
    app.snapshot_where(Duration::from_secs(10), |s| s.get("bar_feed").is_some());
    // The app stops reading while the Host goes on sending.
    std::thread::sleep(Duration::from_millis(1300));

    logind.prepare_for_sleep(true);
    let asked = std::time::Instant::now();
    // logind waits 5 s at most for a delay lock; the Host lets go well within that.
    while !logind.inhibitors(|all| all[0].released()) {
        assert!(
            asked.elapsed() < Duration::from_secs(2),
            "the Host held the PC awake behind its slow app"
        );
        std::thread::sleep(Duration::from_millis(5));
    }
    app.assert_ends(Duration::from_secs(2));
}

#[test]
fn heeds_lock_and_sleep_signals_only_from_logind() {
    let rig = Rig::new();
    rig.tablet_present();
    let logind = Logind::start(&rig);
    let host = start_on_logind(&rig, &logind);
    let mut app = host.app();
    app.next_snapshot();
    // Anyone on the bus can send a signal, to everyone or straight to the Host.
    zbus::block_on(async {
        let prankster = zbus::connection::Builder::address(logind.bus.address.as_str())
            .build()
            .await
            .unwrap();
        let dbus = zbus::fdo::DBusProxy::new(&prankster).await.unwrap();
        let mut targets: Vec<Option<String>> = vec![None];
        targets.extend(
            dbus.list_names()
                .await
                .unwrap()
                .into_iter()
                .map(|n| n.to_string())
                .filter(|n| n.starts_with(':'))
                .map(Some),
        );
        for target in &targets {
            let target = target.as_deref();
            prankster
                .emit_signal(
                    target,
                    SESSION_PATH,
                    "org.freedesktop.login1.Session",
                    "Lock",
                    &(),
                )
                .await
                .unwrap();
            prankster
                .emit_signal(
                    target,
                    MANAGER_PATH,
                    "org.freedesktop.login1.Manager",
                    "PrepareForSleep",
                    &(true,),
                )
                .await
                .unwrap();
        }
    });
    for _ in 0..3 {
        assert_eq!(presence(&app.next_snapshot()), "active");
    }
}

#[test]
fn in_standby_sends_a_bar_feed_that_changed_and_not_one_that_did_not() {
    let rig = Rig::new();
    rig.use_fake_factory();
    rig.tablet_present();
    let compositor = rig.compositor();
    let host = rig.start_on_wayland();
    let mut app = host.app();
    app.snapshot_where(SOON, |s| s.get("bar_feed").is_some());
    go_idle(&compositor, &mut app);
    // The next run, 30 s after the first, prints the same feed: nothing to send.
    rig.wait_factory_runs(2, Duration::from_secs(40));
    app.assert_silent(Duration::from_secs(2));
    // The one after fails, which turns the feed stale: that the app must hear.
    rig.set_factory_mode("fail");
    rig.wait_factory_runs(3, Duration::from_secs(40));
    let line = app
        .next_line(Duration::from_secs(2))
        .expect("no Snapshot for the feed going stale in Standby");
    let snapshot = check_snapshot(&line);
    assert_eq!(snapshot["bar_feed"]["stale"], true);
    assert_eq!(presence(&snapshot), "idle");
}

#[test]
fn in_standby_sends_a_backlight_that_changed_and_not_one_that_did_not() {
    let rig = Rig::new();
    rig.write_backlight("nvidia_0", "max_brightness", "100\n");
    rig.write_backlight("nvidia_0", "brightness", "80\n");
    rig.tablet_present();
    let compositor = rig.compositor();
    let host = rig.start_on_wayland();
    let mut app = host.app();
    assert_eq!(
        go_idle(&compositor, &mut app)["system"]["backlight_fraction"],
        0.8
    );
    // Standby measures every 5 s: an unchanged backlight is no news.
    app.assert_silent(Duration::from_secs(6));
    // The PC dims as it idles (an idle daemon running brightnessctl, say): the tablet follows.
    rig.write_backlight("nvidia_0", "brightness", "10\n");
    let line = app
        .next_line(Duration::from_secs(7))
        .expect("no Snapshot for the backlight changing in Standby");
    let snapshot = check_snapshot(&line);
    assert_eq!(snapshot["system"]["backlight_fraction"], 0.1);
    assert_eq!(presence(&snapshot), "idle");
}

#[test]
fn counts_the_pc_active_when_the_compositor_goes_and_asks_again_when_it_is_back() {
    let rig = Rig::new();
    rig.tablet_present();
    let compositor = rig.compositor();
    let host = rig.start_on_wayland();
    let mut app = host.app();
    go_idle(&compositor, &mut app);
    // A compositor that restarts drops every client; whether the seat is idle is then unknown.
    compositor.drop_clients();
    app.snapshot_where(SOON, |s| presence(s) == "active");
    compositor.wait_notifications_within(2, Duration::from_secs(15));
    compositor.idle();
    app.snapshot_where(SOON, |s| presence(s) == "idle");
}

#[test]
fn follows_the_users_display_session_when_it_moves() {
    let rig = Rig::new();
    rig.tablet_present();
    let logind = Logind::start(&rig);
    let mut host = start_on_logind(&rig, &logind);
    let mut app = host.app();
    app.next_snapshot();
    logind.set_display(OTHER_SESSION_PATH);
    host.wait_log(&format!("for session {OTHER_SESSION_PATH}"));
    logind.lock_other_session();
    app.snapshot_where(SOON, |s| presence(s) == "locked");
}

#[test]
fn blacks_out_before_sleep_even_without_a_display_session() {
    let rig = Rig::new();
    rig.tablet_present();
    let logind = Logind::start_with(
        &rig,
        Setup {
            display: "/",
            ..Setup::default()
        },
    );
    let host = start_on_logind(&rig, &logind);
    let mut app = host.app();
    assert_eq!(presence(&app.next_snapshot()), "active");
    app.catch_up();
    logind.prepare_for_sleep(true);
    logind.wait_released(0);
    app.assert_closed(Duration::from_millis(100));
}

#[test]
fn wakes_up_when_logind_goes_away_while_the_pc_was_about_to_sleep() {
    let rig = Rig::new();
    rig.tablet_present();
    let mut logind = Logind::start(&rig);
    let host = start_on_logind(&rig, &logind);
    let mut app = host.app();
    app.next_snapshot();
    app.catch_up();
    logind.prepare_for_sleep(true);
    app.assert_closed(SOON);
    // Its word that the PC woke will never come: the Host must not stay dark for want of it.
    logind.quit();
    app.snapshot_where(SOON, |s| presence(s) == "active");
}

#[test]
fn sends_nothing_before_it_knows_whether_the_session_is_locked() {
    let rig = Rig::new();
    rig.tablet_present();
    let logind = Logind::start_with(
        &rig,
        Setup {
            locked: true,
            // Each answer within the Host's patience, all three together far slower than the
            // first Snapshot would come, a second after the Host found the tablet.
            delay: Duration::from_millis(2500),
            ..Setup::default()
        },
    );
    let host = rig.start_on_logind(&logind);
    let mut app = host.app();
    let line = app
        .next_line(Duration::from_secs(12))
        .expect("no Snapshot once logind had answered");
    assert_eq!(presence(&check_snapshot(&line)), "locked");
}

#[test]
fn closes_the_link_before_sleep_when_the_display_session_has_just_moved() {
    let rig = Rig::new();
    rig.tablet_present();
    let logind = Logind::start(&rig);
    let host = start_on_logind(&rig, &logind);
    let mut app = host.app();
    app.next_snapshot();
    logind.set_display(OTHER_SESSION_PATH);
    app.catch_up();
    logind.prepare_for_sleep(true);
    logind.wait_released(0);
    app.assert_closed(Duration::from_millis(100));
}

#[test]
fn wakes_when_the_display_session_moves_while_the_pc_sleeps() {
    let rig = Rig::new();
    rig.tablet_present();
    let logind = Logind::start(&rig);
    let host = start_on_logind(&rig, &logind);
    let mut app = host.app();
    app.next_snapshot();
    app.catch_up();
    logind.prepare_for_sleep(true);
    app.assert_closed(SOON);
    logind.set_display(OTHER_SESSION_PATH);
    logind.prepare_for_sleep(false);
    app.snapshot_where(SOON, |s| presence(s) == "active");
}

#[test]
fn sends_without_a_silent_presence_source_once_its_patience_runs_out() {
    let rig = Rig::new();
    rig.tablet_present();
    // A compositor that takes the connection and never answers.
    let compositor = rig.compositor();
    compositor.freeze();
    let host = rig.start_on_wayland();
    let started = std::time::Instant::now();
    let mut app = host.app();
    let line = app
        .next_line(Duration::from_secs(20))
        .expect("no Snapshot while a presence source stayed silent");
    let waited = started.elapsed();
    assert!(
        waited >= Duration::from_secs(14) && waited <= Duration::from_millis(15_500),
        "the first Snapshot came after {waited:?}, not at the 15 s limit"
    );
    assert_eq!(presence(&check_snapshot(&line)), "active");
}

/// The Host on the fake compositor and `logind`, once it listens to both.
fn start_on_both(rig: &Rig, compositor: &Compositor, logind: &Logind) -> Host {
    let host = rig.start_on_desk(Some(()), Some(logind));
    compositor.wait_notifications(1);
    logind.wait_inhibitors(1);
    host
}

#[test]
fn heeds_a_lock_that_comes_as_soon_as_the_display_session_moves() {
    let rig = Rig::new();
    rig.tablet_present();
    let compositor = rig.compositor();
    // Slow to say which session is the display, so the Lock below goes out while the Host
    // is still asking.
    let logind = Logind::start_with(
        &rig,
        Setup {
            delay: Duration::from_millis(500),
            ..Setup::default()
        },
    );
    let host = start_on_both(&rig, &compositor, &logind);
    let mut app = host.app();
    assert_eq!(presence(&app.next_snapshot()), "active");
    logind.set_display(OTHER_SESSION_PATH);
    // The new session locks at once; its LockedHint stays false, as before a locker answers.
    logind.lock_other_session();
    app.snapshot_where(SOON, |s| presence(s) == "locked");
}

#[test]
fn closes_the_link_before_sleep_when_the_moved_display_session_cannot_be_read() {
    let rig = Rig::new();
    rig.tablet_present();
    let compositor = rig.compositor();
    let logind = Logind::start(&rig);
    let host = start_on_both(&rig, &compositor, &logind);
    let mut app = host.app();
    app.next_snapshot();
    logind.set_display(GONE_SESSION_PATH);
    app.catch_up();
    logind.prepare_for_sleep(true);
    logind.wait_released(0);
    // By the time the PC may sleep, the link is already closed.
    app.assert_closed(Duration::from_millis(100));
}

#[test]
fn waits_for_logind_however_slowly_its_answers_add_up_before_the_first_snapshot() {
    let rig = Rig::new();
    rig.tablet_present();
    let compositor = rig.compositor();
    let logind = Logind::start_locked(&rig, true);
    // Each answer well within the Host's patience, together far longer than its 15 s for a
    // silent source.
    let bus = logind.relay(
        &rig,
        Lag {
            answers: Duration::from_millis(2000),
            ..Lag::default()
        },
    );
    let host = rig.start_at_desk(&bus);
    compositor.wait_notifications(1);
    let mut app = host.app();
    let line = app
        .next_line(Duration::from_secs(45))
        .expect("no Snapshot once logind had answered");
    assert_eq!(presence(&check_snapshot(&line)), "locked");
}

#[test]
fn sends_nothing_before_it_listens_for_sleep() {
    let rig = Rig::new();
    rig.tablet_present();
    let compositor = rig.compositor();
    let logind = Logind::start(&rig);
    // Lock news comes at once; the Host's request for sleep news reaches logind's bus late.
    let bus = logind.relay(
        &rig,
        Lag {
            // Within the Host's patience for an answer.
            asks_from: Some(("PrepareForSleep", Duration::from_millis(2500))),
            ..Lag::default()
        },
    );
    let host = rig.start_at_desk(&bus);
    compositor.wait_notifications(1);
    let mut app = host.app();
    let line = app
        .next_line(Duration::from_secs(10))
        .expect("no Snapshot once the Host listened");
    check_snapshot(&line);
    app.catch_up();
    logind.prepare_for_sleep(true);
    app.assert_closed(SOON);
}

#[test]
fn heeds_a_lock_that_logind_sent_while_the_host_first_asked() {
    let rig = Rig::new();
    rig.tablet_present();
    let compositor = rig.compositor();
    let logind = Logind::start_with(
        &rig,
        Setup {
            delay: Duration::from_millis(1500),
            ..Setup::default()
        },
    );
    let host = rig.start_on_desk(Some(()), Some(&logind));
    compositor.wait_notifications(1);
    // The Lock goes out while logind is still working out its LockedHint, false.
    logind.wait_hint_reads(SESSION_PATH, 1);
    logind.lock();
    let mut app = host.app();
    let line = app
        .next_line(Duration::from_secs(10))
        .expect("no Snapshot once logind had answered");
    assert_eq!(presence(&check_snapshot(&line)), "locked");
}

#[test]
fn heeds_a_lock_of_a_moved_display_session_whose_hint_never_comes() {
    let rig = Rig::new();
    rig.tablet_present();
    let compositor = rig.compositor();
    let logind = Logind::start(&rig);
    let host = start_on_both(&rig, &compositor, &logind);
    let mut app = host.app();
    assert_eq!(presence(&app.next_snapshot()), "active");
    logind.set_display(SLOW_SESSION_PATH);
    // The new session locks while the Host waits, in vain, for its LockedHint.
    logind.wait_hint_reads(SLOW_SESSION_PATH, 1);
    logind.lock_session(SLOW_SESSION_PATH);
    app.snapshot_where(Duration::from_secs(8), |s| presence(s) == "locked");
}
