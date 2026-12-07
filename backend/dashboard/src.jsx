import React, { useState, useEffect, useRef } from "react";
import { createRoot } from "react-dom/client";
import {
  BookOpen,
  House,
  Users,
  Plus,
  ArrowRight,
  CalendarDays,
  Download,
  Headphones,
  ShieldCheck,
  CarFront,
  AudioLines,
  PhoneCall,
  X,
  ChevronLeft,
  ChevronRight,
  LockKeyhole,
  UserRound,
} from "lucide-react";
import QRCode from "qrcode";
import "@fontsource/instrument-serif/latin-400.css";
import "@fontsource/instrument-serif/latin-400-italic.css";
import "@fontsource-variable/dm-sans/wght.css";
import "./style.css";

const base = import.meta.env.BASE_URL;
const kinds = {
  sangi: [AudioLines, "Used Sangi", "Sangi"],
  voice: [AudioLines, "Voice conversation", "Conversation"],
  youtube: [Headphones, "Used YouTube with Sangi", "Music & video"],
  ride: [CarFront, "Checked Uber fares", "Travel"],
  message: [ShieldCheck, "Checked a shared message", "Message safety"],
  call: [PhoneCall, "Screened an incoming call", "Call safety"],
};
const nav = ["Overview", "Family members", "Activity journal"];
const navIcons = { Overview: House, "Family members": Users, "Activity journal": BookOpen };
const empty = { profile: null, members: [], events: [] };
function dayKey(d = new Date()) {
  return [
    d.getFullYear(),
    String(d.getMonth() + 1).padStart(2, "0"),
    String(d.getDate()).padStart(2, "0"),
  ].join("-");
}
function bounds(day) {
  const d = new Date(day + "T00:00:00"),
    start = +d / 1000;
  d.setDate(d.getDate() + 1);
  return [start, +d / 1000];
}
const time = (at) =>
  new Date(at * 1000).toLocaleTimeString("en-IN", {
    hour: "numeric",
    minute: "2-digit",
  });
const initial = (name) =>
  name
    .trim()
    .split(/\s+/)
    .map((s) => s[0])
    .slice(0, 2)
    .join("")
    .toUpperCase();
const smsStates = {
  requested: "Family SMS requested · sending unconfirmed",
  sending: "Family SMS is being sent",
  sent: "Family SMS sent by the phone",
  failed: "Family SMS failed to send",
  queued: "Family SMS queued",
  awaiting_registered_number: "Family SMS waiting for a registered number",
};

function ActivityEntry({ event, member }) {
  const [Icon, label, category] = kinds[event.kind] || kinds.sangi;
  const { pickup, destination, vehicle, fare, query, title, carrier } = event.details || {};
  const assessment = event.assessment;
  const fraud = ["whatsapp_fraud", "sms_fraud"].includes(event.action);
  const warning = fraud || ["high_risk", "urgent_help"].includes(assessment?.level) || carrier === "failed";
  const alert = smsStates[event.sms] || (fraud ? "Family alert status unrecorded" :
    assessment ? "No family alert triggered by this check" :
    event.kind === "message" && (!event.action || event.action === "message_check") ? "Family alert status unrecorded" : "");
  const carrierResult = { passed: "Caller ID passed the carrier check", failed: "Caller ID failed the carrier check",
    unavailable: "Carrier verification unavailable" }[carrier];
  return (
    <div className={"entry" + (warning ? " entry-warning" : "")}>
      <time>{time(event.at)}</time>
      <span className={"eventicon " + event.kind}><Icon size={18} strokeWidth={1.65} /></span>
      <div className="entry-copy">
        <b>{event.verified === false ? "Attempted · " : ""}{assessment?.title || event.title || label}</b>
        {!event.action && !event.title && !event.details && <p>Activity details were not recorded.</p>}
        {query && <p>{event.kind === "youtube" ? "Requested" : "Searched for"} · {query}</p>}
        {title && <p>Video · {title}</p>}
        {pickup && <p>From · {pickup}</p>}
        {destination && <p>To · {destination}</p>}
        {(vehicle || fare) && <p>{[vehicle, fare].filter(Boolean).join(" · ")}</p>}
        {carrierResult && <p>{carrierResult}</p>}
        {assessment?.reason && <p>{assessment.reason}</p>}
        {alert && <p className="alert-status">{alert}</p>}
        <small>{member?.name} <span>·</span> {event.app || category}{event.verified === false && " · Outcome unverified"}</small>
      </div>
    </div>
  );
}
function Avatar({ m }) {
  return <span className="avatar initials">{initial(m.name)}</span>;
}
function Modal({ title, close, artwork, children }) {
  const ref = useRef(null);
  useEffect(() => {
    ref.current.showModal();
  }, []);
  return (
    <dialog
      ref={ref}
      className={artwork ? "invite-dialog" : undefined}
      aria-label={title}
      onCancel={(e) => {
        e.preventDefault();
        close();
      }}
    >
      {artwork}
      <div className="modalbody">
      <div className="modalhead">
        <h2>{title}</h2>
        <button aria-label="Close dialog" className="icon" onClick={close}>
          <X />
        </button>
      </div>
      {children}
      </div>
    </dialog>
  );
}
const apkUrl = "https://github.com/prithidevghosh/sangi/releases/latest/download/Sangi.apk";

function AndroidDownload() {
  return (
    <a className="apk-download" href={apkUrl} target="_blank" rel="noopener noreferrer">
      <Download size={15} aria-hidden="true" /> Download the latest Sangi APK
    </a>
  );
}

function InvitationArtwork({ code }) {
  const [qr, setQr] = useState("");
  useEffect(() => {
    let active = true;
    QRCode.toDataURL(code || apkUrl, { scale: 8, margin: 4 }).then(url => {
      if (active) setQr(url);
    }).catch(() => {});
    return () => { active = false; };
  }, [code]);
  return (
    <figure className="invite-scene">
      <div className={"invite-phone" + (code ? " pairing-phone" : "")}>
        <span className="phone-speaker" aria-hidden="true" />
        <span className="phone-wordmark" aria-hidden="true">Sangi</span>
        {qr && <img src={qr} alt={code ? "Pairing QR code" : "Android app download QR code"} />}
        <span className="phone-gesture" aria-hidden="true" />
      </div>
      {qr && <figcaption>{code ? "Scan in Sangi to join" : "Scan with their camera to install"}</figcaption>}
    </figure>
  );
}

function PairCode({ m }) {
  return (
    <>
      <p>On {m.name}’s phone, open Sangi and tap <strong>Join a family</strong>. Scan the QR code or enter this invitation code.</p>
      <strong className="code">{m.code.match(/.{1,4}/g).join(" – ")}</strong>
      <p>Tap <strong>Start sharing</strong> on their phone to connect.</p>
      <p className="subtle">Waiting for {m.name} to confirm sharing.</p>
      <AndroidDownload />
    </>
  );
}
function App() {
  const [page, setPage] = useState("Overview"),
    [day, setDay] = useState(dayKey()),
    [filter, setFilter] = useState("all"),
    [modal, setModal] = useState("");
  const [user, setUser] = useState(undefined),
    [data, setData] = useState(empty),
    [authError, setAuthError] = useState(""),
    [error, setError] = useState(""),
    [loadError, setLoadError] = useState(""),
    [busy, setBusy] = useState(false),
    [challenge, setChallenge] = useState(null),
    [selected, setSelected] = useState(""),
    [tick, refreshJournal] = useState(0),
    [loaded, setLoaded] = useState(false);
  const sdk = useRef(null);
  const registration = useRef(null);
  const [mobileNumber, setMobileNumber] = useState("");
  const [signup, setSignup] = useState(location.hash === "#sign-up");
  useEffect(() => {
    const onRoute = () => {
      setSignup(location.hash === "#sign-up");
      setChallenge(null);
      setError("");
      registration.current = null;
    };
    window.addEventListener("hashchange", onRoute);
    return () => window.removeEventListener("hashchange", onRoute);
  }, []);
  useEffect(() => {
    import("./auth.js")
      .then(async (mod) => {
        sdk.current = mod;
        await mod.connect((u) => {
          setUser(u);
          setData(empty);
          setLoaded(false);
          setModal("");
          setFilter("all");
          setPage("Overview");
          setChallenge(null);
          setLoadError("");
        });
      })
      .catch(() =>
        setAuthError(
          "Phone sign-in is temporarily unavailable. Please try again later.",
        ),
      );
  }, []);
  useEffect(() => {
    if (!user) return;
    let active = true;
    const refresh = async () => {
      try {
        const pending = registration.current;
        if (pending && user.phoneNumber === pending.phone) {
          await sdk.current.api("/profile", "POST", {
            name: pending.name,
            role: pending.role,
          });
          registration.current = null;
        }
        const [a, b] = bounds(day);
        const result = await sdk.current.api("?start=" + a + "&end=" + b);
        if (active) {
          setData(result);
          setLoaded(true);
          setLoadError("");
        }
      } catch (e) {
        if (active) setLoadError(e.message);
      }
    };
    refresh();
    const timer = setInterval(refresh, 10000);
    return () => {
      active = false;
      clearInterval(timer);
    };
  }, [user, day, tick]);
  const { profile, members, events } = data;
  const visible = events.filter((e) => filter === "all" || e.member === filter),
    current = members.find((m) => m.id === selected);
  const open = (s) => {
      setError("");
      setModal(s);
    },
    go = (s) => {
      setPage(s);
      setFilter("all");
    };
  const signOut = async () => {
    await sdk.current.logout();
    history.replaceState(null, "", location.pathname + location.search);
    setSignup(false);
    registration.current = null;
    setMobileNumber("");
  };
  const add = () => open("add");
  const submit = (fn) => async (e) => {
    e.preventDefault();
    if (busy) return;
    setBusy(true);
    setError("");
    try {
      await fn(Object.fromEntries(new FormData(e.target)));
    } catch (ex) {
      setError(
        ex.code?.startsWith("auth/")
          ? "Phone verification failed. Check your number or SMS code and try again."
          : ex.message,
      );
    } finally {
      setBusy(false);
    }
  };
  useEffect(() => {
    if (modal === "pair" && current?.status === "connected") setModal("paired");
  }, [modal, current?.status]);
  const setDate = (value) => {
    if (value && value <= dayKey()) {
      setDay(value);
      if (user) {
        setLoaded(false);
        setData((old) => ({ ...old, events: [] }));
      }
    }
  };
  const stepDay = (offset) => {
    const d = new Date(day + "T12:00");
    d.setDate(d.getDate() + offset);
    setDate(dayKey(d));
  };
  const profileForm = (
    <form
      onSubmit={submit(async (v) => {
        const saved = await sdk.current.api(
          "/profile",
          profile ? "PUT" : "POST",
          v,
        );
        setData({ ...data, profile: profile ? v : saved });
        setModal("");
        refreshJournal((t) => t + 1);
      })}
    >
      <label>
        Your name
        <input
          name="name"
          defaultValue={profile?.name}
          maxLength="60"
          required
        />
      </label>
      <label>
        Your family role
        <input
          name="role"
          defaultValue={profile?.role}
          placeholder="Daughter, son, caregiver…"
          maxLength="60"
          required
        />
      </label>
      <button className="primary" disabled={busy}>
        {profile ? "Save profile" : "Sign up"}
      </button>
    </form>
  );
  if (user === undefined || (user && !profile && !loaded)) {
    const issue = authError || loadError;
    return (
      <main className="session-opening">
        <span className="brand">Sangi</span>
        {issue ? (
          <>
            <p role="alert">{issue}</p>
            <button className="outline" onClick={() => location.reload()}>Try again</button>
            {user && <button className="textbtn" onClick={signOut}>Sign out</button>}
          </>
        ) : <p role="status">Opening your journal…</p>}
      </main>
    );
  }
  if (!user || !profile) {
    const creating = Boolean(user) || signup;
    const title = challenge && !user ? "Check your phone"
      : creating ? "Create your account" : "Sign in to Sangi";
    return (
      <div className="entrance">
        <main className="account-page">
          <div className="account-pane">
            <header className="account-top">
              <span className="brand">
                Sangi
                <span className="waves" aria-hidden="true">
                  <i />
                  <i />
                  <i />
                </span>
              </span>
              {!user && (
                <a href={signup ? "#sign-in" : "#sign-up"}>
                  {signup ? "Back to sign in" : "Sign up"}{" "}
                  <ArrowRight size={15} />
                </a>
              )}
            </header>
            <section className="account-body">
              <h1>{title}</h1>
              {!user ? (
                <form
                  onSubmit={submit(async (values) => {
                    if (challenge) {
                      await challenge.confirm(values.otp);
                      return;
                    }
                    const phone =
                      "+91" +
                      values.phone.replace(/[\s()-]/g, "").replace(/^\+91/, "");
                    if (!/^\+91[0-9]{10}$/.test(phone))
                      throw Error("Enter a 10-digit mobile number.");
                    if (!signup) {
                      const routeAtSubmit = location.hash;
                      const next = await sdk.current.signInRoute(phone);
                      if (location.hash !== routeAtSubmit) return;
                      if (next === "sign-up") {
                        location.hash = "sign-up";
                        return;
                      }
                    }
                    registration.current = signup
                      ? {
                          name: values.name.trim(),
                          role: values.role.trim(),
                          phone,
                        }
                      : null;
                    setChallenge(await sdk.current.send(phone));
                  })}
                >
                  <p>
                    {challenge
                      ? "Enter the six-digit verification code sent to your mobile number."
                      : signup
                        ? "Introduce yourself to the family members you’ll connect with Sangi."
                        : "Open your private family journal with your mobile number."}
                  </p>
                  {!challenge && signup && (
                    <>
                      <label>
                        Your name
                        <input
                          name="name"
                          autoComplete="name"
                          maxLength="60"
                          required
                        />
                      </label>
                      <label>
                        Your family role
                        <input
                          name="role"
                          placeholder="Daughter, son, caregiver…"
                          maxLength="60"
                          required
                        />
                      </label>
                    </>
                  )}
                  {challenge ? (
                    <label>
                      SMS verification code
                      <input
                        key="otp"
                        name="otp"
                        inputMode="numeric"
                        autoComplete="one-time-code"
                        autoFocus
                        required
                        pattern="[0-9]{6}"
                      />
                    </label>
                  ) : (
                    <label>
                      Mobile number
                      <span className="phone-field">
                        <span>+91</span>
                        <input
                          key="phone"
                          type="tel"
                          name="phone"
                          value={mobileNumber}
                          onChange={(event) =>
                            setMobileNumber(event.target.value)
                          }
                          readOnly={busy}
                          autoComplete="tel-national"
                          placeholder="Enter mobile number"
                          required
                          maxLength={18}
                        />
                      </span>
                    </label>
                  )}
                  <div id="captcha" />
                  <button className="primary" disabled={busy}>
                    {busy
                      ? "Please wait…"
                      : challenge
                        ? "Verify and continue"
                        : signup
                          ? "Sign up"
                          : "Sign in"}
                    <ArrowRight size={18} />
                  </button>
                  {challenge && (
                    <button
                      type="button"
                      className="textbtn"
                      onClick={() => {
                        setChallenge(null);
                        setError("");
                      }}
                    >
                      Use another number
                    </button>
                  )}
                </form>
              ) : (
                <>
                  <p>Tell your family who’s inviting them to connect.</p>
                  {profileForm}
                </>
              )}
              {user && (
                <button className="textbtn" onClick={signOut}>
                  Sign out
                </button>
              )}
              {error && <p role="alert">{error}</p>}
            </section>
            <div className="account-foot">
              <LockKeyhole size={14} />
              Private family access
            </div>
          </div>
          <figure className="account-art">
            <img
              src={base + (creating ? "family-album.webp" : "open-window.webp")}
              alt={
                creating
                  ? "Two generations arranging family photographs"
                  : "A woman listening to her radio by an open window"
              }
            />
          </figure>
        </main>
      </div>
    );
  }
  const dateControls = (
    <div className="dates">
      <button aria-label="Previous day" onClick={() => stepDay(-1)}>
        <ChevronLeft size={16} />
      </button>
      <label>
        <CalendarDays size={15} />
        {new Date(day + "T12:00").toLocaleDateString("en-IN", {
          day: "numeric",
          month: "short",
        })}
        <input
          aria-label="Journal date"
          type="date"
          max={dayKey()}
          value={day}
          onChange={(e) => setDate(e.target.value)}
        />
      </label>
      <button
        disabled={day >= dayKey()}
        aria-label="Next day"
        onClick={() => stepDay(1)}
      >
        <ChevronRight size={16} />
      </button>
    </div>
  );
  const memberList = (
    <div className="members">
      {members.map((m) => (
        <button
          key={m.id}
          className="member"
          onClick={() => {
            setSelected(m.id);
            if (m.status === "pending") open("pair");
            else {
              setPage("Activity journal");
              setFilter(m.id);
            }
          }}
        >
          <Avatar m={m} />
          <span>
            <b>{m.name}</b>
            <small>{m.relationship}</small>
          </span>
          <span className={"state " + m.status}>
            {m.status === "connected"
              ? "Connected"
              : m.status === "pending"
                ? "Pair device"
                : "Disconnected"}
          </span>
        </button>
      ))}
      {!members.length && (
        <p className="muted">
          Connect a family member’s Sangi app to see the moments they share.
        </p>
      )}
    </div>
  );
  const circle = (
    <section className="circle">
      <div className="circlehead">
        <h2>Your family</h2>
        <Users size={21} strokeWidth={1.5} aria-hidden="true" />
      </div>
      {memberList}
      <button className="add" onClick={add}>
        <Plus size={16} />
        Add family member
      </button>
    </section>
  );
  const journal = (
    <section className="journal">
      <div className="panelhead">
        <h2>{page === "Overview" ? "Activity journal" : "Shared activity"}</h2>
        {dateControls}
      </div>
      <div className="filters" aria-label="Filter activity by member">
        {[{ id: "all", name: "Everyone" }, ...members].map((m) => (
          <button
            key={m.id}
            aria-pressed={filter === m.id}
            onClick={() => setFilter(m.id)}
          >
            {m.name}
          </button>
        ))}
      </div>
      <div className="entries">
        {visible.slice(0, page === "Overview" ? 4 : undefined).map((e, i) => (
          <ActivityEntry key={i} event={e} member={members.find(m => m.id === e.member)} />
        ))}
        {!visible.length && (
          <p className="muted">No activity shared for this day.</p>
        )}
      </div>
      {page === "Overview" && visible.length > 4 && (
        <button className="textbtn" onClick={() => setPage("Activity journal")}>
          View all activity <ArrowRight size={15} />
        </button>
      )}
    </section>
  );
  return (
    <div className="shell">
      <header className="mast">
        <div className="mastin">
          <button
            aria-label="Sangi overview"
            className="brand"
            onClick={() => go("Overview")}
          >
            Sangi
            <span className="waves" aria-hidden="true">
              <i />
              <i />
              <i />
            </span>
          </button>
          <nav>
            {nav.map((s) => {
              const Icon = navIcons[s];
              return (
                <button key={s} aria-current={page === s ? "page" : undefined} onClick={() => go(s)}>
                  <Icon size={18} strokeWidth={1.6} aria-hidden="true" />
                  {s === "Family members" ? "Family" : s === "Activity journal" ? "Journal" : s}
                </button>
              );
            })}
          </nav>
          <div className="accountnav">
            <button className="sign" onClick={() => go("Settings")}>
              <UserRound size={16} />
              {profile.name}
            </button>
          </div>
        </div>
      </header>
      <main>
        {loadError && <p role="alert">{loadError}</p>}
        {page === "Overview" ? (
          <>
            <section className="hero">
              <div className="herotext">
                <div className="heroDate">
                  {new Date(day + "T12:00").toLocaleDateString("en-IN", {
                    weekday: "long",
                    day: "numeric",
                    month: "long",
                    year: "numeric",
                  })}
                </div>
                <h1>The family <em>journal</em></h1>
                <p>
                  {members.length
                    ? "Shared moments from " +
                      new Intl.ListFormat("en").format(
                        members.slice(0, 3).map((m) => m.name),
                      ) +
                      (members.length > 3 ? " and family." : ".")
                    : "Connect your family to begin."}
                </p>
              </div>
              <div className="journal-prints" aria-hidden="true">
                <img className="album-print" src={base + "family-album.webp"} alt="" />
                <img className="window-print" src={base + "open-window.webp"} alt="" />
              </div>
            </section>
            <div className="grid">
              {journal}
              {circle}
            </div>
          </>
        ) : (
          <>
            <div className="inner">
              <h1>{page}</h1>
            </div>
            {page === "Family members" ? (
              circle
            ) : page === "Activity journal" ? (
              journal
            ) : (
              <section className="settings">
                <h2>Family account</h2>
                <p>
                  {profile?.name} · {profile?.role}
                </p>
                <button className="outline" onClick={() => open("profile")}>
                  Edit profile
                </button>
                {user && (
                  <button className="outline" onClick={signOut}>
                    Sign out
                  </button>
                )}
              </section>
            )}
          </>
        )}
        <footer>
          <span>Sangi</span>
          <small>
            <LockKeyhole size={13} />
            Private family journal
          </small>
        </footer>
        {!loaded && !loadError && <p role="status">Loading your family journal…</p>}
      </main>
      {modal && (
        <Modal
          artwork={modal === "add" || (modal === "pair" && current?.code) ?
            <InvitationArtwork key={modal + (current?.code || "")} code={modal === "pair" ? current.code : null} /> : null}
          title={
            {
              signin: "Welcome to Sangi",
              profile: "Your family profile",
              add: "Add a family member",
              pair: "Connect " + (current?.name || "a member"),
              paired: "Family member connected",
            }[modal]
          }
          close={() => {
            if (modal === "profile" && !profile) return;
            setModal("");
            setError("");
          }}
        >
          {modal === "profile" && profileForm}
          {modal === "add" && (
            <form
              onSubmit={submit(async (v) => {
                const result = await sdk.current.api("/members", "POST", v);
                setData({
                  ...data,
                  members: [...members, { ...v, ...result, status: "pending" }],
                });
                setSelected(result.id);
                setModal("pair");
                refreshJournal((t) => t + 1);
              })}
            >
              <div className="install-guide">
                <h3>Install Sangi on their phone</h3>
                <p>Scan the download QR with their Android camera, or open the link on their phone. Tap the downloaded APK to install it.</p>
                <AndroidDownload />
              </div>
              <h3>Create their invitation</h3>
              <label>
                Family member’s name
                <input name="name" maxLength="60" required />
              </label>
              <label>
                Relationship to you
                <input
                  name="relationship"
                  placeholder="Mother, father, uncle…"
                  maxLength="60"
                  required
                />
              </label>
              <button className="primary" disabled={busy}>
                Create pairing code
              </button>
            </form>
          )}
          {modal === "pair" && current?.code && <PairCode m={current} />}
          {modal === "paired" && (
            <p>
              {current?.name} has confirmed sharing. Their Sangi activity will
              appear in your journal.
            </p>
          )}
          {error && <p role="alert">{error}</p>}
        </Modal>
      )}
    </div>
  );
}
createRoot(document.getElementById("root")).render(<App />);
