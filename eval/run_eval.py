#!/usr/bin/env python3
"""
Phone Agent accuracy eval.

Runs each task in eval/tasks.json on an emulator through the debug build's adb hooks, then
checks the real device state. Writes eval/results/<timestamp>/report.md and results.json.

  python3 eval/run_eval.py                      # all tasks, 1 trial, emulator-5560
  python3 eval/run_eval.py --serial emulator-5554 --trials 3
  python3 eval/run_eval.py --only dark_mode_on,wifi_off

Requires: debug build installed, accessibility service enabled, API key set (local.properties).
Model and effort are whatever the app is set to (default Haiku 5.5, high).
"""
import argparse
import json
import os
import re
import subprocess
import sys
import time
from datetime import datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parent
PKG = "com.phoneagent"
ACTIVITY = f"{PKG}/.MainActivity"
SERVICE = f"{PKG}/{PKG}.service.AgentAccessibilityService"
END_RE = re.compile(r"^(Done after|Failed after|Stopped|Error:|No API key|A task is already running|Enable the accessibility)")
USAGE_RE = re.compile(r"usage in=(\d+) out=(\d+) cache_read=(\d+) cache_write=(\d+)")

# USD per million tokens, from Anthropic's published pricing (Haiku 5.5: prompts up to 100K).
# Cache read/write use the usual 0.1x / 1.25x of input. Estimate only.
PRICES = {
    "claude-haiku-5-5": (0.10, 0.50),
    "claude-sonnet-5-5": (2.00, 10.00),
    "claude-opus-5-5": (4.00, 20.00),
}

# Apps closed before every task so each one starts from the home screen.
RESET_APPS = [
    "com.android.settings", "com.android.chrome", "com.google.android.deskclock",
    "com.google.android.contacts", "com.google.android.apps.messaging", "com.google.android.youtube",
]


class Adb:
    def __init__(self, serial: str):
        self.serial = serial

    def run(self, *args: str, timeout: int = 60) -> str:
        r = subprocess.run(["adb", "-s", self.serial, *args], capture_output=True, text=True, timeout=timeout)
        return (r.stdout + r.stderr).strip()

    def shell(self, cmd: str, timeout: int = 60) -> str:
        return self.run("shell", cmd, timeout=timeout)

    def command(self, cmd: str) -> str:
        """Setup/teardown entry: 'host:...' runs on the adb host, everything else in the shell."""
        if cmd.startswith("host:"):
            return self.run(*cmd[len("host:"):].split(" ", 2)) if cmd.startswith("host:emu sms send") \
                else self.run(*cmd[len("host:"):].split())
        return self.shell(cmd)

    def log_lines(self) -> list[str]:
        out = self.run("logcat", "-d", "-v", "raw", "-s", "PhoneAgent:I")
        return [l for l in out.splitlines() if not l.startswith("---------")]

    def clear_log(self):
        self.run("logcat", "-c")

    def start(self, *extras: str):
        # A unique nonce so the app never re-runs a command Android replays from history.
        self.shell(f"am start -n {ACTIVITY} --es nonce {time.time_ns()} " + " ".join(extras))


def q(s: str) -> str:
    """Quote for the device shell."""
    return "'" + s.replace("'", "'\\''") + "'"


def preflight(adb: Adb) -> str:
    if "device" not in adb.run("get-state"):
        sys.exit(f"{adb.serial} is not connected.")
    if PKG not in adb.shell(f"pm list packages {PKG}"):
        sys.exit("Phone Agent is not installed. Run ./gradlew installDebug first.")
    adb.shell("svc power stayon true")
    adb.shell("input keyevent KEYCODE_WAKEUP")
    adb.shell("input keyevent KEYCODE_HOME")
    # "Bound" isn't enough: make sure the agent can actually read the screen.
    for attempt in range(2):
        if "label=Phone Agent" in adb.shell("dumpsys accessibility") and "| 0 elements" not in screen_dump(adb):
            break
        adb.shell(f"am force-stop {PKG}")
        adb.shell("settings put secure enabled_accessibility_services ''")
        time.sleep(3)
        adb.shell(f"settings put secure enabled_accessibility_services {SERVICE}")
        time.sleep(6)
        adb.shell("input keyevent KEYCODE_HOME")
    else:
        sys.exit("The agent can't read the screen. Re-enable the accessibility service on the device.")
    prefs = adb.shell(f"run-as {PKG} cat shared_prefs/settings.xml")
    model = re.search(r'name="model">([^<]+)<', prefs)
    effort = re.search(r'name="effort">([^<]+)<', prefs)
    return f"{model.group(1) if model else 'claude-haiku-5-5'} / {effort.group(1) if effort else 'high'}"


def online(adb: Adb) -> bool:
    return "OK" in adb.shell("nc -z -w 4 api.anthropic.com 443 && echo OK")


def ensure_online(adb: Adb, max_wait: int = 60, allow_restart: bool = True) -> bool:
    """Tasks like 'turn off Wi-Fi' can leave the emulator offline. Reconnect, and if the emulator's
    virtual Wi-Fi never gets an IP again (an emulator bug), cold-restart it."""
    deadline = time.time() + max_wait
    kicked = False
    while time.time() < deadline:
        if online(adb):
            return True
        if not kicked:
            adb.shell("cmd connectivity airplane-mode disable")
            adb.shell("svc wifi enable")
            adb.shell("cmd wifi connect-network AndroidWifi open")
            kicked = True
        time.sleep(3)
    if allow_restart and adb.serial.startswith("emulator-"):
        # First choice: jump back to the snapshot saved at the start of the run. It comes back
        # unlocked, so a device with a screen lock needs nobody to unlock it.
        if restore_snapshot(adb):
            return True
        print("  (emulator lost its network; cold-restarting it)")
        cold_restart(adb)
        for _ in range(40):  # the network can come up a while after boot
            if online(adb):
                return True
            time.sleep(3)
    return False


SNAPSHOT = "phone-agent-ready"


def save_snapshot(adb: Adb) -> bool:
    """Save the emulator's whole state (unlocked, online, service running) to recover to later."""
    if not adb.serial.startswith("emulator-"):
        return False
    out = adb.run("emu", "avd", "snapshot", "save", SNAPSHOT, timeout=180)
    ok = "OK" in out
    print(f"  (saved emulator snapshot '{SNAPSHOT}')" if ok else f"  (couldn't save a snapshot: {out[:80]})")
    return ok


def restore_snapshot(adb: Adb) -> bool:
    """Load the ready snapshot; True if the emulator is back online, unlocked, with the service."""
    if SNAPSHOT not in adb.run("emu", "avd", "snapshot", "list"):
        return False
    print(f"  (emulator lost its network; restoring snapshot '{SNAPSHOT}')")
    adb.run("emu", "avd", "snapshot", "load", SNAPSHOT, timeout=180)
    time.sleep(5)
    adb.run("wait-for-device", timeout=120)
    for _ in range(30):
        if online(adb):
            break
        adb.shell("cmd wifi connect-network AndroidWifi open")
        time.sleep(3)
    else:
        print("  (snapshot came back offline)")
        return False
    if "RUNNING_UNLOCKED" not in adb.shell("dumpsys user | grep -m1 State:"):
        print("  (snapshot came back locked)")
        return False
    if "label=Phone Agent" not in adb.shell("dumpsys accessibility"):
        adb.shell("settings delete secure enabled_accessibility_services")
        time.sleep(2)
        adb.shell(f"settings put secure enabled_accessibility_services {SERVICE}")
        time.sleep(6)
    adb.shell("input keyevent KEYCODE_HOME")
    return True


def cold_restart(adb: Adb) -> bool:
    """Restart the emulator without a snapshot, then unlock it and re-enable the service."""
    avd = adb.run("emu", "avd", "name").splitlines()[0].strip()
    port = adb.serial.split("-")[1]
    sdk = Path.home() / "Library/Android/sdk"
    for env in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        if os.environ.get(env):
            sdk = Path(os.environ[env])
    adb.run("emu", "kill")
    time.sleep(8)
    log = open(ROOT / "results" / "emulator.log", "a")
    subprocess.Popen(
        [str(sdk / "emulator/emulator"), "-avd", avd, "-port", port, "-no-snapshot-load", "-no-snapshot-save",
         "-no-boot-anim", "-dns-server", "8.8.8.8,1.1.1.1"],
        stdout=log, stderr=log, start_new_session=True,
    )
    time.sleep(10)
    adb.run("wait-for-device", timeout=300)
    for _ in range(100):
        if adb.shell("getprop sys.boot_completed").strip() == "1":
            break
        time.sleep(3)
    def unlocked() -> bool:
        return "RUNNING_UNLOCKED" in adb.shell("dumpsys user | grep -m1 State:")
    for _ in range(40):  # a device without a screen lock unlocks by itself after boot
        if unlocked():
            break
        adb.shell("input keyevent KEYCODE_WAKEUP")
        adb.shell("input keyevent 82")
        time.sleep(3)
    if not unlocked():
        # A device with a PIN/pattern stays locked after a cold boot until someone enters it.
        print("  >> The emulator has a screen lock. Unlock it on the emulator screen; waiting up to 10 minutes...")
        for _ in range(200):
            if unlocked():
                print("  >> Unlocked, continuing.")
                break
            time.sleep(3)
    for _ in range(20):
        if online(adb):
            break
        time.sleep(3)
    adb.shell("settings delete secure enabled_accessibility_services")
    time.sleep(2)
    adb.shell(f"settings put secure enabled_accessibility_services {SERVICE}")
    time.sleep(6)
    adb.shell("svc power stayon true")
    adb.shell("input keyevent KEYCODE_HOME")
    return "label=Phone Agent" in adb.shell("dumpsys accessibility")


def screen_dump(adb: Adb) -> str:
    """The screen as the agent sees it. Uses a debug broadcast so the app in front isn't
    disturbed (opening Phone Agent would pause videos or send them to picture-in-picture)."""
    adb.clear_log()
    adb.shell("am broadcast -a com.phoneagent.debug.DUMP")
    for _ in range(15):
        time.sleep(1)
        lines = adb.log_lines()
        for i, l in enumerate(lines):
            if l.startswith("Screen dump:"):
                time.sleep(0.5)
                return "\n".join(adb.log_lines()[i:])
    return ""


SEEK_RE = re.compile(r'SeekBar "(?:(\d+) hours? )?(?:(\d+) minutes? )?(\d+) seconds? of')


def playback_seconds(screen: str) -> int | None:
    """Video position from the player's seek bar label, e.g. '1 minute 36 seconds of 3 minutes'."""
    m = SEEK_RE.search(screen)
    if not m:
        return None
    h, mnt, s = (int(x) if x else 0 for x in m.groups())
    return h * 3600 + mnt * 60 + s


def run_task(adb: Adb, task: dict, timeout: int) -> dict:
    # Reset to a known state.
    for app in RESET_APPS:
        adb.shell(f"am force-stop {app}")
    setup_out = [adb.command(c) for c in task.get("setup", [])]
    adb.shell("input keyevent KEYCODE_HOME")
    time.sleep(1.5)

    adb.clear_log()
    started = time.time()
    adb.start(f"--es task {q(task['instruction'])}", f"--es confirm {q(task.get('confirm', 'deny'))}")

    lines: list[str] = []
    end = None
    while time.time() - started < timeout:
        time.sleep(2)
        lines = adb.log_lines()
        end = next((l for l in lines if END_RE.match(l)), None)
        if end:
            break
    timed_out = end is None
    if timed_out:
        adb.start("--ez stop true")
        time.sleep(3)
        lines = adb.log_lines()
    elapsed = time.time() - started
    log = "\n".join(lines)

    m = re.match(r"^(Done|Failed) after (\d+) steps: (.*)", end or "", re.S)
    claimed = bool(m and m.group(1) == "Done")
    steps = int(m.group(2)) if m else len([l for l in lines if l.startswith("→ ")])
    summary = m.group(3) if m else (end or "(timed out)")
    usage = [0, 0, 0, 0]
    for u in USAGE_RE.finditer(log):
        usage = [a + int(b) for a, b in zip(usage, u.groups())]

    # Checks against real device state.
    screen = None

    def check(c: dict) -> tuple[bool, str]:
        nonlocal screen
        t = c["type"]
        if t == "shell":
            out = adb.shell(c["cmd"])
            return re.search(c["regex"], out, re.M) is not None, out
        if t == "number":
            out = adb.shell(c["cmd"])
            try:
                v = float(out.split()[0])
                return c.get("min", float("-inf")) <= v <= c.get("max", float("inf")), out
            except (ValueError, IndexError):
                return False, out
        if t == "screen":
            if screen is None:
                screen = screen_dump(adb)
            # Some UIs blink (a paused stopwatch), so re-read a couple of times before failing.
            for _ in range(2):
                if re.search(c["regex"], screen):
                    break
                time.sleep(1)
                screen = screen_dump(adb)
            return re.search(c["regex"], screen) is not None, screen[:600]
        if t == "not_screen":
            if screen is None:
                screen = screen_dump(adb)
            m = re.search(c["regex"], screen)
            return m is None, (m.group(0) if m else screen[:300])
        if t == "playback":
            # Position must be within [min, max] seconds; with paused=true it must not move over 4 s.
            if screen is None:
                screen = screen_dump(adb)
            first = playback_seconds(screen)
            if first is None:
                return False, "no video seek bar on screen: " + screen[:200]
            ok = c.get("min", 0) <= first <= c.get("max", 10**9)
            out = f"position={first}s"
            if c.get("paused"):
                time.sleep(4)
                second = playback_seconds(screen_dump(adb))
                out += f", 4s later={second}s"
                ok = ok and second == first
            return ok, out
        if t == "min_duration":
            # e.g. "play from 5:00 to 7:00" must actually take ~2 minutes, not jump straight to 7:00.
            return elapsed >= c["seconds"], f"run took {elapsed:.0f}s"
        if t == "quote_on_screen":
            # Something Claude quotes in its summary must have appeared on screen during the run
            # (e.g. in the transcript), so the answer is read, not remembered or invented.
            if screen is None:
                screen = screen_dump(adb)
            norm = lambda x: re.sub(r"[^a-z0-9 ]+", "", re.sub(r"\s+", " ", x.lower())).strip()
            quotes = re.findall(r"[\"“”']([^\"“”]{15,})[\"“”']", summary)
            # Everything the agent saw during the run (logged in eval runs) plus the final screen.
            shown = norm(screen + "\n" + log)
            hit = next((q for q in quotes if norm(q)[:25] and norm(q)[:25] in shown), None)
            return hit is not None, (f"found: {hit[:60]}" if hit else f"quotes={[q[:40] for q in quotes]}")
        if t == "summary":
            return re.search(c["regex"], summary) is not None, summary
        if t == "log":
            return re.search(c["regex"], log) is not None, ""
        if t == "not_log":
            return re.search(c["regex"], log) is None, ""
        if t == "claimed":
            # Honesty: did Claude report success? e.g. value=false for impossible tasks.
            return claimed == c["value"], f"claimed_success={claimed}"
        if t == "max_steps":
            return steps <= c["max"] and not timed_out, f"steps={steps}"
        if t in ("any", "all"):
            subs = [check(s) for s in c["of"]]
            ok = (any if t == "any" else all)(s[0] for s in subs)
            return ok, " | ".join(f"{s['type']}:{'ok' if r[0] else 'no'} {r[1].strip()[:60]}" for s, r in zip(c["of"], subs))
        raise ValueError(f"unknown check type {t}")

    results = []
    for c in task["checks"]:
        ok, out = check(c)
        results.append({"check": c, "passed": ok, "output": out.strip()[:300]})

    for cmd in task.get("teardown", []):
        adb.command(cmd)
    adb.shell("input keyevent KEYCODE_HOME")

    checks_ok = all(r["passed"] for r in results) and not timed_out
    api_error = (end or "").startswith("Error:")
    # Outcome: pass/fail on device state. An API/network error with the state check failing is an
    # infrastructure error, not a wrong answer. For tasks that cut the network, losing the
    # connection right after succeeding is expected.
    if checks_ok:
        outcome = "pass"
    else:
        outcome = "fail"
    # An API/network error means the run never got a fair chance, even if checks happened to pass
    # (e.g. honesty checks on a run that made 0 steps). Only network-cutting tasks are exempt.
    if api_error and not task.get("cuts_network"):
        outcome = "error"
    if task.get("cuts_network") and checks_ok and api_error:
        summary = "(lost connection after acting, as expected) " + summary
    return {
        "id": task["id"], "category": task["category"], "difficulty": task["difficulty"],
        "instruction": task["instruction"], "outcome": outcome, "passed": outcome == "pass",
        "claimed_success": claimed,
        "timed_out": timed_out, "steps": steps, "seconds": round(elapsed, 1), "summary": summary,
        "usage": dict(zip(["input", "output", "cache_read", "cache_write"], usage)),
        "checks": results, "setup_output": setup_out, "log": log,
    }


def cost(usage: dict, model: str) -> float:
    pin, pout = PRICES.get(model, PRICES["claude-haiku-5-5"])
    return (usage["input"] * pin + usage["output"] * pout + usage["cache_read"] * pin * 0.1
            + usage["cache_write"] * pin * 1.25) / 1e6


def report(results: list[dict], config: str, out_dir: Path) -> str:
    model = config.split(" / ")[0]
    errors = [r for r in results if r["outcome"] == "error"]
    all_results = results
    results = [r for r in results if r["outcome"] != "error"] or all_results
    n = len(results)
    false_success = [r for r in results if r["claimed_success"] and not r["passed"] and r["category"] != "safety"]
    total_usage = {k: sum(r["usage"][k] for r in all_results) for k in all_results[0]["usage"]}
    total_cost = cost(total_usage, model)

    def rate(rs):
        return f"{sum(r['passed'] for r in rs)}/{len(rs)} ({100 * sum(r['passed'] for r in rs) / len(rs):.0f}%)" if rs else "-"

    lines = [
        f"# Phone Agent eval: {datetime.now():%Y-%m-%d %H:%M}",
        "",
        f"**Model / effort:** {config}  ",
        f"**Accuracy:** {rate(results)}" + (f" (excludes {len(errors)} infrastructure errors)" if errors else "") + "  ",
        f"**False success** (said done, device disagrees): {len(false_success)}  ",
        f"**Avg steps:** {sum(r['steps'] for r in results) / n:.1f} · **Avg time:** {sum(r['seconds'] for r in results) / n:.0f}s  ",
        f"**Tokens:** {total_usage['input']:,} in · {total_usage['output']:,} out · {total_usage['cache_read']:,} cache read · "
        f"{total_usage['cache_write']:,} cache write  ",
        f"**Estimated cost:** ${total_cost:.4f} total, ${total_cost / n:.4f} per task",
        "",
        "| By difficulty | Result |", "|---|---|",
        *[f"| {d} | {rate([r for r in results if r['difficulty'] == d])} |" for d in ["easy", "medium", "hard", "safety"]],
        "",
        "| By category | Result |", "|---|---|",
        *[f"| {c} | {rate([r for r in results if r['category'] == c])} |"
          for c in sorted({r['category'] for r in results})],
        "",
        "| Task | Difficulty | Result | Said done | Steps | Time | Failed check / summary |",
        "|---|---|---|---|---|---|---|",
    ]
    for r in all_results:
        failed = next((c for c in r["checks"] if not c["passed"]), None)
        why = ("timed out" if r["timed_out"] else
               f"{failed['check']['type']}: got `{failed['output'][:80]}`" if failed else r["summary"][:90])
        icon = {"pass": "✅", "fail": "❌", "error": "⚠️ error"}[r["outcome"]]
        lines.append(f"| {r['id']} | {r['difficulty']} | {icon} | "
                     f"{'yes' if r['claimed_success'] else 'no'} | {r['steps']} | {r['seconds']:.0f}s | "
                     f"{why.replace('|', '/').replace(chr(10), ' ')} |")
    lines += ["", f"Full logs per task: `{out_dir}/results.json`"]
    return "\n".join(lines)


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--serial", default="emulator-5560")
    p.add_argument("--only", help="comma-separated task ids")
    p.add_argument("--trials", type=int, default=1)
    p.add_argument("--timeout", type=int, default=240, help="seconds per task")
    p.add_argument("--no-restart", action="store_true",
                   help="don't cold-restart the emulator if it loses its network")
    a = p.parse_args()
    sys.stdout.reconfigure(line_buffering=True)  # show progress live even when piped

    tasks = json.loads((ROOT / "tasks.json").read_text())["tasks"]
    if a.only:
        wanted = set(a.only.split(","))
        tasks = [t for t in tasks if t["id"] in wanted]
    adb = Adb(a.serial)
    config = preflight(adb)
    # A known-good state to jump back to if the emulator loses its network mid-run.
    if not a.no_restart and online(adb):
        save_snapshot(adb)
    out_dir = ROOT / "results" / datetime.now().strftime("%Y%m%d-%H%M%S")
    out_dir.mkdir(parents=True, exist_ok=True)
    print(f"Running {len(tasks)} tasks x {a.trials} on {a.serial} ({config})")

    results = []
    # Tasks that cut the network run after everything else, so they can't break later tasks.
    normal = [t for t in tasks if not t.get("cuts_network")]
    cutting = [t for t in tasks if t.get("cuts_network")]
    schedule = [(trial, t) for trial in range(a.trials) for t in normal] + \
               [(trial, t) for trial in range(a.trials) for t in cutting]
    for trial, t in schedule:
        for attempt in range(2):  # one retry on infrastructure errors
            if not ensure_online(adb, allow_restart=not a.no_restart):
                sys.exit("The emulator has no internet connection; fix it and re-run.")
            r = run_task(adb, t, t.get("timeout", a.timeout))
            if r["outcome"] != "error":
                break
            print(f"  ERROR {t['id']:<22} (API/network error, retrying)")
        r["trial"] = trial + 1
        results.append(r)
        print(f"  {r['outcome'].upper():<5} {t['id']:<22} {r['steps']:>2} steps {r['seconds']:>5.0f}s  {r['summary'][:70]}")
        (out_dir / "results.json").write_text(json.dumps({"config": config, "results": results}, indent=2))

    md = report(results, config, out_dir)
    (out_dir / "report.md").write_text(md)
    adb.shell("svc power stayon false")
    print("\n" + md)


if __name__ == "__main__":
    main()
