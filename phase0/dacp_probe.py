#!/usr/bin/env python3
"""Phase 0 DACP probe: throwaway script to check that Music.app on macOS still speaks DACP.

Standard library only. Uses the macOS `dns-sd` tool for Bonjour advertising and discovery.
Written from scratch; URL formats were checked against public reverse-engineering notes.

Subcommands (run in order):
  selftest              offline checks: pairing hash test vector, DMAP round trip
  pair                  advertise _touch-remote._tcp, show a 4-digit code, wait for Music's /pair
  discover              browse for _touch-able._tcp and resolve the paired library
  login                 GET /login, print session info
  playpause             toggle play/pause
  status                read play status once (revision 1, does not block)
  playlists             list containers (playlists) with item counts
  items <container-id>  list items in a playlist
  play <container-id> <container-item-id>   play one playlist item via playspec

Pairing state (GUID, library service name) lives in a chmod-600 file OUTSIDE the project:
  $DACP_STATE or ~/Library/Application Support/dacp-phase0/pairing.json
"""
import hashlib
import ipaddress
import json
import os
import random
import re
import secrets
import socket
import struct
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, HTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
FIXTURES = os.path.join(HERE, "fixtures")
STATE = os.environ.get(
    "DACP_STATE",
    os.path.expanduser("~/Library/Application Support/dacp-phase0/pairing.json"),
)
SECRETS = []  # strings redacted from all output

# ---------------------------------------------------------------- utilities


def redact(s):
    s = str(s)
    for sec in SECRETS:
        if sec:
            s = s.replace(sec, "<redacted>")
    s = re.sub(r"(session-id=)\d+", r"\1<sid>", s)
    s = re.sub(r"(pairing-guid=0x)[0-9A-Fa-f]+", r"\1<guid>", s)
    return s


def log(*a):
    print(redact(" ".join(str(x) for x in a)), flush=True)


def load_state():
    try:
        with open(STATE) as f:
            st = json.load(f)
    except FileNotFoundError:
        return {}
    SECRETS.extend([st.get("guid", ""), st.get("pair", "")])
    return st


def save_state(st):
    os.makedirs(os.path.dirname(STATE), mode=0o700, exist_ok=True)
    fd = os.open(STATE, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w") as f:
        json.dump(st, f, indent=2)
    os.chmod(STATE, 0o600)


# ---------------------------------------------------------------- pairing hash


def pairing_hash(pair_hex: str, code: str) -> str:
    """MD5 of the 16-char Pair string, then each code digit followed by a NUL byte, uppercase hex."""
    data = pair_hex.encode("ascii") + b"".join(d.encode("ascii") + b"\x00" for d in code)
    return hashlib.md5(data).hexdigest().upper()


# ---------------------------------------------------------------- DMAP codec

# Tags known to be containers. Unknown tags fall back to a structural guess.
CONTAINERS = {
    "msrv", "mlog", "mupd", "avdb", "mlcl", "mlit", "aply", "apso", "adbs", "cmst",
    "mdcl", "cmpa", "casp", "cmgt", "agal", "agar", "abro", "abar", "abal", "abgn",
    "mshl", "mccr", "mdcl", "cacr", "cmcp", "msml", "mlcl", "prsv", "arif", "aeSV",
}
STRINGS = {
    "minm", "cann", "cana", "canl", "cang", "asal", "asar", "asaa", "asgn", "ascm",
    "cmnm", "cmty", "mshc", "ceWM", "ascp", "asfm", "asdt", "assn", "assa", "assl",
}


def _looks_like_container(payload: bytes) -> bool:
    if len(payload) < 8:
        return False
    i = 0
    while i < len(payload):
        if i + 8 > len(payload):
            return False
        tag = payload[i : i + 4]
        if not all(48 <= c <= 122 for c in tag):
            return False
        (ln,) = struct.unpack(">I", payload[i + 4 : i + 8])
        i += 8 + ln
    return i == len(payload)


def dmap_decode(buf: bytes):
    """Return a list of (tag, value) where value is bytes/int/str or a nested list."""
    out = []
    i = 0
    while i + 8 <= len(buf):
        tag = buf[i : i + 4].decode("latin-1")
        (ln,) = struct.unpack(">I", buf[i + 4 : i + 8])
        payload = buf[i + 8 : i + 8 + ln]
        i += 8 + ln
        if tag in CONTAINERS or (tag not in STRINGS and _looks_like_container(payload)):
            out.append((tag, dmap_decode(payload)))
        elif tag in STRINGS:
            out.append((tag, payload.decode("utf-8", "replace")))
        elif ln in (1, 2, 4, 8):
            out.append((tag, int.from_bytes(payload, "big")))
        else:
            # try as text, else keep raw bytes
            try:
                s = payload.decode("utf-8")
                out.append((tag, s if s.isprintable() else payload))
            except UnicodeDecodeError:
                out.append((tag, payload))
    return out


def dmap_encode(items):
    """items: list of (tag, value). value: list -> container, str -> utf-8, bytes raw, (int, size) -> int."""
    out = b""
    for tag, val in items:
        if isinstance(val, list):
            payload = dmap_encode(val)
        elif isinstance(val, str):
            payload = val.encode("utf-8")
        elif isinstance(val, tuple):
            n, size = val
            payload = n.to_bytes(size, "big")
        else:
            payload = val
        out += tag.encode("ascii") + struct.pack(">I", len(payload)) + payload
    return out


def find(tree, tag):
    for t, v in tree:
        if t == tag:
            return v
        if isinstance(v, list):
            r = find(v, tag)
            if r is not None:
                return r
    return None


def find_all(tree, tag):
    res = []
    for t, v in tree:
        if t == tag:
            res.append(v)
        elif isinstance(v, list):
            res.extend(find_all(v, tag))
    return res


def dump(tree, indent=0):
    for t, v in tree:
        if isinstance(v, list):
            log("  " * indent + t)
            dump(v, indent + 1)
        else:
            if isinstance(v, bytes):
                v = "0x" + v.hex() if len(v) <= 32 else f"<{len(v)} bytes>"
            log("  " * indent + f"{t}: {v!r}")


# ---------------------------------------------------------------- Bonjour via dns-sd


def run_dnssd(args, seconds):
    """Run dns-sd under a pty (so output is line-buffered) and return its output after N seconds."""
    p = subprocess.Popen(
        ["script", "-q", "/dev/null", "dns-sd", *args],
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL,
    )
    try:
        out, _ = p.communicate(timeout=seconds)
    except subprocess.TimeoutExpired:
        p.kill()
        out, _ = p.communicate()
    return out.decode("utf-8", "replace")


def browse(regtype, seconds=3):
    out = run_dnssd(["-B", regtype, "local"], seconds)
    names = []
    for line in out.splitlines():
        m = re.search(r"\s(Add)\s+\d+\s+\d+\s+local\.\s+" + re.escape(regtype) + r"\.\s+(.*)$", line)
        if m and m.group(2).strip() not in names:
            names.append(m.group(2).strip())
    return names


def resolve(name, regtype, seconds=3):
    out = run_dnssd(["-L", name, regtype, "local"], seconds)
    m = re.search(r"can be reached at (\S+?)\.?:(\d+)", out)
    if not m:
        return None
    host, port = m.group(1), int(m.group(2))
    txt = {}
    after = out[m.end():]
    for k, v in re.findall(r"([A-Za-z0-9.\-]+)=(\S*)", after):
        txt.setdefault(k, v)
    return {"host": host, "port": port, "txt": txt}


def host_to_ip(host):
    """Resolve via mDNS (dns-sd -G), preferring a non-loopback LAN address like a phone would see."""
    out = run_dnssd(["-G", "v4", host], 2)
    ips = re.findall(r"\s(\d+\.\d+\.\d+\.\d+)\s", out)
    for ip in ips:
        if not ip.startswith("127."):
            return ip
    return ips[0] if ips else None


# ---------------------------------------------------------------- pair


def cmd_pair(timeout_s=300):
    st = load_state()
    pair_hex = secrets.token_hex(8).upper()  # 16 hex chars, also used as the GUID (as known clients do)
    SECRETS.append(pair_hex)
    code = f"{random.randint(0, 9999):04d}"
    expected = pairing_hash(pair_hex, code)
    result = {}
    done = threading.Event()

    class H(BaseHTTPRequestHandler):
        def log_message(self, *a):
            pass

        def do_GET(self):
            client = self.client_address[0]
            ip = ipaddress.ip_address(client)
            if not (ip.is_private or ip.is_loopback or ip.is_link_local):
                log(f"[pair] rejecting non-LAN client {client}")
                self.send_error(403)
                return
            u = urllib.parse.urlparse(self.path)
            q = urllib.parse.parse_qs(u.query)
            log(f"[pair] {client} -> {u.path} params={sorted(q)} UA={self.headers.get('User-Agent')!r}")
            if u.path != "/pair":
                self.send_error(404)
                return
            got = (q.get("pairingcode") or [""])[0].upper()
            if got != expected:
                log("[pair] pairingcode hash mismatch (wrong code typed?) -> 404")
                self.send_error(404)
                return
            body = dmap_encode([
                ("cmpa", [
                    ("cmpg", bytes.fromhex(pair_hex)),
                    ("cmnm", "Pixel DACP Probe"),
                    ("cmty", "iPod"),
                ])
            ])
            self.send_response(200)
            self.send_header("Content-Type", "application/x-dmap-tagged")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            result["servicename"] = (q.get("servicename") or [""])[0]
            result["client"] = client
            result["headers"] = {k: v for k, v in self.headers.items()}
            done.set()

    srv = HTTPServer(("0.0.0.0", 0), H)
    port = srv.server_address[1]
    t = threading.Thread(target=srv.serve_forever, daemon=True)
    t.start()

    txt = ["txtvers=1", "DvNm=Pixel DACP Probe", "RemV=10000", "DvTy=iPod", "RemN=Remote", f"Pair={pair_hex}"]
    adv = subprocess.Popen(
        ["dns-sd", "-R", pair_hex, "_touch-remote._tcp", "local", str(port), *txt],
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
    )
    log(f"[pair] advertising _touch-remote._tcp on port {port}, TXT keys {[x.split('=')[0] for x in txt]}")
    print("", flush=True)
    print(f"    ENTER THIS CODE IN MUSIC:  {code}", flush=True)
    print("", flush=True)
    log("[pair] In Music: sidebar > Devices > 'Pixel DACP Probe' (Remote), then type the code.")
    try:
        ok = done.wait(timeout_s)
    finally:
        adv.terminate()
        time.sleep(0.5)
        srv.shutdown()
    if not ok:
        log(f"[pair] FAIL: no valid /pair request within {timeout_s}s")
        return 1
    st.update({"guid": pair_hex, "pair": pair_hex, "servicename": result["servicename"], "paired_at": time.time()})
    save_state(st)
    log(f"[pair] OK: paired. Music connected from {result['client']}, servicename={result['servicename']}")
    log(f"[pair] request headers: {result['headers']}")
    log(f"[pair] state saved to {STATE} (chmod 600)")
    return 0


# ---------------------------------------------------------------- session


class Dacp:
    def __init__(self, base):
        self.base = base
        self.sid = None

    def get(self, path, fixture=None, timeout=10, raw=False):
        url = self.base + path
        if self.sid is not None and "session-id=" not in path:
            url += ("&" if "?" in path else "?") + f"session-id={self.sid}"
        req = urllib.request.Request(url, headers={
            "Viewer-Only-Client": "1",
            "Client-DAAP-Version": "3.13",
            "Client-DACP-Version": "2.0",
        })
        t0 = time.time()
        try:
            with urllib.request.urlopen(req, timeout=timeout) as r:
                body = r.read()
                status = r.status
                ctype = r.headers.get("Content-Type")
        except urllib.error.HTTPError as e:
            log(f"  GET {path} -> HTTP {e.code}")
            raise
        log(f"  GET {path} -> {status} {ctype} {len(body)}B in {time.time()-t0:.2f}s")
        if fixture and body:
            os.makedirs(FIXTURES, exist_ok=True)
            with open(os.path.join(FIXTURES, fixture), "wb") as f:
                f.write(body)
        if raw or not body:
            return body
        return dmap_decode(body)


def locate_library(st):
    names = browse("_touch-able._tcp", 3)
    log(f"[discover] _touch-able._tcp instances: {names}")
    want = st.get("servicename")
    name = want if want in names else (names[0] if names else None)
    if not name:
        return None
    info = resolve(name, "_touch-able._tcp", 3)
    if not info:
        return None
    info["name"] = name
    info["ip"] = host_to_ip(info["host"])
    return info


def connect(st):
    info = locate_library(st)
    if not info:
        log("[login] FAIL: paired library not found via _touch-able._tcp")
        sys.exit(1)
    log(f"[discover] {info['name']} at {info['host']} ({info['ip']}):{info['port']} TXT={info['txt']}")
    d = Dacp(f"http://{info['ip']}:{info['port']}")
    try:
        si = d.get("/server-info", fixture="server-info.dmap")
        dump(si)
    except Exception as e:
        log(f"  server-info error: {e}")
    tree = d.get(f"/login?pairing-guid=0x{st['guid']}")
    d.sid = find(tree, "mlid")
    log(f"[login] OK: session established (mlid present={d.sid is not None})")
    return d


def cmd_discover():
    st = load_state()
    for t in ["_touch-able._tcp", "_dacp._tcp", "_daap._tcp", "_home-sharing._tcp"]:
        log(f"{t}: {browse(t, 3)}")
    info = locate_library(st)
    log(f"resolved: {info}")
    return 0


def print_status(tree):
    caps = find(tree, "caps")
    state = {2: "stopped", 3: "paused", 4: "playing"}.get(caps, caps)
    log(f"[status] state={state} shuffle={find(tree,'cash')} repeat={find(tree,'carp')} rev={find(tree,'cmsr')}")
    log(f"[status] track={find(tree,'cann')!r} artist={find(tree,'cana')!r} album={find(tree,'canl')!r}")
    canp = find(tree, "canp")
    if isinstance(canp, bytes) and len(canp) == 16:
        dbid, plid, plitem, itemid = struct.unpack(">IIII", canp)
        log(f"[status] canp db={dbid} container={plid} container-item={plitem} item={itemid}")
    log(f"[status] remaining_ms={find(tree,'cant')} total_ms={find(tree,'cast')}")


def main(argv):
    if not argv:
        print(__doc__)
        return 2
    cmd = argv[0]
    if cmd == "selftest":
        h = pairing_hash("0000000000000001", "1234")
        assert h == "690E6FF61E0D7C747654A42AED17047D", h
        enc = dmap_encode([("cmpa", [("cmpg", bytes.fromhex("0011223344556677")), ("cmnm", "x"), ("cmty", "iPod")])])
        dec = dmap_decode(enc)
        assert find(dec, "cmnm") == "x" and find(dec, "cmty") == "iPod", dec
        assert find(dec, "cmpg") == 0x0011223344556677, dec
        print("selftest OK: pairing hash vector matches; DMAP round trip OK")
        return 0
    if cmd == "pair":
        return cmd_pair(int(argv[1]) if len(argv) > 1 else 300)
    if cmd == "discover":
        return cmd_discover()

    st = load_state()
    if not st.get("guid"):
        log("not paired: run `pair` first")
        return 1
    d = connect(st)
    if cmd == "login":
        return 0
    if cmd == "playpause":
        d.get("/ctrl-int/1/playpause")
        time.sleep(1)
        print_status(d.get("/ctrl-int/1/playstatusupdate?revision-number=1"))
        return 0
    if cmd == "status":
        tree = d.get("/ctrl-int/1/playstatusupdate?revision-number=1", fixture="playstatus.dmap")
        dump(tree)
        print_status(tree)
        vol = d.get("/ctrl-int/1/getproperty?properties=dmcp.volume", fixture="getproperty-volume.dmap")
        log(f"[status] volume={find(vol, 'cmvo')}")
        return 0
    dbs = d.get("/databases", fixture="databases.dmap")
    db = find_all(dbs, "mlit")[0]
    dbid, dbpid, dbname = find(db, "miid"), find(db, "mper"), find(db, "minm")
    log(f"[db] id={dbid} persistentid={dbpid:x} name={dbname!r} items={find(db,'mimc')} containers={find(db,'mctc')}")
    if cmd == "playlists":
        tree = d.get(
            f"/databases/{dbid}/containers?meta=dmap.itemname,dmap.itemcount,dmap.itemid,dmap.persistentid,"
            "daap.baseplaylist,com.apple.itunes.special-playlist,com.apple.itunes.smart-playlist,"
            "dmap.parentcontainerid",
            fixture="containers.dmap", timeout=30,
        )
        for it in find_all(tree, "mlit"):
            log(f"  container id={find(it,'miid')} count={find(it,'mimc')} base={find(it,'abpl')} "
                f"special={find(it,'aePS')} smart={find(it,'aeSP')} name={find(it,'minm')!r}")
        return 0
    if cmd == "items":
        cid = int(argv[1])
        tree = d.get(
            f"/databases/{dbid}/containers/{cid}/items?meta=dmap.itemname,dmap.itemid,dmap.persistentid,"
            "daap.songartist,daap.songalbum,daap.songtime,dmap.containeritemid,com.apple.itunes.mediakind,"
            "com.apple.itunes.cloud-id,com.apple.itunes.extended-media-kind&type=music",
            fixture=f"container-{cid}-items.dmap", timeout=60,
        )
        items = find_all(tree, "mlit")
        log(f"[items] returned={len(items)} mtco={find(tree,'mtco')} mrco={find(tree,'mrco')}")
        for it in items[:int(argv[2]) if len(argv) > 2 else 40]:
            log(f"  ci={find(it,'mcti')} item={find(it,'miid')} kind={find(it,'aeMK')} "
                f"{find(it,'minm')!r} - {find(it,'asar')!r}")
        return 0
    if cmd == "play":
        cid, ciid = int(argv[1]), int(argv[2])
        cont = d.get(f"/databases/{dbid}/containers?meta=dmap.itemid,dmap.persistentid")
        cpid = next(find(c, "mper") for c in find_all(cont, "mlit") if find(c, "miid") == cid)
        d.get(
            f"/ctrl-int/1/playspec?database-spec='dmap.persistentid:0x{dbpid:x}'"
            f"&container-spec='dmap.persistentid:0x{cpid:x}'"
            f"&container-item-spec='dmap.containeritemid:0x{ciid:x}'"
        )
        time.sleep(2)
        print_status(d.get("/ctrl-int/1/playstatusupdate?revision-number=1"))
        return 0
    print(__doc__)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
